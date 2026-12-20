package pandastic.studio.models.internal.vehicle;

import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.MoveKind;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Flight over however many ticks a manoeuvre takes, which is the only scale three of its claims exist at.
 *
 * <h2>Why these four and not more per-step assertions</h2>
 * {@code MotorResponse}'s notes record that the four per-step motor suites could not see either of the two
 * defects that shipped, because both were about how long a regime lasts rather than about what its rate is.
 * Flight has that shape in exactly these places:
 *
 * <ol>
 *   <li><strong>A loop</strong> is a pitch trace through the seam at ±180°. One step either side of it
 *       looks correct whichever way the wrap is wrong, and the failure is a nose that jumps a third of a
 *       turn — which is visible only as a <em>sequence</em>.</li>
 *   <li><strong>A dive and a climb</strong> differ by an integral of the coupling over the ticks the
 *       manoeuvre lasted. Per step the term is a sine times a coefficient, which
 *       {@link FlightSolverTest} already pins; what nobody can see from one step is whether it accumulates
 *       into the thing it is for.</li>
 *   <li><strong>A stall</strong> is a regime whose whole interest is how it is left. Its rates are one
 *       multiply each; whether a dive recovers from one is twenty ticks of them composing with the
 *       airspeed they are gated on.</li>
 *   <li><strong>The steepest legal dive</strong> is the {@code LaunchCeilingDriveTest} shape: the question
 *       is not what one step displaces but whether <em>every</em> step of the largest manoeuvre the file
 *       admits stays inside the local-step threshold, because the step that does not is a relocation —
 *       which drops the vertical outright and would stop a dive dead.</li>
 * </ol>
 */
class FlightDriveTest {

    /** The power setting a flying aeroplane is held at throughout, which is the top of the lever. */
    private static final float FULL_THROTTLE = 1F;

    @Test
    void aFullLoopsPitchTraceIsMonotonicAndContinuousThroughTheSeam() {
        final FlightDrivingSimulator flight = FlightDrivingSimulator.aircraft();
        flight.throttle(FULL_THROTTLE);
        // Ninety ticks of held elevator at four degrees a tick is 360: exactly one loop, which crosses the
        // seam once. Flown nose-down so the trace climbs through +180 rather than falling through -180,
        // because that is the crossing a naive wrap gets wrong.
        flight.run(90, FlightDrivingSimulator.NOSE_DOWN);

        final float expected = 90F * FlightFixtures.PITCH_RATE;
        assertAll(
                // Monotone: every step moved the nose the same way, so the seam-corrected total is the whole
                // rotation rather than a figure that cancelled against itself.
                () -> assertEquals(expected, flight.totalPitchTravelled(), 0.05F),
                // Continuous: no step moved the nose further than its own rate, which is what a seam
                // crossing read naively would break — 179 to -177 is four degrees and not 356.
                () -> assertEquals(FlightFixtures.PITCH_RATE, flight.largestPitchStep(), 1.0e-3F),
                // And the published angle stayed inside the interval the wire can carry, on every step.
                () -> assertTrue(flight.trace().stream().allMatch(taken ->
                                Math.abs(taken.pitchDegrees()) <= FlightSolver.HALF_TURN_DEGREES),
                        "an attitude travels as one byte, so an unwrapped angle is unrepresentable"),
                // The loop really crossed the seam rather than stopping short of it: the sign flipped.
                () -> assertTrue(flight.trace().stream().anyMatch(taken -> taken.pitchDegrees() < 0F)
                                && flight.trace().stream().anyMatch(taken -> taken.pitchDegrees() > 0F),
                        "the trace has to visit both sides or the wrap was never exercised")
        );
    }

    @Test
    void aRollTraceIsContinuousThroughTheSeamToo() {
        // The second axis, because the two are integrated by different expressions at different rates and
        // a wrap applied to one is not a wrap applied to the other.
        final FlightDrivingSimulator flight = FlightDrivingSimulator.aircraft();
        flight.throttle(FULL_THROTTLE);
        flight.run(60, FlightDrivingSimulator.ROLL_RIGHT);
        assertAll(
                () -> assertTrue(flight.trace().stream().allMatch(taken ->
                        Math.abs(taken.bankDegrees()) <= FlightSolver.HALF_TURN_DEGREES)),
                () -> assertTrue(flight.trace().stream().anyMatch(taken -> taken.bankDegrees() < 0F),
                        "60 ticks at 6 degrees is 360, so the roll crossed the seam")
        );
    }

    @Test
    void aDiveLeavesFasterThanAClimbOverTheSameNumberOfTicks() {
        // The requirement the coupling exists for, measured as a difference rather than as a rate: a dive
        // buys speed and a climb costs it, and the figure that matters is what they are worth over the
        // ticks a manoeuvre takes.
        final FlightDrivingSimulator dive = FlightDrivingSimulator.aircraft();
        dive.throttle(FULL_THROTTLE);
        // Thirty ticks: fifteen to pitch over to sixty degrees and fifteen holding it there, which is a
        // dive rather than a pitch change.
        dive.run(15, FlightDrivingSimulator.NOSE_DOWN);
        dive.run(15, FlightDrivingSimulator.CENTRED);

        final FlightDrivingSimulator climb = FlightDrivingSimulator.aircraft();
        climb.throttle(FULL_THROTTLE);
        climb.run(15, FlightDrivingSimulator.NOSE_UP);
        climb.run(15, FlightDrivingSimulator.CENTRED);

        assertAll(
                () -> assertTrue(dive.latest().airspeed() > climb.latest().airspeed(),
                        "dive " + dive.latest().airspeed() + " vs climb " + climb.latest().airspeed()),
                // And they really went the two ways: the one that noses down loses altitude and the one
                // that noses up gains it, which is the sign convention the whole projection rests on.
                () -> assertTrue(dive.latest().altitude() < 0.0D,
                        "the dive descended: " + dive.latest().altitude()),
                () -> assertTrue(climb.latest().altitude() > 0.0D,
                        "the climb ascended: " + climb.latest().altitude()),
                // The dive is at the rail, so what the comparison measures is the climb paying for its
                // altitude rather than the dive being credited twice.
                () -> assertEquals(FlightFixtures.TOP_SPEED, dive.latest().airspeed(), 1.0e-5F)
        );
    }

    @Test
    void aStallAtAltitudeIsRecoveredByDiving() {
        final FlightDrivingSimulator flight = FlightDrivingSimulator.aircraft();
        // Throttle closed and the stick centred: the airspeed decays to nothing and the aeroplane stops
        // flying, which is a regime no single step can establish.
        flight.throttle(0F);
        flight.run(10, FlightDrivingSimulator.CENTRED);
        final FlightDrivingSimulator.Sample stalled = flight.latest();

        // Then the throttle forward and the nose held down, which is the recovery a pilot is taught.
        flight.throttle(FULL_THROTTLE);
        flight.run(20, FlightDrivingSimulator.NOSE_DOWN);
        final FlightDrivingSimulator.Sample recovered = flight.latest();

        assertAll(
                () -> assertTrue(stalled.airspeed() < FlightFixtures.STALL_SPEED,
                        "the aeroplane really stalled: " + stalled.airspeed()),
                () -> assertEquals(FlightFixtures.STALL_SINK, stalled.sink(), 1.0e-5F,
                        "and was sinking at the configured figure"),
                () -> assertTrue(recovered.airspeed() > FlightFixtures.STALL_SPEED,
                        "and flew again: " + recovered.airspeed()),
                () -> assertEquals(0F, recovered.sink(),
                        "with the sink blended back out, which is why recovery has a duration"),
                // The nose came back under control rather than staying at the stall's drop: the pilot holds
                // it down to recover and then the stall is over, so the drop stops being applied.
                () -> assertTrue(flight.state().forwardSpeedBlocksPerTick() > stalled.airspeed())
        );
    }

    @Test
    void everyStepOfTheSteepestLegalDiveIsWrittenInPlace() {
        // The LaunchCeilingDriveTest shape. A step that exceeds the local-step threshold is a relocation,
        // and a relocation drops the vertical outright — so an aeroplane whose dive crossed it would stop
        // descending at exactly the moment it was descending fastest, with every coefficient correct.
        //
        // The steepest legal dive is a vertical one at the profile's own rail, which is also where the
        // stall sink is at its largest if one is still blending out. Both are inside this fixture's
        // two-block threshold by construction; the point of driving it is that the arithmetic the harness
        // exercises is the real VehicleStepper.plan rather than a restatement of it.
        final FlightDrivingSimulator flight = FlightDrivingSimulator.aircraft();
        flight.throttle(FULL_THROTTLE);
        // Pitch to ninety degrees — straight down — and hold it there for a while at the rail.
        flight.run(23, FlightDrivingSimulator.NOSE_DOWN);
        flight.run(40, FlightDrivingSimulator.CENTRED);
        assertAll(
                () -> assertTrue(flight.everyStepWasLocal(),
                        "some step was not written in place: " + flight.trace().stream()
                                .filter(taken -> taken.kind() != MoveKind.LOCAL)
                                .map(taken -> taken.tick() + ":" + taken.kind())
                                .toList()),
                () -> assertTrue(flight.latest().altitude() < -20.0D,
                        "and it really dived: " + flight.latest().altitude())
        );
    }

    @Test
    void anAeroplaneOnTheRunwayNeverDigsInHoweverFarTheNoseIsPushedDown() {
        // The grounded floor over a run rather than over one step, because what it has to be is STABLE: a
        // taxiing aeroplane must not accumulate a downward displacement, and it must not accumulate one
        // from a nose the pilot is now allowed to move either. Twenty ticks of held NOSE_DOWN at full
        // throttle is the hardest version of that — the pitch is driven a long way past level and every
        // step's own vertical still has to come out non-negative.
        final FlightDrivingSimulator flight = FlightDrivingSimulator.aircraft();
        flight.throttle(FULL_THROTTLE);
        flight.onGround(true);
        flight.run(20, FlightDrivingSimulator.NOSE_DOWN);
        assertAll(
                () -> assertTrue(flight.latest().pitchDegrees() > 0F,
                        "the elevator works on the runway; rotating is how an aeroplane takes off"),
                () -> assertEquals(0F, flight.latest().bankDegrees(),
                        "the aileron is still the nosewheel, so the bank settles to level"),
                () -> assertTrue(flight.trace().stream().allMatch(taken -> taken.climbStep() >= 0.0D),
                        "no step drove the aeroplane into the floor"),
                () -> assertEquals(0.0D, flight.latest().altitude(), 1.0e-9D),
                // And it taxied, which is what makes the assertions above about a moving aeroplane rather
                // than about a parked one.
                () -> assertTrue(flight.latest().travelled() > 1.0D)
        );
    }

    @Test
    void anAeroplaneRotatesOnTheRunwayAndTheGroundRunLeavesTheGround() {
        // THE TAKE-OFF, driven through the real VehicleStepper.plan, which is the manoeuvre that was
        // impossible for the whole of this layer's first release: the runway branch pinned the nose at level,
        // so the commanded vertical was -f*sin(0) = 0 at every airspeed and a grounded aircraft could
        // accelerate, brake and taxi for ever without climbing a block.
        //
        // The support flag is held TRUE for the whole run on purpose. In the world it would go false on the
        // first step that lifted the root clear, and this asserts the half that has to come first: a
        // GROUNDED step, with the floor in force, produces a positive climb once the nose is up and there is
        // airspeed behind it.
        final FlightDrivingSimulator flight = FlightDrivingSimulator.aircraft();
        flight.throttle(FULL_THROTTLE);
        flight.onGround(true);
        // Accelerate along the runway with the stick centred, then rotate.
        flight.run(20, FlightDrivingSimulator.CENTRED);
        final double beforeRotation = flight.latest().altitude();
        flight.run(20, FlightDrivingSimulator.NOSE_UP);
        assertAll(
                () -> assertEquals(0.0D, beforeRotation, 1.0e-9D,
                        "the take-off run itself is level: a centred elevator holds the nose at zero"),
                () -> assertTrue(flight.latest().pitchDegrees() < 0F,
                        "nose up is negative in the server's own convention"),
                () -> assertTrue(flight.latest().altitude() > 1.0D,
                        "and the aeroplane left the ground: " + flight.latest().altitude()),
                () -> assertTrue(flight.everyStepWasLocal(),
                        "a take-off is written in place like everything else")
        );
    }
}
