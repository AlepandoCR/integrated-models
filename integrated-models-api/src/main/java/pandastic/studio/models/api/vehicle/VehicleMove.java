package pandastic.studio.models.api.vehicle;

import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * One step's worth of decided motion: where the vehicle goes, which way it ends up facing, and the state
 * it carries into the next step.
 *
 * <h2>A displacement, not a destination</h2>
 * Because the authoritative position is the entity's and this layer does not keep a copy — see
 * {@link VehicleState}. Handing the applier a delta lets it add that delta to wherever the entity
 * actually is, which is what makes a vehicle that was pushed by a piston, nudged by a block collision or
 * relocated by another plugin carry on driving from its real position instead of snapping back to one
 * this layer remembered.
 *
 * <h2>Vertical is the entity's business</h2>
 * {@code deltaY} is present and the only thing this layer ever puts in it is a <em>climb's rise</em> —
 * the terrain layer's step-up, which is a displacement spread over a few ticks so a client can
 * interpolate across it. Gravity, buoyancy and the collision response that makes a vehicle climb a slab
 * are all things the server's own entity physics does well and that a plugin reimplementing them does
 * badly. So the vehicle writes horizontal motion, a heading and at most a step up, and lets the entity
 * fall. The component exists because the applier's contract is "apply this displacement" and a
 * displacement has three components; a two-component one would have to grow a third the first time a
 * vehicle climbed anything.
 *
 * <h2>And a flight is not a candidate for it, which is structural rather than a convention</h2>
 * A vehicle leaving a ramp is given a <strong>velocity</strong>, written into the root entity's own
 * pending movement, which the platform then integrates with its own gravity and its own collision-aware
 * move. It is never a component of one of these, and that is what keeps {@link MoveKind#forDelta} —
 * which squares all three components against the local-step threshold — seeing exactly what it saw
 * before vehicles could jump.
 *
 * <p>Folding a launch in here instead is the natural thing to reach for, and it is measurably wrong at
 * the figures a real server runs: a terminal-velocity descent is 3.92 blocks a tick, which against a
 * flat-out 1.008 of horizontal gives a resultant of 4.05 against a threshold of 4.0 — so the longest
 * fall would be judged a teleport, and the relocation that followed drops the vertical outright and
 * forgets the climb. The vehicle would snap, with every coefficient in it correct. A velocity is not a
 * displacement, and the whole of why the vertical axis is safe is that the two never meet in this record.
 *
 * @param deltaX     world x displacement this step, in blocks
 * @param deltaY     world y displacement this step, in blocks; a climb's rise or nothing, never a
 *                   velocity and never a fall
 * @param deltaZ     world z displacement this step, in blocks
 * @param yawDegrees heading after the step, normalised to {@code -180..180}
 * @param next       the state to carry into the next step
 */
public record VehicleMove(
        double deltaX,
        double deltaY,
        double deltaZ,
        float yawDegrees,
        @NotNull VehicleState next
) {

    public VehicleMove {
        Objects.requireNonNull(next, "next");
        if (!Double.isFinite(deltaX) || !Double.isFinite(deltaY) || !Double.isFinite(deltaZ)
                || !Float.isFinite(yawDegrees)) {
            throw new IllegalArgumentException("A vehicle move must be finite");
        }
    }

    /**
     * A step that goes nowhere and leaves the heading alone.
     *
     * @param state the state to carry forward unchanged
     * @return a move with a zero displacement
     */
    public static @NotNull VehicleMove still(@NotNull VehicleState state) {
        Objects.requireNonNull(state, "state");
        return new VehicleMove(0.0D, 0.0D, 0.0D, state.yawDegrees(), state);
    }

    /** Whether the displacement is exactly zero in all three components. */
    public boolean isStationary() {
        return this.deltaX == 0.0D && this.deltaY == 0.0D && this.deltaZ == 0.0D;
    }

    /**
     * Which kind of write this displacement needs.
     *
     * @param maxLocalStepBlocks furthest a single in-place write may reach
     * @return the kind of move
     * @see MoveKind#forDelta(double, double, double, float)
     */
    public @NotNull MoveKind kind(float maxLocalStepBlocks) {
        return MoveKind.forDelta(this.deltaX, this.deltaY, this.deltaZ, maxLocalStepBlocks);
    }
}
