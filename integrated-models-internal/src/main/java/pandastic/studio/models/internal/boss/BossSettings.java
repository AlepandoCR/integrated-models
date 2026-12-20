package pandastic.studio.models.internal.boss;

import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.boss.BossBounds;

import java.util.Objects;

/**
 * Everything the boss layer reads out of configuration, as one immutable snapshot.
 *
 * <p>Same shape and same contract as {@link pandastic.studio.models.internal.ai.AiSettings},
 * {@link pandastic.studio.models.internal.render.RenderSettings} and
 * {@link pandastic.studio.models.internal.view.ViewSettings}: a value a step reads once and uses for the
 * whole step, never a setting per call site. No field has a default here, because a default would be the
 * hardcoded value this type exists to remove.
 *
 * <h2>Not to be confused with its namesake</h2>
 * {@link pandastic.studio.models.internal.config.BossSettings} is a different type with the same simple
 * name: that one is the <em>file</em> — the keys, the comments and the defaults — and this one is the
 * assembled, already-validated bundle this layer reads. The project has the same deliberate shadow for
 * render, simulation, view, binding, command, menu and input; wiring code needs one qualified name.
 *
 * @param bounds                  the ranges a profile is accepted within; see {@link BossBounds}
 * @param rosterGraceTicks        how long after engagement the pool may still be decided. The only window
 *                                in which {@code totalPool} can change, which is what makes "two writes
 *                                and then never again" provable. Checked against {@code view.yml}'s
 *                                sampling interval, because a window containing no roster sample is a key
 *                                nothing reads
 * @param stepPeriodTicks         ticks between two boss steps. The divisor on the whole per-boss bill, and
 *                                the quantiser on the telegraph's resolution
 * @param summonSpawnBudgetPerStep how many summons one step may spawn. Read by the summon layer, which has
 *                                not landed; carried here because the key has to be mapped somewhere or it
 *                                is a tunable an operator cannot reach
 * @param faultLogIntervalNanos   minimum interval between two reports of a failing consumer body.
 *                                Nanoseconds because that is the unit a monotonic clock compares in; the
 *                                file says seconds
 * @param faultsBeforeDisable     consecutive failures after which a consumer body is stopped
 */
public record BossSettings(
        @NotNull BossBounds bounds,
        int rosterGraceTicks,
        int stepPeriodTicks,
        int summonSpawnBudgetPerStep,
        long faultLogIntervalNanos,
        int faultsBeforeDisable
) {

    public BossSettings {
        Objects.requireNonNull(bounds, "bounds");
        if (rosterGraceTicks < 0) {
            throw new IllegalArgumentException(
                    "rosterGraceTicks must not be negative but was " + rosterGraceTicks);
        }
        if (stepPeriodTicks < 1) {
            // The platform rounds anything below a tick up to one, so a value under one would be a
            // configured number that is not the number that runs.
            throw new IllegalArgumentException(
                    "stepPeriodTicks must be at least 1 but was " + stepPeriodTicks);
        }
        if (summonSpawnBudgetPerStep < 1) {
            throw new IllegalArgumentException(
                    "summonSpawnBudgetPerStep must be at least 1 but was " + summonSpawnBudgetPerStep);
        }
        if (faultLogIntervalNanos < 0L) {
            throw new IllegalArgumentException(
                    "faultLogIntervalNanos must not be negative but was " + faultLogIntervalNanos);
        }
        if (faultsBeforeDisable < 1) {
            throw new IllegalArgumentException("faultsBeforeDisable must be at least 1 but was "
                    + faultsBeforeDisable + "; a body has to be allowed to fail once before it can be"
                    + " said to have failed too often");
        }
    }
}
