package pandastic.studio.models.internal.vehicle;

import org.jetbrains.annotations.Contract;
import pandastic.studio.models.api.render.EmissionCadence;

/**
 * When a vehicle's rider HUD is next due: a <strong>measured</strong> interval, armed while somebody is
 * aboard and primed while nobody is.
 *
 * <h2>A divider inside the control step, not a second task</h2>
 * The control step already runs on the one thread allowed to touch this vehicle, at a configured period
 * that defaults to every tick. A second repeating task would be a second dispatch per vehicle to do the
 * work of one, and on a regionised server it would have to follow the root across regions by itself. So
 * the HUD is a divider on the step that exists, placed last — after the move, after the follow pass and
 * after every consumer hook — which also means it is skipped on a relocating step exactly as the
 * controller hooks are. A step whose root is transiently out of the world has nothing true to show a
 * rider.
 *
 * <h2>Why it counts measured ticks and not steps</h2>
 * Because the platform drops missed iterations rather than replaying them, so a step is not a fixed
 * amount of time: on a loaded server a one-tick period genuinely delivers 1.3 ticks of elapsed time. A
 * cadence counting steps would therefore thin out exactly when the server is busy — a HUD that stops
 * refreshing at the one moment a rider is wondering what is happening. It is the same argument
 * {@code VehicleImpl} makes for differencing a monotonic clock in the first place.
 *
 * <h2>The two decisions that are not the obvious ones</h2>
 * <ul>
 *   <li><strong>Primed while off, not accumulating.</strong> An empty vehicle that has been parked for a
 *       minute does not owe sixty sends the instant somebody boards. Being primed is also what makes the
 *       first line land on the <em>same</em> step a rider mounts rather than up to a period later, which
 *       is the difference between a HUD that appears with the seat and one that appears a moment
 *       afterwards and reads as a glitch.</li>
 *   <li><strong>Reset rather than subtract.</strong> Subtracting the period carries a stalled step's
 *       overshoot into the next one, so the vehicle sends twice in consecutive steps to "catch up" — and
 *       an action bar has nothing to catch up on, because each send simply replaces the last. At most one
 *       send per step, always.</li>
 * </ul>
 *
 * <h2>The period is derived from a rate, and the rate may move under it</h2>
 * The caller passes the rate in force on every call, already clamped by the operator's ceiling, because
 * both halves of it are hot-reloadable: a consumer's file can change {@code sendsPerSecond} and the
 * operator's {@code hud.maxSendsPerSecond} can change the clamp. A rate that moves takes effect on the
 * next comparison rather than on a rebuild, so nothing has to be invalidated and no reload path has to
 * know this object exists.
 *
 * <h2>Not thread-safe, and does not need to be</h2>
 * Driven only from one vehicle's control step, on the thread that owns its root entity — one thread at a
 * time by that layer's construction, which is the same argument {@code TerrainSampleGate} and
 * {@code VehicleSample} make for being mutable.
 */
public final class RiderFeedbackCadence {

    /** Measured ticks since the last send, never counted past the period in force. */
    private float sinceSend;

    /** Starts primed, so the first armed step sends. */
    public RiderFeedbackCadence() {
        // Any figure at or above the largest period a legal rate can produce would do; positive infinity
        // is the one that cannot be wrong for a period this object has not been told yet.
        this.sinceSend = Float.MAX_VALUE;
    }

    /**
     * Advances the interval and answers whether this step should send.
     *
     * @param deltaTicks      measured ticks since the previous step, as {@code Plan.ticks()} reports them.
     *                        Zero, negative and non-finite all advance it by nothing
     * @param armed           whether there is anybody to send to and the operator permits it. False
     *                        primes the interval rather than advancing it
     * @param sendsPerSecond  the rate in force, already clamped by the operator's ceiling. A figure at or
     *                        below zero, or a non-finite one, is treated as not armed: a rate that permits
     *                        no send is indistinguishable from being switched off, and refusing it here
     *                        would throw inside a control step over a number an operator typed
     * @return whether to send on this step
     */
    public boolean due(float deltaTicks, boolean armed, float sendsPerSecond) {
        if (!armed || !Float.isFinite(sendsPerSecond) || sendsPerSecond <= 0F) {
            prime();
            return false;
        }
        final float ticks = Float.isFinite(deltaTicks) && deltaTicks > 0F ? deltaTicks : 0F;
        // Saturating rather than wrapping: a primed cadence starts at MAX_VALUE, and adding to that has
        // to stay a comparison that answers "overdue" rather than becoming an infinity.
        this.sinceSend = this.sinceSend >= Float.MAX_VALUE - ticks
                ? Float.MAX_VALUE
                : this.sinceSend + ticks;
        if (this.sinceSend < periodTicks(sendsPerSecond)) {
            return false;
        }
        this.sinceSend = 0F;
        return true;
    }

    /** Forgets where in the interval it was, leaving it primed. For a vehicle being torn down. */
    public void prime() {
        this.sinceSend = Float.MAX_VALUE;
    }

    /**
     * {@code sendsPerSecond} as a period in ticks.
     *
     * <p>The numerator is {@link EmissionCadence#CLIENT_TICK_HZ}, twenty ticks a second — a protocol fact
     * rather than a tunable, and the same constant {@link VehicleStepper} measures its elapsed time
     * against.
     *
     * @param sendsPerSecond the rate in force, which must be positive and finite
     * @return the period, in ticks
     */
    @Contract(pure = true)
    static float periodTicks(float sendsPerSecond) {
        return (float) EmissionCadence.CLIENT_TICK_HZ / sendsPerSecond;
    }
}
