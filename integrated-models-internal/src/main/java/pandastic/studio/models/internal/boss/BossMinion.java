package pandastic.studio.models.internal.boss;

import org.bukkit.entity.Entity;
import org.bukkit.entity.Mob;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.ai.AiPoint;

import java.util.Optional;
import java.util.UUID;

/**
 * One entity this plugin created on a boss's behalf — a modelled projectile's carrier, or a summon — and the
 * thread allowed to touch it.
 *
 * <h2>Why this is its own seam rather than more methods on {@link BossHost}</h2>
 * Because the thread that may touch it is <strong>not the boss's</strong>. A summon walks away; a projectile
 * flies across a region boundary. Every operation below is therefore defined against <em>this</em> entity's
 * own scheduler, and the boss's step reaches none of them directly: it submits.
 *
 * <p>That is the whole of why the design says a boss's teardown submits each removal to <em>that entity's</em>
 * scheduler and never to its own. The platform checks the thread on the removal path as well as on the add
 * path — and on plain Paper that check ignores the chunk coordinates entirely, so a cross-region removal
 * passes silently on the server in front of us and throws on the one an operator migrates to.
 *
 * <h2>What is deliberately not here</h2>
 * Anything about <em>what</em> the entity is for. A carrier's flight arithmetic lives in
 * {@link BossProjectiles} and a summon's policy in {@link BossSummons}; this interface knows only how to
 * move one, watch one and end one, which is what lets both of those be driven against a substitute with no
 * server anywhere.
 */
public interface BossMinion {

    /** Its identity. Safe from any thread; captured once, because an identity never changes. */
    @NotNull UUID entityId();

    /**
     * The entity.
     *
     * <p>Safe to hold; not safe to <em>read</em> from a thread that does not own it. Exposed because a model
     * is bound to an entity through the ordinary binding layer, which is the only way a boss's projectile or
     * summon gets a model and is deliberately not a second path.
     */
    @NotNull Entity entity();

    /**
     * The entity as a creature, when it is one.
     *
     * <p>Empty for a projectile carrier, which is furniture. Read by the summon layer and by nothing else,
     * because installing a plan needs a {@code Mob} and nothing else in this layer does.
     */
    @NotNull Optional<Mob> asCreature();

    /** Whether it still exists. Only meaningful on its own thread. */
    boolean isAlive();

    /** Where it is. Owning-thread only. */
    @NotNull AiPoint position();

    /**
     * Puts it at {@code target}. Owning-thread only.
     *
     * <p>The move that is defined <strong>across a region boundary</strong>, which a projectile crossing one
     * needs and which an in-place move cannot promise. It also discards whatever velocity the entity had,
     * which for a carrier this layer moves itself every step is exactly right.
     *
     * @param target where to put it
     * @return whether the move was accepted
     */
    boolean moveTo(@NotNull AiPoint target);

    /**
     * Runs {@code work} on the thread allowed to touch it, soon.
     *
     * @param work what to run
     * @return {@code false} if there is no such thread any more, meaning it is gone and {@code work} will
     *         never run
     */
    boolean submit(@NotNull Runnable work);

    /**
     * Dispatches {@code body} every {@code periodTicks} on the thread allowed to touch it.
     *
     * @param body        the step; empty for a summon, whose task exists only for the callback below
     * @param retired     run instead, once, if the entity is removed. <strong>The only notification the
     *                    platform gives that it is gone</strong>, which is why every engine-created entity
     *                    here gets a task even when there is nothing for its body to do: without one, a
     *                    summon that died would occupy a slot against the boss's live-count ceiling for the
     *                    rest of the fight, and a boss that summoned waves would run out permanently.
     *                    Critical code — it must not remove entities, load chunks or load worlds — so a
     *                    callback installed here does cheap bookkeeping and nothing else
     * @param periodTicks ticks between executions
     * @return the handle, or {@code null} if it was already gone, in which case neither callback will ever
     *         run and the caller owns the unwind
     */
    @Nullable BossTask repeat(@NotNull Runnable body, @NotNull Runnable retired, long periodTicks);

    /**
     * Removes it from the world with no death. Owning-thread only.
     *
     * <p>{@link pandastic.studio.models.api.boss.SummonPolicy#DESPAWN}, and the only correct answer for the
     * plugin disabling.
     */
    void despawn();

    /**
     * Kills it through the platform's own death path. Owning-thread only.
     *
     * <p>{@link pandastic.studio.models.api.boss.SummonPolicy#KILL}, so an add drops its loot.
     */
    void kill();

    /** This entity in one short phrase, for a log line or a failure message. */
    @NotNull String describe();
}
