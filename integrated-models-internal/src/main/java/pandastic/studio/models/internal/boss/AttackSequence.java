package pandastic.studio.models.internal.boss;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.boss.BossAttack;
import pandastic.studio.models.api.boss.BossPhase;
import pandastic.studio.models.api.boss.BossState;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Which attack a boss is making, how far through it is, and when each one may start again.
 *
 * <h2>One attack at a time, by an early return</h2>
 * {@link #advance} returns from the middle of itself while an attack is in progress, so the selection pass —
 * the walk over the phase's attacks, the cooldown test and every trigger evaluation — is
 * <strong>unreachable</strong> rather than refused. That is what stops a future contributor adding a
 * channelled move that forgets to mark the boss busy: there is no per-attack check to forget, because there
 * is no per-attack check.
 *
 * <h2>Every duration is counted in steps taken, never against the world clock</h2>
 * {@link #stepsTaken} only advances inside {@link #advance}, and {@link BossImpl#step()} returns before
 * reaching it while the boss is paused. So a telegraph is <em>suspended</em> by a pause and a cooldown does
 * not advance — by the absence of a term, which is the same discipline {@code Vehicle.holdStill} is built
 * on.
 *
 * <p>Measured against game time instead, a six-hundred-tick dialog would consume a whole telegraph while no
 * step ran: the effect would never fire, the boss would come back idle, and its cooldown would be spent. That
 * is precisely the asymmetry a behaviour's run already has against game time — the reason the AI pause has to
 * stop every running behaviour on the way in — and it is avoidable here because this layer owns its own
 * clock.
 *
 * <h2>A monotonic counter rather than a set of countdowns</h2>
 * Each attack remembers the step it last started on, and availability is a subtraction. The alternative —
 * decrementing a remaining figure per attack per step — costs a walk of every attack the boss has ever used
 * on every step, including ones belonging to phases it has already left and can never return to, because the
 * remaining fraction only decreases.
 *
 * <h2>Threads</h2>
 * Owning-thread only, like the high-water roster count: written by the step and read by the step and by the
 * damage event, both of which run on the thread that owns the creature. Plain fields, no atomics, and no
 * synchronisation — if that ever stops being true, the first symptom will be a telegraph that fires twice.
 */
final class AttackSequence {

    /**
     * What one {@link #advance} decided.
     *
     * <p>All three attacks are independent and more than one can be present: an attack with no telegraph and
     * no recovery starts, strikes and finishes on a single step, which is the honest reading of an instant
     * move rather than a case anybody has to special-case.
     *
     * @param started            the attack whose wind-up begins on this step, or {@code null}
     * @param struck             the attack whose wind-up has elapsed on this step and whose effect is to be
     *                           run, or {@code null}
     * @param finished           the attack whose recovery has elapsed on this step, or {@code null}
     * @param activeAttackId     what to publish as the active attack, or
     *                           {@link BossState#IDLE}
     * @param busyRemainingTicks how much longer the boss is unable to act. {@code 0} while idle
     */
    record Decision(
            @Nullable BossAttack started,
            @Nullable BossAttack struck,
            @Nullable BossAttack finished,
            @NotNull String activeAttackId,
            long busyRemainingTicks
    ) {

        /** Nothing happened and nothing is in progress. */
        static final @NotNull Decision IDLE =
                new Decision(null, null, null, BossState.IDLE, 0L);

        Decision {
            Objects.requireNonNull(activeAttackId, "activeAttackId");
        }
    }

    /**
     * How many ticks of stepping this boss has done.
     *
     * <p>Not the world's clock and not a count of steps: a count of the <em>ticks those steps covered</em>, so
     * every duration in an attack stays expressed in the ticks an operator wrote. At a step period above one
     * this advances in jumps, which is exactly the quantisation {@code stepPeriodTicks}' own comment says it
     * costs.
     */
    private long stepsTaken;

    /** The attack in progress, or {@code null}. */
    private @Nullable BossAttack active;

    /** The value {@link #stepsTaken} had when {@link #active} started. */
    private long activeStartedAt;

    /** Whether {@link #active}'s effect has already been run, so it cannot be run twice. */
    private boolean struck;

    /** For each attack that has ever started, the value {@link #stepsTaken} had then. */
    private final @NotNull Map<String, Long> startedAt = new HashMap<>();

    /**
     * Moves the sequence on by one step.
     *
     * @param phase     the active phase, or {@code null} for a boss with none
     * @param stepTicks how many ticks this step covers, which is {@code boss.yml}'s {@code stepPeriodTicks}
     * @param armed     whether one attack's trigger wants to start it. The caller supplies this rather than
     *                  the trigger being called here, because a consumer's body has to be contained — counted,
     *                  throttled and eventually stopped — and the containment lives with the fault sink. A
     *                  trigger that threw must answer {@code false}: the safe direction, since the
     *                  alternative is a broken trigger firing an attack every tick for ever
     * @return what happened
     */
    @NotNull Decision advance(
            @Nullable BossPhase phase,
            long stepTicks,
            @NotNull Predicate<BossAttack> armed
    ) {
        Objects.requireNonNull(armed, "armed");
        if (stepTicks < 1L) {
            throw new IllegalArgumentException("A step covers at least one tick but was " + stepTicks);
        }
        this.stepsTaken += stepTicks;

        if (this.active != null) {
            final BossAttack running = this.active;
            final long elapsed = this.stepsTaken - this.activeStartedAt;

            BossAttack struckNow = null;
            if (!this.struck && elapsed >= running.telegraphTicks()) {
                this.struck = true;
                struckNow = running;
            }
            if (elapsed >= running.busyTicks()) {
                this.active = null;
                this.struck = false;
                return new Decision(null, struckNow, running,
                        BossState.IDLE, 0L);
            }
            // THE EARLY RETURN. Everything below — the phase's attack list, the cooldown test, every trigger
            // a consumer wrote — is unreachable while an attack is in progress. A second attack is therefore
            // not refused; there is nothing there to refuse it.
            //
            // Note the branch above returns too, so the step an attack's recovery elapses on starts nothing.
            // That is one idle step between two attacks, which is deliberate rather than an oversight: it
            // keeps the finish and the next start in separate steps, so the idle clip a finish puts back is
            // never immediately replaced by an attack clip in the same tick — two packets in the wrong order
            // for a difference of fifty milliseconds.
            return new Decision(null, struckNow, null, running.id(), running.busyTicks() - elapsed);
        }

        if (phase == null) {
            return Decision.IDLE;
        }
        for (final BossAttack candidate : phase.attacks()) {
            if (!isOffCooldown(candidate)) {
                continue;
            }
            if (!armed.test(candidate)) {
                continue;
            }
            return start(candidate);
        }
        return Decision.IDLE;
    }

    /**
     * Begins {@code attack}, and strikes immediately if it has no wind-up.
     *
     * <p>The cooldown is armed <strong>here</strong>, when the attack starts, rather than when it finishes —
     * so {@code cooldownTicks} is the period between two starts. {@link BossAttack#cooldownTicks()} says what
     * that costs an attack whose cooldown is shorter than its own busy time.
     */
    private @NotNull Decision start(@NotNull BossAttack attack) {
        this.active = attack;
        this.activeStartedAt = this.stepsTaken;
        this.struck = false;
        this.startedAt.put(attack.id(), this.stepsTaken);

        if (attack.telegraphTicks() <= 0L) {
            this.struck = true;
            if (attack.busyTicks() <= 0L) {
                // No wind-up and no recovery: it starts, fires and is over inside one step. Published as
                // idle, because by the end of this step it is.
                this.active = null;
                this.struck = false;
                return new Decision(attack, attack, attack,
                        BossState.IDLE, 0L);
            }
            return new Decision(attack, attack, null, attack.id(), attack.busyTicks());
        }
        return new Decision(attack, null, null, attack.id(), attack.busyTicks());
    }

    /** Whether {@code attack} has waited out its own cooldown. An attack never started always has. */
    private boolean isOffCooldown(@NotNull BossAttack attack) {
        final Long started = this.startedAt.get(attack.id());
        return started == null || this.stepsTaken - started >= attack.cooldownTicks();
    }

    /**
     * How much more a hit is worth right now.
     *
     * <p>The one place {@link pandastic.studio.models.api.boss.AttackCost#recoveryVulnerability()} is read,
     * and it is read from the <em>hit</em> path rather than from the step. The window is exactly "an attack
     * whose effect has fired and whose recovery has not elapsed", which is why {@link #struck} is a field
     * rather than something derived: before the effect fires the boss is winding up, and a telegraph a player
     * has not yet been punished for must not already be the punishment.
     *
     * <p>Owning-thread only, which the damage event already guarantees — the server's damage routine runs on
     * the region that owns the damaged entity.
     *
     * @return the multiplier, exactly {@code 1} unless the boss is recovering from an attack that asked for
     *         more
     */
    float recoveryVulnerability() {
        final BossAttack running = this.active;
        if (running == null || !this.struck) {
            return 1F;
        }
        return running.cost().recoveryVulnerability();
    }

    /** The attack in progress, or {@code null}. For the step's own charge of its self-cost. */
    @Nullable BossAttack active() {
        return this.active;
    }

    /** How many ticks of stepping this boss has done. For a diagnostic and for a test. */
    long stepsTaken() {
        return this.stepsTaken;
    }

    @Override
    public @NotNull String toString() {
        return "AttackSequence[" + (this.active == null ? "idle" : this.active.id()
                + (this.struck ? " recovering" : " winding up")) + ", " + this.stepsTaken
                + " tick(s) stepped, " + this.startedAt.size() + " attack(s) on cooldown]";
    }
}
