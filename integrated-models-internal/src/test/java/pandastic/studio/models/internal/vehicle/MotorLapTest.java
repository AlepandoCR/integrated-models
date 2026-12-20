package pandastic.studio.models.internal.vehicle;

import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.MotorResponse;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A whole plausible lap, driven four ways, so the owner's sentence can be answered with a distance.
 *
 * <h2>The lap</h2>
 * Three identical sectors of 173 ticks each, 519 in all, which is about 26 seconds — long enough for the
 * 250-tick warm-up to be a real part of the first sector and irrelevant to the other two:
 *
 * <ol>
 *   <li>120 ticks of straight, full throttle;</li>
 *   <li>8 ticks of brake into the corner, steering, optionally with the drift key;</li>
 *   <li>25 ticks of drifted corner on the throttle;</li>
 *   <li>20 ticks of exit on the throttle, optionally with the boost.</li>
 * </ol>
 *
 * <p>Every vehicle drives the <strong>same script for the same number of ticks</strong>, so the figure
 * that answers "is this faster" is the distance covered — a lap time would need a track, and a track would
 * need a geometry nobody has specified. Distance over a fixed tick count is the same comparison with
 * nothing invented.
 *
 * <h2>What it is for</h2>
 * {@link MotorCompositionTest} measures the pairs. This measures the sequence the owner described —
 * <em>"el boost [...] seria gran aliado de salir de curvas"</em> — end to end, and separates the two
 * things a corner-exit boost could be doing: the speed multiplier and the heat impulse. One of them does
 * all the work and the other does none, and only a lap shows which.
 */
class MotorLapTest {

    /** The straight, in ticks. */
    private static final int STRAIGHT_TICKS = 120;

    /** The braked entry, in ticks. */
    private static final int ENTRY_TICKS = 8;

    /** The drifted corner, in ticks. */
    private static final int CORNER_TICKS = 25;

    /** The exit, in ticks, which is where the boost is held. */
    private static final int EXIT_TICKS = 20;

    /** Three sectors of the above, which is 519 ticks. */
    private static final int SECTORS = 3;

    // ================================================================ the owner's sentence

    /**
     * Boosting out of the corner covers 9.7% more ground over the same lap, so the sequence works.
     *
     * <p>Measured over the 519-tick lap: 249.45 blocks with the boost held on each of the three exits
     * against 227.36 without. The boost fires once per exit — the cooldown is 100 ticks and the sectors
     * are 173 apart, so every exit gets a fresh burst, which is itself part of the answer.
     *
     * <p>The margin <em>widened</em> from 8.5% when the cooling became proportional, and the reason is the
     * second half of the same key: the braked entry now genuinely costs the furnace, so the burst's heat
     * impulse lands in full instead of being clipped away. See
     * {@link #onTheOwnersSequenceTheBoostsHeatImpulseNowLandsInFull()}.
     */
    @Test
    void boostingOutOfEveryCornerCoversNearlyTenPercentMoreGroundOverTheLap() {
        final double plain = lap(false, false, MotorDrivingSimulator.sledFurnace());
        final double boosted = lap(true, false, MotorDrivingSimulator.sledFurnace());

        assertAll(
                () -> assertEquals(227.36D, plain, 0.01D),
                () -> assertEquals(249.45D, boosted, 0.01D),
                () -> assertEquals(1.0971D, boosted / plain, 0.001D),
                () -> assertTrue(boosted > plain, "the owner's corner-exit ally pays off")
        );
    }

    /**
     * And the furnace is worth more than the boost is: 10.6% of the lap against 5.1%.
     *
     * <p>The same lap with {@link MotorResponse#NONE} covers 205.60 blocks. So the 15% of top speed the
     * tight step envelope leaves for heat is <strong>felt</strong>, measured rather than guessed: it
     * delivers 10.6% more ground over a realistic lap, twice what three boost bursts deliver on their own,
     * and the two compound to 21.3%.
     *
     * <p>Why 10.6 and not 15: the first sector is spent warming up, the corners are spent below the speed
     * where the multiplier is worth its full value, and the braked entries now cost real heat. The 15% is
     * the ceiling, not the average. That figure was 13.1% under the summed cooling law, and the drop is
     * the point rather than a regression — the lap being measured brakes into every corner, and the
     * balance review's whole finding was that such a lap used to be paid <em>more</em> than a committed
     * one. {@code MotorRewardDriveTest.theFurnacesGainIsMonotoneInCommitment} is that ordering, in the api
     * module.
     */
    @Test
    void theFurnaceIsWorthTenPercentOfTheLapWhichIsTwiceWhatTheBoostIs() {
        final double motorless = lap(false, false, MotorResponse.NONE);
        final double furnace = lap(false, false, MotorDrivingSimulator.sledFurnace());
        final double both = lap(true, false, MotorDrivingSimulator.sledFurnace());
        final double boostOnly = lap(true, false, MotorResponse.NONE);

        assertAll(
                () -> assertEquals(205.60D, motorless, 0.01D),
                () -> assertEquals(227.36D, furnace, 0.01D),
                () -> assertEquals(216.10D, boostOnly, 0.01D,
                        "unchanged: with no furnace there is no heat for a cooling rate to act on"),
                () -> assertEquals(249.45D, both, 0.01D),
                () -> assertEquals(1.1058D, furnace / motorless, 0.001D),
                () -> assertEquals(1.0511D, boostOnly / motorless, 0.001D),
                () -> assertEquals(1.2133D, both / motorless, 0.001D),
                () -> assertTrue(furnace / motorless > boostOnly / motorless,
                        "15% of top speed beats three bursts of 1.5x over a lap")
        );
    }

    /**
     * On the owner's own sequence the boost's heat impulse now lands <strong>in full</strong>.
     *
     * <h2>The finding, and the repair that closed it</h2>
     * <em>"el boost cuando lo lanzas [...] aumentara en un valor drastico el calor actual, por lo que
     * seria gran aliado de salir de curvas"</em>. Driven under the summed cooling law: by the time a sled
     * reached a corner exit it was at the furnace ceiling, because a drifted corner on the throttle earns
     * {@code 0.010} a tick while the eight-tick braked entry only spent {@code 0.096}. The impulse was
     * then clipped away in full — and the proof was that the same sequence with the impulse set to
     * {@code 0}, to the shipped {@code 0.35} and to {@code 0.9} covered an identical distance to the last
     * bit over the 200-tick exit. The heat half of the boost was unreachable in the one situation it was
     * asked for.
     *
     * <p>Proportionally the same eight brake ticks take the gauge to <strong>0.5877</strong>, which is
     * below the 0.646 the whole 0.354 impulse needs, so the burst delivers every bit of it and the exit
     * covers <strong>1.63 blocks more</strong> — 1.5% — than the same exit with no impulse. An impulse of
     * 0.9 is still clipped, which is right: 1.0 is full scale and there is nothing above it to give.
     *
     * <p>The eight-tick entry is also exactly why 0.020 was chosen over 0.018 for the coast rate. At 0.018
     * the same sequence leaves 0.6206 — inside the window by 0.025 — and a shorter brake or a longer drift
     * closes that margin, which would make this key go dead again with nothing reporting it.
     */
    @Test
    void onTheOwnersSequenceTheBoostsHeatImpulseNowLandsInFull() {
        final float[] impulses = {0F, 0.35F, 0.9F};
        final double[] exits = new double[impulses.length];
        final float[] heatAtExit = new float[impulses.length];
        final float[] delivered = new float[impulses.length];
        for (int index = 0; index < impulses.length; index++) {
            final MotorDrivingSimulator s = new MotorDrivingSimulator(
                    MotorDrivingSimulator.sledProfile(furnaceWithImpulse(impulses[index])),
                    MotorDrivingSimulator.sledSettings());
            s.run(200, MotorDrivingSimulator.THROTTLE);
            s.run(8, MotorDrivingSimulator.BRAKE);
            s.run(30, MotorDrivingSimulator.THROTTLE | MotorDrivingSimulator.RIGHT
                    | MotorDrivingSimulator.DRIFT);
            heatAtExit[index] = s.latest().heat();
            final double before = s.distanceTravelled();
            final float fired = s.step(MotorDrivingSimulator.THROTTLE
                    | MotorDrivingSimulator.BOOST).heat();
            delivered[index] = fired - heatAtExit[index];
            s.run(199, MotorDrivingSimulator.THROTTLE | MotorDrivingSimulator.BOOST);
            exits[index] = s.distanceTravelled() - before;
        }

        assertAll(
                () -> assertEquals(0.5877F, heatAtExit[0], 1.0E-4F,
                        "the braked entry now costs the furnace enough to make room"),
                () -> assertEquals(0.5877F, heatAtExit[1], 1.0E-4F),
                () -> assertTrue(heatAtExit[1] < 1F - 0.354F,
                        "and 0.5877 is inside the 0.646 the whole impulse needs"),
                () -> assertEquals(0.004F, delivered[0], 1.0E-4F,
                        "with no impulse the step delivers only the throttle tick"),
                () -> assertEquals(0.354F, delivered[1], 1.0E-4F,
                        "the shipped 0.35 impulse lands whole, where it used to land as nothing"),
                () -> assertEquals(0.4123F, delivered[2], 1.0E-4F,
                        "and 0.9 is still clipped, because 1.0 is full scale"),
                () -> assertEquals(109.567D, exits[0], 0.001D),
                () -> assertEquals(111.199D, exits[1], 0.001D),
                () -> assertEquals(1.632D, exits[1] - exits[0], 0.001D,
                        "1.63 blocks of the 200-tick exit, which is 1.5%")
        );
    }

    /**
     * The mechanism is sound: from a genuinely cold corner the same impulse is worth 4.2%.
     *
     * <p>Which is what makes the test above a reachability finding rather than a broken term. Forty ticks
     * off a standing start leaves the furnace at 0.164, where 0.354 fits; the impulse lands in full and the
     * 200 ticks that follow cover 108.72 blocks against 104.30 with no impulse. The behaviour is there, the
     * driving cannot get to it.
     */
    @Test
    void fromAGenuinelyColdCornerTheSameImpulseIsWorthFourPercentOfTheExit() {
        final float[] impulses = {0F, 0.35F};
        final double[] exits = new double[impulses.length];
        final float[] afterFiring = new float[impulses.length];
        for (int index = 0; index < impulses.length; index++) {
            final MotorDrivingSimulator s = new MotorDrivingSimulator(
                    MotorDrivingSimulator.sledProfile(furnaceWithImpulse(impulses[index])),
                    MotorDrivingSimulator.sledSettings());
            s.run(40, MotorDrivingSimulator.THROTTLE);
            final double before = s.distanceTravelled();
            afterFiring[index] = s.step(MotorDrivingSimulator.THROTTLE
                    | MotorDrivingSimulator.BOOST).heat();
            s.run(199, MotorDrivingSimulator.THROTTLE | MotorDrivingSimulator.BOOST);
            exits[index] = s.distanceTravelled() - before;
        }

        assertAll(
                () -> assertEquals(0.1640F, afterFiring[0], 1.0E-4F),
                () -> assertEquals(0.5140F, afterFiring[1], 1.0E-4F),
                () -> assertEquals(104.2973D, exits[0], 0.001D),
                () -> assertEquals(108.7160D, exits[1], 0.001D),
                () -> assertEquals(1.0424D, exits[1] / exits[0], 0.001D)
        );
    }

    /**
     * Brake-drifting the entry costs nothing and turns 12% more heading, which is why it dominates.
     *
     * <p>The fourth way round the lap. Holding the drift key through the eight-tick braked entry covers
     * the same distance to within 0.4% — so there is no lap-distance reason not to — and sweeps 296.2
     * degrees of heading against 265.5, because the drift rate is 1.7 times the ordinary one and the
     * reduced authority at the entry speed scales both equally. Measured beside
     * {@code MotorCompositionTest.brakeDriftingNowCostsTheBrakeFivePercentOfItsCoolingAndStillCornersBetter},
     * which is where the heat half of the same technique is — and which is the half the proportional
     * cooling changed. The heading is unchanged by it, as it must be: the drift reaches no speed term.
     */
    @Test
    void brakeDriftingTheEntryCostsNoDistanceAndSweepsTwelvePercentMoreHeading() {
        final float[] yaws = new float[2];
        final double[] distances = new double[2];
        final boolean[] brakeDrift = {false, true};
        for (int index = 0; index < brakeDrift.length; index++) {
            final MotorDrivingSimulator s = drive(false, brakeDrift[index],
                    MotorDrivingSimulator.sledFurnace());
            yaws[index] = s.totalYawTravelled();
            distances[index] = s.distanceTravelled();
        }

        assertAll(
                () -> assertEquals(265.5F, yaws[0], 0.1F),
                () -> assertEquals(296.2F, yaws[1], 0.1F),
                () -> assertEquals(227.36D, distances[0], 0.01D),
                () -> assertEquals(228.11D, distances[1], 0.01D),
                () -> assertTrue(distances[1] / distances[0] > 0.998D
                                && distances[1] / distances[0] < 1.005D,
                        "the drift key is free in distance terms")
        );
    }

    /**
     * The gauge now takes 7 of its 11 readings over a lap, where it used to take 2.
     *
     * <h2>The finding, and what the repair bought</h2>
     * The heat used to have no equilibrium (see
     * {@code MotorCompositionTest.everyThrottleDutyHasOneStableEquilibriumThatTheCoefficientsPredict}), so
     * after the 250-tick warm-up a lap that was mostly on the throttle sat at the rail: 330 of the 346
     * ticks of the second and third sectors at or above 0.95, and 350 of all 519. The <em>dynamic</em> the
     * owner described — hotter is better, cooling is a cost — was live for the first twelve and a half
     * seconds of a session and after a near-stop, and for the rest of the driving the heat was a constant
     * and the HUD's bar was full. Two of the eleven readings a ten-cell bar can show.
     *
     * <p>Proportionally the same lap takes <strong>seven</strong> of them, a contiguous run from cell 4 to
     * cell 10, and changes cell 20 times across the two sectors that are not warm-up — which is the
     * difference between an instrument and a light. The share at the ceiling is still high (256 of 346) because this lap has
     * 120-tick straights and only an eight-tick brake, which is exactly the driving the reward is for; the
     * geometry sweep below is where a tighter track reads cooler.
     *
     * <p>Whether 20 cell changes a lap reads as informative or as busy is the one thing nobody has
     * measured, and it is a question for a human on a sled rather than for this file.
     */
    @Test
    void theGaugeNowTakesSevenOfItsElevenReadingsOverALap() {
        final MotorDrivingSimulator s = drive(true, false, MotorDrivingSimulator.sledFurnace());
        final int total = s.trace().size();
        final int lateFrom = total / SECTORS;
        final boolean[] seen = new boolean[11];
        int above95 = 0;
        int lateAbove95 = 0;
        int below50 = 0;
        int cellChanges = 0;
        int previousCell = -1;
        for (int index = 0; index < total; index++) {
            final float heat = s.trace().get(index).heat();
            if (heat >= 0.95F) {
                above95++;
                if (index >= lateFrom) {
                    lateAbove95++;
                }
            }
            if (heat < 0.50F) {
                below50++;
            }
            if (index >= lateFrom) {
                // VehicleHudLine's own expression for which cell of a ten-cell bar is lit.
                final int cell = Math.round(heat * 10F);
                seen[cell] = true;
                if (cell != previousCell) {
                    cellChanges++;
                }
                previousCell = cell;
            }
        }
        int distinct = 0;
        for (final boolean lit : seen) {
            if (lit) {
                distinct++;
            }
        }

        final int measuredTotal = total;
        final int measuredAbove95 = above95;
        final int measuredLate = lateAbove95;
        final int measuredBelow50 = below50;
        final int measuredDistinct = distinct;
        final int measuredChanges = cellChanges;
        assertAll(
                () -> assertEquals(519, measuredTotal),
                () -> assertEquals(7, measuredDistinct,
                        "seven of the eleven readings a ten-cell bar can show, against two"),
                () -> assertEquals(20, measuredChanges, "changing cell twenty times over two sectors"),
                () -> assertTrue(seen[4] && seen[10] && !seen[3],
                        "spanning cells 4 to 10 — a contiguous run of seven, not the top two"),
                () -> assertEquals(256, measuredAbove95),
                () -> assertEquals(256, measuredLate,
                        "every tick at the ceiling is in the two sectors that are not warm-up, which"
                                + " is the committed driving this lap is mostly made of"),
                () -> assertEquals(187, measuredBelow50),
                () -> assertEquals(0.740D, (double) measuredLate / (measuredTotal - lateFrom), 0.001D)
        );
    }

    /**
     * The heat across track geometry is now a ramp, where it used to be a cliff between two rails.
     *
     * <h2>The finding, and the repair that closed it</h2>
     * The test above measures one lap with 120-tick straights. Swept across track geometry — the same
     * corner, straights from 120 down to 30 ticks, brake zones of 8, 14 and 20 ticks — the mean heat over
     * the second half of a twelve-lap run used to go 0.994, 0.984, 0.716, 0.095: an intermediate reading
     * was reachable only on a track tight enough to need a 14-tick brake zone every 45 ticks, and the band
     * it occupied was one tick wide. The worst single extra brake tick per corner moved the mean by
     * <strong>0.293 of the gauge</strong>, so a driver braking a shade later than their rival was not
     * slightly hotter, they were in a different mode.
     *
     * <p>The cause was in the rates and not in the track: with no term proportional to the heat the law
     * had no equilibrium, only two break-even duties — one against coasting
     * ({@code coastCool / (throttleHeat + coastCool)}, one throttle tick in three) and one against braking
     * ({@code throttleHeat x 3 = brakeCool}, so one brake tick in four) — and either side of a break-even
     * the heat ran to a rail.
     *
     * <p>Proportionally the same sweep reads 0.703, 0.309, 0.167, 0.112: monotone, continuous, and no
     * break-even anywhere, because every geometry has its own fixed point. The worst single brake tick
     * across the whole 8-to-24 range now moves the mean by <strong>0.036</strong>, and from nine ticks up
     * it is under 0.028. That is the difference between a gauge a driver can aim at and a switch.
     */
    @Test
    void theHeatAcrossTrackGeometryIsNowARampRatherThanACliff() {
        final float[] means = {
                meanHeatOverTheSecondHalf(120, 8),
                meanHeatOverTheSecondHalf(30, 8),
                meanHeatOverTheSecondHalf(30, 14),
                meanHeatOverTheSecondHalf(30, 20),
        };

        // The worst a single extra brake tick per corner can cost, swept rather than sampled: the old
        // law's 0.293 was found at one specific pair of adjacent geometries, so asking about one pair
        // would not have caught it.
        float worstJump = 0F;
        int worstAt = 0;
        float previous = meanHeatOverTheSecondHalf(30, 8);
        for (int brake = 9; brake <= 24; brake++) {
            final float mean = meanHeatOverTheSecondHalf(30, brake);
            if (previous - mean > worstJump) {
                worstJump = previous - mean;
                worstAt = brake;
            }
            previous = mean;
        }

        final float measuredWorst = worstJump;
        final int measuredWorstAt = worstAt;
        assertAll(
                () -> assertEquals(0.703F, means[0], 0.001F),
                () -> assertEquals(0.309F, means[1], 0.001F),
                () -> assertEquals(0.167F, means[2], 0.001F),
                () -> assertEquals(0.112F, means[3], 0.001F),
                () -> assertTrue(means[0] > means[1] && means[1] > means[2] && means[2] > means[3],
                        "monotone in how much braking the track demands"),
                () -> assertEquals(0.0278F, measuredWorst, 1.0E-3F,
                        "the worst single brake tick is worth 0.028 of the gauge, against 0.293"),
                () -> assertEquals(9, measuredWorstAt,
                        "and it is at the short end of the sweep, where the fixed point is steepest")
        );
    }

    /**
     * The mean heat over the last six of twelve laps of a track with these proportions.
     *
     * @param straightTicks ticks of full throttle before each corner
     * @param brakeTicks    ticks of brake into each corner
     * @return the mean heat, a fraction of full scale
     */
    private static float meanHeatOverTheSecondHalf(int straightTicks, int brakeTicks) {
        final MotorDrivingSimulator s = MotorDrivingSimulator.sled();
        for (int lap = 0; lap < 12; lap++) {
            s.run(straightTicks, MotorDrivingSimulator.THROTTLE);
            s.run(brakeTicks, MotorDrivingSimulator.BRAKE | MotorDrivingSimulator.RIGHT);
            s.run(15, MotorDrivingSimulator.THROTTLE | MotorDrivingSimulator.RIGHT
                    | MotorDrivingSimulator.DRIFT);
        }
        final int total = s.trace().size();
        float sum = 0F;
        for (int index = total / 2; index < total; index++) {
            sum += s.trace().get(index).heat();
        }
        return sum / (total - total / 2);
    }

    // ================================================================ the lap itself

    /** The shipped furnace with {@code impulse} substituted for its boost spike. */
    private static MotorResponse furnaceWithImpulse(float impulse) {
        return MotorResponse.builder()
                .throttleHeat(0.004F)
                // Shares of the current heat; see MotorDrivingSimulator#sledFurnace, which these mirror.
                .coastCool(0.020F)
                .brakeCool(0.120F)
                .driftHeat(0.006F)
                .boostHeatImpulse(impulse)
                .boostDuration(30F)
                .boostCooldown(100F)
                .speedMultiplier(1.15F)
                .torqueMultiplier(2.0F)
                .build();
    }

    /** The distance the lap covers, which is the figure every comparison above is made on. */
    private static double lap(boolean boost, boolean brakeDrift, MotorResponse motor) {
        return drive(boost, brakeDrift, motor).distanceTravelled();
    }

    /**
     * Three sectors of straight, braked entry, drifted corner and exit.
     *
     * @param boost      hold the sprint key through each exit
     * @param brakeDrift hold the drift key through each braked entry
     * @param motor      the furnace, or {@link MotorResponse#NONE} for the control
     * @return the simulator, so a caller can read the trace as well as the distance
     */
    private static MotorDrivingSimulator drive(
            boolean boost,
            boolean brakeDrift,
            MotorResponse motor
    ) {
        final MotorDrivingSimulator s = new MotorDrivingSimulator(
                MotorDrivingSimulator.sledProfile(motor), MotorDrivingSimulator.sledSettings());
        for (int sector = 0; sector < SECTORS; sector++) {
            s.run(STRAIGHT_TICKS, MotorDrivingSimulator.THROTTLE);
            s.run(ENTRY_TICKS, MotorDrivingSimulator.BRAKE | MotorDrivingSimulator.RIGHT
                    | (brakeDrift ? MotorDrivingSimulator.DRIFT : 0));
            s.run(CORNER_TICKS, MotorDrivingSimulator.THROTTLE | MotorDrivingSimulator.RIGHT
                    | MotorDrivingSimulator.DRIFT);
            s.run(EXIT_TICKS, MotorDrivingSimulator.THROTTLE
                    | (boost ? MotorDrivingSimulator.BOOST : 0));
        }
        return s;
    }
}
