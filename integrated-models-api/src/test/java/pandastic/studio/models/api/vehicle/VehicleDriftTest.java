package pandastic.studio.models.api.vehicle;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The drift state machine, which is one expression inside {@link VehicleSolver#advance} and therefore has
 * no object of its own to drive — so it is driven through the solver, which is the only way it can be
 * reached and also the only way it is ever used.
 *
 * <p>A test per requirement, and the one worth naming is
 * {@link #aDriftCostsNotOneBitOfSpeed()}. Every other assertion here would survive a future change that
 * added a cornering penalty; that one would not, which is the point of it. The owner's requirement is
 * "cuando derrapa, no pierde velocidad", and the only way to hold a negative — that no term exists —
 * is to pin the two speeds bit for bit against the same step with the key released.
 */
class VehicleDriftTest {

    /** How close two floats have to be to count as the same answer here. */
    private static final float EPSILON = 1.0E-5F;

    /** Space and the right-hand key: the drift combination, to the right. */
    private static final RiderIntent DRIFT_RIGHT =
            RiderIntent.ofBits(RiderIntent.FORWARD_BIT | RiderIntent.RIGHT_BIT
                    | RiderIntent.JUMP_BIT);

    /** The same, to the left. */
    private static final RiderIntent DRIFT_LEFT =
            RiderIntent.ofBits(RiderIntent.FORWARD_BIT | RiderIntent.LEFT_BIT
                    | RiderIntent.JUMP_BIT);

    /** Space with no steering key at all, which the requirement says must not drift. */
    private static final RiderIntent JUMP_ONLY =
            RiderIntent.ofBits(RiderIntent.FORWARD_BIT | RiderIntent.JUMP_BIT);

    /** Space and both steering keys, which cancel before the drift is even asked about. */
    private static final RiderIntent DRIFT_BOTH =
            RiderIntent.ofBits(RiderIntent.FORWARD_BIT | RiderIntent.LEFT_BIT
                    | RiderIntent.RIGHT_BIT | RiderIntent.JUMP_BIT);

    /** Steering with no space: an ordinary corner. */
    private static final RiderIntent TURN_RIGHT =
            RiderIntent.ofBits(RiderIntent.FORWARD_BIT | RiderIntent.RIGHT_BIT);

    /** A state moving fast enough to clear the fixture's drift gate. */
    private static final VehicleState ROLLING = new VehicleState(0.5F, 0F, 0F);

    private static VehicleSteering steering(RiderIntent intent) {
        return VehicleSteering.of(intent, ControlScheme.TURNING);
    }

    // ----------------------------------------------------------- requirement 1: the trigger

    @Test
    void spaceWithASteeringKeyStartsADriftOnThatSide() {
        final VehicleProfile drifter = VehicleFixtures.drifter();

        assertAll(
                () -> assertSame(TurnSide.RIGHT, VehicleSolver
                        .advance(ROLLING, steering(DRIFT_RIGHT), drifter, 1F).next().driftSide()),
                () -> assertSame(TurnSide.LEFT, VehicleSolver
                        .advance(ROLLING, steering(DRIFT_LEFT), drifter, 1F).next().driftSide()),
                () -> assertTrue(VehicleSolver
                        .advance(ROLLING, steering(DRIFT_RIGHT), drifter, 1F).next().isDrifting())
        );
    }

    @Test
    void steeringWithoutSpaceIsAnOrdinaryCorner() {
        final VehicleState next = VehicleSolver
                .advance(ROLLING, steering(TURN_RIGHT), VehicleFixtures.drifter(), 1F).next();

        assertAll(
                () -> assertSame(TurnSide.NONE, next.driftSide()),
                () -> assertEquals(10F, next.yawDegrees(), EPSILON, "the ordinary turn rate")
        );
    }

    // ------------------------------------------------- requirement 2: space alone does nothing

    @Test
    void spaceWithNoSteeringKeyDoesNotDriftAtAll() {
        final VehicleProfile drifter = VehicleFixtures.drifter();

        // Including from a state that WAS drifting, which is the case a latch would get wrong: the side
        // is re-derived every step, so letting go of the direction ends the drift on that same step.
        final VehicleState wasDrifting = new VehicleState(0.5F, 0F, 0F, TurnSide.RIGHT);

        assertAll(
                () -> assertSame(TurnSide.NONE, VehicleSolver
                        .advance(ROLLING, steering(JUMP_ONLY), drifter, 1F).next().driftSide()),
                () -> assertSame(TurnSide.NONE, VehicleSolver
                        .advance(wasDrifting, steering(JUMP_ONLY), drifter, 1F).next().driftSide())
        );
    }

    @Test
    void spaceWithBothSteeringKeysDoesNotDrift() {
        // Free: VehicleSteering.of already cancels two opposing keys to zero, so the side is NONE before
        // the drift condition is reached. Asserted anyway, because the cancel is what makes it true and
        // a change there would break this silently.
        assertSame(TurnSide.NONE, VehicleSolver
                .advance(ROLLING, steering(DRIFT_BOTH), VehicleFixtures.drifter(), 1F)
                .next().driftSide());
    }

    @Test
    void aProfileThatDoesNotDriftNeverDoesHoweverTheKeysAreHeld() {
        // The jump key is not consumed for a vehicle that has opted out, which is what keeps this an
        // inert addition for every consumer already binding it.
        final VehicleProfile car = VehicleFixtures.car();
        final VehicleMove move = VehicleSolver.advance(ROLLING, steering(DRIFT_RIGHT), car, 1F);

        assertAll(
                () -> assertFalse(car.drifts()),
                () -> assertSame(TurnSide.NONE, move.next().driftSide()),
                () -> assertEquals(10F, move.next().yawDegrees(), EPSILON)
        );
    }

    @Test
    void aGroundedDriftIsBitIdenticalThroughTheAirborneAwareForm() {
        // The two absent terms are now selected by one branch each, and the airborne arm of that branch
        // bypasses exactly the speed block this suite's central assertion is about. So the pin is owed in
        // both directions: a drift on the ground must still read every term, and the delegate every
        // assertion here reaches the solver through must still be the grounded one. Bit for bit, because
        // that is this file's own technique.
        final VehicleProfile drifter = VehicleFixtures.drifter();
        final VehicleMove viaDelegate = VehicleSolver.advance(ROLLING, steering(DRIFT_RIGHT), drifter, 2F);
        final VehicleMove viaExplicit =
                VehicleSolver.advance(ROLLING, steering(DRIFT_RIGHT), drifter, 2F, 0F, false);

        assertAll(
                () -> assertEquals(viaDelegate.next(), viaExplicit.next()),
                () -> assertEquals(viaDelegate.deltaX(), viaExplicit.deltaX(), 0.0D),
                () -> assertEquals(viaDelegate.deltaZ(), viaExplicit.deltaZ(), 0.0D),
                () -> assertSame(TurnSide.RIGHT, viaExplicit.next().driftSide())
        );
    }

    @Test
    void aDriftInTheAirCostsNoSpeedEitherAndStillResolvesItsSide() {
        // And the other direction, which is new ground rather than a regression: the hold bypasses the
        // speed block, so the question "does a drift cost speed" has to be asked again there. It cannot,
        // for a second and stronger reason — nothing in the airborne arm reads the side at all — and the
        // side itself is still published, so a consumer's lean does not snap level mid-jump.
        final VehicleProfile drifter = VehicleFixtures.drifter();
        final VehicleState drifted =
                VehicleSolver.advance(ROLLING, steering(DRIFT_RIGHT), drifter, 1F, 0F, true).next();
        final VehicleState turned =
                VehicleSolver.advance(ROLLING, steering(TURN_RIGHT), drifter, 1F, 0F, true).next();

        assertAll(
                () -> assertEquals(turned.forwardSpeedBlocksPerTick(),
                        drifted.forwardSpeedBlocksPerTick(), 0F),
                () -> assertEquals(0.5F, drifted.forwardSpeedBlocksPerTick(),
                        "and both of them kept the whole of it"),
                () -> assertSame(TurnSide.RIGHT, drifted.driftSide()),
                () -> assertEquals(20F, drifted.yawDegrees(), EPSILON,
                        "the drift's own turn rate, which the air does not change")
        );
    }

    // --------------------------------------------------- requirement 3a: the speed is untouched

    @Test
    void aDriftCostsNotOneBitOfSpeed() {
        final VehicleProfile drifter = VehicleFixtures.drifter();

        // The SAME state, profile and elapsed time; the only difference is the jump bit. Bit-for-bit
        // equality rather than an epsilon, because what is being asserted is that no term exists at all.
        final VehicleState drifted =
                VehicleSolver.advance(ROLLING, steering(DRIFT_RIGHT), drifter, 1F).next();
        final VehicleState turned =
                VehicleSolver.advance(ROLLING, steering(TURN_RIGHT), drifter, 1F).next();

        assertAll(
                () -> assertEquals(turned.forwardSpeedBlocksPerTick(),
                        drifted.forwardSpeedBlocksPerTick(), 0F,
                        "a drift must not cost forward speed"),
                () -> assertEquals(turned.strafeSpeedBlocksPerTick(),
                        drifted.strafeSpeedBlocksPerTick(), 0F,
                        "a drift must not cost side speed"),
                // And the two genuinely are different steps, so the equality above is not vacuous.
                () -> assertTrue(drifted.yawDegrees() != turned.yawDegrees()),
                () -> assertTrue(drifted.isDrifting() && !turned.isDrifting())
        );
    }

    @Test
    void aDriftDoesNotChangeTheTopSpeedOrTheBoost() {
        final VehicleProfile drifter = VehicleFixtures.drifter();

        // Twenty ticks of throttle is far past the four the car needs to reach its top speed, so this is
        // the ceiling and not the ramp.
        VehicleState drifting = ROLLING;
        VehicleState cornering = ROLLING;
        for (int tick = 0; tick < 20; tick++) {
            drifting = VehicleSolver.advance(drifting, steering(DRIFT_RIGHT), drifter, 1F).next();
            cornering = VehicleSolver.advance(cornering, steering(TURN_RIGHT), drifter, 1F).next();
        }

        final VehicleState settled = drifting;
        final VehicleState reference = cornering;
        assertAll(
                () -> assertEquals(1F, settled.forwardSpeedBlocksPerTick(), EPSILON),
                () -> assertEquals(reference.forwardSpeedBlocksPerTick(),
                        settled.forwardSpeedBlocksPerTick(), 0F)
        );
    }

    // --------------------------------------------------- requirement 3b: the angle is tighter

    @Test
    void aDriftTurnsAtTheProfilesDriftRate() {
        final VehicleProfile drifter = VehicleFixtures.drifter();

        assertAll(
                () -> assertEquals(20F, VehicleSolver
                        .advance(ROLLING, steering(DRIFT_RIGHT), drifter, 1F).next().yawDegrees(),
                        EPSILON, "ten degrees a tick times the drift multiplier of two"),
                () -> assertEquals(-20F, VehicleSolver
                        .advance(ROLLING, steering(DRIFT_LEFT), drifter, 1F).next().yawDegrees(),
                        EPSILON),
                () -> assertEquals(20F, drifter.driftingTurnRateDegreesPerTick(), EPSILON)
        );
    }

    @Test
    void theTighterTurnIsStillStepSizeIndependent() {
        final VehicleProfile drifter = VehicleFixtures.drifter();

        VehicleState stepped = ROLLING;
        for (int tick = 0; tick < 2; tick++) {
            stepped = VehicleSolver.advance(stepped, steering(DRIFT_RIGHT), drifter, 1F).next();
        }
        final VehicleState jumped =
                VehicleSolver.advance(ROLLING, steering(DRIFT_RIGHT), drifter, 2F).next();

        final VehicleState twoSteps = stepped;
        assertAll(
                () -> assertEquals(twoSteps.yawDegrees(), jumped.yawDegrees(), EPSILON),
                () -> assertEquals(twoSteps.forwardSpeedBlocksPerTick(),
                        jumped.forwardSpeedBlocksPerTick(), EPSILON),
                () -> assertSame(twoSteps.driftSide(), jumped.driftSide())
        );
    }

    // ------------------------------------------------ requirement 4: changing direction mid-drift

    @Test
    void theOppositeKeyFlipsTheDriftInOneStepWithNoNeutralInBetween() {
        final VehicleProfile drifter = VehicleFixtures.drifter();

        final VehicleState right =
                VehicleSolver.advance(ROLLING, steering(DRIFT_RIGHT), drifter, 1F).next();
        final VehicleState flipped =
                VehicleSolver.advance(right, steering(DRIFT_LEFT), drifter, 1F).next();

        assertAll(
                () -> assertSame(TurnSide.RIGHT, right.driftSide()),
                () -> assertSame(TurnSide.LEFT, flipped.driftSide()),
                // One step, not two: there is no intermediate state in which the drift stopped. The yaw
                // is 20 from the first step and -20 from the second.
                () -> assertEquals(0F, flipped.yawDegrees(), EPSILON)
        );
    }

    // -------------------------------------------------------- the gate, and the degenerate cases

    @Test
    void belowTheGateTheKeysDoNotStartADrift() {
        final VehicleProfile drifter = VehicleFixtures.drifter();
        final VehicleState creeping = new VehicleState(0.05F, 0F, 0F);

        final VehicleState next =
                VehicleSolver.advance(creeping, steering(DRIFT_RIGHT), drifter, 1F).next();

        assertAll(
                () -> assertSame(TurnSide.NONE, next.driftSide()),
                () -> assertEquals(10F, next.yawDegrees(), EPSILON,
                        "and so it turns at the ordinary rate, not the drift one")
        );
    }

    @Test
    void theGateIsAMagnitudeSoACreepingReverseIsAlsoRefused() {
        final VehicleProfile drifter = VehicleFixtures.drifter();

        assertAll(
                () -> assertSame(TurnSide.NONE, VehicleSolver.advance(
                        new VehicleState(-0.05F, 0F, 0F), steering(DRIFT_RIGHT), drifter, 1F)
                        .next().driftSide()),
                // Fast enough astern IS eligible, which is what "a magnitude" means. The sled's own
                // reverse top speed happens to sit below its gate, which is a tuning decision rather
                // than a rule of this layer.
                () -> assertSame(TurnSide.RIGHT, VehicleSolver.advance(
                        new VehicleState(-0.4F, 0F, 0F), steering(DRIFT_RIGHT), drifter, 1F)
                        .next().driftSide())
        );
    }

    @Test
    void aStandingStartCannotDriftButTheNextStepCan() {
        final VehicleProfile drifter = VehicleFixtures.drifter();

        // The reason the gate exists: a parked vehicle with the keys held would otherwise pirouette on
        // the spot at the drift rate with a full drift lean on.
        final VehicleState first =
                VehicleSolver.advance(VehicleState.STOPPED, steering(DRIFT_RIGHT), drifter, 1F).next();
        final VehicleState second =
                VehicleSolver.advance(first, steering(DRIFT_RIGHT), drifter, 1F).next();

        assertAll(
                () -> assertSame(TurnSide.NONE, first.driftSide()),
                () -> assertEquals(0.25F, first.forwardSpeedBlocksPerTick(), EPSILON),
                () -> assertSame(TurnSide.RIGHT, second.driftSide())
        );
    }

    @Test
    void anEmptySeatEndsADriftOnTheNextStep() {
        // RiderIntent.NONE has no jump bit, so a drift cannot survive the rider standing up — and there
        // is no latch for it to survive in. The same path covers a rider who disconnected, whose seat
        // reads as idle at the point of use.
        final VehicleProfile drifter = VehicleFixtures.drifter();
        final VehicleState drifting = new VehicleState(0.5F, 0F, 0F, TurnSide.RIGHT);

        final VehicleState next = VehicleSolver.advance(
                drifting, VehicleSteering.of(RiderIntent.NONE, ControlScheme.TURNING), drifter, 1F)
                .next();

        assertSame(TurnSide.NONE, next.driftSide());
    }

    @Test
    void noElapsedTimeRepublishesTheIncomingSideUnchanged() {
        // Zero ticks returns the state it was handed, which carries whatever side the previous step
        // decided. Not a new derivation: nothing has happened, so there is nothing to re-decide.
        final VehicleState drifting = new VehicleState(0.5F, 0F, 0F, TurnSide.LEFT);

        final VehicleMove move = VehicleSolver.advance(
                drifting, steering(JUMP_ONLY), VehicleFixtures.drifter(), 0F);

        assertAll(
                () -> assertSame(drifting, move.next()),
                () -> assertSame(TurnSide.LEFT, move.next().driftSide())
        );
    }

    @Test
    void aStrafingProfileDriftsWithoutTurningTighter() {
        // Documented rather than refused: under STRAFING there is no yaw for the multiplier to act on,
        // so such a profile's drift is lean-only. The side is still published, because the lean is taken
        // from it.
        final VehicleProfile slider = VehicleProfile.builder(VehicleFixtures.BOUNDS)
                .forwardSpeed(1F)
                .strafeSpeed(0.5F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .driftTurn(2F)
                .controls(ControlScheme.STRAFING)
                .build();

        // Through the profile's OWN scheme, which is what the control path does: the right-hand key
        // becomes a negative strafe rather than a positive turn, and the side is taken from it.
        final VehicleSteering sliding =
                VehicleSteering.of(DRIFT_RIGHT, ControlScheme.STRAFING);
        final VehicleState next = VehicleSolver.advance(ROLLING, sliding, slider, 1F).next();

        assertAll(
                () -> assertTrue(slider.drifts()),
                () -> assertEquals(0F, sliding.turn()),
                () -> assertSame(TurnSide.RIGHT, next.driftSide(),
                        "the side is scheme-independent: the right-hand key is RIGHT either way"),
                () -> assertEquals(0F, next.yawDegrees(), EPSILON, "a strafing vehicle never yaws")
        );
    }
}
