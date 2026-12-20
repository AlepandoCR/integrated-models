package pandastic.studio.models.internal.boss;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.boss.BossProfile;
import pandastic.studio.models.api.boss.BossState;

import java.util.Objects;

/**
 * One boss step, as arithmetic: no entity, no world, no clock of its own, no scheduler.
 *
 * <h2>What a step does in this build</h2>
 * Exactly one thing: it closes the grace window. Everything else the design gives a step — resolving the
 * phase, walking the attacks, running a telegraph that has elapsed — arrives with those layers, and a
 * placeholder for them here would be a branch nothing takes.
 *
 * <h2>The orderings that are load-bearing, and where each one lives</h2>
 * <ol>
 *   <li><strong>The pause is the first line, and it is in the caller.</strong> {@link BossImpl} reads the
 *       hold set before it reads the clock and before it counts the roster, so a paused step samples
 *       nothing and reads no clock — which is what makes "a cooldown does not advance while paused" the
 *       absence of a term rather than a frozen clock somebody has to remember to freeze. It is deliberately
 *       not a parameter of this method: a pause that reached here would already have cost the reads it
 *       exists to avoid.</li>
 *   <li><strong>The settings and the roster are each read once per step</strong>, also in the caller. A
 *       step that read configuration twice could straddle a reload and mix generations; a step that read
 *       the roster twice would let a player's sampler land between two stages, so two halves of one step
 *       would disagree about who is present. Both figures arrive here as values.</li>
 *   <li><strong>The pool is written at exactly two sites and the second one is gated.</strong>
 *       {@link BossImpl#engage()} is the first; this method is the second, and it is reachable only while
 *       {@code !poolSealed}. After the seal {@code totalPool} is never written again for the life of the
 *       boss.</li>
 * </ol>
 *
 * <h2>Why the high-water count rather than the count now</h2>
 * Because a player who entered the arena and left again during the window <em>was there while the pool was
 * being decided</em>, and a pool that shrank when they left would let a party game the total by walking a
 * member out on the last tick of the window. The raise is also one-way: {@link BossState#sealed} takes the
 * larger of the two totals, so a leaver cannot shrink a pool at all.
 *
 * <p>And because {@link BossState#damageTaken()} is the stored quantity with the remaining
 * <em>derived</em> from it, the raise cannot give the boss back a single point of damage the players have
 * already dealt. It only moves the finish line, before the race has meaningfully started.
 */
public final class BossStepper {

    private BossStepper() {
    }

    /**
     * What one step decided.
     *
     * @param next           the state to publish
     * @param highWaterRoster the largest roster count seen so far in the grace window, to carry into the
     *                       next step. Meaningless once {@code next.poolSealed()}
     * @param sealedThisStep whether this step is the one that sealed the pool, which is what the
     *                       {@code onPoolSealed} callback fires from — once per boss, ever
     */
    public record Plan(
            @NotNull BossState next,
            int highWaterRoster,
            boolean sealedThisStep
    ) {

        public Plan {
            Objects.requireNonNull(next, "next");
        }
    }

    /**
     * Decides one step.
     *
     * <p>Pure: the same arguments always produce the same plan, which is what makes the seal provable by
     * driving thousands of steps with players joining and leaving at random and asserting that the total is
     * bit-identical to its value on the sealing step.
     *
     * @param current         the state as published
     * @param profile         the boss's own coefficients; read only for {@link BossProfile#poolFor}
     * @param settings        the configuration, read once by the caller
     * @param highWaterRoster the largest roster count seen so far in the window
     * @param rosterNow       how many players the caller counted in the arena this step
     * @param gameTime        the world's tick counter, read once by the caller
     * @return what to publish and what to carry
     */
    @Contract(pure = true)
    public static @NotNull Plan plan(
            @NotNull BossState current,
            @NotNull BossProfile profile,
            @NotNull BossSettings settings,
            int highWaterRoster,
            int rosterNow,
            long gameTime
    ) {
        Objects.requireNonNull(current, "current");
        Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(settings, "settings");

        if (!current.isEngaged() || current.poolSealed()) {
            // Before the fight there is nothing to decide, and after the seal there is nothing left that a
            // step may write. Both are early returns rather than guards inside the arithmetic, so a future
            // contributor adding a term cannot forget either: the term is simply unreachable.
            return new Plan(current, highWaterRoster, false);
        }

        final int highWater = Math.max(highWaterRoster, rosterNow);
        // The window is bounded below by view.yml's sampling interval, checked across the two files,
        // because a window containing no roster sample would decide the pool from the count at engagement
        // and leave rosterGraceTicks a key nothing reads. The clock this compares is the world's own
        // monotonic tick count rather than its settable full time, so an operator typing /time set cannot
        // close a window early or hold one open; see EntityBossHost.gameTime().
        if (gameTime - current.engagedAtGameTime() < settings.rosterGraceTicks()) {
            return new Plan(current, highWater, false);
        }

        final double pool = profile.poolFor(current.level(), highWater);
        return new Plan(current.sealed(pool, highWater), highWater, true);
    }
}
