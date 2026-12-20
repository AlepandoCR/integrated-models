package pandastic.studio.models.api.ai;

import org.bukkit.entity.Mob;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

/**
 * One plan installed on one creature: the handle a plugin holds onto.
 *
 * <h2>What it owns</h2>
 * The rebuilt brain, the sensors' scheduled tasks, the memory view, and the published intent. None of
 * those are reachable any other way, and all of them are released by {@link #uninstall()}.
 *
 * <h2>Thread rules, which differ per method on purpose</h2>
 * <ul>
 *   <li>{@link #memories()} returns a view whose every method is confined to the thread that owns the
 *       creature. Outside a behaviour or sensor body that is not the thread you are on, so the view
 *       refuses rather than tearing a read. Schedule onto the creature's own scheduler, or publish what
 *       you need as an intent.</li>
 *   <li>{@link #intent()} is safe from any thread, and is the designed way to read a creature's current
 *       decision from somewhere else — the simulation thread included. One volatile read of one
 *       immutable value.</li>
 *   <li>{@link #uninstall()} is safe from any thread, any number of times. It has to be: the most
 *       common caller is the platform telling us the creature is gone, and the second most common is a
 *       plugin shutting down from a thread that owns nothing.</li>
 *   <li>{@link #driveIntent()} must run on the thread that owns the creature, because it schedules a
 *       repeating task against it. {@link #isIntentDriven()} is safe from any thread.</li>
 *   <li>{@link #isInstalled()}, {@link #getPlan()} and {@link #getUniqueIdentifier()} are safe from any
 *       thread.</li>
 * </ul>
 *
 * <h2>Applying the intent: use this driver, and never a second one</h2>
 * {@link #intent()} is a <em>decision</em> and nothing more — a behaviour publishes it and something else
 * turns it into a creature that walks and looks. {@link #driveIntent()} is that something else: one pass per
 * creature tick, on the creature's own scheduler, applying exactly what the intent says.
 *
 * <p>Every consumer was previously told to write that loop itself, and this method is the supported
 * replacement. It is <em>offered</em> rather than imposed — nothing starts it, so a consumer that keeps its
 * own driver behaves exactly as it did. What is not optional is the pair: <strong>do not run your own intent
 * driver against a creature this one is driving</strong>, and do not drive a creature whose movement
 * something else already owns.
 *
 * <p>The engine <strong>cannot detect</strong> the second writer. There is no handle to register and no
 * ownership flag to take, so two writers of one rotation with no rule for which wins is a defect that
 * produces no diagnostic anywhere — the seat-roll defect in a new place. It bites hardest on anything that
 * has to be held still: the platform's own {@code Entity#lookAt} writes the pitch, the yaw, the head yaw and
 * both previous-tick values <em>directly</em> and never touches the creature's look control, so making a
 * creature unaware — which puts its brain tick, both goal selectors, its path navigation, its move control
 * and its look control all past an early return — does not stop a driver that lives in another plugin. This
 * driver is gated on its first line instead, which is why a hold can only be proved while it is the one
 * applying the intent. {@link pandastic.studio.models.api.boss.Boss} states the prohibition in the
 * imperative for the one case in this plugin that depends on it.
 *
 * <h2>Single use</h2>
 * A controller installs once and uninstalls once. There is no reinstall: a plan change is a fresh
 * {@link CreatureAi#install} on the same creature, which rebuilds the brain again. The alternative is a
 * handle that has to decide what happens to sensor tasks dispatched against a brain that no longer
 * exists, and every answer to that is a task writing memories nothing reads.
 *
 * <h2>Uninstalling does not fully undo installing</h2>
 * The brain is restored — rebuilt from the creature's own species factory, carrying the memories it had
 * — but the vanilla goal selectors are not, when the plan cleared them. Goals are registered in the
 * creature's constructor and nothing can re-run that. See {@link AiPlan#clearsVanillaGoals()}.
 */
public interface AiController extends AutoCloseable {

    /** The plan that was installed. Fixed for this handle's life. */
    @NotNull AiPlan getPlan();

    /**
     * The creature this plan is driving.
     *
     * <p>Safe to hold, because the controller holds it too. Not safe to <em>read</em> from a thread
     * that does not own it, which is a property of the creature rather than of this method.
     */
    @NotNull Mob getMob();

    /**
     * This installation's identity, distinct from the creature's.
     *
     * <p>Two plans on one creature are not supported — the second install replaces the first — but an
     * installation still needs a name of its own so that a log line about a plan that has already been
     * replaced is distinguishable from one about its replacement.
     */
    @NotNull UUID getUniqueIdentifier();

    /**
     * What the creature remembers.
     *
     * <p>Owning-thread only; see the class documentation and {@link AiMemoryView}.
     *
     * @return the view, valid until {@link #uninstall()}
     */
    @NotNull AiMemoryView memories();

    /**
     * The creature's current decision.
     *
     * <p>Safe from any thread. {@link AiIntent#NONE} before any behaviour has published, and after
     * {@link #uninstall()}.
     *
     * <p>Reading an intent is not applying one. If what you want is a creature that actually walks and
     * looks, call {@link #driveIntent()} rather than writing a loop over this method: a loop of your own is
     * a second writer of the creature's rotation, which nothing here can detect and which no hold can stop.
     * See the class documentation.
     *
     * @return the live intent, never {@code null}
     */
    @NotNull AiIntent intent();

    /** Whether this plan is still driving the creature. */
    boolean isInstalled();

    /**
     * Holds or releases this plan's sensors.
     *
     * <p>A sensor is a repeating task on the creature's own scheduler, so it runs <em>outside</em> the
     * creature's tick entirely. That is why it needs a hold of its own: every other way of stopping a
     * creature being driven works by making the creature's own tick stop asking its brain anything, and
     * none of those reaches a task the platform dispatches independently. A creature held every other way
     * would therefore keep running box queries and writing memories, and would resume having chosen a
     * target while it was frozen.
     *
     * <p>A held sensor is <strong>not</strong> an uninstalled one: {@link #isInstalled()} stays true, the
     * tasks stay scheduled, the brain stays rebuilt and the memories stay exactly as they were. Nothing is
     * caught up on release — a sensor that would have run eleven times during the hold runs once, next
     * period — because a sensor publishes what it can see now rather than a history.
     *
     * <p>Safe from any thread: one volatile write, read by each sensor body on the thread that runs it.
     * Idempotent, and counted nowhere — this is a boolean and not a hold set, because the party that holds
     * a plan is whatever owns the creature and there is exactly one of those. A caller needing several
     * independent reasons counts them itself; {@code pandastic.studio.models.api.boss.PauseReason} is what
     * that looks like for the one case in this plugin that has it.
     *
     * @param paused whether the sensors are held
     */
    void setSensorsPaused(boolean paused);

    /**
     * Whether this plan's sensors are held.
     *
     * <p>Safe from any thread. Unrelated to {@link #isInstalled()}: a held plan is installed, and an
     * uninstalled one has no sensors to hold.
     *
     * @return whether the sensors are held
     */
    boolean areSensorsPaused();

    /**
     * Starts the engine's own intent driver on this creature.
     *
     * <p>From here on, every one of the creature's own ticks applies whatever {@link #intent()} says: a move
     * target becomes a path at the intent's own speed multiplier, the absence of one stops the path, and a
     * look target turns the creature. One pass per creature tick and no other rate is correct — the brain
     * publishes at most one decision per tick and the platform rounds anything faster up to one — so there
     * is nothing to configure here and no configuration key for it.
     *
     * <p><strong>Explicit on purpose, and that is the one decision in this method rather than a detail.</strong>
     * Nothing starts the driver implicitly: not installing a plan, not binding a boss, not spawning a model.
     * Applying an intent is a write to the creature, and a consumer that already writes it would make this
     * the second writer; see the class documentation for why that is undetectable and what it costs.
     *
     * <p>Must run on the thread that owns the creature. Idempotent — a second call while it is already
     * running answers {@code true} and schedules nothing.
     *
     * <p>Declared rather than defaulted, deliberately. A {@code default} is right only for an operation some
     * implementation genuinely <em>cannot express</em>, and every implementation of this interface can
     * express this one: a missing override would silently report a creature as undriven while having been
     * asked to drive it, which is a creature standing still with nothing to point at.
     *
     * @return whether the driver is now running. {@code false} for a creature that has already gone and for
     *         a plan that has already been uninstalled — in both cases there is nothing left to drive, and
     *         in neither is the caller expected to do anything about it
     */
    boolean driveIntent();

    /**
     * Whether the engine's own intent driver is running on this creature.
     *
     * <p>Safe from any thread. Unrelated to {@link #isInstalled()} in both directions: an installed plan
     * need never have been driven, and a driver is cancelled by the teardown of the installation it was
     * started from.
     *
     * <p>It answers about <em>this</em> plugin's driver and can say nothing whatsoever about one of a
     * consumer's own, which is exactly why the class documentation states a prohibition instead of
     * promising a check.
     *
     * @return whether the driver is scheduled and has not been cancelled
     */
    boolean isIntentDriven();

    /**
     * Cancels the intent driver, stops every sensor, stops every running behaviour, and restores the
     * creature's own brain.
     *
     * <p>The driver first, because it is the only one of those that writes to the creature itself rather
     * than to its memories: one left running past the teardown would read {@link AiIntent#NONE} for ever and
     * stop the restored creature's own path on every tick, which is a creature that cannot walk.
     *
     * <p>Idempotent and safe from any thread. The work that has to happen on the creature's thread is
     * dispatched there; the work that does not — cancelling tasks, clearing the intent — happens
     * immediately, so that a caller on a pool thread is not left wondering whether the creature is still
     * being driven when this returns.
     *
     * <p>Cancelling is not optional bookkeeping. A repeating task dispatched through an entity's
     * scheduler is <strong>never</strong> cancelled for a plugin on disable, unlike a main-scheduler
     * one, so a sensor whose handle was dropped keeps running after the plugin's classloader has been
     * closed and fails on the first lazy class load after that — during shutdown, pointing nowhere near
     * the creature that leaked it.
     */
    void uninstall();

    /**
     * {@link #uninstall()}, so a controller can be managed with try-with-resources.
     *
     * <p>Declared without the checked exception {@link AutoCloseable} permits: nothing about releasing
     * an installation can fail in a way a caller could handle, and a checked exception here would force
     * an empty catch block at every call site.
     */
    @Override
    default void close() {
        uninstall();
    }
}
