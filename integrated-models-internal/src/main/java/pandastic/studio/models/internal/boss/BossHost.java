package pandastic.studio.models.internal.boss;

import org.bukkit.entity.EntityType;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.ai.AiPoint;

import java.util.UUID;

/**
 * One boss creature, the thread allowed to touch it, and everything this layer does to it and to the world
 * immediately around it.
 *
 * <h2>The seam the whole region-safety argument rests on</h2>
 * On a regionised server a creature may only be touched from the thread ticking the region that owns it,
 * and the platform has no strict checking mode — a cross-region touch fails silently rather than throwing.
 * Worse, on plain Paper the entity-add thread check <em>ignores the chunk coordinates entirely</em> and is
 * literally "am I a tick thread", while on Folia it resolves real region ownership. So the permissive
 * server is the one in front of us and the strict one is the one an operator migrates to, which is the
 * worst ordering available: the mistake ships and the first person to meet it is somebody else.
 *
 * <p>This interface therefore puts every platform operation the boss layer performs behind one object
 * whose implementation is the only place in the package that names a platform type. Everything else here —
 * the verdict, the conversion, the ledger, the pool arithmetic, the seal, the pause bookkeeping, the
 * teardown ordering — is logic over this seam and is exercised against a substitute with no server
 * anywhere.
 *
 * <h2>Why the scheduler is the creature's and not its region's</h2>
 * An entity scheduler follows its entity across region and world changes, and its task dies with the
 * entity. A region-scheduled task is pinned to the region it was posted from, so a boss step dispatched
 * that way runs on the wrong thread the moment the creature crosses a boundary — silently, because nothing
 * checks.
 */
public interface BossHost {

    /** The creature. Safe to hold; not safe to read from a thread that does not own it. */
    @NotNull Mob mob();

    /**
     * The creature's identity.
     *
     * <p>On the seam rather than read through {@link #mob()} because it is the one thing about a creature
     * this layer needs from a thread that may not own it: the damage listener looks a boss up by it on
     * whichever region fired the event, and the teardown path runs from anywhere. An identity never
     * changes, so a host is expected to capture it once.
     */
    @NotNull UUID creatureId();

    /**
     * Whether the calling thread is the one allowed to read and mutate this creature.
     *
     * <p>The guard on this layer's own entry points. The platform will not guard them, so an entry point
     * that happens to be called from the wrong thread produces a corrupt write and no diagnostic at all.
     */
    boolean isOwnedByCurrentThread();

    /** Whether the creature still exists. Only meaningful on the owning thread. */
    boolean isAlive();

    /**
     * The game time of the creature's world, in ticks.
     *
     * <p>Game time and not a wall clock, for the reason the AI layer's own clock is game time: a creature
     * in an unloaded chunk stops ticking, and a wall clock would expire a per-attacker cooldown while the
     * boss was not there to notice. Owning-thread only.
     */
    long gameTime();

    /**
     * Runs {@code work} on the thread allowed to touch this creature, soon.
     *
     * @param work what to run
     * @return {@code false} if there is no such thread any more, meaning the creature is gone and
     *         {@code work} will never run. The caller decides what that means
     */
    boolean submit(@NotNull Runnable work);

    /**
     * Dispatches {@code body} every {@code periodTicks} on the thread allowed to touch this creature.
     *
     * @param body        the step, run on the owning thread; never concurrently with itself
     * @param retired     run instead, once, if the creature is removed. For an entity this is the
     *                    <em>only</em> notification the platform gives that it is gone, which is what makes
     *                    it the authoritative teardown trigger. The platform documents it as critical code
     *                    — it must not remove entities, load chunks or load worlds — so a callback
     *                    installed here does cheap bookkeeping and nothing else
     * @param periodTicks ticks between executions
     * @return the handle to cancel with, or {@code null} if the creature was already gone, in which case
     *         neither callback will ever run and the caller owns the unwind
     */
    @Nullable BossTask repeat(@NotNull Runnable body, @NotNull Runnable retired, long periodTicks);

    /**
     * Makes the creature ready to be a boss. Owning-thread only.
     *
     * <p>Three writes, all plain platform API, all reversed by {@link #restore()}:
     *
     * <ol>
     *   <li>The invulnerability window goes to <strong>zero</strong>. This is a <em>correctness</em> write
     *       rather than a tuning one. Vanilla's own i-frame test returns <strong>before the damage event is
     *       built at all</strong> — the server compares the amount against the last one it took and returns
     *       {@code false} with no event fired — so with the default twenty-tick window a ten-player fight
     *       hands this engine one hit in ten and the only symptom is a boss that seems to have far more
     *       health than its pool says. The engine's own per-attacker cooldown replaces it.</li>
     *   <li>The knockback resistance goes to the profile's. The platform multiplies a knockback's strength
     *       by {@code 1 - resistance} on the first instructions of its own knockback routine, so {@code 1}
     *       is immovable; the cancellable knockback <em>event</em> still fires, which is correct.</li>
     *   <li>The creature is made non-persistent, so a server that stops mid-fight does not come back with a
     *       boss standing in an empty arena with no fight attached to it.</li>
     * </ol>
     *
     * <p>What this deliberately does <strong>not</strong> do is set the entity invulnerable or write
     * {@code MAX_HEALTH}; both are argued on {@link pandastic.studio.models.api.boss.Boss}.
     *
     * @param knockbackResistance the profile's resistance, a fraction in {@code [0, 1]}
     * @return whether the writes were made; {@code false} if the creature had already gone
     */
    boolean prepare(double knockbackResistance);

    /**
     * Puts back what {@link #prepare} changed. Owning-thread only.
     *
     * <p>Best effort: a creature that has already been removed is not written to, and that is the common
     * case, because the usual end of a boss is its own death.
     */
    void restore();

    /**
     * The online player with {@code playerId}, or {@code null}.
     *
     * <p>On the seam rather than reached directly, so this package names no platform type outside its
     * implementation — and so a test can decide who is online. Safe from any thread: the platform's player
     * lookup is a concurrent map keyed by identity and is region-independent, which is the same property
     * the seat layer leans on when it asks whether a rider is still connected.
     *
     * @param playerId who to look up
     * @return the player, or {@code null} if they are not online
     */
    @Nullable Player onlinePlayer(@NotNull UUID playerId);

    /**
     * Kills the creature, crediting {@code credit}. Owning-thread only.
     *
     * <p><strong>Must not go through the damage pipeline.</strong> The platform's kill path sets the health
     * and calls the death routine directly, so it fires no damage event and this engine's own listener is
     * not re-entered. The alternative a contributor reaches for first — damaging the creature by a huge
     * amount — goes <em>through</em> that pipeline, where our listener zeroes it: a boss that can never die,
     * with nothing in a log to point at.
     *
     * @param credit who to attribute the kill to, or {@code null}
     * @return whether the creature was killed
     */
    boolean kill(@Nullable Player credit);

    // =================================================================================================
    // The world around it: the attack, projectile and summon layers' half
    // =================================================================================================

    /**
     * Where the creature is. Owning-thread only.
     *
     * <p>An {@link AiPoint} rather than a platform location for the reason that record states: a location
     * carries a world reference whose interesting uses are only defined on the thread that owns the region
     * being asked about, and what comes out of here is handed to a consumer's trigger body.
     *
     * @return the position
     */
    @NotNull AiPoint position();

    /**
     * Whether the calling thread may create an entity at {@code location} inline.
     *
     * <p>Asked of a <em>position</em> rather than of the creature, because the owning region is a property
     * of the chunk a position falls in — which is the whole reason a summon placed away from the boss has to
     * be dispatched rather than spawned where the step is standing.
     *
     * <p><strong>Do not read a {@code true} from the platform as a safety net on the server in front of us.</strong>
     * On plain Paper the platform's own entity-add thread check is literally "am I a tick thread" and
     * ignores the chunk coordinates; only on Folia does it resolve region ownership. So a wrong-region spawn
     * passes silently here and throws there, which is the worst ordering available — the mistake ships and
     * the first person to meet it is an operator who migrated. The correctness of the hop rests on this
     * method being asked, not on anything complaining when it is not.
     *
     * @param location where the entity would go
     * @return whether an inline spawn there is legal
     */
    boolean ownsLocation(@NotNull AiPoint location);

    /**
     * Runs {@code work} on the thread that owns {@code location}, soon.
     *
     * <p>The region hop, and it is <strong>not</strong> a violation of this project's "never the region
     * scheduler for per-entity work" rule: a spawn is per-<em>location</em> work, which is exactly what a
     * region scheduler is for, and the entity it creates does not exist yet so it has no scheduler of its
     * own to use. Everything done to that entity <em>afterwards</em> goes through {@link BossMinion}.
     *
     * @param location where the work belongs
     * @param work     what to run
     * @return {@code false} if nothing will ever tick that region again — an unloaded world — meaning
     *         {@code work} will never run
     */
    boolean runAt(@NotNull AiPoint location, @NotNull Runnable work);

    /**
     * Spawns a platform projectile at the creature and throws it along {@code velocity}.
     *
     * <p>Owning-thread only, and legal inline for the same reason a projectile is launched <em>at</em> the
     * boss: the boss's own thread owns the boss's own chunk by construction. After this the server owns the
     * arc, the collision and the hit, and this plugin holds a count rather than a task.
     *
     * @param type     what to spawn
     * @param velocity blocks per tick along each axis, already scaled to the projectile's speed
     * @return the projectile's identity, or {@code null} if the type cannot be spawned or the creature has
     *         gone
     */
    @Nullable UUID launchProjectile(@NotNull EntityType type, @NotNull AiPoint velocity);

    /**
     * Spawns an invisible, weightless, silent, invulnerable, non-persistent carrier at {@code location}.
     *
     * <p>Furniture: it has no AI, no collision and no opinion of its own, so the flight arithmetic is this
     * layer's. Must only be called from a thread {@link #ownsLocation(AiPoint)} accepts.
     *
     * @param type     what to spawn; an armour stand is the designed-for case
     * @param location where to put it
     * @return the carrier, or {@code null} if the type cannot be spawned or the world has gone
     */
    @Nullable BossMinion spawnCarrier(@NotNull EntityType type, @NotNull AiPoint location);

    /**
     * Spawns a live, non-persistent creature at {@code location}.
     *
     * <p>Unlike a carrier this keeps its AI, its gravity and its collision, because a summon is meant to be
     * a monster. Non-persistent so that a server stopping mid-fight does not come back with a herd of
     * orphans — the single flag that makes the restart case correct with no bookkeeping at all.
     *
     * <p>Must only be called from a thread {@link #ownsLocation(AiPoint)} accepts.
     *
     * @param type     what to spawn
     * @param location where to put it
     * @return the summon, or {@code null} if the type cannot be spawned or the world has gone
     */
    @Nullable BossMinion spawnCreature(@NotNull EntityType type, @NotNull AiPoint location);

    /**
     * Damages a player, as the creature. Owning-thread only.
     *
     * <p>Refuses a target the calling thread does not also own, and that is the honest answer rather than a
     * limitation: the platform's damage routine reads the damager's own position for the knockback, so
     * dealing damage across a region boundary is a read of another thread's entity — which nothing would
     * complain about on the server in front of us and which throws on the one an operator migrates to. A mob
     * genuinely cannot reach across a boundary; vanilla's own sensors live with the same limit.
     *
     * @param target who to hurt
     * @param amount how much, in the platform's own damage units
     * @return whether the damage was applied
     */
    boolean strike(@NotNull UUID target, double amount);

    /** This boss in one short phrase, for a log line or a failure message. */
    @NotNull String describe();
}
