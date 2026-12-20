package pandastic.studio.models.internal.boss;

/**
 * A boss's repeating step task, reduced to the two things this layer does with it.
 *
 * <p>A seam rather than the platform's own handle for the reason
 * {@link pandastic.studio.models.internal.ai.AiTask} is one: everything with a decision in it belongs
 * where a test can reach it, and the real implementation is a two-line adapter over a scheduled task.
 *
 * <h2>Why the handle has to be retained</h2>
 * A repeating task dispatched through an entity's scheduler is <strong>never</strong> cancelled for a
 * plugin on disable — unlike one on the main scheduler, which the platform sweeps. A boss step whose
 * handle was dropped keeps running after the plugin's classloader has been closed and fails on the first
 * lazy class load after that: during shutdown, with a stack trace pointing nowhere near the fight that
 * leaked it. So every task this layer schedules is held and cancelled by hand, and
 * {@code BossRuntime.shutdown()} is reached from {@code onDisable}'s first statement.
 */
public interface BossTask {

    /**
     * Stops further executions.
     *
     * <p>Idempotent, safe from any thread, and safe to call from inside the task's own body — which is what
     * happens when a step notices the boss has been despawned.
     *
     * <p>Does <strong>not</strong> wait for an execution already in flight, and this layer never needs it
     * to: a step that lands after the cancel finds a despawned boss and returns on its first line.
     */
    void cancel();

    /** Whether this task has been cancelled. */
    boolean isCancelled();
}
