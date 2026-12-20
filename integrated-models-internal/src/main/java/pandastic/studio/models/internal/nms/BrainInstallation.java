package pandastic.studio.models.internal.nms;

import org.jetbrains.annotations.NotNull;

/**
 * A rebuilt brain, live on a creature, and the way back.
 *
 * <h2>What "the way back" can and cannot restore</h2>
 * {@link #uninstall()} rebuilds the creature's own brain through its species' own factory, carrying the
 * memories it currently holds across, and puts it back. That is as close to undone as the server
 * permits, and it is close: the creature returns to being driven by the behaviour its species was
 * written with.
 *
 * <p>What it cannot restore is goals. A creature's goals are registered in its constructor and there is
 * no supported way to re-run that, so a plan that cleared them has made an irreversible change. The
 * decision is the plan's — see {@link pandastic.studio.models.api.ai.AiPlan#clearsVanillaGoals()} — and
 * it is recorded here so that an uninstall does not look like it is restoring something it is not.
 *
 * <h2>Threading</h2>
 * {@link #uninstall()} replaces a field on a live creature and stops its running behaviours, so it is
 * owning-thread only and an implementation asserts that rather than trusting its caller — the platform
 * has no strict thread-check mode and a field write from a foreign region thread fails silently.
 * {@link #isInstalled()} and {@link #describe()} are safe from anywhere.
 */
public interface BrainInstallation {

    /**
     * Raw access to the creature's memories, through the brain this installation built.
     *
     * <p>Unguarded; see {@link MemoryStore}. Valid until {@link #uninstall()}, after which a read
     * answers {@code null} and a write is discarded — which is the correct behaviour rather than a
     * failure, because the thing being written no longer drives anything.
     *
     * @return the store
     */
    @NotNull MemoryStore memories();

    /** Whether this installation is still driving the creature. */
    boolean isInstalled();

    /**
     * Fires the stop callback of every behaviour this brain currently has running, and leaves the brain
     * installed.
     *
     * <h2>Why a pause needs this and a flag would not do</h2>
     * A behaviour's run is measured against the world's <em>game time</em> rather than against a counter
     * the plugin advances — which was the right decision for its own reason, because a creature in an
     * unloaded chunk stops ticking and a counter would make a five-second behaviour last five seconds of
     * <em>ticking</em>. The consequence is that a behaviour which was running when a hold began resumes
     * believing it has been running for the whole hold, and is stopped on the first tick back whatever its
     * own continuation test says. So the hold ends them on the way in instead, through the api's own stop
     * path — which {@code AiBehaviour.stop} already promises is the only place a behaviour can rely on
     * being told it is finished.
     *
     * <p>The alternative, refused: compensating each control's start instant by the length of the hold. It
     * would have to reach every control in the adapter, and it would leave a behaviour that was mid-swing
     * resuming mid-swing against a player who walked away during the dialog — a boss that hits somebody
     * for having read the explanation.
     *
     * <h2>What it is not</h2>
     * Not an uninstall: the brain stays installed, the memories stay as they are, and nothing is restarted
     * here. The brain's own next tick starts whatever wants to start, which is the only correct way to
     * resume — an implementation that restarted them itself would be choosing the activity instead of
     * letting the brain choose it.
     *
     * <p>Idempotent: a second call finds nothing running. Owning-thread only, for the class
     * documentation's reason — a stop callback runs a plan's own body against a live creature.
     */
    void stopRunningBehaviours();

    /**
     * Stops the running behaviours and restores the creature's own brain.
     *
     * <p>Idempotent. Owning-thread only; see the class documentation.
     */
    void uninstall();

    /** This installation in one phrase, for a log line or a failure message. */
    @NotNull String describe();
}
