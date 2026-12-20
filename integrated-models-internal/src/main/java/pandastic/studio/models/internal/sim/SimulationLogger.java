package pandastic.studio.models.internal.sim;

import org.jetbrains.annotations.NotNull;

/**
 * Where a simulation failure goes.
 *
 * <p>A seam rather than a direct {@code ComponentLogger} call, for the same reason
 * {@link SimulationScheduler} is one: the rate limiter in {@link RateLimitedLogger} is real logic and
 * has to be testable, and a test cannot usefully implement Adventure's logger. The Adventure binding is
 * one delegating method in {@link ComponentSimulationLogger}.
 *
 * <p>Implementations are called from the simulation thread and must be thread-safe.
 */
@FunctionalInterface
public interface SimulationLogger {

    /**
     * Reports that something threw.
     *
     * @param message what was being attempted, naming the rig where one is known
     * @param thrown  the failure
     */
    void error(@NotNull String message, @NotNull Throwable thrown);

    /**
     * Reports a bounded diagnostic observation that is not a failure.
     *
     * <p>A {@code default} that discards, so the interface stays functional and every existing lambda —
     * production fallbacks and test fakes alike — keeps compiling and keeps meaning what it meant. The
     * production binding ({@link ComponentSimulationLogger}) overrides it to write at INFO; a fake that
     * wants to assert on notes implements the interface as a class.
     *
     * <p>The caller owns the bounding. This method applies no rate limit of its own, because the two
     * callers that exist are budgeted at the source (a countdown per vehicle), and a second limiter here
     * would make the budget's own "last line" announcement a lie.
     *
     * @param message one line, already formatted
     */
    default void note(@NotNull String message) {
    }

    /** Discards everything. For tests and for a caller that has its own reporting. */
    @NotNull SimulationLogger DISCARDING = (message, thrown) -> {
    };
}
