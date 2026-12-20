package pandastic.studio.models.internal.vehicle;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.RiderIntent;
import pandastic.studio.models.api.vehicle.TerrainResponse;
import pandastic.studio.models.api.vehicle.VehicleKind;
import pandastic.studio.models.api.vehicle.VehicleProfile;
import pandastic.studio.models.api.vehicle.VehicleState;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A climb lifts the root off its own ground, so the platform's support flag goes false <em>during</em> a
 * climb — and that is the one regime no other test in this module models.
 *
 * <h2>Why this suite exists and why every other climb test misses it</h2>
 * Every existing climb test re-uses one {@code baseY} for the whole climb: {@code TerrainSolverTest}'s
 * multi-tick walk sets {@code sample.set(GROUND_Y, GROUND_Y, …)} on every iteration, so the vehicle in
 * those tests never actually rises and the platform's own vertical never enters the picture. The step
 * harnesses are the same: {@code MotorDrivingSimulator}'s stated premise is <em>"the ground is flat and
 * the host can move in place"</em>, and {@code BallisticFlightSim} scripts a lip rather than a climb. So
 * the airborne fact and the climb's servo have never been driven against each other.
 *
 * <p>They interact, and the arithmetic is three readings off the server jar:
 *
 * <ul>
 *   <li>{@code TerrainSolver.commandedRise} is a servo to an absolute world y, and
 *       {@code TerrainSample.baseY()} is <em>the vehicle's own y</em> — so a climb spread over more than
 *       one tick leaves the root standing above the surface under it for every tick but the last.</li>
 *   <li>{@code Entity.move} writes {@code onGround = verticalCollision && movement.y < 0} unconditionally
 *       (bytecode 693–729 of the 26.3 server), so our own rise sets the flag false.</li>
 *   <li>The platform's own tick then moves the root by the delta a grounded tick leaves, which is exactly
 *       {@code (0 − 0.08) × 0.98 = −0.0784} blocks ({@code LivingEntity.travelInAir}, gravity at 122–128
 *       and the drag at 235–260). A root more than that above the ground does <strong>not</strong> get its
 *       flag back.</li>
 * </ul>
 *
 * So the specification's claim that the flag is "honest at the top of the control step, where the last
 * writer was the platform's own vertical move on the previous tick" holds only for a step whose
 * predecessor wrote no rise of its own. A multi-tick climb reads <em>airborne</em> on its second tick and
 * on every tick after it.
 *
 * <h2>What that costs, and why it is not about the launch</h2>
 * The airborne branch inside {@code TerrainSolver.climb} cancels the climb — all three numbers zeroed —
 * so the vehicle abandons the step it was half way up and falls back down, re-arms, and does it again. It
 * is driven here with {@code launchEfficiency == 0F}, which is the shipped {@code vehicle.yml} default,
 * precisely so that the finding cannot be read as a launch defect: no velocity is written at all and the
 * vehicle still fails to climb.
 *
 * <p>A climb is spread over more than one tick whenever the clearance to the step is more than one tick
 * of travel ({@code climbDurationTicks} is {@code clamp(clearance / speed, 1, stepDurationTicks)}), which
 * for an adjacent column is any speed below about three quarters of a block a tick. The shipped sled's
 * unboosted 0.42 is inside that.
 */
@DisplayName("a climb lifts the root, so the support flag lies for the rest of the climb")
class VehicleClimbAirborneTest {

    /** The surface the climb starts from. */
    private static final double GROUND_Y = 64.0D;

    /** {@code Attributes.<clinit>}: {@code new RangedAttribute("attribute.name.gravity", 0.08, …)}. */
    private static final double GRAVITY = 0.08D;

    /** {@code LivingEntity.getAirDrag()}, the vertical share a falling root keeps each tick. */
    private static final double AIR_DRAG = 0.98D;

    /** What a grounded tick leaves in the root's own pending vertical: restituted to zero, then gravity. */
    private static final double GROUNDED_RESIDUAL = (0.0D - GRAVITY) * AIR_DRAG;

    /**
     * One step of a climb, driven through the production planner with the platform's half modelled.
     *
     * @param tick       which step this was, from one
     * @param offGround  what the planner was told about the root's support, read at the top of the step
     * @param rise       the rise the plan wrote, in blocks
     * @param launch     the velocity the plan asked for, in blocks per tick
     * @param climbing   whether the attitude handed forward still owes rise
     * @param rootY      where the root stood at the end of the step, after the platform's own tick
     */
    private record Step(
            int tick,
            boolean offGround,
            double rise,
            double launch,
            boolean climbing,
            double rootY
    ) {
    }

    /**
     * Drives a vehicle at {@code speed} into a one-block step {@code clearance} blocks away.
     *
     * <p>The horizontal is modelled only as the clearance closing, because the question is entirely about
     * the vertical: the surface under the vehicle stays {@link #GROUND_Y} until the box has arrived, which
     * is what a climb is for. The platform's own tick runs after the control step, which is the order
     * Folia uses — the entity schedulers before {@code tickChildren}.
     */
    private static @NotNull List<Step> climbIntoAStep(
            float efficiency,
            float speed,
            double clearance,
            int steps
    ) {
        final TerrainResponse terrain =
                VehicleFixtures.launching(0F, 0F, 1F, 4, efficiency, 1F);
        final VehicleProfile profile = VehicleProfile.builder(VehicleFixtures.LAUNCH_VEHICLE_BOUNDS)
                .forwardSpeed(speed)
                .reverseSpeed(0.5F)
                .acceleration(speed)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .kind(VehicleKind.GROUND)
                .terrain(terrain)
                .build();
        final VehicleSettings settings = VehicleFixtures.launchSettings();
        final TerrainSample sample = new TerrainSample();

        VehicleState state = VehicleState.STOPPED;
        TerrainAttitude attitude = TerrainAttitude.LEVEL;
        double rootY = GROUND_Y;
        double pending = GROUNDED_RESIDUAL;
        boolean onGround = true;
        double left = clearance;

        final double top = GROUND_Y + 1.0D;
        boolean crossed = false;

        final List<Step> trace = new ArrayList<>();
        for (int tick = 0; tick < steps; tick++) {
            // The surface under the vehicle is the step's own top once its box has arrived, which is what
            // EntityVehicleHost.surfaceIn reports and says so: it scans downward from the block the base
            // is inside, so "a vehicle already part-way into a step reads the top of that step as its
            // surface". The column ahead stays the step's top, which is level with the vehicle by then
            // and therefore a rise of zero.
            final double floor = crossed ? top : GROUND_Y;
            sample.set(rootY, floor, true, top,
                    TerrainSample.PROBE_RUN_BLOCKS, Math.max(0.0D, left));

            final VehicleStepper.Plan plan = VehicleStepper.plan(state,
                    RiderIntent.ofBits(RiderIntent.FORWARD_BIT), profile, settings,
                    VehicleStepper.NANOS_PER_TICK, attitude, sample, true, 0F, !onGround);
            final boolean offGround = !onGround;
            state = plan.move().next();
            attitude = plan.terrain().next();

            // Our own in-place write, which Entity.move applies and whose +dy sets onGround false.
            rootY += plan.move().deltaY();

            // The horizontal, which the step's own face CLIPS: Entity.move resolves the y axis first and
            // the horizontal ones after it — inside the SAME write — so a vehicle whose rise has reached
            // the top face passes on that very step and one whose has not is stopped dead against it.
            // Modelling the clip, and modelling it in that order, is what makes this harness able to tell
            // a climb that succeeded from one that merely wrote some rise.
            final double travel = Math.abs(state.forwardSpeedBlocksPerTick());
            if (left > 0.0D) {
                left = Math.max(0.0D, left - travel);
            }
            if (left <= 0.0D && rootY >= top - 1e-9D) {
                crossed = true;
            }

            // Then the platform's own tick: the move happens with the incoming delta and gravity is
            // applied to it afterwards.
            final double resting = crossed ? top : GROUND_Y;
            rootY += pending;
            if (rootY <= resting) {
                rootY = resting;
                onGround = true;
                pending = GROUNDED_RESIDUAL;
            } else {
                onGround = false;
                pending = (pending - GRAVITY) * AIR_DRAG;
            }

            trace.add(new Step(tick + 1, offGround, plan.move().deltaY(),
                    plan.terrain().launchSpeedBlocksPerTick(), attitude.isClimbing(), rootY));
        }
        return trace;
    }

    // ------------------------------------------------------------------ the premise

    @Test
    @DisplayName("the premise: one tick of a multi-tick climb lifts the root further than gravity returns")
    void aClimbsOwnRiseExceedsOneTickOfGravity() {
        // Three blocks of clearance at one block a tick is a three-tick climb, which is the ordinary
        // shape: climbDurationTicks is clamp(clearance / speed, 1, stepDurationTicks). The first step
        // therefore writes a third of a block, and the platform can only give 0.0784 of it back.
        final List<Step> trace = climbIntoAStep(0F, 1F, 3.0D, 1);
        final Step first = trace.getFirst();

        assertAll(
                () -> assertFalse(first.offGround(), "the climb is armed from a grounded step"),
                () -> assertEquals(1.0D / 3.0D, first.rise(), 1e-6D),
                () -> assertTrue(first.rise() > -GROUNDED_RESIDUAL,
                        "so the root cannot be back on the ground by the top of the next step"),
                () -> assertTrue(first.rootY() > GROUND_Y + 0.2D,
                        "it ends the step standing above its own surface, at " + first.rootY())
        );
    }

    // ------------------------------------------------------------------ what it costs

    @Test
    @DisplayName("the whole rise is delivered, and the climb is not cancelled half way up")
    void aMultiTickClimbCompletes() {
        final List<Step> trace = climbIntoAStep(0F, 1F, 3.0D, 6);

        assertAll(
                // Every step after the first reads airborne, because our own rise is what put the root
                // there. That is the observation; it must not be read as a flight.
                () -> assertTrue(trace.get(1).offGround(),
                        "the second step of a climb does read off the ground"),
                () -> assertTrue(trace.get(1).rise() > 0.0D,
                        "the second step still writes its share of the rise"),
                () -> assertTrue(trace.get(2).rise() > 0.0D,
                        "and so does the third"),
                () -> assertTrue(trace.get(0).climbing() && trace.get(1).climbing(),
                        "the climb is still owed rise across the ticks it is spread over"),
                // Which is the only figure that matters: the vehicle is standing on top of the block it
                // set out to climb. The rise WRITTEN is a little over a block, because commandedRise is a
                // servo and makes up each tick of gravity the hover lost — the same make-up that is why
                // the grade is predicted rather than measured.
                () -> assertEquals(GROUND_Y + 1.0D, trace.get(2).rootY(), 1e-6D,
                        "the root ends the climb on the step's own top face"),
                () -> assertTrue(trace.get(3).rise() == 0.0D && !trace.get(3).offGround(),
                        "and it is supported there, so the step after writes nothing and reads grounded")
        );
    }

    @Test
    @DisplayName("and it writes no velocity, even with a launch configured, because it never left anything")
    void aMultiTickClimbLaunchesNothing() {
        // Driven with the launch live, so the assertion is about the climb rather than about a key being
        // zero. A vehicle climbing a step has not left a ramp: there is ground ahead of it and under it.
        final List<Step> trace = climbIntoAStep(1F, 1F, 3.0D, 6);

        for (final Step step : trace) {
            assertEquals(0.0D, step.launch(), () -> "step " + step.tick() + " launched "
                    + step.launch() + " while climbing a step it had not reached");
        }
    }

    @Test
    @DisplayName("and a climb still cannot arm in mid-air, which is what makes the third term safe")
    void aClimbCannotArmWhileTheRootIsOffTheGround() {
        // The hazard a term that suppresses the airborne verdict invites: if a climb could arm mid-fall,
        // suppressing the verdict would hand it back the up-to-stepHeight-a-step servo shove the cancel
        // was written to delete, through a vehicle falling past a higher column.
        //
        // It cannot, and that is a proof rather than a guard. The suppressing term requires
        // TerrainAttitude#isClimbing(), which is climbRemainingBlocks > 0, and the arming block inside
        // TerrainSolver.climb is reached only when that is zero — so inside the arming block the airborne
        // verdict is the platform's flag and nothing else, and the airborne branch has already returned.
        // Asserted rather than merely argued, because the equivalence is what a future term could break.
        final VehicleProfile profile = VehicleProfile.builder(VehicleFixtures.LAUNCH_VEHICLE_BOUNDS)
                .forwardSpeed(1F)
                .reverseSpeed(0.5F)
                .acceleration(1F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .kind(VehicleKind.GROUND)
                .terrain(VehicleFixtures.launching(0F, 0F, 1F, 4, 0F, 1F))
                .build();
        final TerrainSample higherColumnAhead = new TerrainSample();
        // Falling past a wall whose top is within the step height: supported below, higher ahead, exactly
        // the reading that arms a climb on the ground.
        higherColumnAhead.set(70.0D, 69.5D, true, 70.5D);

        final VehicleStepper.Plan falling = VehicleStepper.plan(new VehicleState(1F, 0F, 0F),
                RiderIntent.ofBits(RiderIntent.FORWARD_BIT), profile, VehicleFixtures.launchSettings(),
                VehicleStepper.NANOS_PER_TICK, TerrainAttitude.LEVEL, higherColumnAhead, true, 0F, true);
        final VehicleStepper.Plan standing = VehicleStepper.plan(new VehicleState(1F, 0F, 0F),
                RiderIntent.ofBits(RiderIntent.FORWARD_BIT), profile, VehicleFixtures.launchSettings(),
                VehicleStepper.NANOS_PER_TICK, TerrainAttitude.LEVEL, higherColumnAhead, true, 0F, false);

        assertAll(
                () -> assertFalse(falling.terrain().next().isClimbing(),
                        "a vehicle in the air arms nothing, however climbable the column beside it"),
                () -> assertEquals(0.0D, falling.move().deltaY(),
                        "and writes no rise, which is what the shove would have been"),
                () -> assertTrue(standing.move().deltaY() > 0.0D,
                        "while the identical reading from the ground does climb it")
        );
    }

    @Test
    @DisplayName("the shipped sled's unboosted speed is inside the regime, so this is not a corner")
    void theSledsOwnCruiseIsAMultiTickClimb() {
        // 0.42 blocks a tick with three quarters of a block of clearance is 1.79 ticks of climb, which is
        // the common case for a vehicle that is not flat out.
        //
        // What the cancel cost here is the whole of climbDurationTicks rather than the climb itself: the
        // vehicle stalls against the face and then snaps up the block in one tick once its clearance has
        // closed to zero, because a zero clearance clamps the duration to one. So the measured symptom is
        // not "it cannot climb" but "the smooth rise arrivesWithinTheClimb exists to produce is replaced
        // by a stall and a jerk" — plus one spurious launch per kerb for any vehicle that has a launch
        // configured, which is the half a rider sees.
        final List<Step> trace = climbIntoAStep(0F, 0.42F, 0.75D, 12);

        boolean everOffGround = false;
        for (final Step step : trace) {
            everOffGround |= step.offGround();
        }
        final boolean lifted = everOffGround;

        assertAll(
                () -> assertTrue(lifted, "the climb does lift the root off its own ground"),
                () -> assertTrue(trace.get(0).rise() > 0.0D && trace.get(1).rise() > 0.0D,
                        "both ticks of a two-tick climb write their share"),
                () -> assertEquals(GROUND_Y + 1.0D, trace.get(1).rootY(), 1e-6D,
                        "and the block is climbed on the tick the duration says, not later"),
                () -> assertEquals(1, (int) trace.stream().filter(Step::climbing).count(),
                        "one attitude owes rise, because the second tick finishes the climb")
        );
    }
}
