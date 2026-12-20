package pandastic.studio.models.internal.ai;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.ai.AiIntent;
import pandastic.studio.models.api.ai.AiPoint;

import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * The engine's own intent driver: what turns a decision into a creature that walks and looks.
 *
 * <h2>Why this is the engine's and not a consumer's, which is the one line this moves</h2>
 * A plan publishes an {@link AiIntent} and something else applies it. Every consumer has so far been told
 * to write that something else themselves, and they did — about forty lines, a repeating task on the
 * creature's own scheduler, reading the controller's intent and calling the platform's path and look
 * methods.
 *
 * <p>That is fine until the creature has to be held still, and then it is not fine at all, for a measured
 * reason: <strong>the platform's own look call turns the creature regardless of whether the creature's
 * tick is doing anything.</strong> It writes the pitch, the yaw, the head yaw and both previous-tick
 * values directly and never touches the look control, so making a creature unaware — which puts its brain,
 * its navigation, its move control and its look control all past an early return — does not stop a
 * consumer's driver turning it. A hold therefore cannot be <em>proved</em> while the code that moves the
 * creature lives in another plugin, and a hold that cannot be proved is a boss that keeps watching the
 * players through the explanation they are reading.
 *
 * <p>So this class exists, it is gated, and the gate is its first line. The corollary, documented where a
 * consumer reads it: a consumer must not run its own intent driver against a creature this one is driving.
 * Two writers of one rotation with no rule for which wins is a defect this project has already paid for
 * once in the seat layer, and nothing here can detect it.
 *
 * <h2>The ordering inside one pass, and what each line buys</h2>
 * <ol>
 *   <li><strong>The gate is the first line.</strong> Nothing below it is reached: the intent is not read,
 *       the creature is not touched, and the path is not even asked whether it exists. That is what makes
 *       "a held creature is not driven" the <em>absence of a term</em> rather than a flag every future
 *       line has to remember to honour — the discipline this project applies to a vehicle's hold and to
 *       a drift costing no speed.</li>
 *   <li><strong>The intent is read once.</strong> It is published from the creature's own tick and read
 *       here from the creature's own scheduler, so two reads could straddle a publication and leave the
 *       move target and the look target describing two different decisions — the hazard the pose
 *       pipeline's "one driver sample per step" rule exists for, in the same shape.</li>
 *   <li><strong>The move is applied before the look.</strong> No correctness depends on it and the order
 *       is still worth fixing: a path search may move nothing this tick while a look always lands, so
 *       doing the expensive one first keeps a failed search from being blamed for a head that did turn.</li>
 * </ol>
 *
 * <h2>Why the period is not a configuration key</h2>
 * Because its legal range is one value. The thing this reads is published by the creature's brain, which
 * is ticked once per creature tick; a driver slower than that discards decisions the plan made, and the
 * platform rounds anything faster than one tick up to one. So {@link #PERIOD_TICKS} is structure, like the
 * sensor period's own floor, and a key for it would be a key with nothing to choose between.
 *
 * <h2>What a held driver deliberately does not do</h2>
 * It does not stop the path it last set. The hold's structural half already makes the creature's own
 * navigation unreachable, so the creature does not follow it; clearing it here would be a second mechanism
 * for the same outcome, and on release the creature would have forgotten where it was going. A held
 * creature resumes where it was, which is the same decision the memories make — they do not expire during
 * a hold either, and for the same reason.
 */
public final class IntentDriver {

    /**
     * Ticks between two passes.
     *
     * <p>Structure, not a tunable. See the class documentation: the brain publishes at most one intent per
     * creature tick, and the platform's scheduler rounds anything under a tick up to one, so one is both
     * the floor and the ceiling of what is correct.
     */
    public static final long PERIOD_TICKS = 1L;

    private final @NotNull AiHost host;
    private final @NotNull Supplier<AiIntent> intents;
    private final @NotNull BooleanSupplier held;
    private final @NotNull BooleanSupplier installed;

    /** Guarded by {@code this}: the handle, retained because the platform will not cancel it for us. */
    private @Nullable AiTask task;

    /** Guarded by {@code this}. Single-use, so a stopped driver cannot be restarted. */
    private boolean stopped;

    /**
     * @param host      the creature, the thread rules around it, and the three writes an intent becomes
     * @param intents   the decision, read once per pass. One volatile read of an immutable value
     * @param held      whether this driver is held. Read on the <em>first line</em> of every pass, and a
     *                  supplier rather than a field here so that the hold lives beside the other halves
     *                  of the same hold instead of being a second thing to set
     * @param installed whether the plan behind {@code intents} is still installed. A driver that outlived
     *                  its plan would read {@link AiIntent#NONE} for ever and stop the creature's path
     *                  every tick, which is a creature that cannot walk and nothing to point at
     */
    public IntentDriver(
            @NotNull AiHost host,
            @NotNull Supplier<AiIntent> intents,
            @NotNull BooleanSupplier held,
            @NotNull BooleanSupplier installed
    ) {
        this.host = Objects.requireNonNull(host, "host");
        this.intents = Objects.requireNonNull(intents, "intents");
        this.held = Objects.requireNonNull(held, "held");
        this.installed = Objects.requireNonNull(installed, "installed");
    }

    /**
     * Schedules this driver on the creature's own scheduler.
     *
     * <p>The creature's and not its region's, for the reason every repeating task in this plugin uses it:
     * an entity scheduler follows its entity across region and world changes and its task dies with the
     * entity, while a region-scheduled one is pinned to the region it was posted from and would be writing
     * a creature's rotation from the wrong thread the moment it walked over a boundary — silently, because
     * nothing checks.
     *
     * <p>Idempotent: a second call while running answers {@code true} and schedules nothing.
     *
     * @return whether this driver is now running. {@code false} for a creature that has already gone, in
     *         which case neither callback will ever run and the caller owns the unwind
     */
    public synchronized boolean start() {
        if (this.stopped) {
            return false;
        }
        if (this.task != null) {
            return true;
        }
        final AiTask scheduled = this.host.repeat(this::drive, this::stop, PERIOD_TICKS);
        if (scheduled == null) {
            return false;
        }
        this.task = scheduled;
        return true;
    }

    /**
     * Cancels this driver, once, from whichever direction notices first.
     *
     * <p>Safe from any thread and safe from inside {@link #drive()} — cancelling a repeating task from its
     * own execution is supported and does not wait for that execution to finish, which is the same thing
     * a sensor that has failed too often relies on.
     */
    public synchronized void stop() {
        if (this.stopped) {
            return;
        }
        this.stopped = true;
        final AiTask scheduled = this.task;
        this.task = null;
        if (scheduled != null) {
            scheduled.cancel();
        }
    }

    /** Whether this driver is scheduled and has not been cancelled. */
    public synchronized boolean isRunning() {
        return this.task != null;
    }

    /**
     * One pass: read the hold, read the decision, apply it.
     *
     * <p>Owning-thread only, which it is by construction — the only production caller is the task
     * {@link #start()} dispatched on the creature's own scheduler. Separate from the scheduling so that
     * the ordering above is exercisable without a server.
     */
    void drive() {
        if (this.held.getAsBoolean()) {
            // The first line. See the class documentation: everything below is unreachable while held,
            // which is what makes the guarantee structural rather than a flag somebody has to honour.
            return;
        }
        if (!this.installed.getAsBoolean()) {
            stop();
            return;
        }

        final AiIntent intent = this.intents.get();

        final AiPoint movePoint = intent.movePoint();
        if (movePoint != null) {
            this.host.moveTo(movePoint, intent.moveSpeed());
        } else {
            this.host.stopMoving();
        }

        final AiPoint lookPoint = intent.lookPoint();
        if (lookPoint != null) {
            this.host.lookAt(lookPoint);
        }
    }

    @Override
    public @NotNull String toString() {
        return "IntentDriver[" + this.host.describe() + ", running=" + isRunning() + "]";
    }
}
