package pandastic.studio.models.api.boss;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * Everything a boss will tell anybody about itself, as one immutable value published through one
 * volatile field.
 *
 * <h2>The damage is stored and the remaining is derived, and that one choice is what makes the pool
 * provable</h2>
 * Store the <em>remaining</em> health and every recomputation of the total has to decide what happens to
 * it — and every answer is wrong: keep the fraction and a joiner heals the boss, keep the absolute and
 * the displayed bar falls because reinforcements arrived. Store the <em>damage taken</em> and a
 * recomputation cannot heal the boss, cannot undo what the players achieved and cannot be gamed by
 * somebody walking in. Same decision as "heat is a fraction, not a temperature": pick the representation
 * that makes the bad state unrepresentable.
 *
 * <p>Which is also why <strong>there is no healing anywhere in this layer</strong>, and that is
 * load-bearing twice: it is what makes {@link #damageTaken()} monotonic, and monotonicity is what will
 * make a phase boundary crossable at most once when the phase layer lands. A consumer that wants a
 * healing boss gets a second boss.
 *
 * <h2>Reading it</h2>
 * One volatile read of an immutable record, safe from any thread, and the <strong>only</strong> truth
 * about a boss's health: the creature's own {@code getHealth()} stays at whatever the species gives it
 * for the boss's entire life, by design.
 *
 * @param totalPool          the sealed pool, in this plugin's own units. Exactly {@code 0} until
 *                          {@link #poolSealed()}, which is why {@link #remainingFraction()} answers
 *                          {@code 1} rather than dividing by it
 * @param damageTaken        how much of the pool the players have spent. Monotonically non-decreasing
 *                          for the boss's whole life, including across the one grace-window raise
 * @param poolSealed         whether the grace window has closed and {@link #totalPool()} is final
 * @param rosterAtSeal       the high-water roster count the pool was computed from. Zero before the
 *                          seal. Kept because it is the one figure that explains a total an operator
 *                          thinks is wrong
 * @param level              the level this boss was bound at
 * @param phaseId            the active phase's {@link BossPhase#id()}, or {@link #NO_PHASE} for a boss whose
 *                          profile declares none
 * @param activeAttackId     the attack being wound up or recovered from, or {@link #IDLE}
 * @param busyUntilGameTime  the game time at which the active attack's wind-up and recovery both finish, or
 *                          {@code 0} while idle. <strong>Derived from a countdown rather than stored as a
 *                          deadline</strong>, and refreshed on every step the boss actually takes — which is
 *                          what makes a pause suspend a telegraph instead of consuming it. The consequence
 *                          is visible and is the right one: while the boss is paused no step runs, so this
 *                          figure is the one the last step published and recedes into the past. A consumer
 *                          reading it during a pause should read {@link #paused()} beside it
 * @param engagedAtGameTime  the game time {@link Boss#engage()} was called at, which is what the grace
 *                          window is measured from. {@code 0} before engagement
 * @param paused             whether any {@link PauseReason} is held
 */
public record BossState(
        double totalPool,
        double damageTaken,
        boolean poolSealed,
        int rosterAtSeal,
        int level,
        @NotNull String phaseId,
        @NotNull String activeAttackId,
        long busyUntilGameTime,
        long engagedAtGameTime,
        boolean paused
) {

    /**
     * What {@link #phaseId()} says for a boss whose profile declares no phases.
     *
     * <p>Also what it says before the first step of a boss that has them, which is one tick at most.
     */
    public static final @NotNull String NO_PHASE = "";

    /** What {@link #activeAttackId()} says while the boss is idle. */
    public static final @NotNull String IDLE = "";

    public BossState {
        Objects.requireNonNull(phaseId, "phaseId");
        Objects.requireNonNull(activeAttackId, "activeAttackId");
        if (!Double.isFinite(totalPool) || totalPool < 0.0D) {
            throw new IllegalArgumentException(
                    "A boss pool must be finite and not negative but was " + totalPool);
        }
        if (!Double.isFinite(damageTaken) || damageTaken < 0.0D) {
            throw new IllegalArgumentException(
                    "Damage taken must be finite and not negative but was " + damageTaken);
        }
        if (level < 1) {
            throw new IllegalArgumentException("A boss level starts at 1 but was " + level);
        }
        if (rosterAtSeal < 0) {
            throw new IllegalArgumentException("A roster cannot be negative but was " + rosterAtSeal);
        }
    }

    /**
     * A boss that has been bound and not yet engaged.
     *
     * @param level the level it was bound at
     * @return the initial state
     */
    @Contract(value = "_ -> new", pure = true)
    public static @NotNull BossState unengaged(int level) {
        return new BossState(0.0D, 0.0D, false, 0, level, NO_PHASE, IDLE, 0L, 0L, false);
    }

    /** How much of the pool is left, never below zero. */
    public double remaining() {
        return Math.max(0.0D, this.totalPool - this.damageTaken);
    }

    /**
     * How much of the pool is left, as a fraction in {@code [0, 1]}.
     *
     * <p>Answers {@code 1} while the pool is unsealed, which is the honest reading rather than a guard
     * against dividing by zero: before the seal the total is still being decided, so "untouched" is the
     * only thing a bar can truthfully show. A sealed pool is always positive, because
     * {@link BossProfile#poolFor(int, int)} cannot produce a non-positive total.
     */
    public double remainingFraction() {
        return this.poolSealed ? remaining() / this.totalPool : 1.0D;
    }

    /**
     * Whether the players have spent the whole pool.
     *
     * <p>Gated on the seal, so a boss cannot be declared dead during the window in which its total is
     * still {@code 0}.
     */
    public boolean isSpent() {
        return this.poolSealed && this.damageTaken >= this.totalPool;
    }

    /** Whether {@link Boss#engage()} has been called. */
    public boolean isEngaged() {
        return this.engagedAtGameTime > 0L;
    }

    /**
     * This state with {@code amount} more damage taken.
     *
     * @param amount how much our-scale damage to add; must be finite and not negative
     * @return the new state
     */
    @Contract(value = "_ -> new", pure = true)
    public @NotNull BossState withDamage(double amount) {
        return new BossState(this.totalPool, this.damageTaken + amount, this.poolSealed,
                this.rosterAtSeal, this.level, this.phaseId, this.activeAttackId,
                this.busyUntilGameTime, this.engagedAtGameTime, this.paused);
    }

    /**
     * This state with the pool raised and sealed.
     *
     * <p>{@code totalPool} is <strong>raised only</strong>: a leaver cannot shrink a pool that was
     * decided while they were present. {@link #damageTaken()} is carried through untouched, which is what
     * makes the raise unable to give the boss back a single point of damage the players already dealt —
     * it only moves the finish line, before the race has meaningfully started.
     *
     * @param pool   the pool the high-water roster computes to
     * @param roster the high-water roster it was computed from
     * @return the sealed state
     */
    @Contract(value = "_, _ -> new", pure = true)
    public @NotNull BossState sealed(double pool, int roster) {
        return new BossState(Math.max(this.totalPool, pool), this.damageTaken, true, roster, this.level,
                this.phaseId, this.activeAttackId, this.busyUntilGameTime, this.engagedAtGameTime,
                this.paused);
    }

    /**
     * This state, engaged at {@code gameTime} with an opening pool.
     *
     * @param pool     the pool the roster at engagement computes to, so the bar is honest from the first
     *                 tick
     * @param gameTime the game time engagement happened at; the grace window is measured from it
     * @return the engaged state
     */
    @Contract(value = "_, _ -> new", pure = true)
    public @NotNull BossState engaged(double pool, long gameTime) {
        return new BossState(pool, this.damageTaken, this.poolSealed, this.rosterAtSeal, this.level,
                this.phaseId, this.activeAttackId, this.busyUntilGameTime, gameTime, this.paused);
    }

    /** Whether an attack is being wound up or recovered from. */
    public boolean isBusy() {
        return !this.activeAttackId.isEmpty();
    }

    /**
     * This state in {@code phaseId}.
     *
     * <p>Answers {@code this} for an unchanged phase, which matters more than it looks: a boss's step
     * resolves its phase every tick and a fresh record per tick per boss would be an allocation nobody
     * asked for. Same reason {@code BoneHolds.holdingDegrees} answers {@code this}.
     *
     * @param phaseId the phase, or {@link #NO_PHASE}
     * @return the new state, or {@code this}
     */
    @Contract(pure = true)
    public @NotNull BossState withPhase(@NotNull String phaseId) {
        Objects.requireNonNull(phaseId, "phaseId");
        return phaseId.equals(this.phaseId) ? this : new BossState(this.totalPool, this.damageTaken,
                this.poolSealed, this.rosterAtSeal, this.level, phaseId, this.activeAttackId,
                this.busyUntilGameTime, this.engagedAtGameTime, this.paused);
    }

    /**
     * This state with an attack in progress.
     *
     * @param attackId          the attack being wound up or recovered from
     * @param busyUntilGameTime the game time it finishes at, as this step computes it from the remaining
     *                          countdown
     * @return the new state
     */
    @Contract(value = "_, _ -> new", pure = true)
    public @NotNull BossState attacking(@NotNull String attackId, long busyUntilGameTime) {
        Objects.requireNonNull(attackId, "attackId");
        return new BossState(this.totalPool, this.damageTaken, this.poolSealed, this.rosterAtSeal,
                this.level, this.phaseId, attackId, busyUntilGameTime, this.engagedAtGameTime,
                this.paused);
    }

    /**
     * This state with nothing in progress.
     *
     * <p>Answers {@code this} for a boss that was already idle, for {@link #withPhase}'s reason.
     *
     * @return the new state, or {@code this}
     */
    @Contract(pure = true)
    public @NotNull BossState idle() {
        return isBusy() ? attacking(IDLE, 0L) : this;
    }

    /**
     * This state with the pause flag set.
     *
     * @param paused whether any reason is held
     * @return the new state
     */
    @Contract(value = "_ -> new", pure = true)
    public @NotNull BossState withPaused(boolean paused) {
        return paused == this.paused ? this : new BossState(this.totalPool, this.damageTaken,
                this.poolSealed, this.rosterAtSeal, this.level, this.phaseId, this.activeAttackId,
                this.busyUntilGameTime, this.engagedAtGameTime, paused);
    }
}
