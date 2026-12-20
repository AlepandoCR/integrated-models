package pandastic.studio.models.api.boss;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * What a consumer is told about its own boss.
 *
 * <p>Every method defaults to nothing, so a consumer implements the two it cares about rather than the
 * whole surface, and so a method added by a later phase does not break anything already written.
 *
 * <h2>Threads</h2>
 * Every callback runs on the thread that owns the creature — a boss step for the lifecycle ones, the
 * damage event for {@link #onHit}, and whichever thread called {@link Boss#pause} for that one, after the
 * hop onto the creature's thread. So a body may touch the boss and the creature and must not block.
 *
 * <p>A body that throws is reported through {@code boss.yml}'s fault keys and, after enough consecutive
 * failures, is stopped: a listener that throws throws on every hit, and the alternative is a fight
 * producing twenty stack traces a second with nothing else getting a turn. The boss carries on without
 * it, which is a boss whose consumer is not being told things rather than a frozen one.
 *
 * <h2>Why the attack half is three callbacks rather than one</h2>
 * {@link #onTelegraph} and {@link #onAttack} are the two instants a presentation layer cares about and they
 * are different instants: a sound, a particle ring or a warning title belongs to the wind-up, and the thing
 * that actually happened belongs to the effect. An attack with a wind-up of zero fires both on one step, in
 * that order, which is the honest reading of an instant move rather than a special case.
 */
public interface BossListener {

    /**
     * The identity: hears nothing.
     *
     * <p>A reference comparison against this is how "this boss has no listener" is asked, which is the
     * shape this project uses instead of a predicate computed from a term list.
     */
    @NotNull BossListener NONE = new BossListener() {

        @Override
        public @NotNull String toString() {
            return "BossListener.NONE";
        }
    };

    /**
     * The fight has started: {@link Boss#engage()} was called and the opening pool has been published.
     *
     * <p>The boss is <em>not</em> sealed yet — the roster is still being watched for
     * {@code rosterGraceTicks}. A consumer putting a bar on the screen should put it up here and expect
     * the total to be raised once.
     *
     * @param boss the boss
     */
    default void onEngage(@NotNull Boss boss) {
    }

    /**
     * The grace window has closed and the total is final for the rest of the fight.
     *
     * <p>Fires exactly once per boss, on the one step that seals it, and never again — not on a join, a
     * leave, a death, a disconnect, a configuration reload or a phase change.
     *
     * @param boss      the boss
     * @param totalPool the sealed total
     * @param roster    the high-water roster count it was computed from, which is what explains the total
     */
    default void onPoolSealed(@NotNull Boss boss, double totalPool, int roster) {
    }

    /**
     * An attack has started winding up.
     *
     * <p>Fired on the step the attack is selected, <em>before</em> its animation is played, so a consumer
     * adding a sound or a warning gets it on the same tick as the clip rather than one behind it. The boss
     * is busy from this instant until {@link BossAttack#busyTicks()} have elapsed.
     *
     * <p>For an attack whose wind-up is zero this fires immediately before {@link #onAttack}, on one step.
     *
     * @param boss   the boss
     * @param attack what it is starting
     */
    default void onTelegraph(@NotNull Boss boss, @NotNull BossAttack attack) {
    }

    /**
     * An attack's wind-up has elapsed and its effect has run.
     *
     * <p>Fired <em>after</em> the effect, so a consumer's own presentation follows whatever the effect did
     * rather than racing it — and so a listener watching a projectile attack is told about the launch that
     * happened rather than the one that was about to. The boss is still busy for the attack's recovery,
     * during which it is worth {@link AttackCost#recoveryVulnerability()} times as much per hit.
     *
     * <p>Not fired at all for an attack whose effect threw, because an attack that failed did not happen.
     *
     * @param boss   the boss
     * @param attack what fired
     */
    default void onAttack(@NotNull Boss boss, @NotNull BossAttack attack) {
    }

    /**
     * The fight has crossed a phase boundary.
     *
     * <p>Fires at most once per boundary per fight, which is a <em>proof</em> rather than a promise this
     * layer debounces: the damage taken only increases and the total is sealed, so the remaining fraction
     * only decreases. See {@link BossPhase}.
     *
     * <p>Fired after the outgoing idle clip has been stopped and the incoming one started, and it does not
     * interrupt a running attack — that attack's own recovery finishes first.
     *
     * @param boss the boss
     * @param from the phase it has left
     * @param to   the phase it has entered
     */
    default void onPhase(@NotNull Boss boss, @NotNull BossPhase from, @NotNull BossPhase to) {
    }

    /**
     * Somebody hit the boss, whatever the engine decided about it.
     *
     * <p>Fires for <strong>every</strong> verdict including the ignored ones, because a consumer
     * debugging "why does hitting it do nothing" needs the {@link DamageVerdict#IGNORED_OUTSIDE_ARENA},
     * and a verdict only visible in a log is a verdict nobody sees.
     *
     * <p>Called after the platform's damage has been zeroed and after the pool has been charged, so
     * {@link Boss#getState()} already reflects this hit.
     *
     * @param boss    the boss
     * @param hit     who landed it and what it was worth
     * @param verdict what the engine decided
     */
    default void onHit(
            @NotNull Boss boss,
            @NotNull HitAttribution hit,
            @NotNull DamageVerdict verdict
    ) {
    }

    /**
     * A {@link PauseReason} was taken or released, and it changed whether the boss is held.
     *
     * <p>Fires only on the transition — the first {@code pause} and the last {@code resume} — because a
     * second hold is not a second pause.
     *
     * @param boss   the boss
     * @param reason the reason that was taken or released
     * @param paused whether the boss is now held
     */
    default void onPause(@NotNull Boss boss, @NotNull PauseReason reason, boolean paused) {
    }

    /**
     * The boss is dead.
     *
     * <p>Fires before the creature is killed, so the creature still exists and the state still carries the
     * pool that was spent. The vanilla death pipeline — {@code EntityDeathEvent}, the loot table, the
     * experience, the death animation and sound, the advancement triggers — runs afterwards and is the
     * platform's, not this layer's.
     *
     * @param boss   the boss
     * @param credit who the kill is attributed to, or {@code null} when nothing could be
     */
    default void onDefeat(@NotNull Boss boss, @Nullable Player credit) {
    }
}
