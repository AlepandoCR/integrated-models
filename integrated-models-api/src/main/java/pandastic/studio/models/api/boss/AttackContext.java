package pandastic.studio.models.api.boss;

import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.ai.AiContext;
import pandastic.studio.models.api.ai.AiPoint;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Everything a trigger or an effect body may touch, and the thread it may touch it from.
 *
 * <h2>Valid for one call, on one thread</h2>
 * Handed to a body running on the thread that owns the boss's creature, and valid for <strong>that call
 * only</strong> — {@link AiContext}'s rule, restated because it is the same rule and because getting it
 * wrong looks exactly the same: nothing throws, and a figure read later belongs to a tick that has gone.
 * Keep what you learned, not the context.
 *
 * <h2>Everything below was read once, by the step, before any body ran</h2>
 * The configuration, the clock and the roster are each read a single time per step and the figures are
 * carried in here. That is two of this project's standing hazards closed at once: a step reading
 * configuration twice can straddle a reload and mix generations, and a step reading the roster twice lets a
 * player's own sampler land between two stages, so the trigger that armed an attack and the effect that
 * fired it disagree about who is present.
 *
 * <p>Which is also why {@link #combatants()} is a list rather than a live query: it is what the position
 * index said at the top of this step, sorted nearest first, and asking it twice in one body is free.
 *
 * <h2>Outward damage goes through here and never through {@code Player#damage}</h2>
 * A body that damaged a player directly would be writing to another region's entity whenever the arena
 * reached across a boundary — the defect navicraft's own attack behaviour was repaired for, which its
 * javadoc now records as "the same bug twice". {@link #strike(UUID, double)} lets the engine do the one
 * check that matters once, and takes an identity rather than a {@code Player} so the mistake is not
 * expressible from a body at all. See {@link Combatant}.
 */
public interface AttackContext {

    /** The boss. Safe to call anything on; see the class documentation about keeping it. */
    @NotNull Boss boss();

    /**
     * What the boss published at the top of this step.
     *
     * <p>Read from here rather than from {@link Boss#getState()}, so a body and the step it is running
     * inside cannot disagree about the pool.
     */
    @NotNull BossState state();

    /** The world's monotonic tick counter, read once by the step. */
    long gameTime();

    /** Where the boss is. */
    @NotNull AiPoint position();

    /**
     * Everybody in the arena, nearest first.
     *
     * <p>Immutable, computed once per step, and empty for a boss nobody is fighting. The distances are
     * measured from {@link #position()}.
     */
    @NotNull List<Combatant> combatants();

    /** The closest player in the arena, or empty. */
    @NotNull Optional<Combatant> nearestCombatant();

    /**
     * Who this body is about, when it is about somebody.
     *
     * <p>Empty on every context the boss's own step builds, and present on exactly one kind: the context an
     * engine-owned projectile's {@code onHit} effect is run with, where it names the player the projectile
     * struck. One method rather than a second effect vocabulary, so a consumer writes one shape of lambda
     * and an impact can summon adds or launch a second projectile without learning anything new.
     *
     * @return who was struck, or empty
     */
    @NotNull Optional<UUID> victim();

    /**
     * Plays an animation on the boss, through its own {@link AnimationCue}.
     *
     * <p>A no-op answering {@code false} for a name the cue does not know. An attack's own animation is
     * played by the engine when its wind-up begins, so a body calling this is adding a second one.
     *
     * @param animationName the clip
     * @return whether anything was played
     */
    boolean playAnimation(@NotNull String animationName);

    /**
     * Launches a projectile from the boss.
     *
     * <p>Refused, answering {@code false}, when this boss already has as many of that <em>form</em> in
     * flight as {@code boss.yml} permits — the two forms have separate ceilings an order of magnitude apart
     * because one costs this plugin a scheduled task and one does not.
     *
     * @param projectile what to launch
     * @return whether it was launched
     */
    boolean launch(@NotNull BossProjectile projectile);

    /**
     * Summons creatures around the boss.
     *
     * <p>The answer is how many were <strong>admitted</strong> — accepted against the live-count ceiling —
     * rather than how many exist yet: a wave is spread over steps at {@code boss.yml}'s
     * {@code summonSpawnBudgetPerStep}, because sixteen entity adds plus sixteen model binds in one tick all
     * land on one region thread.
     *
     * @param summon what to summon
     * @return how many were admitted, between 0 and {@link BossSummon#count()}
     */
    int summon(@NotNull BossSummon summon);

    /**
     * Damages a player, as the boss.
     *
     * <p>The engine performs it, so a body never calls {@code Player#damage} and never has to decide which
     * thread that is legal on. The platform's own damage pipeline runs, so armour, enchantments, resistance,
     * the knockback and every other plugin's listener all apply — this is an ordinary hit that happens to
     * have been dealt by a boss.
     *
     * <p><strong>A target in another region is refused rather than hit.</strong> That is the honest answer
     * rather than a limitation: a mob genuinely cannot reach across a region boundary — vanilla's own
     * sensors live with the same limit, which is why a mob one region away is not looking at you — and the
     * alternative is a write to another thread's entity that nothing would complain about on the server in
     * front of us and that throws on the one an operator migrates to.
     *
     * @param target who to hurt
     * @param amount how much, in the platform's own damage units — <em>not</em> this plugin's pool units,
     *               because the player's health is the platform's
     * @return whether the damage was applied. {@code false} for somebody offline, out of reach, or already
     *         gone
     */
    boolean strike(@NotNull UUID target, double amount);
}
