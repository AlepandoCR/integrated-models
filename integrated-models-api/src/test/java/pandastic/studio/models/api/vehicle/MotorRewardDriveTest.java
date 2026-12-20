package pandastic.studio.models.api.vehicle;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Locale;
import java.util.function.IntFunction;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <em>"Cuanto más caliente esté, mejor va a ir"</em> and <em>"si vas gas a fondo todo el tiempo entonces
 * te recompensa"</em>, measured as time and distance over long runs on the shipped sled's own numbers.
 *
 * <h2>What a test of a reward has to be</h2>
 * Not a multiplication. The question is whether a rider can feel it, so every figure here is in a unit a
 * rider has: ticks to fill the furnace, blocks per second, ticks round a 400-block lap, blocks of lead
 * after one second off the line. The control is always the <em>same chassis</em> with
 * {@link MotorResponse#NONE} — the sled the owner drove before the furnace existed — so a difference
 * between the two is the furnace and cannot be anything else.
 *
 * <h2>Three of these tests were balance findings, and the review acted on all three at once</h2>
 * The furnace was always strongly perceptible and the 15% top-speed envelope was never the limiting
 * factor — the doubled torque does most of the work. What the coefficients did <em>not</em> do was
 * separate driving styles: the cooling was a share of <em>full scale</em>, so a corner cost 4% of the
 * gauge, any style on the throttle more than a third of the time saturated at the ceiling, and committing
 * to it bought about four blocks a minute against a driver who lifted. The three tests below carried those
 * figures so a review would have numbers to move against.
 *
 * <p>It moved them with one expression: the cooling is now a share of the <em>current</em> heat, so the
 * law has a fixed point for every style instead of only the two rails. Each test is kept and re-pointed
 * at the property rather than at the figure —
 * {@link #commitmentNowBuysTwentySevenBlocksAMinuteAgainstADriverWhoLifts()},
 * {@link #everyThrottleDutyHasItsOwnEquilibriumHeat()} and
 * {@link #aOneSecondLiftCostsAThirdOfTheGauge()} — and
 * {@link #theFurnacesGainIsMonotoneInCommitment()} is new, because the defect those three were symptoms of
 * was a reward that paid the <em>least</em> committed style the most.
 *
 * <p>{@link #brakingForCornersKeepsTheFurnaceCold()} is the owner's asymmetry doing the work it was asked
 * to do, and it long predates the above: it was what the heat-law repair bought.
 */
class MotorRewardDriveTest {

    /** How close two figures that have accumulated over hundreds of steps have to be. */
    private static final float EPSILON = 1.0E-4F;

    /** How close two accumulated distances in blocks have to be. */
    private static final double BLOCKS_EPSILON = 1.0E-2D;

    // ------------------------------------------------------------- what it costs to earn

    @Test
    @DisplayName("full throttle from cold needs 250 ticks — 12.5 seconds — to fill the furnace")
    void fullThrottleFromColdNeedsTwoHundredAndFiftyTicksToFillTheFurnace() {
        // The price of the reward, in the unit the owner stated it in ("un tiempo"). The two band
        // thresholds the shipped HUD colours by are pinned beside it, because what a rider sees is the
        // band changing rather than the fraction.
        final VehicleDriveSim.Trace flatOut = VehicleDriveSim.drive(ShippedSledFixture.sled(), 300,
                VehicleDriveSim.holding(VehicleDriveSim.fullThrottle()));

        assertAll(
                () -> assertEquals(250, flatOut.ticksToReachHeat(1F).orElseThrow()),
                () -> assertEquals(12.5F, 250F / ShippedSledFixture.TICKS_PER_SECOND, EPSILON),
                () -> assertEquals(63, flatOut.ticksToReachHeat(0.25F).orElseThrow(),
                        "out of the cold band after 3.15 s"),
                () -> assertEquals(150, flatOut.ticksToReachHeat(0.6F).orElseThrow(),
                        "into the hot band after 7.5 s")
        );
    }

    // ------------------------------------------------------------- what it buys

    @Test
    @DisplayName("a full furnace is worth 15% of top speed and exactly double the torque")
    void aFullFurnaceIsWorthFifteenPercentOfTopSpeedAndDoubleTheTorque() {
        // Measured at the solver's own output rather than from the profile's product, which is what
        // proves the heat reaches the speed through all three of its sites: a build that scaled only the
        // target would be clamped straight back to 0.42 by approach's last line.
        final VehicleDriveSim.Trace hot = VehicleDriveSim.drive(ShippedSledFixture.sled(), 600,
                VehicleDriveSim.holding(VehicleDriveSim.fullThrottle()));
        final VehicleDriveSim.Trace cold = VehicleDriveSim.drive(
                ShippedSledFixture.sledWithoutMotor(), 600,
                VehicleDriveSim.holding(VehicleDriveSim.fullThrottle()));
        final VehicleDriveSim.Trace hotFromRest = VehicleDriveSim.drive(ShippedSledFixture.sled(),
                VehicleDriveSim.rollingAt(0F, 1F), 60,
                VehicleDriveSim.holding(VehicleDriveSim.fullThrottle()));

        assertAll(
                () -> assertEquals(0.483F, hot.peakSpeed(), EPSILON),
                () -> assertEquals(ShippedSledFixture.TOP_SPEED, cold.peakSpeed(), EPSILON),
                () -> assertEquals(ShippedSledFixture.HEAT_SPEED_MULTIPLIER,
                        hot.peakSpeed() / cold.peakSpeed(), EPSILON),
                () -> assertEquals(9.66F, hot.peakSpeed() * ShippedSledFixture.TICKS_PER_SECOND,
                        EPSILON, "9.66 blocks a second against 8.40"),
                () -> assertEquals(12, hotFromRest.ticksToReachSpeed(0.41F).orElseThrow(),
                        "and a full furnace halves the time to speed"),
                () -> assertEquals(23, cold.ticksToReachSpeed(0.41F).orElseThrow())
        );
    }

    @Test
    @DisplayName("all four heat insertion sites are live and separable")
    void allFourHeatInsertionSitesAreLiveAndSeparable() {
        // Heat reaches the speed through THREE sites — the target, the rail handed to the integrator and
        // the clamp inside it — and the torque through ONE, the gaining branch. A build that did only
        // some of them produces either no visible effect or a capped one, so each half is isolated by
        // neutralising the other multiplier: "nothing happened" then becomes distinguishable from "one
        // of the two happened".
        final StringBuilder table = new StringBuilder("furnace              top  ticks\n");
        table.append(isolate("speed only", ShippedSledFixture.furnaceWithSpeedOnly()));
        table.append(isolate("torque only", ShippedSledFixture.furnaceWithTorqueOnly()));
        table.append(isolate("both", ShippedSledFixture.furnace()));
        table.append(isolate("neither", ShippedSledFixture.furnaceThatBuysNothing()));

        assertEquals("""
                furnace              top  ticks
                speed only          0.483     23
                torque only         0.420     12
                both                0.483     12
                neither             0.420     23
                """, table.toString());
    }

    @Test
    @DisplayName("the torque is what a rider feels first and the top speed is what they feel later")
    void theTorqueIsWhatARiderFeelsFirstAndTheTopSpeedIsWhatTheyFeelLater() {
        // The answer to "is 15% enough to be felt": the question is mis-aimed, because the 15% is not
        // what carries the feel. Off the line a full furnace covers exactly twice the ground in half a
        // second and is nearly three blocks ahead after one, and that advantage decays into the 15% over
        // about ten seconds. So the lever for "it should feel more earned" is the cooling side or the
        // torque, never heat.maxSpeedMultiplier — which simulation.yml's step budget pins at 1.15 anyway.
        final VehicleDriveSim.Trace hot = VehicleDriveSim.drive(ShippedSledFixture.sled(),
                VehicleDriveSim.rollingAt(0F, 1F), 200,
                VehicleDriveSim.holding(VehicleDriveSim.fullThrottle()));
        final VehicleDriveSim.Trace cold = VehicleDriveSim.drive(
                ShippedSledFixture.sledWithoutMotor(), 200,
                VehicleDriveSim.holding(VehicleDriveSim.fullThrottle()));

        assertAll(
                () -> assertEquals(1.980D, hot.distanceAfterTicks(10F), BLOCKS_EPSILON),
                () -> assertEquals(0.990D, cold.distanceAfterTicks(10F), BLOCKS_EPSILON),
                () -> assertEquals(2.000D,
                        hot.distanceAfterTicks(10F) / cold.distanceAfterTicks(10F), 1.0E-3D,
                        "exactly twice the ground after half a second"),
                () -> assertEquals(2.877D,
                        hot.distanceAfterTicks(20F) - cold.distanceAfterTicks(20F), BLOCKS_EPSILON,
                        "and 2.88 blocks of lead after one"),
                () -> assertEquals(1.761D,
                        hot.distanceAfterTicks(20F) / cold.distanceAfterTicks(20F), 1.0E-3D,
                        "the ratio is already decaying at one second")
        );
    }

    @Test
    @DisplayName("heat halves the corner-exit recovery, which is a bigger effect than the top speed")
    void heatHalvesTheCornerExitRecovery() {
        // The figure a rider meets on every corner of every lap, where the top speed only shows up on a
        // straight long enough to reach it. Exactly 2.0x, because the torque multiplier is 2.0 and the
        // recovery is spent entirely in the gaining branch.
        assertAll(
                () -> assertEquals(12, recoveryTicks(ShippedSledFixture.sledWithoutMotor(), 0F),
                        "no furnace: 12 ticks from half speed back to full"),
                () -> assertEquals(8, recoveryTicks(ShippedSledFixture.sled(), 0.5F)),
                () -> assertEquals(6, recoveryTicks(ShippedSledFixture.sled(), 1F),
                        "a full furnace: 6 ticks, exactly half")
        );
    }

    // ------------------------------------------------------------- what it buys over a lap

    @Test
    @DisplayName("the furnace is worth 5.5 seconds on a 400-block lap — 11.4% — against the same sled cold")
    void theFurnaceIsWorthFiveAndAHalfSecondsOnAFourHundredBlockLap() {
        // The headline perceptibility figure. Eleven per cent of a lap time is not marginal: on the same
        // chassis, flat out from a standing start, the furnace crosses 400 blocks 110 ticks sooner.
        final int withFurnace = ticksToCover(ShippedSledFixture.sled(), 400D,
                VehicleDriveSim.holding(VehicleDriveSim.fullThrottle()));
        final int without = ticksToCover(ShippedSledFixture.sledWithoutMotor(), 400D,
                VehicleDriveSim.holding(VehicleDriveSim.fullThrottle()));

        assertAll(
                () -> assertEquals(854, withFurnace, "42.70 s"),
                () -> assertEquals(964, without, "48.20 s"),
                () -> assertEquals(5.50F, (without - withFurnace) / ShippedSledFixture.TICKS_PER_SECOND,
                        EPSILON),
                () -> assertEquals(0.1141F, (without - withFurnace) / (float) without, 1.0E-3F)
        );
    }

    @Test
    @DisplayName("a minute flat out is 68 blocks further with the furnace than without")
    void aMinuteFlatOutIsSixtyEightBlocksFurtherWithTheFurnace() {
        // The same reward stated as a gap rather than as a time, which is the form a rider on a circuit
        // actually experiences it in — they are not timing themselves, they are looking at somebody else.
        final double withFurnace = VehicleDriveSim.drive(ShippedSledFixture.sled(), 1_200,
                VehicleDriveSim.holding(VehicleDriveSim.fullThrottle())).distanceBlocks();
        final double without = VehicleDriveSim.drive(ShippedSledFixture.sledWithoutMotor(), 1_200,
                VehicleDriveSim.holding(VehicleDriveSim.fullThrottle())).distanceBlocks();

        assertAll(
                () -> assertEquals(567.152D, withFurnace, BLOCKS_EPSILON),
                () -> assertEquals(499.308D, without, BLOCKS_EPSILON),
                () -> assertEquals(67.844D, withFurnace - without, BLOCKS_EPSILON, "+13.6%"),
                () -> assertEquals(12.600D, rollingStartGainBlocks(), BLOCKS_EPSILON,
                        "and from a rolling start at each sled's own top speed, 12.6 blocks in ten"
                                + " seconds — which is the 15% on its own, with no torque in it")
        );
    }

    // ------------------------------------------------------------- the balance findings

    @Test
    @DisplayName("commitment now buys 27 blocks a minute against a driver who lifts for corners")
    void commitmentNowBuysTwentySevenBlocksAMinuteAgainstADriverWhoLifts() {
        // THE OWNER'S ONE CAPITALISED REQUIREMENT, as the figure that used to contradict it. The gap
        // between flat out and a four-corners-a-lap style was 34 blocks a minute, of which the FURNACE
        // contributed 4.3 — the rest was the chassis, and the same pair with no furnace on either sled was
        // 30 blocks apart. The furnace's own contribution to commitment was 0.44 s a minute, because the
        // lifting driver redlined too.
        //
        // With the cooling proportional, a 20-tick lift costs a third of the gauge instead of 4% of it, so
        // the lifting driver settles around 0.72 and never sees the ceiling. The furnace's own
        // contribution is 27.19 blocks a minute — a factor of 6.4 — and this is the measurement that
        // decided the coast rate: the same column reads 15.80 at 0.014, 24.00 at 0.018 and 36.11 at 0.028.
        final double committed = minuteOf(ShippedSledFixture.sled(),
                VehicleDriveSim.holding(VehicleDriveSim.fullThrottle()));
        final double lifting = minuteOf(ShippedSledFixture.sled(), fourCornersALap());
        final double committedCold = minuteOf(ShippedSledFixture.sledWithoutMotor(),
                VehicleDriveSim.holding(VehicleDriveSim.fullThrottle()));
        final double liftingCold = minuteOf(ShippedSledFixture.sledWithoutMotor(), fourCornersALap());

        assertAll(
                () -> assertEquals(567.152D, committed, BLOCKS_EPSILON,
                        "the committed driver is bit-identical: a held throttle takes no cooling branch"),
                () -> assertEquals(509.949D, lifting, BLOCKS_EPSILON),
                () -> assertEquals(57.204D, committed - lifting, BLOCKS_EPSILON),
                () -> assertEquals(30.016D, committedCold - liftingCold, BLOCKS_EPSILON,
                        "the chassis' own share of the gap is unchanged, as it must be"),
                () -> assertEquals(27.188D, (committed - lifting) - (committedCold - liftingCold),
                        1.0E-2D, "so the furnace is worth 27.19 blocks a minute of commitment"),
                () -> assertEquals(0.720F, VehicleDriveSim.drive(ShippedSledFixture.sled(), 1_200,
                        fourCornersALap()).peakHeat(), 1.0E-3F,
                        "because the driver who lifts for every corner no longer reaches the ceiling")
        );
    }

    @Test
    @DisplayName("every throttle duty has its own equilibrium heat, which the two coefficients predict")
    void everyThrottleDutyHasItsOwnEquilibriumHeat() {
        // THE REPLACEMENT for "no throttle duty above one in three stays off the rail", and it asserts a
        // different KIND of thing on purpose rather than the same claim at a new number.
        //
        // The old test pinned a break-even duty of exactly coastCool / (throttleHeat + coastCool) = 1/3.
        // That figure existed because the law was a sum of signed constants: its map from one lap to the
        // next had slope exactly one, so the only fixed points were the two rails and the duty that
        // separated them was the one where the two constants cancelled. Above it every style saturated,
        // below it none lit at all, and the gauge was bimodal — two of its eleven readings on a real lap.
        // Re-pointing that test at a new break-even duty would assert a property the law no longer has.
        //
        // What it has instead is an interior, and the honest pin is the fixed point itself. Over a cycle
        // of `on` ticks at the throttle (an absolute gain, no cooling) and `off` ticks coasting (a
        // geometric decay), the heat at the end of the off leg maps h -> (h + g.on).r^off, whose fixed
        // point is
        //
        //     g . on . r^off / (1 - r^off)        where r = 1 - coastCool
        //
        // — a different value for every duty, monotone in it, and derived from the two coefficients with
        // nothing measured. The test drives six duties and asserts the driven heat converges to exactly
        // that, which is a claim no retune can satisfy by accident.
        final StringBuilder table = new StringBuilder("duty      peak  final  predicted\n");
        for (final int[] cycle : new int[][]{{20, 20}, {40, 40}, {60, 20}, {60, 60}, {40, 80}, {30, 90}}) {
            table.append(duty(cycle[0], cycle[1]));
        }

        assertAll(
                () -> assertEquals("""
                        duty      peak  final  predicted
                        20/20    0.241  0.161      0.161
                        40/40    0.289  0.129      0.129
                        60/20    0.722  0.482      0.482
                        60/60    0.342  0.102      0.102
                        40/80    0.200  0.040      0.040
                        30/90    0.143  0.023      0.023
                        """, table.toString()),
                // And the fixed points are strictly ordered by commitment, which is what "an interior"
                // buys and what the two rails could not express at any coefficient.
                () -> assertTrue(equilibrium(60, 20) > equilibrium(40, 40), "60/20 is hotter than 40/40"),
                () -> assertTrue(equilibrium(40, 40) > equilibrium(40, 80)),
                () -> assertTrue(equilibrium(40, 80) > equilibrium(30, 90)),
                () -> assertTrue(equilibrium(60, 20) < 1F,
                        "and none of them is the ceiling, which only a held throttle reaches")
        );
    }

    @Test
    @DisplayName("a one-second lift costs a third of the gauge, where it used to cost 4%")
    void aOneSecondLiftCostsAThirdOfTheGauge() {
        // THE COEFFICIENT BEHIND BOTH FINDINGS ABOVE, and the measurement that chose 0.020. Lifting off
        // for a corner used to cost so little — 4% of the gauge for a whole second — that the gauge could
        // not tell a committed driver from a normal one. A twenty-tick corner lift now costs 33.2%, the
        // half-life coasting is 34 ticks (1.7 s) and it takes 149 ticks (7.45 s) to fall under a twentieth,
        // which is what "se enfría cuando deja de acelerar un tiempo" asks for without being instant.
        assertAll(
                () -> assertEquals(0.904F, liftFor(5), 1.0E-3F,
                        "a quarter-second lift: 9.6% of the gauge, against 1% before"),
                () -> assertEquals(0.668F, liftFor(20), 1.0E-3F, "one second: 33.2%"),
                () -> assertEquals(0.298F, liftFor(60), 1.0E-3F, "three seconds: 70%"),
                () -> assertEquals(0.018F, liftFor(200), 1.0E-3F, "and ten seconds is all but out"),
                () -> assertEquals(0.332F, 1F - liftFor(20), 1.0E-3F),
                () -> assertEquals(0.050F, (1F - liftFor(20)) * (ShippedSledFixture.HEAT_SPEED_MULTIPLIER
                        - 1F), 1.0E-3F, "33% of the gauge is 5.0% of top speed, against 0.6% before")
        );
    }

    @Test
    @DisplayName("the furnace's gain over motor_enabled:false is monotone in commitment")
    void theFurnacesGainIsMonotoneInCommitment() {
        // THE DEFECT THE THREE TESTS ABOVE WERE SYMPTOMS OF, as the one figure that states it. Each row is
        // the same style driven twice — once on the shipped sled, once on the identical chassis with
        // MotorResponse.NONE, which is `motor_enabled: false` — so the percentage is the furnace's own
        // contribution and cannot be the chassis.
        //
        // Shipped, the column read +13.6% flat out, +15.2% on a racing lap, +16.2% braking 8 ticks into
        // every corner and +10.5% braking 16: the furnace paid the LEAST committed style the MOST, which
        // is the opposite of what it was built for and is not something any of the six keys could reorder.
        // The cause was the unit — a brake that removed a fixed slice of full scale took most of a cold
        // driver's small furnace and a tenth of a hot driver's, so the cold driver's remaining heat was
        // worth proportionally more.
        //
        // Proportionally it reads +13.6 / +12.5 / +5.6 / +4.2, strictly decreasing. The ordering is the
        // test; the figures are there so a retune has to look at them.
        final double flatOut = furnaceGain(VehicleDriveSim.holding(VehicleDriveSim.fullThrottle()));
        final double racingLap = furnaceGain(racingLap());
        final double brakeEight = furnaceGain(VehicleDriveSim.alternating(
                VehicleDriveSim.fullThrottle(), 60, VehicleDriveSim.astern(), 8));
        final double brakeSixteen = furnaceGain(VehicleDriveSim.alternating(
                VehicleDriveSim.fullThrottle(), 60, VehicleDriveSim.astern(), 16));

        assertAll(
                () -> assertEquals(13.588D, flatOut, 1.0E-2D, "flat out, unchanged from shipped"),
                () -> assertEquals(12.461D, racingLap, 1.0E-2D, "a racing lap, against +15.2% shipped"),
                () -> assertEquals(5.582D, brakeEight, 1.0E-2D, "8 brake ticks, against +16.2% shipped"),
                () -> assertEquals(4.171D, brakeSixteen, 1.0E-2D, "16 of them, against +10.5%"),
                () -> assertTrue(flatOut > racingLap, "flat out pays more than a racing lap"),
                () -> assertTrue(racingLap > brakeEight, "which pays more than braking for corners"),
                () -> assertTrue(brakeEight > brakeSixteen, "which pays more than braking harder")
        );
    }

    @Test
    @DisplayName("braking for corners genuinely keeps the furnace cold, which lifting off cannot")
    void brakingForCornersKeepsTheFurnaceCold() {
        // What the repaired asymmetry bought, and the reason the balance finding above is about the COAST
        // rate specifically rather than about the whole law. The same four-corners-a-lap pattern with the
        // brake instead of a lift never gets out of the cold band: peak 0.27 against 1.00.
        //
        // It costs a great deal of lap time — 1351 ticks for the 400 blocks against 909 — which is the
        // trade the owner asked for and is what makes the furnace a decision rather than a free gift.
        final VehicleDriveSim.Trace braking = VehicleDriveSim.drive(ShippedSledFixture.sled(), 1_200,
                VehicleDriveSim.alternating(VehicleDriveSim.fullThrottle(), 60,
                        VehicleDriveSim.astern(), 20));
        final VehicleDriveSim.Trace lifting =
                VehicleDriveSim.drive(ShippedSledFixture.sled(), 1_200, fourCornersALap());

        assertAll(
                () -> assertEquals(0.251F, braking.peakHeat(), 1.0E-3F),
                () -> assertEquals(0.033F, braking.finalState().heat(), 1.0E-3F),
                // And the lifting driver is no longer at the ceiling either, which is the proportional
                // cooling: 0.72 at its hottest rather than 1.00, so the two styles are now separable from
                // each other as well as from a commitment.
                () -> assertEquals(0.720F, lifting.peakHeat(), 1.0E-3F),
                () -> assertEquals(0.481F, lifting.finalState().heat(), 1.0E-3F),
                () -> assertTrue(braking.distanceBlocks() < lifting.distanceBlocks(),
                        "and it costs ground, which is the trade"),
                () -> assertEquals(352.936D, braking.distanceBlocks(), BLOCKS_EPSILON),
                () -> assertEquals(1_365, ticksToCover(ShippedSledFixture.sled(), 400D,
                        VehicleDriveSim.alternating(VehicleDriveSim.fullThrottle(), 60,
                                VehicleDriveSim.astern(), 20)))
        );
    }

    // ------------------------------------------------------------- the cold identity

    @Test
    @DisplayName("a sled whose heat buys nothing is bit-for-bit the one that shipped before the furnace")
    void aSledWhoseHeatBuysNothingIsBitForBitTheOneThatShippedBeforeTheFurnace() {
        // The strong form of the back-compatibility claim, driven rather than reasoned: a furnace that
        // still earns heat, still publishes a rate and reaches full scale, fitted to a chassis that is
        // otherwise identical, produces the same speed, the same heading and the same drift side on every
        // one of 400 scripted ticks — at a tolerance of exactly zero. Anything that read heat anywhere
        // nobody has named would show up here as a divergence with no other explanation.
        final VehicleProfile neutral = ShippedSledFixture.sledWithAuthority(
                ShippedSledFixture.TURN_AUTHORITY, ShippedSledFixture.furnaceThatBuysNothing());
        final VehicleDriveSim.Trace warm =
                VehicleDriveSim.drive(neutral, 400, MotorRewardDriveTest::everyRegime);
        final VehicleDriveSim.Trace never = VehicleDriveSim.drive(
                ShippedSledFixture.sledWithoutMotor(), 400, MotorRewardDriveTest::everyRegime);

        assertAll(
                () -> assertEquals(0.70872F, warm.finalState().heat(), 1.0E-4F,
                        "the furnace really did light — and under the proportional law the brake and"
                                + " coast legs of this script cost it real heat, so it ends at 0.71"
                                + " rather than pinned at the ceiling"),
                () -> assertEquals(0F, never.finalState().heat(), 0F, "and the control's never did"),
                () -> {
                    for (int index = 0; index < warm.size(); index++) {
                        final VehicleDriveSim.Step hot = warm.step(index);
                        final VehicleDriveSim.Step cold = never.step(index);
                        assertEquals(cold.speed(), hot.speed(), 0F, "speed at step " + index);
                        assertEquals(cold.after().yawDegrees(), hot.after().yawDegrees(), 0F,
                                "heading at step " + index);
                        assertEquals(cold.after().driftSide(), hot.after().driftSide(),
                                "drift side at step " + index);
                    }
                }
        );
    }

    // ------------------------------------------------------------- helpers

    /** A straight on the throttle and a corner off it, four times a lap. */
    private static IntFunction<VehicleSteering> fourCornersALap() {
        return VehicleDriveSim.alternating(VehicleDriveSim.fullThrottle(), 60,
                VehicleDriveSim.coasting(), 20);
    }

    /**
     * A racing lap: a 120-tick straight, eight ticks of brake, a 25-tick drifted corner, a 20-tick exit.
     *
     * <p>The geometry the balance review drove every one of its lap figures on, reproduced here rather
     * than approximated: a driver who brakes for the corner, drifts it on the power and then accelerates
     * out, which is what the shipped sled is quickest with. It is the only script in this file with four
     * phases, and it is the one that distinguishes "committed" from "flat out in a straight line".
     *
     * @return the 173-tick cycle
     */
    private static IntFunction<VehicleSteering> racingLap() {
        return index -> {
            final int phase = Math.floorMod(index, 173);
            if (phase < 120) {
                return VehicleDriveSim.fullThrottle();
            }
            if (phase < 128) {
                return VehicleDriveSim.astern();
            }
            if (phase < 153) {
                return VehicleDriveSim.fullThrottleDrifting();
            }
            return VehicleDriveSim.fullThrottle();
        };
    }

    /**
     * What the furnace adds to a minute of {@code script}, as a percentage over the same chassis cold.
     *
     * <p>The control is {@link ShippedSledFixture#sledWithoutMotor()}, which differs in the motor and in
     * nothing else, so the figure is the furnace and cannot be the chassis or the script.
     *
     * @param script what the rider holds
     * @return per cent
     */
    private static double furnaceGain(IntFunction<VehicleSteering> script) {
        final double hot = minuteOf(ShippedSledFixture.sled(), script);
        final double cold = minuteOf(ShippedSledFixture.sledWithoutMotor(), script);
        return (hot / cold - 1.0D) * 100.0D;
    }

    /**
     * The heat an {@code on}/{@code off} throttle duty settles at, from the two coefficients alone.
     *
     * <p>The fixed point of {@code h -> (h + throttleHeat.on) . (1 - coastCool)^off}, measured at the end
     * of the off leg, which is the coldest point of the cycle. Nothing is driven: this is the prediction
     * the driven run is checked against.
     *
     * @param on  ticks of held throttle
     * @param off ticks of coasting
     * @return the fraction of full scale
     */
    private static float equilibrium(int on, int off) {
        final double retained = Math.pow(1F - ShippedSledFixture.COAST_COOL, off);
        return (float) (ShippedSledFixture.THROTTLE_HEAT * on * retained / (1.0D - retained));
    }

    /** Every regime in one script: straight, corner, drift, brake, coast, boost. */
    private static VehicleSteering everyRegime(int index) {
        if (index < 80) {
            return VehicleDriveSim.fullThrottle();
        }
        if (index < 120) {
            return VehicleDriveSim.fullThrottleTurning();
        }
        if (index < 160) {
            return VehicleDriveSim.fullThrottleDrifting();
        }
        if (index < 190) {
            return VehicleDriveSim.astern();
        }
        if (index < 230) {
            return VehicleDriveSim.coasting();
        }
        return VehicleDriveSim.fullThrottleBoosting();
    }

    private static double minuteOf(VehicleProfile profile, IntFunction<VehicleSteering> script) {
        return VehicleDriveSim.drive(profile, 1_200, script).distanceBlocks();
    }

    private static double rollingStartGainBlocks() {
        final double hot = VehicleDriveSim.drive(ShippedSledFixture.sled(),
                VehicleDriveSim.rollingAt(0.483F, 1F), 200,
                VehicleDriveSim.holding(VehicleDriveSim.fullThrottle())).distanceBlocks();
        final double cold = VehicleDriveSim.drive(ShippedSledFixture.sledWithoutMotor(),
                VehicleDriveSim.rollingAt(ShippedSledFixture.TOP_SPEED, 0F), 200,
                VehicleDriveSim.holding(VehicleDriveSim.fullThrottle())).distanceBlocks();
        return hot - cold;
    }

    private static float liftFor(int ticks) {
        return VehicleDriveSim.drive(ShippedSledFixture.sled(),
                        VehicleDriveSim.rollingAt(ShippedSledFixture.TOP_SPEED, 1F), ticks,
                        VehicleDriveSim.holding(VehicleDriveSim.coasting()))
                .finalState().heat();
    }

    private static int recoveryTicks(VehicleProfile profile, float heat) {
        return VehicleDriveSim.drive(profile,
                        VehicleDriveSim.rollingAt(ShippedSledFixture.TOP_SPEED / 2F, heat), 60,
                        VehicleDriveSim.holding(VehicleDriveSim.fullThrottle()))
                .ticksToReachSpeed(ShippedSledFixture.TOP_SPEED).orElseThrow();
    }

    private static int ticksToCover(
            VehicleProfile profile,
            double blocks,
            IntFunction<VehicleSteering> script
    ) {
        final VehicleDriveSim.Trace trace = VehicleDriveSim.drive(profile, 4_000, script);
        for (int index = 0; index < trace.size(); index++) {
            if (trace.pathLengthBlocks(0, index + 1) >= blocks) {
                return index + 1;
            }
        }
        throw new IllegalStateException("The run never covered " + blocks + " blocks");
    }

    private static String isolate(String label, MotorResponse motor) {
        final VehicleProfile profile = ShippedSledFixture.sledWithAuthority(
                ShippedSledFixture.TURN_AUTHORITY, motor);
        final VehicleDriveSim.Trace trace = VehicleDriveSim.drive(profile,
                VehicleDriveSim.rollingAt(0F, 1F), 600,
                VehicleDriveSim.holding(VehicleDriveSim.fullThrottle()));
        return String.format(Locale.ROOT, "%-15s %9.3f %6d\n", label, trace.peakSpeed(),
                trace.ticksToReachSpeed(0.41F).orElseThrow());
    }

    /**
     * One row of the equilibrium table: a duty driven for 2400 ticks beside what the closed form predicts.
     *
     * <p>Every cycle length used has to <em>divide</em> 2400, so the run ends at the end of an off leg —
     * which is the point the fixed point is defined at. A duty whose period does not divide it ends
     * part-way up a straight and reads higher, for a reason that has nothing to do with the law.
     */
    private static String duty(int on, int off) {
        if (2_400 % (on + off) != 0) {
            throw new IllegalArgumentException(
                    "The cycle must divide the run or the final sample is mid-leg: " + on + '/' + off);
        }
        final VehicleDriveSim.Trace trace = VehicleDriveSim.drive(ShippedSledFixture.sled(), 2_400,
                VehicleDriveSim.alternating(VehicleDriveSim.fullThrottle(), on,
                        VehicleDriveSim.coasting(), off));
        return String.format(Locale.ROOT, "%-8s %5.3f  %5.3f      %5.3f\n", on + "/" + off,
                trace.peakHeat(), trace.finalState().heat(), equilibrium(on, off));
    }
}
