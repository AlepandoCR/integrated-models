package pandastic.studio.models.api.vehicle;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Speed-sensitive steering: the identity, the curve, the clamp, and the invariant that keeps the
 * existing product bound a proof.
 *
 * <p>{@link #theRateCanOnlyEverBeLoweredAndNeverRaised()} is the one worth naming. It is why this feature
 * needed <em>no new operator bound at all</em>: {@code requireWithin}'s existing check of
 * {@code turnRateDegreesPerTick x driftTurnMultiplier} against the server's ceiling still bounds the
 * fastest the vehicle will ever rotate, and the comment in the vehicle layer that reasons about how far a
 * terrain probe can be off its heading stays true. A factor permitted above one would have invalidated
 * both, silently.
 */
class VehicleTurnAuthorityTest {

    private static final float EPSILON = 1.0E-5F;

    private static final RiderIntent TURN_RIGHT =
            RiderIntent.ofBits(RiderIntent.FORWARD_BIT | RiderIntent.RIGHT_BIT);
    private static final RiderIntent DRIFT_RIGHT = RiderIntent.ofBits(
            RiderIntent.FORWARD_BIT | RiderIntent.RIGHT_BIT | RiderIntent.JUMP_BIT);

    private static VehicleSteering steering(RiderIntent intent) {
        return VehicleSteering.of(intent, ControlScheme.TURNING);
    }

    // ------------------------------------------------------------------- the identity

    @Test
    void anAuthorityOfOneIsSpeedBlindSteeringWhichIsTodaysLine() {
        final VehicleProfile car = VehicleFixtures.car();

        assertAll(
                () -> assertEquals(1F, car.turnAuthorityAtTopSpeed(), 0F),
                () -> assertEquals(10F, car.turnRateDegreesPerTick(0F, false), 0F),
                () -> assertEquals(10F, car.turnRateDegreesPerTick(0.5F, false), 0F),
                () -> assertEquals(10F, car.turnRateDegreesPerTick(1F, false), 0F),
                () -> assertEquals(10F, car.turnRateDegreesPerTick(99F, false), 0F)
        );
    }

    @Test
    void theIdentityIsExactlyTheProfilesOwnRateAndNotApproximatelyIt() {
        // Bit for bit, because that is what keeps every vehicle written before this term existed
        // unchanged: base x 1F, and one is the multiplicative identity.
        final VehicleProfile drifter = VehicleFixtures.drifter();

        assertAll(
                () -> assertEquals(drifter.turnRateDegreesPerTick(),
                        drifter.turnRateDegreesPerTick(0.37F, false), 0F),
                () -> assertEquals(drifter.driftingTurnRateDegreesPerTick(),
                        drifter.turnRateDegreesPerTick(0.37F, true), 0F)
        );
    }

    // ------------------------------------------------------------------- the curve

    @Test
    void fullAuthorityAtZeroSpeedSoAParkedVehicleKeepsItsWholePivotRate() {
        // Today's behaviour, and what a player expects when manoeuvring in a tight space. The known
        // oddity it leaves — a parked vehicle pivoting at the full rate and taking the full bank — is
        // named in the design rather than fixed, because fixing it needs a second key for the low end.
        final VehicleProfile heavy = VehicleFixtures.heavySteering();

        assertEquals(10F, heavy.turnRateDegreesPerTick(0F, false), 0F);
    }

    @Test
    void theCurveIsLinearBetweenZeroAndTheUnboostedTopSpeed() {
        // A quarter kept at a top speed of one, so the authority at half speed is 1 - 0.5 x 0.75 = 0.625
        // and the rate is 6.25 degrees a tick. Exact in binary, which is why the fixture is a quarter.
        final VehicleProfile heavy = VehicleFixtures.heavySteering();

        assertAll(
                () -> assertEquals(10F, heavy.turnRateDegreesPerTick(0F, false), 0F),
                () -> assertEquals(8.125F, heavy.turnRateDegreesPerTick(0.25F, false), EPSILON),
                () -> assertEquals(6.25F, heavy.turnRateDegreesPerTick(0.5F, false), EPSILON),
                () -> assertEquals(4.375F, heavy.turnRateDegreesPerTick(0.75F, false), EPSILON),
                () -> assertEquals(2.5F, heavy.turnRateDegreesPerTick(1F, false), EPSILON)
        );
    }

    @Test
    void theFloorIsReachedAtTheTopSpeedAndHoldsAboveIt() {
        // The clamp, and it is a decision: neither the boost nor a hot furnace costs extra steering,
        // because a boosted vehicle that could not avoid the wall it was heading for is the opposite of
        // what a boost is for. It also keeps the curve's meaning independent of the motor.
        final VehicleProfile heavy = VehicleFixtures.heavySteering();

        assertAll(
                () -> assertEquals(2.5F, heavy.turnRateDegreesPerTick(1F, false), EPSILON),
                () -> assertEquals(2.5F, heavy.turnRateDegreesPerTick(1.5F, false), EPSILON),
                () -> assertEquals(2.5F, heavy.turnRateDegreesPerTick(10F, false), EPSILON)
        );
    }

    @Test
    void theMagnitudeIsWhatCountsSoReversingCostsTheSameSteering() {
        final VehicleProfile heavy = VehicleFixtures.heavySteering();

        assertEquals(heavy.turnRateDegreesPerTick(0.5F, false),
                heavy.turnRateDegreesPerTick(-0.5F, false), 0F);
    }

    @Test
    void theDriftRateIsScaledByTheSameAuthority() {
        final VehicleProfile heavy = VehicleFixtures.heavySteering();

        assertAll(
                () -> assertEquals(20F, heavy.turnRateDegreesPerTick(0F, true), 0F),
                () -> assertEquals(12.5F, heavy.turnRateDegreesPerTick(0.5F, true), EPSILON),
                () -> assertEquals(5F, heavy.turnRateDegreesPerTick(1F, true), EPSILON)
        );
    }

    // ------------------------------------------------------------------- the invariant

    @Test
    void theRateCanOnlyEverBeLoweredAndNeverRaised() {
        // The proof that no new turn bound is needed. Across the whole speed range and both sides of the
        // drift, the result never exceeds the drift rate — which is the figure requireWithin already
        // checks as a product against the server's ceiling.
        final VehicleProfile heavy = VehicleFixtures.heavySteering();
        final float ceiling = heavy.driftingTurnRateDegreesPerTick();

        for (float speed = -3F; speed <= 3F; speed += 0.125F) {
            final float ordinary = heavy.turnRateDegreesPerTick(speed, false);
            final float drifting = heavy.turnRateDegreesPerTick(speed, true);
            assertTrue(ordinary <= heavy.turnRateDegreesPerTick() + EPSILON,
                    "ordinary rate at " + speed + " was " + ordinary);
            assertTrue(drifting <= ceiling + EPSILON,
                    "drift rate at " + speed + " was " + drifting);
        }
    }

    @Test
    void aZeroAuthorityIsRefusedByTheApiForACorrectnessReasonAndNotAFeelOne() {
        // At zero the rate in force at top speed is zero, so the terrain layer's bank fraction — the
        // achieved yaw rate over the rate in force — is a zero over zero. That is a NaN roll, which
        // throws out of the motion's constructor every step: a crash loop rather than a wrong angle.
        final IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> VehicleProfile.builder(VehicleFixtures.HOT_BOUNDS)
                        .forwardSpeed(1F).acceleration(0.25F).braking(0.5F).turnRate(10F)
                        .turnAuthority(0F)
                        .build());

        assertAll(
                () -> assertTrue(refused.getMessage().contains("turnAuthorityAtTopSpeed")),
                // And above one there is nothing to keep: an authority is a share of the profile's own
                // rate, and a value above one would raise it and break the product bound.
                () -> assertThrows(IllegalArgumentException.class,
                        () -> VehicleProfile.builder(VehicleFixtures.HOT_BOUNDS)
                                .forwardSpeed(1F).acceleration(0.25F).braking(0.5F).turnRate(10F)
                                .turnAuthority(1.5F)
                                .build())
        );
    }

    @Test
    void theOperatorsFloorIsASeparateCheckWithASeparateComplaint() {
        // Two checks, two reasons: the api refuses zero because the arithmetic is undefined, and the
        // operator refuses anything below their own floor because a vehicle that cannot corner at speed
        // is a statement about the world they built.
        final VehicleBounds strict = new VehicleBounds(2F, 1F, 45F, 4F, 3F, 0.5F,
                VehicleFixtures.TERRAIN_BOUNDS, VehicleFixtures.MOTOR_BOUNDS);

        final IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> VehicleProfile.builder(strict)
                        .forwardSpeed(1F).acceleration(0.25F).braking(0.5F).turnRate(10F)
                        .turnAuthority(0.25F)
                        .build());

        assertAll(
                () -> assertTrue(refused.getMessage().contains("turnAuthorityAtTopSpeed")),
                () -> assertTrue(refused.getMessage().contains("minTurnAuthorityAtTopSpeed")),
                // At the floor exactly it is admitted.
                () -> VehicleProfile.builder(strict)
                        .forwardSpeed(1F).acceleration(0.25F).braking(0.5F).turnRate(10F)
                        .turnAuthority(0.5F)
                        .build()
        );
    }

    // ------------------------------------------------------------------- through the solver

    @Test
    void theSolverIntegratesTheHeadingAtTheRateInForce() {
        final VehicleProfile heavy = VehicleFixtures.heavySteering();

        final VehicleState slow = VehicleSolver.advance(
                new VehicleState(0.5F, 0F, 0F), steering(TURN_RIGHT), heavy, 1F).next();
        final VehicleState flatOut = VehicleSolver.advance(
                new VehicleState(1F, 0F, 0F), steering(TURN_RIGHT), heavy, 1F).next();

        assertAll(
                () -> assertEquals(6.25F, slow.yawDegrees(), EPSILON),
                () -> assertEquals(2.5F, flatOut.yawDegrees(), EPSILON)
        );
    }

    @Test
    void theAuthorityIsTakenFromTheIncomingSpeedNotTheOutgoingOne() {
        // Which is the same read the drift gate takes and the same one the terrain layer's bank
        // denominator takes off `previous`. One sample per step, read once: a rate chosen from a speed
        // this step's own acceleration had already changed would disagree with the lean computed from
        // the speed the step came in at.
        final VehicleProfile heavy = VehicleFixtures.heavySteering();
        final VehicleState parked = VehicleState.STOPPED;

        final VehicleState next =
                VehicleSolver.advance(parked, steering(TURN_RIGHT), heavy, 1F).next();

        assertAll(
                () -> assertEquals(10F, next.yawDegrees(), EPSILON,
                        "the full pivot rate, because it came in parked"),
                () -> assertEquals(0.25F, next.forwardSpeedBlocksPerTick(), EPSILON,
                        "even though it leaves the step moving")
        );
    }

    @Test
    void theSolverStillTurnsTighterInADriftAtEverySpeed() {
        final VehicleProfile heavy = VehicleFixtures.heavySteering();

        for (float speed = 0.2F; speed <= 1F; speed += 0.2F) {
            final VehicleState from = new VehicleState(speed, 0F, 0F);
            final float cornering = VehicleSolver
                    .advance(from, steering(TURN_RIGHT), heavy, 1F).next().yawDegrees();
            final float drifting = VehicleSolver
                    .advance(from, steering(DRIFT_RIGHT), heavy, 1F).next().yawDegrees();
            assertTrue(drifting > cornering,
                    "at " + speed + " the drift must still be the tighter line");
        }
    }

    // ------------------------------------------------------------------- the radius table

    @Test
    void theMeasuredRadiusSpreadIsWhatTheDesignDerived() {
        // The point of the whole feature, as the one figure a driver actually feels: the turning radius
        // is speed over angular rate, so the spread between flat out and braked to half is the product of
        // the speed ratio and the inverse authority ratio rather than the speed ratio alone.
        //
        // The fixture keeps a quarter of its rate at a top speed of one, which is a sharper curve than
        // the shipped sled's; the property asserted is the one the design claims, not the sled's figures.
        final VehicleProfile heavy = VehicleFixtures.heavySteering();

        final double flatOut = radiusBlocks(heavy, 1F, false);
        final double halfSpeed = radiusBlocks(heavy, 0.5F, false);
        final double geometryAlone = flatOut / 2.0D;

        assertAll(
                // Braking to half speed more than halves the radius, which is the requirement: a turn is
                // easier if you brake than if you are flat out, as a code term and not only as geometry.
                () -> assertTrue(halfSpeed < geometryAlone,
                        "braked " + halfSpeed + " must be tighter than geometry's " + geometryAlone),
                // Two from the geometry times 2.5 from the authority ratio (0.625 against 0.25), so the
                // spread is five where geometry alone gives two.
                () -> assertEquals(5.0D, flatOut / halfSpeed, 1.0E-3D,
                        "the speed ratio TIMES the authority ratio, not the speed ratio alone"),
                // And drifting at full speed nearly halves the flat-out radius with no extra term, which
                // is "drift to get round a corner at speed" falling out of the two features meeting.
                () -> assertTrue(radiusBlocks(heavy, 1F, true) < flatOut * 0.55D)
        );
    }

    /** The turning radius at {@code speed}, in blocks: speed over the angular rate in force. */
    private static double radiusBlocks(VehicleProfile profile, float speed, boolean drifting) {
        final double omega = Math.toRadians(profile.turnRateDegreesPerTick(speed, drifting));
        return speed / omega;
    }
}
