package pandastic.studio.models.api.vehicle;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The airborne speed hold: one branch inside {@link VehicleSolver#advance}, driven through the solver
 * because that is the only way it can be reached and also the only way it is ever used.
 *
 * <h2>Why the central assertions are equalities and not tolerances</h2>
 * The owner's complaint was that <em>"la velocidad que se mantiene al caer es muy bajo % de la velocidad
 * a la que se iba"</em>, and the answer is <strong>100%</strong> — not "most of it". A tolerance would
 * pass for a future air-drag coefficient of 0.999, which is precisely the change this suite exists to
 * refuse. So every retention assertion is {@code assertEquals} on two floats with no epsilon, which is
 * {@code VehicleDriftTest}'s own construction applied to a different absent term: <em>it cannot be added
 * unnoticed</em>.
 *
 * <p>The negative being held is that no term exists. {@link VehicleProfile#frictionPerTick()},
 * {@link VehicleProfile#brakingBlocksPerTickSquared()}, both targets, the boost and the heat rails are
 * all unreachable while airborne, and the only way to pin that is to drive the same step with every key
 * combination a rider can hold and assert the speed did not move.
 */
class VehicleSolverAirborneTest {

    /** How close two floats have to be to count as the same answer, where a tolerance is honest. */
    private static final float EPSILON = 1.0E-5F;

    private static final RiderIntent THROTTLE = RiderIntent.ofBits(RiderIntent.FORWARD_BIT);

    private static final RiderIntent COASTING = RiderIntent.NONE;

    private static final RiderIntent BRAKE = RiderIntent.ofBits(RiderIntent.BACKWARD_BIT);

    private static final RiderIntent SPRINTING =
            RiderIntent.ofBits(RiderIntent.FORWARD_BIT | RiderIntent.SPRINT_BIT);

    private static final RiderIntent TURN_RIGHT =
            RiderIntent.ofBits(RiderIntent.FORWARD_BIT | RiderIntent.RIGHT_BIT);

    private static final RiderIntent DRIFT_RIGHT =
            RiderIntent.ofBits(RiderIntent.FORWARD_BIT | RiderIntent.RIGHT_BIT | RiderIntent.JUMP_BIT);

    /** Half the fixture car's top speed, which is above its drift gate and below every rail. */
    private static final VehicleState ROLLING = new VehicleState(0.5F, 0F, 0F);

    private static VehicleSteering steering(RiderIntent intent) {
        return VehicleSteering.of(intent, ControlScheme.TURNING);
    }

    private static VehicleSteering sliding(RiderIntent intent) {
        return VehicleSteering.of(intent, ControlScheme.STRAFING);
    }

    // ------------------------------------------------------------------ the hold itself

    @Test
    @DisplayName("every key a rider can hold leaves the forward speed bit-identical in the air")
    void theForwardSpeedIsCarriedWhateverTheRiderIsHolding() {
        final VehicleProfile car = VehicleFixtures.car();

        assertAll(
                () -> assertEquals(0.5F, airborne(ROLLING, THROTTLE, car, 1F)
                        .forwardSpeedBlocksPerTick(), "a held throttle adds nothing"),
                () -> assertEquals(0.5F, airborne(ROLLING, COASTING, car, 1F)
                        .forwardSpeedBlocksPerTick(), "and friction removes nothing"),
                () -> assertEquals(0.5F, airborne(ROLLING, BRAKE, car, 1F)
                        .forwardSpeedBlocksPerTick(), "the brake is not a brake in free air"),
                () -> assertEquals(0.5F, airborne(ROLLING, SPRINTING, car, 1F)
                        .forwardSpeedBlocksPerTick(), "nor is the boost an accelerator"),
                () -> assertEquals(0.5F, airborne(ROLLING, TURN_RIGHT, car, 1F)
                        .forwardSpeedBlocksPerTick(), "and steering costs nothing either")
        );
    }

    @Test
    @DisplayName("and it is independent of how long the step was")
    void theHoldIsExactAtEveryStepLength() {
        // Not a step-size-independence claim about an integrator but the absence of one: there is no
        // integrator on this path at all, so a four-tick step and four one-tick steps are the same
        // float because neither moved the value.
        final VehicleProfile car = VehicleFixtures.car();

        assertAll(
                () -> assertEquals(0.5F, airborne(ROLLING, COASTING, car, 1F)
                        .forwardSpeedBlocksPerTick()),
                () -> assertEquals(0.5F, airborne(ROLLING, COASTING, car, 2F)
                        .forwardSpeedBlocksPerTick()),
                () -> assertEquals(0.5F, airborne(ROLLING, COASTING, car, 4F)
                        .forwardSpeedBlocksPerTick()),
                () -> assertEquals(0.5F, airborne(ROLLING, THROTTLE, car, 4F)
                        .forwardSpeedBlocksPerTick())
        );
    }

    @Test
    @DisplayName("the strafe axis is held by the same branch")
    void theStrafeSpeedIsCarriedToo() {
        // The second axis is a separate line and could be forgotten, which would leave a hovercraft
        // sliding to a halt in mid-air while its forward speed was preserved.
        final VehicleProfile hovercraft = VehicleFixtures.hovercraft();
        final VehicleState drifting = new VehicleState(0.5F, 0.25F, 0F);

        assertAll(
                () -> assertEquals(0.25F, airborne(drifting, sliding(RiderIntent.NONE), hovercraft, 1F)
                        .strafeSpeedBlocksPerTick(), "no surface, no sideways friction"),
                () -> assertEquals(0.25F, airborne(drifting,
                        sliding(RiderIntent.ofBits(RiderIntent.RIGHT_BIT)), hovercraft, 1F)
                        .strafeSpeedBlocksPerTick(), "and no sideways acceleration"),
                () -> assertEquals(0.5F, airborne(drifting, sliding(RiderIntent.NONE), hovercraft, 1F)
                        .forwardSpeedBlocksPerTick())
        );
    }

    @Test
    @DisplayName("100% against the grounded step it replaces, which loses 50% a tick to friction")
    void theHoldIsMeasuredAgainstWhatTheGroundWouldHaveTaken() {
        // The owner's figure, as a ratio rather than as a value. The fixture car's friction is a half,
        // so a grounded coast over two ticks keeps a quarter of the speed and the airborne one keeps
        // all of it.
        final VehicleProfile car = VehicleFixtures.car();
        final float grounded = VehicleSolver.advance(ROLLING, steering(COASTING), car, 2F)
                .next().forwardSpeedBlocksPerTick();
        final float held = airborne(ROLLING, COASTING, car, 2F).forwardSpeedBlocksPerTick();

        assertAll(
                () -> assertEquals(0.125F, grounded, EPSILON, "a half per tick, twice"),
                () -> assertEquals(0.5F, held),
                () -> assertNotEquals(grounded, held, "the whole point of the parameter")
        );
    }

    // ------------------------------------------------------------------ what it does NOT change

    @Test
    @DisplayName("the heading still integrates, bit for bit as it does on the ground")
    void steeringIsUnaffected() {
        // Required by "para lograr saltos": a rider who cannot aim a jump has the controls taken away at
        // the moment they are most engaged. And bit for bit, because the rate is speed-scaled and the
        // speed the hold publishes is the incoming one.
        final VehicleProfile car = VehicleFixtures.car();
        final VehicleMove grounded = VehicleSolver.advance(ROLLING, steering(TURN_RIGHT), car, 1F);
        final VehicleMove flying =
                VehicleSolver.advance(ROLLING, steering(TURN_RIGHT), car, 1F, 0F, true);

        assertAll(
                () -> assertEquals(10F, flying.yawDegrees(), EPSILON),
                () -> assertEquals(grounded.yawDegrees(), flying.yawDegrees())
        );
    }

    @Test
    @DisplayName("the furnace is untouched: a held throttle still heats in the air")
    void theMotorStillRuns() {
        // The furnace is the drive train and not the ground, so it keeps working — which is also what
        // makes a jump cost the rider nothing they have to earn back.
        final VehicleProfile car = VehicleFixtures.furnaceCar();
        final VehicleState cold = new VehicleState(0.5F, 0F, 0F);
        final VehicleState grounded =
                VehicleSolver.advance(cold, steering(THROTTLE), car, 1F).next();
        final VehicleState flying =
                VehicleSolver.advance(cold, steering(THROTTLE), car, 1F, 0F, true).next();

        assertAll(
                () -> assertEquals(0.004F, flying.heat(), "the throttle rate, unmodified"),
                () -> assertEquals(grounded.heat(), flying.heat()),
                () -> assertEquals(grounded.heatRatePerTick(), flying.heatRatePerTick())
        );
    }

    @Test
    @DisplayName("the drift still resolves and the boost timer still arms")
    void theOtherTwoStateMachinesAreUntouched() {
        final VehicleProfile drifter = VehicleFixtures.furnaceDrifter();
        final VehicleState flying =
                VehicleSolver.advance(ROLLING, steering(DRIFT_RIGHT), drifter, 1F, 0F, true).next();
        final VehicleState bursting =
                VehicleSolver.advance(ROLLING, steering(SPRINTING), drifter, 1F, 0F, true).next();

        assertAll(
                () -> assertSame(TurnSide.RIGHT, flying.driftSide()),
                () -> assertTrue(flying.isDrifting()),
                () -> assertEquals(30F, bursting.boostTimerTicks(), EPSILON,
                        "the fixture furnace's burst duration")
        );
    }

    @Test
    @DisplayName("the envelope rail still catches a speed a narrowed profile cannot hold")
    void theRailSurvivesTheHold() {
        // The one thing the hold keeps from the grounded path, and it is kept because it costs nothing:
        // a profile that has since been narrowed must not have its old speed carried for ever by a
        // vehicle that happens to be in the air.
        final VehicleProfile car = VehicleFixtures.car();
        final VehicleState tooFast = new VehicleState(4F, 0F, 0F);
        final VehicleState tooFastAstern = new VehicleState(-4F, 0F, 0F);

        assertAll(
                () -> assertEquals(1F, airborne(tooFast, COASTING, car, 1F)
                        .forwardSpeedBlocksPerTick(), "clamped to the profile's whole envelope"),
                () -> assertEquals(-0.5F, airborne(tooFastAstern, COASTING, car, 1F)
                        .forwardSpeedBlocksPerTick(), "and to the reverse half of it")
        );
    }

    @Test
    @DisplayName("a zero-tick step still goes nowhere and still carries the speed")
    void aZeroTickStepIsUnchanged() {
        final VehicleMove move =
                VehicleSolver.advance(ROLLING, steering(THROTTLE), VehicleFixtures.car(), 0F, 0F, true);

        assertAll(
                () -> assertEquals(0.0D, move.deltaX()),
                () -> assertEquals(0.0D, move.deltaZ()),
                () -> assertEquals(0.5F, move.next().forwardSpeedBlocksPerTick())
        );
    }

    @Test
    @DisplayName("the vertical is still never a component of the move")
    void nothingVerticalIsEverWritten() {
        // The teleport hazard, pinned at the one place it could be reintroduced in this module: a
        // velocity is not a displacement, so no airborne step may put anything into deltaY. MoveKind
        // squares all three components against the local-step threshold.
        final VehicleMove move =
                VehicleSolver.advance(ROLLING, steering(THROTTLE), VehicleFixtures.car(), 4F, 0F, true);

        assertEquals(0.0D, move.deltaY());
    }

    // ------------------------------------------------------------------ the compatibility delegate

    @Test
    @DisplayName("the five-argument form is exactly the grounded step")
    void theDelegateIsTheIdentity() {
        // Which is what makes every one of the sixty-odd existing call sites across this module's
        // vehicle suites a regression test for the grounded path.
        final VehicleProfile car = VehicleFixtures.furnaceCar();
        final VehicleState hot = new VehicleState(0.5F, 0.1F, 30F, TurnSide.NONE, 0.5F, 0F, 0F);

        for (final RiderIntent intent
                : new RiderIntent[]{THROTTLE, COASTING, BRAKE, SPRINTING, TURN_RIGHT}) {
            final VehicleMove five = VehicleSolver.advance(hot, steering(intent), car, 1.5F, 0F);
            final VehicleMove six = VehicleSolver.advance(hot, steering(intent), car, 1.5F, 0F, false);
            assertAll(
                    () -> assertEquals(five.deltaX(), six.deltaX()),
                    () -> assertEquals(five.deltaZ(), six.deltaZ()),
                    () -> assertEquals(five.yawDegrees(), six.yawDegrees()),
                    () -> assertEquals(five.next(), six.next(),
                            () -> "the five-argument form must be the grounded step for " + intent)
            );
        }
    }

    @Test
    @DisplayName("and so is the four-argument form, which does not know about either parameter")
    void theOlderDelegateIsAlsoTheIdentity() {
        final VehicleProfile car = VehicleFixtures.car();
        final VehicleMove four = VehicleSolver.advance(ROLLING, steering(THROTTLE), car, 1F);
        final VehicleMove six = VehicleSolver.advance(ROLLING, steering(THROTTLE), car, 1F, 0F, false);

        assertEquals(four.next(), six.next());
    }

    /** The state one airborne step produces. */
    private static VehicleState airborne(
            VehicleState from,
            RiderIntent intent,
            VehicleProfile profile,
            float ticks
    ) {
        return VehicleSolver.advance(from, steering(intent), profile, ticks, 0F, true).next();
    }

    /** The same, for a steering resolved under the other control scheme. */
    private static VehicleState airborne(
            VehicleState from,
            VehicleSteering resolved,
            VehicleProfile profile,
            float ticks
    ) {
        return VehicleSolver.advance(from, resolved, profile, ticks, 0F, true).next();
    }
}
