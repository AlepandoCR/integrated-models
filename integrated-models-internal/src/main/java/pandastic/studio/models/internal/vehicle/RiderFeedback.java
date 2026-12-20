package pandastic.studio.models.internal.vehicle;

import org.jetbrains.annotations.Contract;

/**
 * How fast a vehicle <strong>actually travelled</strong>, measured from the two position samples one
 * control step already takes.
 *
 * <h2>Why the commanded speed is not the answer</h2>
 * {@link pandastic.studio.models.api.vehicle.VehicleState#forwardSpeedBlocksPerTick()} is what the solver
 * decided, and {@link VehicleImpl#apply} documents why that is not the same thing: a partly applied
 * in-place move is a <em>normal</em> outcome — a wall, a slab, a fence — and "the state keeps the
 * commanded speed either way", because the next step reads the real position back and measures its
 * displacement from there. So a vehicle pinned against a wall publishes its full top speed for as long as
 * the rider holds the key, which is correct for the physics and a lie on a gauge.
 *
 * <p>The real figure costs nothing: the step reads the root's position before the move and again after
 * it, precisely so the seats can be followed to where the vehicle ended up rather than to where it was
 * sent. Differencing those two samples is one subtraction and one square root.
 *
 * <h2>Four cases, each handled rather than assumed away</h2>
 * <ol>
 *   <li><strong>No time passed.</strong> A step with {@code ticks == 0} — the first step of a vehicle's
 *       life, or one that landed in the same nanosecond as the last — has nothing to divide by, so the
 *       previous figure stands.</li>
 *   <li><strong>A relocation.</strong> The asynchronous teleport leaves the sample describing the
 *       <em>destination</em> rather than a position that was read back, so differencing it would hand
 *       back exactly the commanded displacement. The caller skips the measurement for such a step; the
 *       threshold below is the belt to that braces.</li>
 *   <li><strong>A displacement that is not travel.</strong> Anything beyond
 *       {@code maxLocalStepBlocks} is already the figure this layer uses to decide that a step cannot be
 *       written in place, so it is already the server's own statement about how far one step may carry a
 *       vehicle. Reusing it costs no new key.</li>
 *   <li><strong>An idle step.</strong> The step returns before re-reading the sample at all, so there is
 *       nothing to difference and the previous figure stands.</li>
 * </ol>
 *
 * <h2>Horizontal only</h2>
 * A climbing vehicle is not travelling faster for rising, and a rise is spread over several steps by the
 * terrain layer rather than being motion the rider asked for. Including the vertical would make a sled
 * going up a hill read as quicker than the same sled on the flat at the same throttle.
 *
 * <h2>Pure statics, so it needs no vehicle to test</h2>
 * Everything here is arithmetic over two doubles and three floats. That is the whole reason it is a class
 * of its own rather than four lines inside {@link VehicleImpl#stepOnce()}: the four cases above are
 * exactly the ones a test should pin, and none of them needs a host, an entity or a thread.
 */
public final class RiderFeedback {

    private RiderFeedback() {
        throw new AssertionError("No instances.");
    }

    /**
     * The horizontal ground speed this step achieved, or {@code previous} when this step cannot say.
     *
     * @param deltaX            how far the root moved east, as the two samples differ
     * @param deltaZ            how far the root moved south, as the two samples differ
     * @param ticks             the measured ticks this step integrated, as
     *                          {@link VehicleStepper.Plan#ticks()} reports them
     * @param maxLocalStepBlocks the configured furthest a single in-place write may reach, which is
     *                          already this layer's statement about what counts as travel rather than
     *                          relocation
     * @param previous          the figure in force, kept whenever this step has nothing to measure
     * @return blocks per tick, never negative and never non-finite
     */
    @Contract(pure = true)
    public static float groundSpeed(
            double deltaX,
            double deltaZ,
            float ticks,
            float maxLocalStepBlocks,
            float previous
    ) {
        if (!Float.isFinite(ticks) || ticks <= 0F) {
            // No time passed, so there is nothing to divide by. The honest answer is the last one.
            return previous;
        }
        final double moved = Math.hypot(deltaX, deltaZ);
        if (!Double.isFinite(moved) || moved > (double) maxLocalStepBlocks) {
            // Further than one step may legally be written in place, so this was a relocation or a push
            // by something else, not travel. No new key: maxLocalStepBlocks is already the threshold.
            return previous;
        }
        return (float) (moved / (double) ticks);
    }
}
