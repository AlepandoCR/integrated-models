package pandastic.studio.models.api.boss;

import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.model.Model;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * One boss this plugin is driving: a creature whose health is <strong>ours</strong> and whose hits are
 * the platform's.
 *
 * <h2>The one sentence</h2>
 * The engine reads the platform's damage figure out of an {@code EntityDamageEvent}, decides whether it
 * counts and who it belongs to, <strong>zeroes it so the creature's own health never moves</strong>, and
 * subtracts a converted amount from a pool that lives in this plugin.
 *
 * <h2>Why a pool of our own</h2>
 * Because the vanilla ceiling is real, it is in a file this plugin does not own, and exceeding it is
 * silent. {@code MAX_HEALTH} is a ranged attribute whose maximum Spigot overwrites from
 * {@code settings.attribute.maxHealth.max} — {@code 1024} by default, and {@code 1024} on the server this
 * was measured against — and the attribute's own sanitiser is a clamp with no log and no exception. So a
 * forty thousand point boss written into the attribute <em>is</em> a 1024-point boss, nothing says so, and
 * no configuration of this plugin can reach the key.
 *
 * <p>Consequently the creature's {@code getHealth()} stays at whatever its species gives it for this
 * boss's entire life, and {@link #getState()} is the <strong>only</strong> truth about its health. A
 * consumer reading the entity's health is reading a number this layer deliberately never moves.
 *
 * <h2>What a hit still does, which is everything except the health</h2>
 * Zeroing the event rather than cancelling it is the whole trick, and the difference is visible: a
 * <em>cancelled</em> hit is a hit that silently did not happen, which reads as a miss, while a
 * <em>zeroed</em> hit keeps the hurt flash, the hurt sound, the knockback, the per-attacker bookkeeping
 * and the "who hurt me" resolution — every one of which the server performs after the damage has already
 * been applied. What it does not keep is the subtraction, because the subtraction is of zero.
 *
 * <h2>Three writes are made to the creature at bind, and one lever is deliberately refused</h2>
 * The i-frame window is set to zero, the knockback resistance is set to the profile's, and the creature is
 * made non-persistent. The first is a <em>correctness</em> write rather than a tuning one: vanilla's
 * invulnerability test returns <strong>before the damage event is fired at all</strong>, so with the
 * default twenty-tick window a ten-player fight hands this engine one hit in ten and the only symptom is a
 * boss that seems to have far more health than its pool says. The engine's own per-attacker cooldown
 * replaces it and ships at the value vanilla's half-window delivered.
 *
 * <p>What is refused is {@code setInvulnerable(true)}, and a future contributor will reach for it first:
 * an invulnerable entity returns from {@code hurtServer} <em>before</em> the event is built, so no
 * {@code EntityDamageEvent} is ever fired and the engine could not read the player's hit either. One lever
 * cannot do both jobs.
 *
 * <h2>How a boss dies</h2>
 * {@link #defeat(Player)} kills the creature through the platform's own kill path, which sets the health
 * and calls the death routine directly and therefore fires <strong>no damage event</strong> for this
 * engine's own listener to zero. The obvious alternative — damaging it by a huge amount — goes through the
 * damage pipeline, so our listener zeroes it: a boss that can never die, with nothing in a log to point
 * at.
 *
 * <p>What that buys is the whole vanilla death pipeline: the death event, the loot table, the experience,
 * the animation and sound, the advancement triggers. A consumer that wants no drops cancels the death
 * event or empties the loot table; a consumer that wants drops cannot synthesise them. That asymmetry is
 * why there is one answer here rather than a profile switch.
 *
 * <h2>This is a {@link Model}</h2>
 * So a consumer holding a mixed collection can tint, scale, glow and animate a boss without branching on
 * what it is. The appearance and animation vocabulary is routed to the rigged model the consumer bound to
 * the creature, exactly as a vehicle routes it to the model behind its visual, and
 * {@link #getEntity()} answers the creature — which is honest, because unlike a vehicle a boss's visual
 * <em>is</em> bound to its root.
 *
 * <h2>Do not run your own intent driver against a boss's creature</h2>
 * If you install an {@link pandastic.studio.models.api.ai.AiPlan} on the creature behind a boss, apply its
 * decisions with {@link pandastic.studio.models.api.ai.AiController#driveIntent()} and <strong>do not write a
 * driver of your own</strong>. No repeating task that reads {@code controller.intent()} and calls
 * {@code Mob#lookAt} or the creature's pathfinder, and nothing else of yours that writes that creature's
 * rotation or its path. This layer installs no plan itself — {@link BossBinder#bind} takes none — so if a
 * boss is being driven at all, the driver is one a consumer started, which is what makes this the consumer's
 * rule to keep rather than something the engine can arrange.
 *
 * <p>The reason is measured rather than stylistic. {@link #pause(PauseReason)} works by making the creature
 * unaware, which puts the server's own brain tick, both goal selectors, the path navigation, the move control
 * and the look control all past an early return — and the platform's own {@code Entity#lookAt} reaches none
 * of them: it writes the pitch, the yaw, the head yaw and both previous-tick values <em>directly</em>.
 * <strong>A paused boss driven by a consumer's own driver therefore keeps turning</strong>, and keeps
 * watching the players through the explanation they are reading. The engine's own driver returns on its
 * first line while any hold is in force, and that is the half of a pause which cannot exist while the code
 * that turns the boss lives in another plugin.
 *
 * <p>The engine cannot detect the second writer. There is no handle to register, no ownership flag to take
 * and no symptom but a boss that moves when it was told not to — two writers of one rotation with no rule for
 * which wins, which is the seat-roll defect in a new place. So it is stated here, at the one place a consumer
 * reads, rather than refused.
 *
 * <h2>Threads</h2>
 * Every getter here is safe from any thread: {@link #getState()} is one volatile read of an immutable
 * value and the collections are copies. {@link #pause}, {@link #resume} and {@link #despawn()} are safe
 * from any thread and dispatch whatever has to happen on the creature's own thread. {@link #engage()} and
 * {@link #defeat(Player)} say their own rule.
 */
public interface Boss extends Model {

    /** What this boss is: its pool, its scaling, its conversion and its arena. Fixed for its life. */
    @NotNull BossProfile getProfile();

    /**
     * The creature this boss is.
     *
     * <p>Empty once the boss has been despawned. Safe to hold while it is not; not safe to <em>read</em>
     * from a thread that does not own it, which is a property of the creature rather than of this method.
     */
    @NotNull Optional<Mob> getCreature();

    /**
     * Everything this boss will tell anybody about itself.
     *
     * <p>One volatile read of an immutable record, safe from any thread. Read it <strong>once</strong> per
     * decision and hold the result: two reads can straddle a hit and disagree about the pool.
     */
    @NotNull BossState getState();

    /**
     * Starts the fight: computes the opening pool from the roster now and publishes it.
     *
     * <p>The total is <em>not</em> final yet. For {@code rosterGraceTicks} afterwards the boss watches the
     * high-water roster count, and exactly one step then raises the total to match it and seals it. After
     * that the total is never written again for the rest of this boss's life — not by a join, a leave, a
     * death, a disconnect, a configuration reload or a phase change.
     *
     * <p>Before engagement every hit is {@link DamageVerdict#IGNORED_NOT_ENGAGED}, so a boss can stand in
     * its arena indefinitely while players gather.
     *
     * <p>Safe from any thread; the work that touches the creature is dispatched to its own thread.
     *
     * @return whether this call started the fight — {@code false} if it was already engaged or if the boss
     *         is no longer alive
     */
    boolean engage();

    /** Whether {@link #engage()} has been called. */
    boolean isEngaged();

    /** Everybody who has landed an accepted hit on this boss. A copy. */
    @NotNull Set<UUID> getCombatants();

    /**
     * How much of this boss's pool one player has spent.
     *
     * @param player who to ask about
     * @return their accumulated our-scale damage, or {@code 0} for somebody who has not hit it
     */
    double damageDealtBy(@NotNull UUID player);

    /**
     * Who has spent the most of this boss's pool.
     *
     * @return the top damager, or empty if nobody has landed an accepted hit
     */
    @NotNull Optional<UUID> topDamager();

    /**
     * Holds the boss still for a named reason.
     *
     * <p>Several reasons may be held at once and the boss is paused while any of them is, which is what
     * stops a phase transition finishing in the middle of a dialog and releasing a hold the dialog took.
     * See {@link PauseReason}.
     *
     * <p>While paused the boss takes no damage ({@link DamageVerdict#IGNORED_PAUSED}, with the platform's
     * own damage still zeroed) and its step returns on its first line — so nothing is sampled, no clock is
     * read, and any cooldown does not advance, by the absence of a term rather than by a frozen clock. The
     * creature is also made unaware, its plan's sensors are held and its running behaviours are ended, and
     * the engine's own intent driver returns on its first line.
     *
     * <p>The one thing a pause cannot reach is a driver of <em>your</em> own, which is why running one
     * against a boss's creature is prohibited rather than merely discouraged; see the class documentation.
     *
     * <p>Safe from any thread.
     *
     * @param reason why it is being held
     * @return whether this call began the pause, as opposed to adding a second hold to one already in
     *         force
     */
    boolean pause(@NotNull PauseReason reason);

    /**
     * Releases one named hold.
     *
     * @param reason the hold to release
     * @return whether this call ended the pause, as opposed to leaving another hold in force
     */
    boolean resume(@NotNull PauseReason reason);

    /** Whether any hold is in force. */
    boolean isPaused();

    /** Every hold currently in force, as an immutable snapshot. */
    @NotNull Set<PauseReason> pauseReasons();

    /**
     * Kills the boss, crediting {@code credit}.
     *
     * <p>Reached automatically when the pool is spent, and callable directly by a consumer that wants to
     * end a fight. Either way the creature is killed through the platform's own kill path, which fires no
     * damage event — see the class documentation for why the alternative produces a boss that can never
     * die.
     *
     * <p>Safe from any thread. On the creature's own thread the answer means "the defeat has started"; off
     * it the work is dispatched and the answer means "accepted", with every condition re-checked there —
     * so a boss that dies in the meantime is not killed twice.
     *
     * @param credit who to attribute the kill to, or {@code null} to credit {@link #topDamager()}. A
     *               credit of {@code null} with nobody having hit it is a kill nobody is credited for,
     *               which is honest rather than an error
     * @return whether this call spent the boss, as opposed to finding it already spent or already gone
     */
    boolean defeat(@Nullable Player credit);
}
