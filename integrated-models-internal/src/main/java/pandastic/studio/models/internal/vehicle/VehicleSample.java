package pandastic.studio.models.internal.vehicle;

/**
 * One reading of where a vehicle's root entity is: the scratch buffer the owning region thread fills
 * before deciding anything.
 *
 * <h2>Whether the root is standing on something, and why it arrived late</h2>
 * {@link #onGround()} was deliberately absent until 2.1.0, on the argument that nothing read it and that
 * a field nothing consumes is a field that will quietly stop being filled. Its readers all live in the
 * one control step, and the list is kept current on purpose — a reader removed without this list being
 * cut is how the field goes back to being unconsumed:
 *
 * <ul>
 *   <li>the <strong>speed hold</strong> — {@link pandastic.studio.models.api.vehicle.VehicleSolver#advance}
 *       carries both translational speeds while a vehicle is off its surface, because
 *       {@link pandastic.studio.models.api.vehicle.VehicleProfile#frictionPerTick()} is a statement about
 *       a surface and there is none;</li>
 *   <li>the published {@link pandastic.studio.models.api.vehicle.Vehicle#getAirborneTicks()}, which is
 *       what a consumer reads to know its vehicle is in the air;</li>
 *   <li>the <strong>launch</strong> — {@link TerrainSolver#respond} cancels the climb on the step a
 *       vehicle goes airborne and converts the grade it was climbing into an upward velocity, written
 *       through {@link VehicleHost#launchVertical(double)};</li>
 *   <li>{@link VehicleHost#clearFallDistance()}, which the step calls while the vehicle is off the
 *       ground;</li>
 *   <li>the <strong>seat carry</strong> — {@link VehicleHost#verticalVelocityBlocksPerTick()} is asked
 *       only while the vehicle is off its surface, and its answer is added to every seat target, because
 *       this reading is taken before the root's own physics tick and a supported root's pending fall is
 *       one its own collision is about to discard. See
 *       {@link VehicleSeats#follow(VehicleSample, SeatSettings, float, float, double)}.</li>
 * </ul>
 *
 * <h2>Only the first {@code readInto} of a step may be trusted for it</h2>
 * <strong>Our own {@link VehicleHost#moveLocal} clobbers the platform's flag.</strong> The platform's
 * {@code Entity.move} computes {@code verticalCollisionBelow = verticalCollision && movement.y < 0} and
 * then writes the entity's ground state from it unconditionally, so a horizontal write with no rise sets
 * it false whatever the ground is doing. The step therefore reads the flag into a local at its first and
 * only honest reading — before anything is decided, where the last writer was the platform's own vertical
 * move on the previous tick — and never asks the sample again. The re-read after the move exists to
 * measure a displacement, and its ground state is this layer's own answer reflected back.
 *
 * <p>That one-tick staleness is load-bearing rather than tolerated: the step that drives off a lip still
 * reads grounded, which is what lets the grade of the surface it was on be recorded before the flight
 * begins. The launch then reads the carried grade on the next step, which is the first to read airborne.
 *
 * <h2>And "honest" means honest about the platform, which is not the same as honest about the ground</h2>
 * The paragraph above is a statement about <em>who wrote the flag last</em>, and it is true. It is not a
 * statement that the flag answers "is this vehicle on its surface", and reading it as one cost this layer
 * a defect: a climb is the <strong>other</strong> writer of the root's vertical. {@code commandedRise} is
 * a servo to an absolute world y and {@link TerrainSample#baseY()} is the vehicle's own y, so a climb
 * spread over more than one tick leaves the root standing above the surface under it — and the platform's
 * own following tick can only give back the {@code (0 − 0.08) × 0.98 = −0.0784} blocks a grounded tick
 * leaves. So from the second tick of such a climb the flag reads false at the top of the step, honestly
 * and about a root this layer lifted itself. Every reader in the list above therefore goes through
 * {@link VehicleStepper#isAirborne}, which asks that second question, and none of them reads this
 * accessor directly.
 *
 * <h2>Mutable, and that is the point</h2>
 * The same argument {@link pandastic.studio.models.internal.binding.AnchorSample} makes. This is filled
 * once per control step for every vehicle on the server and consumed inside the method that filled it; a
 * record would allocate one object per vehicle per tick for no benefit. So it is a reusable buffer owned
 * by one vehicle and written only on that vehicle's owning region thread. It is not thread-safe and does
 * not need to be: nothing else ever reads it, and what leaves the step is an immutable
 * {@link pandastic.studio.models.api.vehicle.VehicleState} published whole.
 *
 * <h2>Why the position is read at all, when the solver works in displacements</h2>
 * Because a teleport needs an absolute destination, and the only correct base for that destination is
 * where the entity <em>actually is</em> — not where this layer last decided it should be. A vehicle that
 * was pushed by a piston, stopped by a wall or relocated by another plugin has moved without this layer's
 * involvement, and adding a displacement to a remembered position would snap it back. So the position is
 * read fresh every step and the state carries only the things the entity cannot be asked for.
 */
public final class VehicleSample {

    private double x;
    private double y;
    private double z;
    private float yawDegrees;
    private boolean onGround;

    /** Overwrites every field. Called from the owning region thread and nowhere else. */
    public void set(double x, double y, double z, float yawDegrees, boolean onGround) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.yawDegrees = yawDegrees;
        this.onGround = onGround;
    }

    /**
     * Overwrites the position and the heading, and declares the root supported.
     *
     * <p>The shape this method had before the ground state existed, and {@code true} is the conservative
     * reading rather than a convenience: it arms nothing and suppresses nothing — a supported vehicle
     * keeps its friction, keeps its climb and is not airborne. Its one production caller is
     * {@code VehicleImpl.relocate}, which leaves the sample describing a destination nobody has probed
     * and whose ground state is read by nothing this step, the flag having been taken at the top of it.
     */
    public void set(double x, double y, double z, float yawDegrees) {
        set(x, y, z, yawDegrees, true);
    }

    /** World x, in blocks. */
    public double x() {
        return this.x;
    }

    /** World y, in blocks. */
    public double y() {
        return this.y;
    }

    /** World z, in blocks. */
    public double z() {
        return this.z;
    }

    /**
     * The root entity's heading, in degrees, exactly as the platform reports it.
     *
     * <p>Read so that a vehicle can be <em>seeded</em> from its entity at mount time rather than starting
     * at an arbitrary heading. It is deliberately not read afterwards: this layer is authoritative about
     * the heading, so treating the entity's value as input every step would let any other plugin's
     * rotation become a steering command.
     */
    public float yawDegrees() {
        return this.yawDegrees;
    }

    /**
     * Whether the root entity is standing on something, as the platform last decided.
     *
     * <p>The platform's own support flag, not a block read: the server writes it when the entity moves
     * and does not recompute it otherwise, which is exactly the question this layer wants — "is it being
     * held up by something" rather than "is there a block under it right now". The same value and the
     * same argument {@link pandastic.studio.models.internal.binding.AnchorSample#airborne()} carries for
     * the gait.
     *
     * <p>See the class note for the one point in a control step at which it is honest, and for why
     * nothing may ask it twice.
     */
    public boolean onGround() {
        return this.onGround;
    }

    @Override
    public String toString() {
        return "VehicleSample[" + this.x + ", " + this.y + ", " + this.z + ", yaw=" + this.yawDegrees
                + ", onGround=" + this.onGround + "]";
    }
}
