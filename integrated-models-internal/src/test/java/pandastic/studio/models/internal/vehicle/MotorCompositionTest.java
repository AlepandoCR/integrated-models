package pandastic.studio.models.internal.vehicle;

import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.MotorResponse;
import pandastic.studio.models.api.vehicle.MotorTransmission;
import pandastic.studio.models.api.vehicle.VehicleProfile;
import pandastic.studio.models.api.vehicle.VehicleState;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Whether the motor's terms <em>compose</em>, measured by driving the shipped sled rather than by reading.
 *
 * <h2>What this suite is for, and what it deliberately is not</h2>
 * Every term in the motor has its own suite pinning its own arithmetic: {@code MotorHeatTest} the rates,
 * {@code MotorRailTest} the asymmetry, {@code VehicleTurnAuthorityTest} the curve,
 * {@code TerrainBankDenominatorTest} the fraction. None of them can see an <em>interaction</em>, because
 * each holds the other layers still. So this suite holds nothing still: it steps the real
 * {@link VehicleStepper#plan} over hundreds of ticks with a script on the keys, through
 * {@link MotorDrivingSimulator}, and asserts on the figure a driver would notice — a top speed reached, a
 * cornering radius, a recovery time, a lap distance.
 *
 * <p>Every figure asserted below came out of a run. Where the measured behaviour is <strong>not</strong>
 * what the requirement asked for, the test still asserts the measurement and says so in its own name and
 * javadoc — a characterisation, so the gap is a line in a suite rather than a paragraph in a report that
 * nothing checks. Five of them are that shape and each says which requirement it falls short of.
 *
 * <h2>One tick per step</h2>
 * Step-size independence holds only <em>within</em> a regime: the solver decides its regime once per step
 * from that step's own inputs, so braking across zero or coasting across the drift gate legitimately give
 * a different answer for one four-tick step than for four one-tick steps. Every test here steps by one
 * tick except {@link #oneFourTickStepAgreesWithFourOneTickStepsInsideOneRegime()}, which is about exactly
 * that.
 */
class MotorCompositionTest {

    /** The sled's unboosted top speed, which is the authority curve's denominator. */
    private static final float COLD_TOP_SPEED = 0.42F;

    /** The sled's top speed with a full furnace: {@code 0.42 x 1.15}. */
    private static final float HOT_TOP_SPEED = 0.483F;

    /** Long enough for the shipped furnace to reach its ceiling, which takes 250 ticks. */
    private static final int WARM_UP_TICKS = 300;

    private static final float EPSILON = 1.0E-5F;

    // ================================================================ heat against turn authority

    /**
     * The headline pair: heat raises the top speed and the authority falls with speed, so does the
     * reward defeat itself?
     *
     * <p>Measured: it does not defeat itself, it is exactly <em>neutral</em>. Above the unboosted top
     * speed the authority fraction is clamped at one, so the rate in force is frozen at its floor and the
     * radius {@code v / w} grows in direct proportion to the speed. A full furnace buys 15.0% more speed
     * and pays 14.9% more cornering radius — so the gain is a straight-line gain and in a corner the
     * driver gives all of it back by braking to the same speed they would have cornered at anyway.
     */
    @Test
    void heatBuysFifteenPercentOfSpeedAndPaysFifteenPercentOfCorneringRadius() {
        final MotorDrivingSimulator hot = MotorDrivingSimulator.sled();
        hot.run(WARM_UP_TICKS, MotorDrivingSimulator.THROTTLE);
        final MotorDrivingSimulator.Sample hotTurn =
                hot.step(MotorDrivingSimulator.THROTTLE | MotorDrivingSimulator.RIGHT);

        final MotorDrivingSimulator cold = MotorDrivingSimulator.coldSled();
        cold.run(WARM_UP_TICKS, MotorDrivingSimulator.THROTTLE);
        final MotorDrivingSimulator.Sample coldTurn =
                cold.step(MotorDrivingSimulator.THROTTLE | MotorDrivingSimulator.RIGHT);

        final double hotRadius = MotorDrivingSimulator.radiusBlocks(hotTurn);
        final double coldRadius = MotorDrivingSimulator.radiusBlocks(coldTurn);

        assertAll(
                () -> assertEquals(1F, hotTurn.heat(), EPSILON, "the furnace reached its ceiling"),
                () -> assertEquals(0F, coldTurn.heat(), 0F, "MotorResponse.NONE never heats"),
                () -> assertEquals(HOT_TOP_SPEED, hotTurn.forwardSpeed(), EPSILON),
                () -> assertEquals(COLD_TOP_SPEED, coldTurn.forwardSpeed(), EPSILON),
                // The rate in force is identical, because both speeds are at or above the denominator.
                () -> assertEquals(coldTurn.turnRateInForce(), hotTurn.turnRateInForce(), 0F),
                () -> assertEquals(15.2789D, coldRadius, 0.001D),
                () -> assertEquals(17.5707D, hotRadius, 0.001D),
                // Speed ratio and radius ratio agree to three decimal places: exactly neutral.
                () -> assertEquals(hotTurn.forwardSpeed() / coldTurn.forwardSpeed(),
                        hotRadius / coldRadius, 0.001D,
                        "above the unboosted top speed every percent of heat is a percent of radius")
        );
    }

    /**
     * Why the pair is neutral rather than self-defeating: the authority saturates at the top speed.
     *
     * <p>{@code VehicleProfile.turnRateDegreesPerTick} clamps the fraction at one against the
     * <em>unboosted</em> top speed, which is the decision that keeps a boost from costing steering. The
     * consequence for heat is that every speed the furnace or the boost reaches shares one rate, so the
     * curve has nothing left to take away.
     */
    @Test
    void theRateInForceIsFrozenAtItsFloorForEverySpeedHeatOrTheBoostCanReach() {
        final VehicleProfile sled = MotorDrivingSimulator.sledProfile();
        final float floor = 3.5F * 0.45F;

        assertAll(
                () -> assertEquals(floor, sled.turnRateDegreesPerTick(COLD_TOP_SPEED, false), EPSILON),
                () -> assertEquals(floor, sled.turnRateDegreesPerTick(HOT_TOP_SPEED, false), EPSILON),
                () -> assertEquals(floor, sled.turnRateDegreesPerTick(0.7245F, false), EPSILON),
                // And below it the curve is live, which is what makes braking the cornering tool.
                () -> assertEquals(3.5F, sled.turnRateDegreesPerTick(0F, false), EPSILON),
                () -> assertEquals(2.5375F, sled.turnRateDegreesPerTick(0.21F, false), EPSILON)
        );
    }

    /**
     * The owner's requirement that a corner is easier braked than flat out, measured as a radius spread.
     *
     * <p><em>"un giro se puede hacer mas facilmente si frenas a que si vas a fondo"</em>. Both halves pull
     * the same way — braking lowers {@code v} and raises {@code w} — so the spread is the product of the
     * two, and from a hot flat-out sled eleven ticks of brake shrink the radius by a factor of 6.5.
     */
    @Test
    void brakingShrinksTheRadiusBySixAndAHalfTimesAndHeatDoesNotChangeThat() {
        final double[] radii = new double[5];
        final int[] brakeTicks = {0, 3, 5, 8, 11};
        for (int index = 0; index < brakeTicks.length; index++) {
            final MotorDrivingSimulator s = MotorDrivingSimulator.sled();
            s.run(WARM_UP_TICKS, MotorDrivingSimulator.THROTTLE);
            s.run(brakeTicks[index], MotorDrivingSimulator.BRAKE);
            radii[index] = MotorDrivingSimulator.radiusBlocks(
                    s.step(MotorDrivingSimulator.BRAKE | MotorDrivingSimulator.RIGHT));
        }

        assertAll(
                () -> assertEquals(16.4794D, radii[0], 0.001D),
                () -> assertEquals(12.2433D, radii[1], 0.001D),
                () -> assertEquals(8.7958D, radii[2], 0.001D),
                () -> assertEquals(5.1143D, radii[3], 0.001D),
                () -> assertEquals(2.5180D, radii[4], 0.001D),
                () -> assertEquals(6.544D, radii[0] / radii[4], 0.005D,
                        "eleven ticks of brake is a 6.5x tighter line")
        );
    }

    /**
     * The same corner costs the same <em>time</em> hot or cold and 15% more <em>track</em>.
     *
     * <p>A ninety-degree sweep at full steering takes 58 ticks at either temperature, because the rate in
     * force is the same floor. What differs is the arc: 24.37 blocks cold against 28.01 hot. So the price
     * of the reward is corridor width, not lap time — which is the honest statement of "is the reward
     * self-defeating" and is why it is neutral rather than negative.
     */
    @Test
    void aNinetyDegreeSweepCostsTheSameTicksHotOrColdAndFifteenPercentMoreTrack() {
        final double[] arcs = new double[2];
        final int[] ticks = new int[2];
        final float[] heats = {0F, 1F};
        for (int index = 0; index < heats.length; index++) {
            final MotorDrivingSimulator s = MotorDrivingSimulator.sled();
            for (int step = 0; step < 400; step++) {
                s.forceHeat(heats[index]);
                s.step(MotorDrivingSimulator.THROTTLE);
            }
            final double before = s.distanceTravelled();
            final float yawBefore = s.totalYawTravelled();
            int swept = 0;
            while (Math.abs(s.totalYawTravelled() - yawBefore) < 90F && swept < 1000) {
                s.forceHeat(heats[index]);
                s.step(MotorDrivingSimulator.THROTTLE | MotorDrivingSimulator.RIGHT);
                swept++;
            }
            arcs[index] = s.distanceTravelled() - before;
            ticks[index] = swept;
        }

        assertAll(
                () -> assertEquals(58, ticks[0]),
                () -> assertEquals(58, ticks[1]),
                () -> assertEquals(24.3746D, arcs[0], 0.001D),
                () -> assertEquals(28.0140D, arcs[1], 0.001D),
                () -> assertEquals(1.1493D, arcs[1] / arcs[0], 0.001D)
        );
    }

    // ================================================================ heat against the bank

    /**
     * The lean is <strong>bit-identical</strong> hot and cold, so the roll carries no heat information.
     *
     * <h2>A characterisation, and the requirement it falls short of</h2>
     * {@code TerrainBankDenominatorTest} is named for the claim that "the lean now carries speed
     * information for the first time", and it pins that claim by handing the solver a yaw rate the
     * vehicle did not achieve. Driven end to end, that state is unreachable: {@code VehicleSteering.turn()}
     * is exactly {@code -1}, {@code 0} or {@code +1}, so a held key always achieves the rate in force
     * exactly and a released one achieves zero. The fraction is therefore always {@code +-1} or {@code 0},
     * and the published roll is the ceiling or nothing — at every speed and at every heat, which is what
     * it was before the authority existed. Measured across a 60-tick corner that includes a drift entry
     * and exit, the worst difference between a redlined sled and a motorless one is exactly zero degrees.
     */
    @Test
    void theLeanIsBitIdenticalHotAndColdSoTheRollCarriesNoHeatInformation() {
        final MotorDrivingSimulator hot = MotorDrivingSimulator.sled();
        final MotorDrivingSimulator cold = MotorDrivingSimulator.coldSled();
        hot.run(WARM_UP_TICKS, MotorDrivingSimulator.THROTTLE);
        cold.run(WARM_UP_TICKS, MotorDrivingSimulator.THROTTLE);

        float worst = 0F;
        for (int index = 0; index < 60; index++) {
            final int bits = MotorDrivingSimulator.THROTTLE | MotorDrivingSimulator.RIGHT
                    | (index > 20 && index < 45 ? MotorDrivingSimulator.DRIFT : 0);
            worst = Math.max(worst,
                    Math.abs(hot.step(bits).bankDegrees() - cold.step(bits).bankDegrees()));
        }
        final float measuredWorst = worst;

        assertAll(
                () -> assertEquals(1F, hot.latest().heat(), EPSILON),
                () -> assertEquals(0F, cold.latest().heat(), 0F),
                () -> assertEquals(HOT_TOP_SPEED, hot.latest().forwardSpeed(), EPSILON),
                () -> assertEquals(COLD_TOP_SPEED, cold.latest().forwardSpeed(), EPSILON),
                () -> assertEquals(0F, measuredWorst, 0F,
                        "a 15% speed difference moves the roll by not one bit")
        );
    }

    /**
     * The achieved yaw rate equals the rate in force exactly, for every reachable steering input.
     *
     * <p>Which is the arithmetic behind the test above, stated so the reason is pinned and not only the
     * symptom: the terrain layer's fraction is {@code achieved / inForce}, and the two sides are the same
     * product computed from the same incoming speed by the same profile method. Nothing a rider can hold
     * puts a value strictly between the rails into it.
     */
    @Test
    void everyReachableSteeringInputAchievesExactlyTheRateInForce() {
        final MotorDrivingSimulator s = MotorDrivingSimulator.sled();
        s.run(WARM_UP_TICKS, MotorDrivingSimulator.THROTTLE);

        final int[] inputs = {
                MotorDrivingSimulator.THROTTLE | MotorDrivingSimulator.RIGHT,
                MotorDrivingSimulator.THROTTLE | MotorDrivingSimulator.LEFT,
                MotorDrivingSimulator.THROTTLE | MotorDrivingSimulator.LEFT
                        | MotorDrivingSimulator.RIGHT,
                MotorDrivingSimulator.THROTTLE | MotorDrivingSimulator.RIGHT
                        | MotorDrivingSimulator.DRIFT,
                MotorDrivingSimulator.BRAKE | MotorDrivingSimulator.RIGHT,
                MotorDrivingSimulator.COAST,
        };
        for (final int bits : inputs) {
            final float incoming = s.state().forwardSpeedBlocksPerTick();
            final float yawBefore = s.state().yawDegrees();
            final MotorDrivingSimulator.Sample taken = s.step(bits);
            final float achieved = VehicleState.normaliseDegrees(taken.yawDegrees() - yawBefore);
            final float inForce = s.profile()
                    .turnRateDegreesPerTick(incoming, taken.driftSide().isSide());
            assertTrue(achieved == 0F || Math.abs(Math.abs(achieved) - inForce) < EPSILON,
                    "bits " + bits + " achieved " + achieved + " against a rate in force of "
                            + inForce);
        }
    }

    /**
     * And the fix is still load-bearing, which the test above must not be read as denying.
     *
     * <p>Without the authority in the denominator a flat-out sled would divide the reduced rate it
     * achieves by the profile's nominal rate, so the fraction would be 0.45 and the roll 6.3 degrees
     * against the 14 a parked one takes — a sled that leans <em>less</em> the faster it goes. The
     * speed-blindness measured above is the correct behaviour for a held key; the unfixed form was wrong
     * for one.
     */
    @Test
    void withoutTheAuthorityInTheDenominatorAFlatOutSledWouldLeanSixDegreesNotFourteen() {
        final VehicleProfile sled = MotorDrivingSimulator.sledProfile();
        final float nominal = sled.turnRateDegreesPerTick();

        final float[] speeds = {0F, 0.1F, 0.21F, COLD_TOP_SPEED, HOT_TOP_SPEED};
        final float[] unfixed = new float[speeds.length];
        for (int index = 0; index < speeds.length; index++) {
            final float inForce = sled.turnRateDegreesPerTick(speeds[index], false);
            unfixed[index] = Math.clamp(inForce / nominal, -1F, 1F) * 14F;
        }

        assertAll(
                () -> assertEquals(14F, unfixed[0], EPSILON, "a parked sled was never affected"),
                () -> assertEquals(12.1667F, unfixed[1], 1.0E-4F),
                () -> assertEquals(10.15F, unfixed[2], 1.0E-4F),
                () -> assertEquals(6.3F, unfixed[3], 1.0E-4F),
                () -> assertEquals(6.3F, unfixed[4], 1.0E-4F,
                        "the unfixed form would have halved the lean of a hot sled")
        );
    }

    // ================================================================ the boost against the drift

    /**
     * The boost fired mid-drift buys <strong>no extra rotation at all</strong> and 50% more radius.
     *
     * <p>Thirty ticks of a right-hand drift turn the sled through exactly 80.325 degrees whether the
     * sprint key is down or not, because the rate in force is already at its floor at either speed. What
     * the burst changes is the distance covered while doing it: 14.37 blocks against 20.96, so the radius
     * goes from 10.34 to 15.50. The lean is unchanged to the bit, at a 29.53-degree peak either way.
     *
     * <p>Which is consistent with the owner's own framing — the boost is a <em>corner exit</em> ally, not a
     * corner aid — but it is worth having measured, because "it helps you get round the corner" is the
     * reading the key invites and the measurement says the opposite: mid-corner it widens the line by half
     * and rotates no faster.
     */
    @Test
    void theBoostFiredMidDriftBuysNoRotationAndHalfAgainTheRadius() {
        final float[] yaws = new float[2];
        final double[] distances = new double[2];
        final double[] radii = new double[2];
        final float[] peakBanks = new float[2];
        final boolean[] boosting = {false, true};

        for (int index = 0; index < boosting.length; index++) {
            final MotorDrivingSimulator s = MotorDrivingSimulator.sled();
            s.run(200, MotorDrivingSimulator.THROTTLE);
            final float yawBefore = s.totalYawTravelled();
            final double distanceBefore = s.distanceTravelled();
            final int bits = MotorDrivingSimulator.THROTTLE | MotorDrivingSimulator.RIGHT
                    | MotorDrivingSimulator.DRIFT
                    | (boosting[index] ? MotorDrivingSimulator.BOOST : 0);
            s.run(30, bits);
            yaws[index] = s.totalYawTravelled() - yawBefore;
            distances[index] = s.distanceTravelled() - distanceBefore;
            radii[index] = MotorDrivingSimulator.radiusBlocks(s.latest());
            peakBanks[index] = s.peakAbsoluteBank();
        }

        assertAll(
                () -> assertEquals(80.325F, yaws[0], 1.0E-3F),
                () -> assertEquals(yaws[0], yaws[1], 0F,
                        "the burst buys not one degree of extra rotation"),
                () -> assertEquals(14.3703D, distances[0], 0.001D),
                () -> assertEquals(20.9643D, distances[1], 0.001D),
                () -> assertEquals(10.3357D, radii[0], 0.001D),
                () -> assertEquals(15.5036D, radii[1], 0.001D),
                () -> assertEquals(1.5001D, radii[1] / radii[0], 0.001D),
                () -> assertEquals(peakBanks[0], peakBanks[1], 0F,
                        "and the lean is unchanged, because the fraction was already one")
        );
    }

    /**
     * The boost's heat impulse is discarded by the unit clamp above two thirds of full scale.
     *
     * <p>The shipped impulse is 0.35 and the step it fires on also earns its 0.004 of throttle heat, so
     * 0.354 is asked for. Measured delivery against the heat it fired from: the whole of it below 0.646,
     * 0.200 at a heat of 0.8, 0.050 at 0.95 and exactly nothing at the ceiling.
     */
    @Test
    void theBoostHeatImpulseIsDiscardedAboveTwoThirdsOfFullScale() {
        final float[] from = {0F, 0.2F, 0.4F, 0.65F, 0.8F, 0.95F, 1F};
        final float[] delivered = new float[from.length];
        for (int index = 0; index < from.length; index++) {
            final MotorDrivingSimulator s = MotorDrivingSimulator.sled();
            s.run(50, MotorDrivingSimulator.THROTTLE);
            s.forceHeat(from[index]);
            delivered[index] = s.step(MotorDrivingSimulator.THROTTLE | MotorDrivingSimulator.BOOST)
                    .heat() - from[index];
        }

        assertAll(
                () -> assertEquals(0.354F, delivered[0], EPSILON),
                () -> assertEquals(0.354F, delivered[1], EPSILON),
                () -> assertEquals(0.354F, delivered[2], EPSILON),
                () -> assertEquals(0.350F, delivered[3], EPSILON),
                () -> assertEquals(0.200F, delivered[4], EPSILON),
                () -> assertEquals(0.050F, delivered[5], EPSILON),
                () -> assertEquals(0F, delivered[6], 0F)
        );
    }

    /**
     * A sled that has been driving can now reach the impulse's window <strong>and still be moving</strong>.
     *
     * <h2>The finding, and the repair that closed it</h2>
     * The owner asked for the burst to <em>"aumentara en un valor drastico el calor actual, por lo que
     * seria gran aliado de salir de curvas"</em>. For 0.354 of impulse to be delivered in full the furnace
     * has to be below 0.646, and under the summed cooling law there was no way to get there and still be
     * moving: braking removed 0.012 of full scale a tick but 0.030 of speed, so the sled came to a dead
     * stop after 17 brake ticks with the furnace still at <strong>0.796</strong>, and coasting took 176
     * ticks — nearly nine seconds — to reach 0.65, by which point the speed was 0.0138, 3% of the top. The
     * impulse was sized for a scale the driving could not reach, and the whole of a corner-exit boost's
     * benefit was its speed multiplier.
     *
     * <p>Proportionally the same 17 brake ticks leave <strong>0.114</strong>, so the whole impulse fits
     * with room to spare, and a plain coast reaches 0.65 in <strong>22 ticks</strong> — 1.1 s — while the
     * sled is still doing 0.310 b/t, 74% of its cold top speed. {@code MotorLapTest} drives the owner's
     * own corner-exit sequence end to end and finds the impulse delivered in full there too.
     */
    @Test
    void brakingFromRedlineNowReachesTheImpulsesWindowWhileStillMoving() {
        final MotorDrivingSimulator braked = MotorDrivingSimulator.sled();
        braked.run(WARM_UP_TICKS, MotorDrivingSimulator.THROTTLE);
        int brakeTicks = 0;
        while (braked.latest().forwardSpeed() > 0F && brakeTicks < 60) {
            braked.step(MotorDrivingSimulator.BRAKE);
            brakeTicks++;
        }

        final MotorDrivingSimulator coasted = MotorDrivingSimulator.sled();
        coasted.run(WARM_UP_TICKS, MotorDrivingSimulator.THROTTLE);
        int coastTicks = 0;
        while (coasted.latest().heat() > 0.65F && coastTicks < 2000) {
            coasted.step(MotorDrivingSimulator.COAST);
            coastTicks++;
        }

        final int measuredBrakeTicks = brakeTicks;
        final int measuredCoastTicks = coastTicks;
        assertAll(
                () -> assertEquals(17, measuredBrakeTicks, "the stopping distance is unchanged"),
                () -> assertEquals(0.1138F, braked.latest().heat(), 1.0E-4F,
                        "braking to a standstill now leaves an eighth of the furnace alight"),
                () -> assertTrue(braked.latest().heat() < 0.646F,
                        "so the whole impulse fits, with 0.53 of room to spare"),
                () -> assertEquals(22, measuredCoastTicks, "and a coast gets there in 1.1 s"),
                () -> assertEquals(0.3097F, coasted.latest().forwardSpeed(), 1.0E-4F,
                        "with the sled still doing 74% of its cold top speed, which is the point")
        );
    }

    // ================================================================ heat against the friction regime

    /**
     * Heat does not touch the coasting decay, which is the regime it must not reach.
     *
     * <p>{@code approach}'s coasting branch is the friction and the torque factor is only read on the
     * gaining branch, so the decay is the world's and not the engine's. Measured over 100 coasting ticks
     * from each vehicle's own top speed, the retained share agrees to within a float ulp of the
     * geometric {@code 0.98^100}.
     */
    @Test
    void aFullFurnaceDoesNotChangeTheCoastingDecayByOneUlp() {
        final MotorDrivingSimulator hot = MotorDrivingSimulator.sled();
        hot.run(WARM_UP_TICKS, MotorDrivingSimulator.THROTTLE);
        final float hotFrom = hot.latest().forwardSpeed();
        hot.run(100, MotorDrivingSimulator.COAST);

        final MotorDrivingSimulator cold = MotorDrivingSimulator.coldSled();
        cold.run(WARM_UP_TICKS, MotorDrivingSimulator.THROTTLE);
        final float coldFrom = cold.latest().forwardSpeed();
        cold.run(100, MotorDrivingSimulator.COAST);

        final float hotRetained = hot.latest().forwardSpeed() / hotFrom;
        final float coldRetained = cold.latest().forwardSpeed() / coldFrom;

        assertAll(
                // 0.98^100, which is the same figure as the speed retention below — a coincidence worth
                // naming so it does not read as a copy-paste: the shipped sled's frictionPerTick is 0.02
                // and its coastCoolPerTick is now 0.020, and both are geometric. Two unrelated keys that
                // happen to be equal, in two layers that never meet.
                () -> assertEquals(0.1326198F, hot.latest().heat(), 1.0E-6F,
                        "the furnace did cool while coasting: a fiftieth of what is left, 100 times"),
                () -> assertEquals(0.1326198F, hotRetained, 1.0E-6F),
                () -> assertEquals(0.1326198F, coldRetained, 1.0E-6F),
                () -> assertEquals(coldRetained, hotRetained, 1.0E-6F),
                () -> assertEquals((float) Math.pow(0.98D, 100.0D), hotRetained, 1.0E-6F)
        );
    }

    /**
     * What heat actually buys, and it is the torque rather than the top speed.
     *
     * <p>The gaining branch is the one place the torque factor is read, and on the shipped sled the
     * multiplier is 2 against the speed multiplier's 1.15. Measured from a corner speed of 0.21 back up to
     * the cold top speed: 14 ticks cold, 9 at half heat, 7 hot. So the furnace halves the corner-exit
     * recovery, which is a larger effect than the 15% of top speed and is where the owner's <em>"mejor va
     * a ir"</em> is actually felt.
     */
    @Test
    void heatHalvesTheCornerExitRecoveryWhichIsABiggerEffectThanTheTopSpeed() {
        final float[] heats = {0F, 0.5F, 1F};
        final int[] recovery = new int[heats.length];
        for (int index = 0; index < heats.length; index++) {
            final MotorDrivingSimulator s = MotorDrivingSimulator.sled();
            for (int step = 0; step < 400; step++) {
                s.forceHeat(heats[index]);
                s.step(MotorDrivingSimulator.THROTTLE);
            }
            while (s.latest().forwardSpeed() > 0.21F) {
                s.forceHeat(heats[index]);
                s.step(MotorDrivingSimulator.BRAKE);
            }
            int ticks = 0;
            while (s.latest().forwardSpeed() < COLD_TOP_SPEED && ticks < 500) {
                s.forceHeat(heats[index]);
                s.step(MotorDrivingSimulator.THROTTLE);
                ticks++;
            }
            recovery[index] = ticks;
        }

        assertAll(
                () -> assertEquals(14, recovery[0]),
                () -> assertEquals(9, recovery[1]),
                () -> assertEquals(7, recovery[2]),
                () -> assertEquals(2F, (float) recovery[0] / recovery[2], 0.001F)
        );
    }

    /**
     * And the same torque makes the burst arrive sooner, which compounds with the higher ceiling.
     *
     * <p>A 30-tick burst spends its first ticks climbing to the boosted target at the acceleration rate in
     * force. Cold that takes 12 of the 30; hot it takes 7, because the torque factor is 2 — so a hot sled
     * gets 23 ticks at a boosted top of 0.7245 where a cold one gets 18 at 0.63.
     */
    @Test
    void theBurstRampsInSevenTicksHotAndTwelveColdSoTheHotSledSpendsLongerAtItsCeiling() {
        final float[] heats = {0F, 1F};
        final int[] ramp = new int[heats.length];
        for (int index = 0; index < heats.length; index++) {
            final MotorDrivingSimulator s = MotorDrivingSimulator.sled();
            for (int step = 0; step < 400; step++) {
                s.forceHeat(heats[index]);
                s.step(MotorDrivingSimulator.THROTTLE);
            }
            final float target = COLD_TOP_SPEED * 1.5F * (1F + heats[index] * 0.15F);
            int ticks = 0;
            while (s.latest().forwardSpeed() < target * 0.999F && ticks < 60) {
                s.forceHeat(heats[index]);
                s.step(MotorDrivingSimulator.THROTTLE | MotorDrivingSimulator.BOOST);
                ticks++;
            }
            ramp[index] = ticks;
        }

        assertAll(
                () -> assertEquals(12, ramp[0]),
                () -> assertEquals(7, ramp[1]),
                () -> assertTrue(30 - ramp[1] > 30 - ramp[0],
                        "the hot sled spends five more of the thirty ticks at its ceiling")
        );
    }

    // ================================================================ the acceleration pitch

    /**
     * The furnace in the acceleration-pitch denominator exactly halves the published angle.
     *
     * <p>Which answers the one interaction a test could only get wrong by not looking for the right step.
     * While the throttle is held and the speed is climbing at the full rate the fraction is exactly one
     * with the heat in the denominator and above one without it, so both clamp to the ceiling and the two
     * forms are indistinguishable. They separate on a <em>partial</em> accelerating step — the one where
     * the speed closes on its target, which is where a boost ends or a hot hull tops out.
     *
     * <p>Measured over a 600-tick natural run on an otherwise identical
     * {@link MotorDrivingSimulator#boatProfile()} hull (accelerate, brake, accelerate, boost), the worst
     * separation is <strong>2.75 degrees</strong> of a 30-degree ceiling — 2.75 against 5.49 — at a heat
     * of exactly 1.0, where the ratio is the torque multiplier itself because <em>neither</em> form
     * saturates.
     *
     * <p>Those figures were 10.53 / 19.47 / a saturated 30 / 0.814 under the summed cooling law and
     * 13.62 / 16.38 / 30 / 0.832 before the heat law was repaired, and in neither case was the difference
     * this denominator. The worst partial step is whichever step the hull tops out on, and which one that
     * is depends on the heat the hull has as it closes — so a change to the <em>cooling</em> moves it. The
     * proportional cooling empties the furnace during the 20-tick brake phase (0.11 left, where the summed
     * law left 0.80), the hull re-warms to the ceiling on the long throttle phase that follows, and by
     * then it is topping out in a small final step rather than a 0.023 b/t one. Noting it because a reader
     * comparing passes would otherwise look for a change in the terrain layer, where there is none.
     *
     * <p>The durable half of this test is the other assertion: the angle the solver publishes <em>is</em>
     * the heat-scaled form, on every gaining step of the run and not only at the extreme.
     */
    @Test
    void theHeatInTheAccelerationPitchDenominatorHalvesTheAngleOnAPartialStep() {
        final VehicleProfile boat = MotorDrivingSimulator.boatProfile();
        final MotorDrivingSimulator s =
                new MotorDrivingSimulator(boat, MotorDrivingSimulator.sledSettings());

        float worst = 0F;
        float worstWith = 0F;
        float worstWithout = 0F;
        float worstHeat = 0F;
        int gainingSteps = 0;
        for (int index = 0; index < 600; index++) {
            final int bits;
            if (index < 300 || (index >= 320 && index < 500)) {
                bits = MotorDrivingSimulator.THROTTLE;
            } else if (index < 320) {
                bits = MotorDrivingSimulator.BRAKE;
            } else {
                bits = MotorDrivingSimulator.THROTTLE | MotorDrivingSimulator.BOOST;
            }
            final float speedBefore = s.state().forwardSpeedBlocksPerTick();
            final MotorDrivingSimulator.Sample taken = s.step(bits);
            if (Math.abs(taken.forwardSpeed()) < Math.abs(speedBefore)) {
                continue;
            }
            gainingSteps++;
            final float change = taken.forwardSpeed() - speedBefore;
            final float withHeat = 0.018F * boat.motor().torqueFactor(taken.heat());
            final float pitchWith = -Math.clamp(change / withHeat, -1F, 1F) * 30F;
            final float pitchWithout = -Math.clamp(change / 0.018F, -1F, 1F) * 30F;
            assertEquals(pitchWith, taken.pitchDegrees(), 1.0E-3F,
                    "the published pitch is the heat-scaled form, on tick " + taken.tick());
            if (Math.abs(pitchWith - pitchWithout) > worst) {
                worst = Math.abs(pitchWith - pitchWithout);
                worstWith = pitchWith;
                worstWithout = pitchWithout;
                worstHeat = taken.heat();
            }
        }

        final float measuredWorst = worst;
        final float measuredWith = worstWith;
        final float measuredWithout = worstWithout;
        final float measuredHeat = worstHeat;
        final int measuredGaining = gainingSteps;
        assertAll(
                () -> assertTrue(measuredGaining > 500,
                        "the run was mostly accelerating: " + measuredGaining + " gaining steps"),
                () -> assertEquals(2.7473F, measuredWorst, 1.0E-3F),
                () -> assertEquals(-2.7473F, measuredWith, 1.0E-3F),
                () -> assertEquals(-5.4947F, measuredWithout, 1.0E-3F),
                () -> assertEquals(1F, measuredHeat, 1.0E-3F),
                () -> assertEquals(2F, measuredWithout / measuredWith, 1.0E-3F,
                        "exactly the torque multiplier, because neither form saturates any more")
        );
    }

    // ================================================================ the heat law's own shape

    /**
     * Every per-tick rate the law can reach, measured off the solver and laid beside each other.
     *
     * <p>Three of the seven are the interaction, and the two of those three that used not to match the
     * requirement now do. {@code coast + drift} used to earn {@code +0.004} — exactly the full-throttle
     * rate, with the throttle released — and {@code brake + drift} used to lose only {@code 0.006}, half
     * the drastic cooling braking is supposed to be. Both followed from the cooling being a share of
     * <em>full scale</em>, which made an absolute drift gain comparable with it; as a share of the current
     * heat the same two coefficients leave the coast-drift <em>cooling</em> at any heat above
     * {@code driftHeat / coastCool} and leave the brake-drift keeping 95% of its cooling at the ceiling.
     *
     * <p>Every figure below is therefore the configured rate times the heat the step opened with, which
     * here is {@code 0.5}. The gains are unchanged, and that asymmetry is the whole law.
     */
    @Test
    void everyReachableHeatRateMeasuredOffTheSolver() {
        assertAll(
                () -> assertEquals(0.004F, rateFor(MotorDrivingSimulator.THROTTLE), EPSILON),
                () -> assertEquals(-0.010F, rateFor(MotorDrivingSimulator.COAST), 1.0E-5F),
                () -> assertEquals(-0.060F, rateFor(MotorDrivingSimulator.BRAKE), 1.0E-5F),
                () -> assertEquals(0.010F, rateFor(MotorDrivingSimulator.THROTTLE
                        | MotorDrivingSimulator.RIGHT | MotorDrivingSimulator.DRIFT), EPSILON),
                () -> assertEquals(-0.004F, rateFor(MotorDrivingSimulator.RIGHT
                        | MotorDrivingSimulator.DRIFT), 1.0E-5F),
                () -> assertEquals(-0.054F, rateFor(MotorDrivingSimulator.BRAKE
                        | MotorDrivingSimulator.RIGHT | MotorDrivingSimulator.DRIFT), 1.0E-5F),
                // The jump key alone is not a drift, by construction rather than by a branch.
                () -> assertEquals(-0.010F, rateFor(MotorDrivingSimulator.DRIFT), 1.0E-5F),
                () -> assertEquals(0.004F, rateFor(MotorDrivingSimulator.THROTTLE
                        | MotorDrivingSimulator.RIGHT), EPSILON)
        );
    }

    /** The rate the solver publishes for one step of {@code bits} from a warm, moving sled. */
    private static float rateFor(int bits) {
        final MotorDrivingSimulator s = MotorDrivingSimulator.sled();
        s.run(60, MotorDrivingSimulator.THROTTLE);
        s.forceHeat(0.5F);
        return s.step(bits).heatRate();
    }

    /**
     * Releasing the throttle and holding the drift key now earns 44% of what full throttle does.
     *
     * <h2>The finding, and the repair that closed it</h2>
     * <em>"si vas gas a fondo todo el tiempo entonces te recompensa"</em>. Full throttle used not to be
     * the unique reward: the drift gain is {@code 0.006} and the coast loss was {@code 0.002} of full
     * scale, so coasting through a drift netted {@code +0.004} — the throttle rate to the last digit — and
     * over the 69 ticks a coast-drift lasts the furnace gained 0.274 against full throttle's 0.276 while
     * the sled asked the engine for nothing at all.
     *
     * <p>The coast loss is now a share of the current heat, so the coast-drift has a <em>ceiling</em> at
     * {@code driftHeat / coastCool} = 0.30 instead of a rate. Driven from the same forced 0.5 over the
     * same 69 ticks it ends at 0.343 — on its way <em>down</em> toward 0.30 — against 0.776 for a held
     * throttle. The technique still works and still costs no speed; it is no longer a substitute for
     * commitment.
     */
    @Test
    void coastDriftingNowSettlesAtItsOwnCeilingRatherThanMatchingAHeldThrottle() {
        final int coastDrift = MotorDrivingSimulator.RIGHT | MotorDrivingSimulator.DRIFT;

        final MotorDrivingSimulator drifting = MotorDrivingSimulator.sled();
        drifting.run(WARM_UP_TICKS, MotorDrivingSimulator.THROTTLE);
        drifting.forceHeat(0.5F);
        int ticks = 0;
        while (ticks < 400) {
            if (!drifting.step(coastDrift).driftSide().isSide()) {
                break;
            }
            ticks++;
        }

        final MotorDrivingSimulator throttled = MotorDrivingSimulator.sled();
        throttled.run(WARM_UP_TICKS, MotorDrivingSimulator.THROTTLE);
        throttled.forceHeat(0.5F);
        throttled.run(ticks, MotorDrivingSimulator.THROTTLE);

        final MotorDrivingSimulator coasting = MotorDrivingSimulator.sled();
        coasting.run(WARM_UP_TICKS, MotorDrivingSimulator.THROTTLE);
        coasting.forceHeat(0.5F);
        coasting.run(ticks, MotorDrivingSimulator.COAST);

        final int measuredTicks = ticks;
        assertAll(
                () -> assertEquals(69, measuredTicks,
                        "a coast-drift lasts until the speed falls through the 0.12 gate"),
                () -> assertEquals(0.3426F, drifting.latest().heat(), 1.0E-4F),
                () -> assertEquals(0.7760F, throttled.latest().heat(), 1.0E-4F),
                () -> assertEquals(0.1240F, coasting.latest().heat(), 1.0E-4F),
                () -> assertEquals(0.441F, drifting.latest().heat() / throttled.latest().heat(),
                        1.0E-3F, "44% of a held throttle, against 99.7% before"),
                () -> assertTrue(drifting.latest().heat() > coasting.latest().heat(),
                        "the drift is still a real technique: it beats a plain coast by 0.22"),
                () -> assertTrue(drifting.latest().heat() > 0.30F,
                        "and 69 ticks is not yet all the way down to its 0.30 ceiling")
        );
    }

    /**
     * Brake-drifting now costs the brake 5% of its cooling, where it used to cost half of it.
     *
     * <h2>The finding, and the repair that closed it</h2>
     * <em>"frenar reduce drasticamente el calor a comparacion de simplemente dejar de acelerar"</em>. It
     * does — six times, at every heat — but the driver can also hold the drift key, and the drift gain is
     * added to the brake loss rather than excluded by it. Against a brake that removed {@code 0.012} of
     * full scale a tick, the drift's {@code 0.006} netted {@code -0.006}: brake-drifting kept
     * <strong>twice</strong> the heat for one extra key, while reaching the same speed, turning through
     * 70% more heading and cornering on a 41% smaller radius. Strictly dominant.
     *
     * <p>Against a brake that removes 12% of the <em>current</em> heat the same absolute gain is a
     * twentieth of it at the ceiling: measured over ten brake ticks from a redlined sled, the plain brake
     * removes 0.7215 of the gauge and the drifting one 0.6854 — the drift keeps <strong>95.0%</strong> of
     * the cooling. The extra heading is now paid for, with no key and no new branch.
     *
     * <p>The three non-heat figures are deliberately unchanged, and that is the point of asserting them
     * here: the drift is read on exactly two lines of the solver, one of which is the heat gain, so a
     * change to the cooling cannot touch the speed, the yaw or the radius.
     */
    @Test
    void brakeDriftingNowCostsTheBrakeFivePercentOfItsCoolingAndStillCornersBetter() {
        final float[] lost = new float[2];
        final float[] speed = new float[2];
        final float[] yaw = new float[2];
        final double[] radius = new double[2];
        final boolean[] drifting = {false, true};

        for (int index = 0; index < drifting.length; index++) {
            final MotorDrivingSimulator s = MotorDrivingSimulator.sled();
            s.run(WARM_UP_TICKS, MotorDrivingSimulator.THROTTLE);
            final float heatBefore = s.latest().heat();
            final float yawBefore = s.totalYawTravelled();
            s.run(10, MotorDrivingSimulator.BRAKE | MotorDrivingSimulator.RIGHT
                    | (drifting[index] ? MotorDrivingSimulator.DRIFT : 0));
            lost[index] = heatBefore - s.latest().heat();
            speed[index] = s.latest().forwardSpeed();
            yaw[index] = s.totalYawTravelled() - yawBefore;
            radius[index] = MotorDrivingSimulator.radiusBlocks(s.latest());
        }

        assertAll(
                () -> assertEquals(0.7215F, lost[0], 1.0E-4F),
                () -> assertEquals(0.6854F, lost[1], 1.0E-4F),
                () -> assertEquals(0.950F, lost[1] / lost[0], 0.001F,
                        "the drift keeps 95.0% of the cooling, against 50.0% before"),
                () -> assertEquals(speed[0], speed[1], 0F, "a drift still costs no speed"),
                () -> assertEquals(19.5038F, yaw[0], 1.0E-3F),
                () -> assertEquals(33.1564F, yaw[1], 1.0E-3F),
                () -> assertEquals(4.1546D, radius[0], 0.001D),
                () -> assertEquals(2.4439D, radius[1], 0.001D)
        );
    }

    /**
     * The furnace now has a stable intermediate equilibrium, and the two coefficients predict it exactly.
     *
     * <h2>The finding, and the repair that closed it</h2>
     * The law used to be a signed constant rate with no term proportional to the heat, so there was no
     * partial level it settled at — above a break-even duty it climbed to the ceiling and below it fell to
     * nothing. The break-even was exactly {@code coastCool / (throttleHeat + coastCool)} of the ticks on
     * throttle, one tick in three for the shipped rates. Measured over 1200 ticks: one throttle tick in
     * two reached 0.998, one in three sat on the knife edge at a peak of 0.004, and one in four never left
     * zero. An intermediate reading was a transient and never a setting.
     *
     * <p>With the loss a share of the current heat the map over one duty cycle is
     * {@code h -> (h + throttleHeat) . (1 - coastCool)^(period - 1)}, a contraction, so every duty has
     * exactly one fixed point:
     *
     * <pre>{@code throttleHeat . r^(period - 1) / (1 - r^(period - 1))     where r = 1 - coastCool}</pre>
     *
     * Driven, the four duties settle at 0.196, 0.097, 0.064 and 0.038 — each agreeing with that closed
     * form to six decimals, strictly ordered by duty, and none of them a rail. There is no break-even duty
     * left to state, which is why this test asserts the fixed point rather than a crossing.
     *
     * <p>The 250-tick warm-up is untouched, as it must be: a held throttle takes no cooling branch at all.
     */
    @Test
    void everyThrottleDutyHasOneStableEquilibriumThatTheCoefficientsPredict() {
        final int[] periods = {2, 3, 4, 6};
        final float[] after = new float[periods.length];
        final float[] predicted = new float[periods.length];
        for (int index = 0; index < periods.length; index++) {
            final int period = periods[index];
            final MotorDrivingSimulator s = MotorDrivingSimulator.sled();
            s.run(1200, tick -> tick % period == 0 ? MotorDrivingSimulator.THROTTLE
                    : MotorDrivingSimulator.COAST);
            after[index] = s.latest().heat();
            predicted[index] = equilibrium(period);
        }

        final MotorDrivingSimulator flatOut = MotorDrivingSimulator.sled();
        int toRedline = 0;
        while (flatOut.latest().heat() < 1F && toRedline < 2000) {
            flatOut.step(MotorDrivingSimulator.THROTTLE);
            toRedline++;
        }
        final int measuredToRedline = toRedline;

        assertAll(
                () -> assertEquals(0.1960F, after[0], 1.0E-4F, "one throttle tick in two"),
                () -> assertEquals(0.0970F, after[1], 1.0E-4F, "one in three, which used to be the"
                        + " knife edge and is now just another interior point"),
                () -> assertEquals(0.0640F, after[2], 1.0E-4F),
                () -> assertEquals(0.0376F, after[3], 1.0E-4F),
                () -> {
                    for (int index = 0; index < periods.length; index++) {
                        assertEquals(predicted[index], after[index], 1.0E-5F,
                                "the closed form predicts the driven heat at one tick in "
                                        + periods[index]);
                    }
                },
                () -> assertTrue(after[0] > after[1] && after[1] > after[2] && after[2] > after[3],
                        "strictly ordered by commitment, which two rails could not express"),
                () -> assertTrue(after[0] < 1F && after[3] > 0F, "and none of them is a rail"),
                () -> assertEquals(250, measuredToRedline, "12.5 seconds from cold to redline")
        );
    }

    /**
     * The heat a "one throttle tick in {@code period}" duty settles at, from the coefficients alone.
     *
     * @param period the cycle length, of which one tick is on the throttle
     * @return the fraction of full scale
     */
    private static float equilibrium(int period) {
        final double retained = Math.pow(1.0D - 0.020F, period - 1);
        return (float) (0.004F * retained / (1.0D - retained));
    }

    // ================================================================ the rails and the gates

    /**
     * A full furnace cannot reach the reverse drift gate, and the margin is one configuration key.
     *
     * <p>{@code sled.yml}'s own comment says "the 0.08 reverse top speed can never reach [the 0.12 gate] —
     * a reverse drift is unreachable unless you lower this on purpose". With heat on the reverse rail that
     * is no longer a property of the two keys alone: the reverse top becomes {@code 0.08 x 1.15 = 0.092},
     * still short, but the gate is reached at a speed multiplier of 1.5 and {@code vehicle.yml}'s
     * {@code heat.maxSpeedMultiplier} ceiling is 1.15. So the claim holds on the shipped configuration and
     * holds <em>because</em> of that ceiling rather than by construction.
     */
    @Test
    void aFullFurnaceCannotReachTheReverseDriftGateAndTheMarginIsTheOperatorsCeiling() {
        final MotorDrivingSimulator s = MotorDrivingSimulator.sled();
        s.forceHeat(1F);
        for (int index = 0; index < 200; index++) {
            s.forceHeat(1F);
            s.step(MotorDrivingSimulator.BRAKE);
        }
        s.forceHeat(1F);
        final MotorDrivingSimulator.Sample reversing = s.step(MotorDrivingSimulator.BRAKE
                | MotorDrivingSimulator.RIGHT | MotorDrivingSimulator.DRIFT);

        assertAll(
                // 0.08 x 1.147: the step's own cooling takes 2% off the forced 1.0 before the rail is
                // computed, so the reachable reverse top is a shade under the product of the two keys.
                () -> assertEquals(-0.0918F, reversing.forwardSpeed(), 1.0E-4F),
                () -> assertFalse(reversing.driftSide().isSide(), "no reverse drift"),
                () -> assertTrue(0.08F * 1.15F < 0.12F, "the shipped multiplier keeps it short"),
                () -> assertEquals(1.5F, 0.12F / 0.08F, EPSILON,
                        "and 1.5 is where it would become reachable, which the bounds refuse")
        );
    }

    /**
     * A manual furnace whose fireman stops stoking decays its speed with the target, not at the brake.
     *
     * <p>The one case where heat <em>falls</em> while the throttle is held, which is unreachable under
     * {@code AUTOMATIC} (a held throttle always gains) and is the case {@code VehicleSolver}'s own note
     * about the rails is written for. Measured: the target falls by 0.00315 a tick, which is well inside
     * the braking step of 0.030, so the speed tracks the target exactly rather than being clamped down by
     * either rail — no cliff, and the braking rate never enters it.
     */
    @Test
    void aManualFurnaceGoingOutUnderThrottleLetsTheSpeedTrackItsTargetRatherThanTheBrake() {
        final MotorResponse manual = MotorResponse.builder()
                .transmission(MotorTransmission.MANUAL)
                .manualHeatBlend(0.05F)
                .speedMultiplier(1.15F)
                .torqueMultiplier(2.0F)
                .build();
        final MotorDrivingSimulator s = new MotorDrivingSimulator(
                MotorDrivingSimulator.sledProfile(manual), MotorDrivingSimulator.sledSettings());
        s.stoke(1F);
        s.run(400, MotorDrivingSimulator.THROTTLE);
        final float stoked = s.latest().forwardSpeed();

        s.stoke(0F);
        final float before = s.state().forwardSpeedBlocksPerTick();
        final MotorDrivingSimulator.Sample cooling = s.step(MotorDrivingSimulator.THROTTLE);
        final float delta = before - cooling.forwardSpeed();

        assertAll(
                () -> assertEquals(1F, s.state().heat() + 0.05F, 1.0E-4F,
                        "the blend of 0.05 took exactly a twentieth off the first cooling tick"),
                () -> assertEquals(HOT_TOP_SPEED, stoked, 1.0E-4F),
                () -> assertEquals(0.00315F, delta, 1.0E-5F),
                () -> assertTrue(delta < 0.030F,
                        "the braking rate is never the binding constraint, so there is no cliff"),
                () -> assertEquals(COLD_TOP_SPEED * (1F + 0.95F * 0.15F),
                        cooling.forwardSpeed(), 1.0E-4F,
                        "the speed is exactly this step's target")
        );
    }

    /**
     * One four-tick step agrees with four one-tick steps, inside one regime.
     *
     * <p>The regime being "the throttle held, the speed below its target", which is the one a loaded
     * server spends its time in. The heat and the speed agree to a float ulp; the distance differs by
     * 0.8%, which is the displacement being integrated from the speed at the <em>end</em> of each step and
     * is a property of the closed form rather than of the motor.
     */
    @Test
    void oneFourTickStepAgreesWithFourOneTickStepsInsideOneRegime() {
        final MotorDrivingSimulator fine = MotorDrivingSimulator.sled();
        final MotorDrivingSimulator coarse = MotorDrivingSimulator.sled();
        fine.run(200, MotorDrivingSimulator.THROTTLE);
        for (int index = 0; index < 50; index++) {
            coarse.step(MotorDrivingSimulator.THROTTLE, 4F);
        }

        assertAll(
                () -> assertEquals(fine.latest().heat(), coarse.latest().heat(), 1.0E-5F),
                () -> assertEquals(fine.latest().forwardSpeed(), coarse.latest().forwardSpeed(),
                        1.0E-5F),
                () -> assertEquals(fine.distanceTravelled(), coarse.distanceTravelled(), 1.0D)
        );
    }

    /**
     * A grade under the sled while it drifts: the two angles compose and neither exceeds its ceiling.
     *
     * <p>The slope pitch and the drift bank are written by the same step and blended by the same two
     * rates, so a sled drifting uphill is the one state where both of the terrain layer's angles are
     * non-zero at once. Driven on a 0.5-block grade, the roll reaches its 34.16-degree drift aim and the
     * pitch its 30-degree ceiling scaled by the grade, hot and cold alike — and the pitch is unaffected by
     * the furnace, correctly, because {@code GROUND} does not pitch from acceleration and a hillside does
     * not get steeper because an engine got hot.
     */
    @Test
    void aDriftOnAGradeComposesTheRollAndThePitchWithoutEitherLeavingItsCeiling() {
        final float[] peakBanks = new float[2];
        final float[] peakPitches = new float[2];
        final float[] peakSpeeds = new float[2];
        final boolean[] motored = {false, true};

        for (int index = 0; index < motored.length; index++) {
            final MotorDrivingSimulator s = motored[index]
                    ? MotorDrivingSimulator.sled()
                    : MotorDrivingSimulator.coldSled();
            s.groundAhead(0.5D);
            s.run(WARM_UP_TICKS, MotorDrivingSimulator.THROTTLE);
            s.run(60, MotorDrivingSimulator.THROTTLE | MotorDrivingSimulator.RIGHT
                    | MotorDrivingSimulator.DRIFT);
            peakBanks[index] = s.peakAbsoluteBank();
            peakPitches[index] = s.peakAbsolutePitch();
            peakSpeeds[index] = s.peakSpeed();
        }

        assertAll(
                // The drift aim is 28 x 1.22 = 34.16, and a first-order blend cannot pass it.
                () -> assertTrue(peakBanks[1] <= 34.16F + EPSILON,
                        "the roll aim was exceeded: " + peakBanks[1]),
                () -> assertEquals(peakBanks[0], peakBanks[1], 0F,
                        "and the roll is the same hot and cold, on a grade as on the flat"),
                // Half a block over the one-block probe run is a grade of 0.5, so half the ceiling.
                () -> assertEquals(15F, peakPitches[1], 1.0E-2F),
                () -> assertEquals(peakPitches[0], peakPitches[1], 0F),
                () -> assertEquals(COLD_TOP_SPEED, peakSpeeds[0], EPSILON),
                () -> assertEquals(HOT_TOP_SPEED, peakSpeeds[1], EPSILON)
        );
    }

    /**
     * Nothing in the composition produces a non-finite angle or escapes its rail, under random keys.
     *
     * <p>Thirty-two thousand steps of uniformly random seven-bit input over the shipped sled and the same
     * sled with {@link MotorResponse#NONE}, which reaches every combination of throttle, brake, both
     * steering keys, the drift key and the boost key in every order. The heat stays in {@code [0, 1]}, the
     * speed inside the hottest boosted rail, the roll inside the operator's 45-degree ceiling, and every
     * published float is finite. This is the test that would catch a {@code 0/0} introduced by a future
     * term, which is the failure mode {@code requireBankIsDrivable} exists for.
     */
    @Test
    void thirtyTwoThousandRandomKeyStepsStayFiniteAndInsideEveryRail() {
        final Random random = new Random(20261204L);
        final VehicleProfile[] profiles = {
                MotorDrivingSimulator.sledProfile(),
                MotorDrivingSimulator.sledProfile(MotorResponse.NONE),
        };
        int steps = 0;
        for (final VehicleProfile profile : profiles) {
            for (int run = 0; run < 40; run++) {
                final MotorDrivingSimulator s =
                        new MotorDrivingSimulator(profile, MotorDrivingSimulator.sledSettings());
                for (int index = 0; index < 400; index++) {
                    final MotorDrivingSimulator.Sample taken = s.step(random.nextInt(128));
                    steps++;
                    assertTrue(Float.isFinite(taken.heat())
                                    && taken.heat() >= 0F && taken.heat() <= 1F,
                            "heat left the unit range: " + taken);
                    assertTrue(Float.isFinite(taken.bankDegrees())
                                    && Math.abs(taken.bankDegrees()) <= 45F,
                            "the roll left the operator's ceiling: " + taken);
                    assertTrue(Float.isFinite(taken.pitchDegrees()), "a non-finite pitch: " + taken);
                    assertTrue(Float.isFinite(taken.forwardSpeed())
                                    && Math.abs(taken.forwardSpeed()) <= 0.7245F + 1.0E-4F,
                            "the speed left the hottest boosted rail: " + taken);
                    assertTrue(Float.isFinite(taken.heatRate()), "a non-finite rate: " + taken);
                }
            }
        }
        assertEquals(32000, steps);
    }

    /**
     * And the cold identity, end to end: a furnace that never lights is the sled that shipped before one.
     *
     * <p>Asserted here rather than left to {@code MotorBackCompatTest} because that suite holds one step
     * still. This one drives 400 ticks of a scripted corner — straight, turn, drift, brake, boost — and
     * compares a {@link MotorResponse#NONE} sled against one carrying the shipped sled's <em>non-neutral
     * multipliers</em> with all four driving rates set to zero, so its heat is zero on every step and the
     * two factors are {@code 1F} exactly. Every published float agrees <strong>bit for bit</strong>, which
     * is the strong form of "heat is earned extra and never a derate": a 1.15 and a 2.0 sitting on the
     * profile cost nothing at all until something lights the fire.
     */
    @Test
    void aSledWhoseFurnaceNeverLightsIsBitForBitTheOneThatShippedBeforeIt() {
        final MotorResponse unlit = MotorResponse.builder()
                .speedMultiplier(1.15F)
                .torqueMultiplier(2.0F)
                .build();
        final MotorDrivingSimulator none = MotorDrivingSimulator.coldSled();
        final MotorDrivingSimulator cold = new MotorDrivingSimulator(
                MotorDrivingSimulator.sledProfile(unlit), MotorDrivingSimulator.sledSettings());

        for (int index = 0; index < 400; index++) {
            final int bits = switch (index / 80) {
                case 0 -> MotorDrivingSimulator.THROTTLE;
                case 1 -> MotorDrivingSimulator.THROTTLE | MotorDrivingSimulator.RIGHT;
                case 2 -> MotorDrivingSimulator.THROTTLE | MotorDrivingSimulator.RIGHT
                        | MotorDrivingSimulator.DRIFT;
                case 3 -> MotorDrivingSimulator.BRAKE;
                default -> MotorDrivingSimulator.THROTTLE | MotorDrivingSimulator.BOOST;
            };
            final MotorDrivingSimulator.Sample a = none.step(bits);
            final MotorDrivingSimulator.Sample b = cold.step(bits);
            assertEquals(0F, b.heat(), 0F, "the unlit furnace stayed out on tick " + index);
            assertEquals(a.forwardSpeed(), b.forwardSpeed(), 0F, "speed on tick " + index);
            assertEquals(a.yawDegrees(), b.yawDegrees(), 0F, "heading on tick " + index);
            assertEquals(a.bankDegrees(), b.bankDegrees(), 0F, "roll on tick " + index);
            assertSame(a.driftSide(), b.driftSide(), "drift side on tick " + index);
        }
    }
}
