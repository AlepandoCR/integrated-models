package pandastic.studio.models.internal.vehicle;

import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.TerrainResponse;
import pandastic.studio.models.api.vehicle.TurnSide;
import pandastic.studio.models.api.vehicle.VehicleBounds;
import pandastic.studio.models.api.vehicle.VehicleKind;
import pandastic.studio.models.api.vehicle.VehicleProfile;
import pandastic.studio.models.api.vehicle.VehicleState;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bank fraction's denominator, which is the half of speed-sensitive steering that fails silently.
 *
 * <p>The named regression is {@link #withoutTheFixAFastVehicleWouldLeanLessThanASlowOne()}: it states, as
 * arithmetic a test can check, what the unfixed form would have produced. Divide by the profile's nominal
 * rate while the solver is turning at the reduced one and the fraction falls below one, so a flat-out
 * cornering vehicle leans <em>less</em> than a slow one — backwards, and it would also break
 * {@link TerrainResponse}'s own doctrine that every angle is a ceiling scaled by the fraction of a
 * full-rate input achieved.
 *
 * <p>The positive statement is {@link #aRiderHoldingTheKeyFullyGetsTheWholeLeanAtEverySpeed()}, and the
 * new behaviour is {@link #theLeanNowCarriesSpeedInformationForTheFirstTime()} — the fraction drops below
 * one only when the vehicle is failing to achieve the rate in force, which before this change could
 * never happen because the rate in force did not depend on anything.
 */
class TerrainBankDenominatorTest {

    private static final float EPSILON = 1.0E-5F;

    private static final double GROUND_Y = 64.0D;

    /** Snaps to its target, so an assertion is about the target rather than about the blend. */
    private static final TerrainResponse SNAPPING = VehicleFixtures.snapping(20F, 0F, 0F, 0F, 1);

    private final TerrainSample sample = new TerrainSample();

    // ------------------------------------------------------------------ the positive statement

    @Test
    void aRiderHoldingTheKeyFullyGetsTheWholeLeanAtEverySpeed() {
        // The requirement. A rider holding the key is achieving the rate in force by definition, so the
        // fraction is exactly one and the model takes the whole ceiling — at a standstill, at half speed
        // and flat out alike. The vehicle corners differently; the lean does not shrink.
        final VehicleProfile heavy =
                VehicleFixtures.heavySteeringProfile(VehicleKind.GROUND, SNAPPING);
        flat();

        assertAll(
                () -> assertEquals(20F, leanAt(heavy, 0F).bankDegrees(), EPSILON),
                () -> assertEquals(20F, leanAt(heavy, 0.25F).bankDegrees(), EPSILON),
                () -> assertEquals(20F, leanAt(heavy, 0.5F).bankDegrees(), EPSILON),
                () -> assertEquals(20F, leanAt(heavy, 1F).bankDegrees(), EPSILON)
        );
    }

    @Test
    void theFractionStaysInsideTheUnitRangeAtEverySpeedAndBothWaysRound() {
        final VehicleProfile heavy =
                VehicleFixtures.heavySteeringProfile(VehicleKind.GROUND, SNAPPING);
        flat();

        for (float step = 0F; step <= 1.5F; step += 0.125F) {
            final float speed = step;
            final float right = leanAt(heavy, speed).bankDegrees();
            final float left = leanAt(heavy, speed, -1F).bankDegrees();
            assertAll(
                    () -> assertTrue(Math.abs(right) <= 20F + EPSILON,
                            "at " + speed + " the roll was " + right),
                    () -> assertTrue(Math.abs(left) <= 20F + EPSILON,
                            "at " + speed + " the roll was " + left)
            );
        }
    }

    @Test
    void aDriftStillReplacesBothTheCeilingAndTheDenominator() {
        // The 2.0.0 lesson, intact: the drift rate reaches the denominator through the same profile method
        // the authority does, so a drifting vehicle at any speed still takes the drift ceiling rather than
        // a fraction of 1.7 that Math.clamp would have eaten.
        final TerrainResponse drifty = new TerrainResponse(20F, 0F, 0F, 0F, 1, 1F, 28F, 1F, 0F, 0);
        final VehicleProfile heavy = VehicleFixtures.heavySteeringProfile(VehicleKind.GROUND, drifty);
        flat();

        // At half speed the drift rate in force is 12.5 degrees a tick, which is the rate the solver
        // would integrate at, so achieving exactly that is a full-rate drift.
        final TerrainSolver.Motion drifting = TerrainSolver.respond(TerrainAttitude.LEVEL, this.sample,
                heavy, new VehicleState(0.5F, 0F, 0F), drifted(12.5F), 1F, true);

        assertEquals(28F, drifting.bankDegrees(), EPSILON);
    }

    // ------------------------------------------------------------------ the named regression

    @Test
    void withoutTheFixAFastVehicleWouldLeanLessThanASlowOne() {
        // The arithmetic of the bug, stated rather than described. The unfixed denominator is the
        // profile's nominal rate; the achieved rate is what the solver integrates at, which is the rate
        // in force. At the top speed of this fixture those are 10 and 2.5, so the unfixed fraction is a
        // quarter and the model would have taken a quarter of its ceiling while the rider held the key.
        final VehicleProfile heavy =
                VehicleFixtures.heavySteeringProfile(VehicleKind.GROUND, SNAPPING);
        flat();

        final float nominalRate = heavy.turnRateDegreesPerTick();
        final float rateInForceAtTopSpeed = heavy.turnRateDegreesPerTick(1F, false);
        final float unfixedFraction = rateInForceAtTopSpeed / nominalRate;
        final float unfixedLean = unfixedFraction * 20F;

        assertAll(
                () -> assertEquals(0.25F, unfixedFraction, EPSILON),
                () -> assertEquals(5F, unfixedLean, EPSILON),
                // And what the fixed form actually produces, which is the whole ceiling.
                () -> assertEquals(20F, leanAt(heavy, 1F).bankDegrees(), EPSILON),
                // A slow vehicle was never affected, so the symptom would have been exactly "it leans
                // less the faster it goes" — the inverse of what a lean means.
                () -> assertEquals(20F, leanAt(heavy, 0F).bankDegrees(), EPSILON)
        );
    }

    @Test
    void theDenominatorIsReadOffTheIncomingSpeedAndNotTheOutgoingOne() {
        // The same read the solver takes, which is what keeps the two from disagreeing. A vehicle
        // accelerating hard inside the step came IN slower than it leaves, and taking the denominator
        // from the outgoing speed would divide by a rate the solver never turned at — so the lean would
        // under-read by exactly this step's acceleration, on every accelerating step for ever.
        final VehicleProfile heavy =
                VehicleFixtures.heavySteeringProfile(VehicleKind.GROUND, SNAPPING);
        flat();

        // Came in parked, so the rate in force was the full ten and achieving ten is a full-rate turn —
        // even though the vehicle leaves the step doing a quarter of a block a tick.
        final TerrainSolver.Motion motion = TerrainSolver.respond(TerrainAttitude.LEVEL, this.sample,
                heavy, VehicleState.STOPPED, new VehicleState(0.25F, 0F, 10F), 1F, true);

        assertEquals(20F, motion.bankDegrees(), EPSILON);
    }

    // ------------------------------------------------------------------ the new behaviour

    @Test
    void aPartialYawRateReadsDifferentlyAtDifferentSpeedsButNoRiderCanProduceOne() {
        // THIS TEST USED TO BE CALLED "theLeanNowCarriesSpeedInformationForTheFirstTime", AND THAT NAME
        // WAS WRONG. The claim came out of the design and was never measured against the real input path.
        // What is true: a vehicle achieving LESS than the rate in force leans proportionally, and the
        // rate in force is smaller at speed, so a partial input does read differently at different
        // speeds — which is what the two figures below show.
        //
        // What is NOT true, and is why the name had to change: nothing a rider can hold produces a
        // partial yaw rate. VehicleSteering#turn() is only -1, 0 or +1 — opposing keys cancel to nothing
        // — so the achieved rate equals the rate in force to the bit for every reachable input, the
        // fraction is always exactly +-1 or 0, and the roll is the ceiling or nothing at every speed,
        // exactly as it was before the authority existed. Measured on the shipped sled, the worst
        // difference between a redlined sled's bank and a motorless one's over a sixty-tick corner
        // including a drift entry and exit is 0.0 degrees. MotorCompositionTest pins that end to end.
        //
        // The partial fraction is reachable only from a future analogue steering axis, or from a bug in
        // which this layer computed the rate in force differently from the solver — which is exactly the
        // hazard the one shared VehicleProfile method exists to prevent, and what
        // withoutTheFixAFastVehicleWouldLeanLessThanASlowOne() measures the cost of.
        final VehicleProfile heavy =
                VehicleFixtures.heavySteeringProfile(VehicleKind.GROUND, SNAPPING);
        flat();

        // Two and a half degrees of yaw in one tick: the whole of the rate in force at top speed, and a
        // quarter of it at a standstill. Both are injected rather than steered, for the reason above.
        final float parkedLean = leanAtRate(heavy, 0F, 2.5F).bankDegrees();
        final float flatOutLean = leanAtRate(heavy, 1F, 2.5F).bankDegrees();

        assertAll(
                () -> assertEquals(5F, parkedLean, EPSILON),
                () -> assertEquals(20F, flatOutLean, EPSILON),
                () -> assertTrue(flatOutLean > parkedLean,
                        "the same yaw rate is a bigger share of a smaller ceiling")
        );
    }

    @Test
    void theSmallestAuthorityAProfileMayDeclareStillLeansAtTopSpeed() {
        // The terrain-side half of the underflow repair, and the reason the api's threshold is exactly
        // 0x1.0p-24F rather than a round number somebody picked.
        //
        // An authority that is positive but vanishes in `1F - a` used to be admitted by every check there
        // was — the compact constructor reads the component, requireBankIsDrivable reads the NOMINAL rate
        // and VehicleBounds' compatibility constructors supply a 0F floor — and produced a rate in force
        // of exactly zero at or above the top speed. The fraction below was then 0/0, Math.clamp
        // propagated the NaN, and this call threw "A terrain attitude must be finite" on EVERY step at or
        // above the top speed: a crash loop, which is the exact failure requireBankIsDrivable exists to
        // prevent, reached through the back door.
        //
        // VehicleProfile refuses it now, so the broken profile cannot be built to drive it here. What is
        // left to prove is that the value the api DOES admit as the smallest is big enough for this
        // layer: a finite lean at the top speed, above it where the fraction clamps, and reversing.
        //
        // Built on the SIX-ARGUMENT VehicleBounds rather than on a fixture, because that form's authority
        // floor is 0F — deliberately, so a pre-2.1.0 configuration admits every profile it used to — and
        // it is therefore the exact shape through which the defect was reachable.
        final VehicleProfile smallest = VehicleProfile.builder(
                        new VehicleBounds(2F, 1F, 45F, 4F, 3F, VehicleFixtures.TERRAIN_BOUNDS))
                .forwardSpeed(1F)
                .reverseSpeed(0.5F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .turnAuthority(0x1.0p-24F)
                .kind(VehicleKind.GROUND)
                .terrain(SNAPPING)
                .build();
        flat();

        assertAll(
                () -> assertTrue(smallest.turnRateDegreesPerTick(1F, false) > 0F,
                        "the rate in force at top speed is positive, which is all the division needs"),
                () -> assertTrue(Float.isFinite(leanAt(smallest, 1F).bankDegrees())),
                () -> assertTrue(Float.isFinite(leanAt(smallest, 2F).bankDegrees()),
                        "including above the top speed, where the fraction clamps at one"),
                () -> assertTrue(Float.isFinite(leanAt(smallest, -1F).bankDegrees()),
                        "and reversing, which uses the magnitude")
        );
    }

    @Test
    void aSpeedBlindProfileIsUnaffectedBitForBit() {
        // The identity, and it is why none of the existing terrain tests had to move: an authority of one
        // makes the denominator the profile's own rate at every speed, which is what it always was.
        final VehicleProfile plain =
                VehicleFixtures.terrainProfile(VehicleKind.GROUND, SNAPPING);
        flat();

        assertAll(
                () -> assertEquals(leanAt(plain, 0F).bankDegrees(),
                        leanAt(plain, 1F).bankDegrees(), 0F),
                () -> assertEquals(20F, leanAt(plain, 1F).bankDegrees(), EPSILON),
                () -> assertEquals(10F, leanAtRate(plain, 1F, 5F).bankDegrees(), EPSILON)
        );
    }

    @Test
    void theStrafingSchemeIsUntouchedBecauseItHasNoYawToRead() {
        // Documented rather than enforced: under STRAFING the lean is scaled by the side speed and the
        // turn rate is not read at all, so an authority on such a profile changes nothing.
        final VehicleProfile slider =
                VehicleFixtures.strafingTerrainProfile(VehicleKind.GROUND, SNAPPING);
        flat();

        final TerrainSolver.Motion sliding = TerrainSolver.respond(TerrainAttitude.LEVEL, this.sample,
                slider, VehicleState.STOPPED, new VehicleState(1F, -0.5F, 0F), 1F, true);

        assertEquals(20F, sliding.bankDegrees(), EPSILON);
    }

    /** A flat sample under and ahead of the vehicle. */
    private void flat() {
        this.sample.set(GROUND_Y, GROUND_Y, true, GROUND_Y);
    }

    /** A drifting outgoing state at {@code yawRate} degrees of turn over the step. */
    private static VehicleState drifted(float yawRate) {
        return new VehicleState(0.5F, 0F, yawRate,
                TurnSide.RIGHT);
    }

    /** One step at {@code speed}, achieving the whole rate in force to the right. */
    private TerrainSolver.Motion leanAt(VehicleProfile profile, float speed) {
        return leanAt(profile, speed, 1F);
    }

    /** One step at {@code speed}, achieving the whole rate in force in direction {@code sign}. */
    private TerrainSolver.Motion leanAt(VehicleProfile profile, float speed, float sign) {
        return leanAtRate(profile, speed, sign * profile.turnRateDegreesPerTick(speed, false));
    }

    /** One step at {@code speed} whose heading moved by {@code yawRate} degrees over one tick. */
    private TerrainSolver.Motion leanAtRate(VehicleProfile profile, float speed, float yawRate) {
        return TerrainSolver.respond(TerrainAttitude.LEVEL, this.sample, profile,
                new VehicleState(speed, 0F, 0F), new VehicleState(speed, 0F, yawRate), 1F, true);
    }
}
