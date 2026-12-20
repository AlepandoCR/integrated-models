package pandastic.studio.models.internal.vehicle;

import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.ControlScheme;
import pandastic.studio.models.api.vehicle.FlightResponse;
import pandastic.studio.models.api.vehicle.MotorResponse;
import pandastic.studio.models.api.vehicle.MoveKind;
import pandastic.studio.models.api.vehicle.RiderIntent;
import pandastic.studio.models.api.vehicle.TerrainResponse;
import pandastic.studio.models.api.vehicle.VehicleKind;
import pandastic.studio.models.api.vehicle.VehicleProfile;
import pandastic.studio.models.api.vehicle.VehicleState;
import pandastic.studio.models.api.vehicle.VehicleSteering;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * One flight step at a time: every rate against the key that produced it, the stall boundary, the grounded
 * floor, the wrap at the seam, and the bit-for-bit identity a profile that does not fly keeps.
 *
 * <h2>What this file can and cannot see</h2>
 * Each assertion here pins one term against one configured figure, which is exactly what the four motor
 * per-step suites do — and {@code MotorResponse}'s own notes record that not one of them could see either
 * of the two defects that shipped, because both were about how long a regime lasts rather than about what
 * its rate is. The same bound applies here: a pitch trace through a loop, a dive that buys speed over
 * twenty ticks and a stall recovered by diving are integrals, and they are {@link FlightDriveTest}'s.
 *
 * <h2>Blends of exactly one throughout</h2>
 * A blend of one snaps, which is the only setting under which the angle a step produces <em>is</em> the
 * angle the rates and the sticks describe. Every other blend makes an assertion about a rate also an
 * assertion about a blend, which is {@code VehicleFixtures.snapping}'s own argument.
 */
class FlightSolverTest {

    /** The rest threshold the stepper is given, which is also the sink's snap floor. */
    private static final float REST = 0.05F;

    private static VehicleState level(float speed) {
        return new VehicleState(speed, 0F, 0F);
    }

    private static VehicleSteering stick(int bits) {
        return VehicleSteering.of(RiderIntent.ofBits(bits), ControlScheme.FLIGHT);
    }

    private static FlightSolver.Flight fly(
            VehicleProfile profile,
            VehicleState state,
            VehicleSteering steering,
            TerrainAttitude attitude,
            float ticks,
            float throttle,
            boolean offGround
    ) {
        return FlightSolver.fly(state, steering, profile, attitude, ticks, throttle, offGround, REST);
    }

    @Test
    void theElevatorMovesTheNoseAtItsOwnRateAndNothingElses() {
        final VehicleProfile aircraft = FlightFixtures.aircraft();
        final FlightSolver.Flight down = fly(aircraft, level(1F), stick(RiderIntent.FORWARD_BIT),
                TerrainAttitude.LEVEL, 1F, 1F, true);
        final FlightSolver.Flight up = fly(aircraft, level(1F), stick(RiderIntent.BACKWARD_BIT),
                TerrainAttitude.LEVEL, 1F, 1F, true);
        assertAll(
                // Forward is forward: W pitches the nose DOWN, and positive is nose down in the sign the
                // server measures pitch in, so the uninverted stick needs no negation at all.
                () -> assertEquals(FlightFixtures.PITCH_RATE, down.motion().pitchDegrees()),
                () -> assertEquals(-FlightFixtures.PITCH_RATE, up.motion().pitchDegrees()),
                () -> assertEquals(0F, down.motion().bankDegrees(),
                        "and the elevator touches no other axis")
        );
    }

    @Test
    void theInvertedStickIsOneFlagAndNotASignedRate() {
        final FlightSolver.Flight down = fly(FlightFixtures.invertedAircraft(), level(1F),
                stick(RiderIntent.FORWARD_BIT), TerrainAttitude.LEVEL, 1F, 1F, true);
        assertEquals(-FlightFixtures.PITCH_RATE, down.motion().pitchDegrees(),
                "pulling back raises the nose, which is the sim convention and the other value of the flag");
    }

    @Test
    void theAileronRollsAtItsOwnRateIntoTheTurn() {
        final VehicleProfile aircraft = FlightFixtures.aircraft();
        final FlightSolver.Flight right = fly(aircraft, level(1F), stick(RiderIntent.RIGHT_BIT),
                TerrainAttitude.LEVEL, 1F, 1F, true);
        assertAll(
                // Positive is the model's right side down, the sign TerrainSolver.bankTarget uses, so a
                // right-hand stick passes straight through — which is what makes the coordinated turn below
                // yaw the way the pilot is rolling.
                () -> assertEquals(FlightFixtures.ROLL_RATE, right.motion().bankDegrees()),
                () -> assertEquals(0F, right.motion().pitchDegrees())
        );
    }

    @Test
    void theRollReturnsToLevelOnlyWhileTheStickIsCentred() {
        final VehicleProfile aircraft = FlightFixtures.aircraft();
        final TerrainAttitude banked = new TerrainAttitude(20F, 0F, 0F, 0F);
        final FlightSolver.Flight released = fly(aircraft, level(1F), stick(0),
                banked, 1F, 1F, true);
        final FlightSolver.Flight held = fly(aircraft, level(1F), stick(RiderIntent.RIGHT_BIT),
                banked, 1F, 1F, true);
        assertAll(
                // A snapping return, so the published angle IS the target.
                () -> assertEquals(0F, released.motion().bankDegrees()),
                // And the return does not fight the stick: a term quietly subtracting from another term is
                // the shape this project refuses, so an airframe rolls at exactly the rate its file states.
                () -> assertEquals(20F + FlightFixtures.ROLL_RATE, held.motion().bankDegrees())
        );
    }

    @Test
    void theCoordinatedTurnFollowsTheRollThisStepProduced() {
        final FlightSolver.Flight right = fly(FlightFixtures.aircraft(), level(1F),
                stick(RiderIntent.RIGHT_BIT), TerrainAttitude.LEVEL, 1F, 1F, true);
        final float expected = FlightFixtures.YAW_FOLLOWS_BANK
                * (float) Math.sin(Math.toRadians((double) FlightFixtures.ROLL_RATE));
        assertAll(
                () -> assertEquals(expected, right.move().yawDegrees(), 1.0e-6F),
                // Level, the term is exactly zero by arithmetic rather than by a threshold.
                () -> assertEquals(0F, fly(FlightFixtures.aircraft(), level(1F), stick(0),
                        TerrainAttitude.LEVEL, 1F, 1F, true).move().yawDegrees())
        );
    }

    @Test
    void theMotionIsAProjectionSoTheStepsMagnitudeIsTheAirspeed() {
        // The whole reason no cross-file product moved: a flying step displaces the airspeed, split by the
        // attitude, rather than the airspeed plus something vertical.
        final VehicleProfile aircraft = FlightFixtures.aircraft();
        final TerrainAttitude diving = new TerrainAttitude(0F, 30F, 0F, 0F);
        final FlightSolver.Flight dive = fly(aircraft, level(1F), stick(0), diving, 1F, 1F, true);
        final double speed = dive.move().next().forwardSpeedBlocksPerTick();
        final double magnitude = Math.sqrt(
                dive.move().deltaX() * dive.move().deltaX()
                        + dive.move().deltaY() * dive.move().deltaY()
                        + dive.move().deltaZ() * dive.move().deltaZ());
        assertAll(
                // A tolerance rather than an equality, and only because the horizontal component is
                // narrowed to a float on the way out: the claim is "the projection adds no magnitude",
                // which a single-precision rounding of a cosine cannot falsify and cannot hide.
                () -> assertEquals(speed, magnitude, 1.0e-6D),
                // Nose down is a descent: negative pitch is nose up in the server's convention, so the
                // minus inside the solver is what makes the sign come out this way round.
                () -> assertTrue(dive.move().deltaY() < 0.0D)
        );
    }

    @Test
    void aNoseUpAttitudeClimbs() {
        final TerrainAttitude climbing = new TerrainAttitude(0F, -30F, 0F, 0F);
        final FlightSolver.Flight climb =
                fly(FlightFixtures.aircraft(), level(1F), stick(0), climbing, 1F, 1F, true);
        assertTrue(climb.move().deltaY() > 0.0D);
    }

    @Test
    void theDiveCouplingIsScaledByTheSineOfTheAttitudeItWasHeldAt() {
        // Against the INCOMING pitch, which is the cycle break: the pitch below is integrated from the
        // stick, so coupling to this step's own would make the two mutually recursive.
        final VehicleProfile aircraft = FlightFixtures.aircraft();
        final TerrainAttitude diving = new TerrainAttitude(0F, 90F, 0F, 0F);
        final float coasting = fly(aircraft, level(0.5F), stick(0), TerrainAttitude.LEVEL, 1F, 0F, true)
                .move().next().forwardSpeedBlocksPerTick();
        final float dived = fly(aircraft, level(0.5F), stick(0), diving, 1F, 0F, true)
                .move().next().forwardSpeedBlocksPerTick();
        assertAll(
                () -> assertEquals(FlightFixtures.COUPLING, dived - coasting, 1.0e-6F,
                        "a vertical dive buys the whole coefficient, sin(90) being one"),
                // And a level attitude buys exactly nothing, by arithmetic.
                () -> assertEquals(coasting,
                        fly(aircraft, level(0.5F), stick(0), TerrainAttitude.LEVEL, 1F, 0F, true)
                                .move().next().forwardSpeedBlocksPerTick())
        );
    }

    @Test
    void theThrottleIsTheCommandedHeatAndTheTargetIsLinearInIt() {
        final VehicleProfile aircraft = FlightFixtures.aircraft();
        // A snapping manual blend, so this step's heat IS the demand and the target is immediate.
        final FlightSolver.Flight full = fly(aircraft, level(0F), stick(0),
                TerrainAttitude.LEVEL, 1F, 1F, true);
        final FlightSolver.Flight half = fly(aircraft, level(0F), stick(0),
                TerrainAttitude.LEVEL, 1F, 0.5F, true);
        assertAll(
                () -> assertEquals(1F, full.move().next().heat()),
                () -> assertEquals(0.5F, half.move().next().heat()),
                // The acceleration is the profile's, so one tick from a standstill gets one tick of it.
                () -> assertEquals(FlightFixtures.ACCELERATION,
                        full.move().next().forwardSpeedBlocksPerTick(), 1.0e-6F),
                () -> assertEquals(FlightFixtures.ACCELERATION,
                        half.move().next().forwardSpeedBlocksPerTick(), 1.0e-6F,
                        "the rate is the same; what differs is the target it is approaching")
        );
    }

    @Test
    void aClosedThrottleDecaysTheAirspeedAtTheBrakingRateAndNotAtTheFriction() {
        // The whole of the drag model, and the one place frictionPerTick's absence is visible: the fixture
        // sets a friction of a half, which would halve this figure if it were reachable.
        final FlightSolver.Flight coast = fly(FlightFixtures.aircraft(), level(1F), stick(0),
                TerrainAttitude.LEVEL, 1F, 0F, true);
        assertEquals(1F - FlightFixtures.BRAKING, coast.move().next().forwardSpeedBlocksPerTick(),
                1.0e-6F);
    }

    @Test
    void anAircraftWithAirspeedIsNotStalledAndNoStallTermApplies() {
        // The exact boundary is pinned on FlightResponse#isStalled, which is the one place it is decided;
        // what this asserts is that the four stall terms are absent when it answers false — that nothing in
        // the solver applies a nose drop, a sink or a reduced elevator to an aeroplane that is flying.
        final VehicleProfile aircraft = FlightFixtures.aircraft();
        final FlightSolver.Flight flying = fly(aircraft, level(0.5F), stick(0),
                TerrainAttitude.LEVEL, 1F, 1F, true);
        assertAll(
                () -> assertTrue(flying.move().next().forwardSpeedBlocksPerTick()
                        > FlightFixtures.STALL_SPEED),
                () -> assertEquals(0F, flying.motion().next().stallSinkBlocksPerTick()),
                () -> assertEquals(0F, flying.motion().pitchDegrees())
        );
    }

    @Test
    void aStallDropsTheNoseAndSinks() {
        // The throttle closed and the airspeed already below the boundary, so this step is a stall. The
        // nose blends toward the configured drop at the profile's own angle blend and the sink toward the
        // configured figure at its own, both of which this fixture snaps — so each published figure is the
        // key that produced it.
        final FlightSolver.Flight stalled = fly(FlightFixtures.aircraft(), level(0.02F), stick(0),
                TerrainAttitude.LEVEL, 1F, 0F, true);
        assertAll(
                () -> assertEquals(FlightFixtures.NOSE_DROP, stalled.motion().pitchDegrees()),
                () -> assertEquals(FlightFixtures.STALL_SINK,
                        stalled.motion().next().stallSinkBlocksPerTick())
        );
    }

    @Test
    void aStalledElevatorKeepsExactlyItsConfiguredShareOfTheRate() {
        // On the settling fixture rather than the snapping one, and that is the point of its existing: with
        // an angle blend of one the published pitch IS the nose drop, so the elevator's own contribution is
        // erased and the authority would be invisible. At a blend of a half both terms survive.
        //
        // Pulling back moves the nose by -(PITCH_RATE x AUTHORITY) before the drop blends it, so the
        // difference between holding up and letting go is that figure times the blend's retained share:
        // 4 x 0.5 x 0.5 = exactly 1 degree, and exact in binary.
        final VehicleProfile aircraft = FlightFixtures.settlingNoseAircraft();
        final float released = fly(aircraft, level(0.02F), stick(0),
                TerrainAttitude.LEVEL, 1F, 0F, true).motion().pitchDegrees();
        final float heldUp = fly(aircraft, level(0.02F), stick(RiderIntent.BACKWARD_BIT),
                TerrainAttitude.LEVEL, 1F, 0F, true).motion().pitchDegrees();
        assertAll(
                () -> assertEquals(FlightFixtures.PITCH_RATE * FlightFixtures.STALL_AUTHORITY * 0.5F,
                        released - heldUp, 1.0e-6F),
                // And the drop is applied AFTER the stick rather than instead of it, so a pilot fighting a
                // stall still moves the nose at the authority they have left.
                () -> assertTrue(heldUp < released),
                // Unstalled, the same stick on the same airframe gets the whole rate, so the figure above
                // really is the authority rather than the blend on its own.
                () -> assertEquals(FlightFixtures.PITCH_RATE,
                        -fly(aircraft, level(0.5F), stick(RiderIntent.BACKWARD_BIT),
                                TerrainAttitude.LEVEL, 1F, 1F, true).motion().pitchDegrees(),
                        1.0e-6F)
        );
    }

    @Test
    void theSinkIsAddedToTheProjectionAndSnapsBelowTheRestThreshold() {
        final VehicleProfile aircraft = FlightFixtures.aircraft();
        final TerrainAttitude sinking = new TerrainAttitude(0F, 0F, 0F, 0F,
                TerrainAttitude.NO_TARGET, 0F, 0F, 0F, FlightFixtures.STALL_SINK);
        // Flying again, so the sink blends toward nothing — and the fixture's blend snaps, so it arrives at
        // exactly zero rather than at the geometric tail that would cost a position write for ever.
        final FlightSolver.Flight recovered = fly(aircraft, level(1F), stick(0), sinking, 1F, 1F, true);
        assertAll(
                () -> assertEquals(0F, recovered.motion().next().stallSinkBlocksPerTick()),
                // And while it is in force it is the one additive term: a level stalled aircraft travels
                // its airspeed across the ground and sinks beside it.
                () -> assertEquals(-(double) FlightFixtures.STALL_SINK,
                        fly(aircraft, level(0.02F), stick(0), TerrainAttitude.LEVEL, 1F, 0F, true)
                                .move().deltaY(), 1.0e-9D)
        );
    }

    @Test
    void onTheGroundTheAileronIsTheNosewheelAndTheBankSettlesToLevel() {
        final VehicleProfile aircraft = FlightFixtures.aircraft();
        final TerrainAttitude askew = new TerrainAttitude(20F, 20F, 0F, 0F);
        final FlightSolver.Flight taxiing = fly(aircraft, level(0.2F),
                stick(RiderIntent.RIGHT_BIT), askew, 1F, 1F, false);
        assertAll(
                // The aileron has nothing to move while the gear is down, so the bank settles at the
                // model's own rate — which the fixture snaps. Leaving the roll out of that leaves an
                // aeroplane parked at twenty degrees of bank.
                () -> assertEquals(0F, taxiing.motion().bankDegrees()),
                // The nosewheel steers at the profile's own ground turn rate, through the same method
                // VehicleSolver integrates a car's heading with.
                () -> assertEquals(aircraft.turnRateDegreesPerTick(
                                taxiing.move().next().forwardSpeedBlocksPerTick(), false),
                        taxiing.move().yawDegrees(), 1.0e-6F),
                () -> assertTrue(taxiing.move().deltaY() >= 0.0D,
                        "an aeroplane on the ground must not be driven into the floor")
        );
    }

    @Test
    void onTheGroundTheElevatorStillWorksBecauseRotatingIsHowAnAeroplaneTakesOff() {
        // THE REGRESSION THIS FILE EXISTS TO HOLD. Both angles used to settle to level on a supported step,
        // which is right for the aileron and wrong for the elevator: with the nose pinned at zero the
        // commanded vertical is -f*sin(0) = 0 at every airspeed, so a grounded aircraft accelerates, brakes,
        // taxis and CANNOT CLIMB. On a server where the support flag was being substituted for a weightless
        // root that was every step of an aircraft's life, and it read as "only roll and pitch are broken"
        // with every coefficient in every file correct.
        final VehicleProfile aircraft = FlightFixtures.aircraft();
        final FlightSolver.Flight rotating = fly(aircraft, level(0.5F),
                stick(RiderIntent.BACKWARD_BIT), TerrainAttitude.LEVEL, 1F, 1F, false);
        assertAll(
                // The full rate, because a grounded aircraft is not a stalled one however slow it is, and
                // nose UP because the uninverted stick's backward key raises it.
                () -> assertEquals(-FlightFixtures.PITCH_RATE, rotating.motion().pitchDegrees(), 1.0e-6F),
                // And the whole point: a nose-up attitude with airspeed behind it leaves the ground. The
                // floor at zero is what keeps the nose-DOWN case from driving into it, which is the next
                // assertion rather than this one.
                () -> assertTrue(rotating.move().deltaY() > 0.0D,
                        "a rotated aeroplane with airspeed must climb: " + rotating.move().deltaY()),
                () -> assertTrue(fly(aircraft, level(0.5F), stick(RiderIntent.FORWARD_BIT),
                                TerrainAttitude.LEVEL, 1F, 1F, false).move().deltaY() == 0.0D,
                        "and a nose-down one on the ground must not be driven into the floor")
        );
    }

    @Test
    void onTheGroundTheNoseReturnsToLevelOnlyWhileTheElevatorIsCentred() {
        // The same gate #bank has, for its reason: a return that ran while the stick was held would fight
        // it and the nose would rotate at less than the rate the airframe's own file states.
        final VehicleProfile aircraft = FlightFixtures.aircraft();
        final TerrainAttitude noseUp = new TerrainAttitude(0F, -20F, 0F, 0F);
        assertAll(
                () -> assertEquals(0F, fly(aircraft, level(0.5F), stick(0), noseUp, 1F, 1F, false)
                        .motion().pitchDegrees(), "a centred elevator settles at the model's own rate"),
                () -> assertEquals(-20F - FlightFixtures.PITCH_RATE,
                        fly(aircraft, level(0.5F), stick(RiderIntent.BACKWARD_BIT), noseUp, 1F, 1F, false)
                                .motion().pitchDegrees(), 1.0e-6F,
                        "a held elevator integrates from where the nose already was")
        );
    }

    @Test
    void aGroundedAircraftCannotStallHoweverSlowlyItIsTaxiing() {
        final FlightSolver.Flight stopped = fly(FlightFixtures.aircraft(), level(0F), stick(0),
                TerrainAttitude.LEVEL, 1F, 0F, false);
        assertAll(
                () -> assertEquals(0F, stopped.motion().next().stallSinkBlocksPerTick()),
                () -> assertEquals(0F, stopped.motion().pitchDegrees())
        );
    }

    @Test
    void bothAttitudesWrapAtTheSeamRatherThanGrowing() {
        final VehicleProfile aircraft = FlightFixtures.aircraft();
        // One tick short of the seam on each axis, so this step crosses it. The wrap is lossless because an
        // attitude travels as one byte and the client takes the shortest path between two of them; see
        // FlightSolver.HALF_TURN_DEGREES.
        final TerrainAttitude nearSeam = new TerrainAttitude(
                FlightSolver.HALF_TURN_DEGREES - 1F, FlightSolver.HALF_TURN_DEGREES - 1F, 0F, 0F);
        final FlightSolver.Flight over = fly(aircraft, level(1F),
                stick(RiderIntent.FORWARD_BIT | RiderIntent.RIGHT_BIT), nearSeam, 1F, 1F, true);
        assertAll(
                () -> assertTrue(over.motion().pitchDegrees() < 0F,
                        "179 + 4 is -177 and not 183: " + over.motion().pitchDegrees()),
                () -> assertTrue(over.motion().bankDegrees() < 0F,
                        "and the same on the other axis: " + over.motion().bankDegrees()),
                () -> assertTrue(over.motion().pitchDegrees() >= -FlightSolver.HALF_TURN_DEGREES),
                () -> assertTrue(over.motion().bankDegrees() >= -FlightSolver.HALF_TURN_DEGREES)
        );
    }

    @Test
    void aFlightStepHasNoRiseAndNoLaunchOnAnyStep() {
        // Structural rather than tuned: the vertical is in the move, where a client can interpolate across
        // it, and an aircraft does not launch off ramps. VehicleImpl's own launch call is gated on
        // hasLaunch(), so a non-zero figure here would write a velocity into the root every flying tick.
        final FlightSolver.Flight dive = fly(FlightFixtures.aircraft(), level(1F),
                stick(RiderIntent.FORWARD_BIT), new TerrainAttitude(0F, 60F, 0F, 0F), 1F, 1F, true);
        assertAll(
                () -> assertEquals(0.0D, dive.motion().rise()),
                () -> assertEquals(0.0D, dive.motion().launchSpeedBlocksPerTick()),
                () -> assertTrue(dive.move().deltaY() != 0.0D, "the vertical is in the move instead")
        );
    }

    @Test
    void noElapsedTimeChangesNothingAtAll() {
        final TerrainAttitude banked = new TerrainAttitude(20F, 10F, 0F, 0F);
        final FlightSolver.Flight nothing = fly(FlightFixtures.aircraft(), level(1F),
                stick(RiderIntent.FORWARD_BIT), banked, 0F, 1F, true);
        assertAll(
                () -> assertSame(banked, nothing.motion().next()),
                () -> assertTrue(nothing.move().isStationary()),
                () -> assertSame(nothing.move().next(), nothing.move().next())
        );
    }

    @Test
    void theTwoAttitudesAreStepSizeIndependent() {
        // The property every closed form in this project exists for, asserted on the two things that have
        // it exactly: both angles are a rate times the measured tick count, so four single-tick steps and
        // one four-tick step reach the same attitude and a control loop that missed three ticks produces an
        // aircraft that responded late rather than one somewhere else.
        //
        // The AIRSPEED is deliberately not in this assertion, and that is a stated limit rather than an
        // omission. The dive coupling reads the pitch the aircraft was holding, which a four-tick step sees
        // once and four single-tick steps see four different values of — so the two legitimately differ
        // while the aircraft is pitching, exactly as the drift gate and a brake across zero make the ground
        // solver's own independence hold only WITHIN a regime. MotorDrivingSimulator's class note makes the
        // same point about the motor.
        final VehicleProfile aircraft = FlightFixtures.aircraft();
        final VehicleSteering held = stick(RiderIntent.FORWARD_BIT | RiderIntent.RIGHT_BIT);
        TerrainAttitude attitude = TerrainAttitude.LEVEL;
        VehicleState state = level(0.5F);
        for (int tick = 0; tick < 4; tick++) {
            final FlightSolver.Flight step = fly(aircraft, state, held, attitude, 1F, 1F, true);
            attitude = step.motion().next();
            state = step.move().next();
        }
        final FlightSolver.Flight once =
                fly(aircraft, level(0.5F), held, TerrainAttitude.LEVEL, 4F, 1F, true);
        final TerrainAttitude stepwise = attitude;
        assertAll(
                () -> assertEquals(stepwise.pitchDegrees(), once.motion().pitchDegrees(), 1.0e-4F),
                () -> assertEquals(stepwise.bankDegrees(), once.motion().bankDegrees(), 1.0e-4F)
        );
    }

    @Test
    void aProfileCarryingTheIdentityResponseIsPlannedBitForBitAsItWasBeforeFlightExisted() {
        // The MotorBackCompatTest shape: the claim is not "close enough" but "no branch was taken". Two
        // profiles identical in every driving figure, one built through the pre-flight constructor and one
        // through the canonical form with FlightResponse.NONE, planned through the real stepper against the
        // same state, intent, settings and terrain — and compared as whole records.
        final VehicleProfile legacy = new VehicleProfile(1F, 0.5F, 0F, 0.25F, 0.5F, 0.5F, 10F, 2F, 1F,
                0F, 1F, ControlScheme.TURNING, VehicleKind.FLYER, TerrainResponse.NONE,
                MotorResponse.NONE);
        final VehicleProfile declared = new VehicleProfile(1F, 0.5F, 0F, 0.25F, 0.5F, 0.5F, 10F, 2F, 1F,
                0F, 1F, ControlScheme.TURNING, VehicleKind.FLYER, TerrainResponse.NONE,
                MotorResponse.NONE, FlightResponse.NONE);
        final VehicleSettings settings = VehicleFixtures.settings();
        final long nanos = VehicleStepper.NANOS_PER_TICK;
        final RiderIntent intent = RiderIntent.ofBits(
                RiderIntent.FORWARD_BIT | RiderIntent.RIGHT_BIT | RiderIntent.SPRINT_BIT);
        final VehicleStepper.Plan before = VehicleStepper.plan(level(0.5F), intent, legacy, settings,
                nanos, TerrainAttitude.LEVEL, new TerrainSample(), true, 0F, false, false);
        final VehicleStepper.Plan after = VehicleStepper.plan(level(0.5F), intent, declared, settings,
                nanos, TerrainAttitude.LEVEL, new TerrainSample(), true, 0F, false, false);
        assertAll(
                () -> assertEquals(before, after),
                () -> assertEquals(before.move(), after.move()),
                () -> assertEquals(before.terrain(), after.terrain()),
                () -> assertEquals(MoveKind.LOCAL, after.kind(),
                        "and the ground path really ran, rather than both being idle"),
                () -> assertTrue(after.move().deltaY() == 0.0D,
                        "a driven flyer writes no vertical, which is what it always did")
        );
    }
}
