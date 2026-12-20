package pandastic.studio.models.api.vehicle;

import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Speed-sensitive steering as a driver experiences it: the turn <strong>radius</strong>, measured by
 * driving circles rather than computed from the coefficient.
 *
 * <h2>Why radius and not rate</h2>
 * {@code VehicleTurnAuthorityTest} pins the rate, which is the term the change added. A driver cannot
 * perceive a rate: what they perceive is how wide the vehicle goes round, and that was <em>already</em>
 * speed-dependent before this change as pure geometry, because {@code r = v / omega} is linear in speed
 * at a constant rate. So the only question worth asking about the new term is what it does to a curve
 * that was already sloping the right way — amplify it, or fight it — and that question can only be
 * answered in blocks.
 *
 * <p>Every figure in here comes out of {@link VehicleDriveSim}, which steps the real solver and
 * accumulates the real displacement. Nothing is derived from {@code turnRateDegreesPerTick} and then
 * asserted against itself.
 *
 * <h2>The two curves on one chassis</h2>
 * {@code 0.45F} is the shipped sled's authority and {@code 1F} is the identity, which is exactly the
 * behaviour of every build before 2.1.0. Driving the same chassis twice, once with each, is what makes
 * "before" and "after" a measurement rather than a memory.
 */
class VehicleTurnRadiusDriveTest {

    /** A full turn to the right at full throttle. */
    private static final int FLAT_OUT =
            RiderIntent.FORWARD_BIT | RiderIntent.RIGHT_BIT;

    /** The same, holding sprint. */
    private static final int FLAT_OUT_BOOSTING = FLAT_OUT | RiderIntent.SPRINT_BIT;

    /** The same again, holding jump, which is the drift key beside a steering key. */
    private static final int FLAT_OUT_DRIFTING = FLAT_OUT_BOOSTING | RiderIntent.JUMP_BIT;

    /** Full brake with the turn still held: the owner's "frenas" input. */
    private static final int BRAKING_INTO_THE_CORNER =
            RiderIntent.BACKWARD_BIT | RiderIntent.RIGHT_BIT;

    /** The turn key alone, which is what a parked vehicle is asked to pivot by. */
    private static final int TURN_ONLY = RiderIntent.RIGHT_BIT;

    /** Long enough for the slowest sweep below to reach its target speed and trace a whole circle. */
    private static final int SETTLE_STEPS = 3_000;

    /** The window the steady measurements are taken over, at the end of a settled run. */
    private static final int WINDOW_STEPS = 400;

    /** Steps of straight-line throttle before a corner measurement, long enough for anything to settle. */
    private static final int STRAIGHT_STEPS = 200;

    /**
     * The corner window, in steps.
     *
     * <p>Ten and not twenty: the sled brakes at 0.03 a tick from 0.42, so fourteen ticks is a dead stop
     * and twenty is travelling backwards. One regime per measurement, which is the solver's own rule.
     */
    private static final int CORNER_STEPS = 10;

    // ----------------------------------------------------------------- the two radius curves

    /**
     * The whole answer, as one measured table: the radius a driver gets at every speed, before and after.
     *
     * <p>Asserted as an exact block of text for the reason this project already asserts a HUD line that
     * way — a table of numbers in a message is a number nobody reads, where a table of numbers in a
     * source file is reviewed, and a drift in any one cell names itself.
     *
     * <p>Read the last column. It is {@code 1 / authority(v)} by construction, so the new term multiplies
     * a radius that was <em>already</em> linear in speed by a factor that itself grows with speed: the
     * curve is amplified, never opposed. That is the finding, and it is why the spread in the row below
     * the table is larger than the ratio of the speeds.
     */
    @Test
    void theRadiusCurveIsMeasuredAtEverySpeedBeforeAndAfter() {
        final StringBuilder table = new StringBuilder();
        table.append("throttle  speed  rate    radius  was     factor\n");
        for (final float throttle : new float[]{0F, 0.25F, 0.5F, 0.75F, 1F}) {
            final double now = steadyRadius(0.45F, throttle);
            final double was = steadyRadius(1F, throttle);
            final double speed = steadySpeed(throttle);
            // An escaped newline rather than %n: the format specifier emits the PLATFORM separator, so
            // on Windows every row would end CRLF and the text block below, which is LF, would never
            // match — a test that fails on one developer's machine for a reason nothing prints.
            table.append(String.format(Locale.ROOT, "%8.2f %6.3f %6.3f %7.2f %7.2f %7s\n",
                    throttle, speed, steadyRate(0.45F, throttle), now, was,
                    // A parked vehicle traces no circle at all, so there is no ratio of radii to state
                    // and a zero over zero would print NaN into a table a human reads.
                    throttle == 0F
                            ? "-"
                            : String.format(Locale.ROOT, "%.3f", now / was)));
        }

        assertEquals("""
                throttle  speed  rate    radius  was     factor
                    0.00  0.000  3.500    0.00    0.00       -
                    0.25  0.105  3.019    1.99    1.72   1.159
                    0.50  0.210  2.538    4.74    3.44   1.379
                    0.75  0.315  2.056    8.78    5.16   1.702
                    1.00  0.420  1.575   15.28    6.88   2.222
                """, table.toString());
    }

    /**
     * No speed anywhere gets a tighter radius than it had before, and only a standstill is unchanged.
     *
     * <p>The first half is the proof that lets the feature need no new operator bound: the authority is
     * at most one, so the rate can only fall and the radius can only grow. The second half is the answer
     * to "has low-speed turning become twitchy" — it has not <em>become</em> anything, because the only
     * speed the curve leaves alone is zero and everything above it is strictly <em>wider</em>, which is
     * the calmer direction. A sled that was hard to place at a crawl is exactly as hard as it was.
     */
    @Test
    void everySpeedIsWiderThanBeforeAndOnlyAStandstillIsIdentical() {
        assertAll(
                () -> assertEquals(steadyRadius(1F, 0F), steadyRadius(0.45F, 0F),
                        "a parked vehicle is the one speed the authority leaves alone"),
                () -> assertTrue(steadyRadius(0.45F, 0.1F) > steadyRadius(1F, 0.1F),
                        "a tenth of the throttle is already wider than it was"),
                () -> assertTrue(steadyRadius(0.45F, 0.5F) > steadyRadius(1F, 0.5F),
                        "half throttle is wider than it was"),
                () -> assertTrue(steadyRadius(0.45F, 1F) > steadyRadius(1F, 1F),
                        "flat out is wider than it was"));
    }

    /**
     * The spread across the drivable range, which is the figure the owner's sentence is about.
     *
     * <p>"Un giro se puede hacer mas facilmente si frenas a que si vas a fondo" is a statement about a
     * <em>ratio</em>, so the ratio is what is asserted. Before the change it is the ratio of the two
     * speeds and nothing else; after it, the authority multiplies it again.
     */
    @Test
    void theSpreadBetweenFlatOutAndHalfSpeedMoreThanDoubled() {
        final double wasSpread = steadyRadius(1F, 1F) / steadyRadius(1F, 0.5F);
        final double nowSpread = steadyRadius(0.45F, 1F) / steadyRadius(0.45F, 0.5F);

        assertAll(
                () -> assertEquals(2.000D, wasSpread, 0.005D,
                        "before the change the spread was exactly the ratio of the speeds"),
                () -> assertEquals(3.223D, nowSpread, 0.005D,
                        "after it, the authority multiplies the geometry rather than fighting it"));
    }

    /**
     * The contrast between a crawl and flat out nearly doubled, while the crawl itself barely moved.
     *
     * <p>This is the honest answer to "is low-speed turning now twitchy". In <em>absolute</em> terms it
     * is not: a crawl was a two-block circle before and is a two-block circle now, and a standstill is
     * bit-identical. What did change is the <em>contrast</em> — the ratio between the tightest line a
     * driver can take and the widest — and that is what a driver's hands learn. It went from fourfold to
     * nearly eightfold, so the same key now means two quite different things at the two ends of the
     * speed range, and that is the feature working rather than a defect: it is precisely what
     * <em>"un giro se puede hacer mas facilmente si frenas a que si vas a fondo"</em> asks for.
     *
     * <p>The second half states it in the unit a driver counts in. A right-angle corner used to take the
     * same 26 ticks at every speed, because the rate was speed-blind; it now takes 30 ticks at a crawl
     * and 58 flat out. Nothing got faster, and the one that got slower is the one the owner was
     * complaining about.
     */
    @Test
    void theContrastBetweenACrawlAndFlatOutNearlyDoubledWhileTheCrawlItselfBarelyMoved() {
        final double crawlWas = steadyRadius(1F, 0.25F);
        final double crawlNow = steadyRadius(0.45F, 0.25F);

        assertAll(
                () -> assertEquals(4.000D, steadyRadius(1F, 1F) / crawlWas, 0.005D,
                        "before: the widest line was four times the tightest, purely by speed"),
                () -> assertEquals(7.667D, steadyRadius(0.45F, 1F) / crawlNow, 0.005D,
                        "after: nearly eight times, which is the contrast a driver feels"),
                () -> assertEquals(1.159D, crawlNow / crawlWas, 0.002D,
                        "and the crawl itself moved by under a sixth, from 1.72 to 1.99 blocks"),
                // Ticks to put a right angle on the vehicle, which is the figure a corner is made of.
                () -> assertEquals(26, ticksToSweep(1F, 0.25F, 90F),
                        "before, at a crawl: the rate was speed-blind, so this is every speed"),
                () -> assertEquals(26, ticksToSweep(1F, 1F, 90F),
                        "before, flat out: the same, which is the whole complaint"),
                () -> assertEquals(30, ticksToSweep(0.45F, 0.25F, 90F),
                        "after, at a crawl: four ticks slower"),
                () -> assertEquals(58, ticksToSweep(0.45F, 1F, 90F),
                        "after, flat out: more than twice as long"));
    }

    // ----------------------------------------------------------------- braking into a corner

    /**
     * The owner's sentence, driven: flat out into a corner against braking into the same corner.
     *
     * <p>Both runs reach top speed on the same 200 steps of straight-line throttle and then hold the
     * turn for half a second. One keeps the throttle; the other presses the opposite key. The figure is
     * how far round the corner the vehicle got, because that is what "easier" means to somebody trying
     * to make an apex.
     *
     * <p>Half a second and not a whole one, deliberately: the sled brakes at 0.03 a tick from 0.42, so
     * fourteen ticks is a dead stop and twenty is already travelling <em>backwards</em>. A window that
     * crosses zero measures a three-point turn, and the path length over swept angle it reports is not a
     * cornering radius at all. Ten ticks keeps both runs in one regime, which is the discipline the
     * solver itself has.
     */
    @Test
    void brakingRoundACornerGetsFurtherRoundItThanHoldingTheThrottle() {
        final VehicleProfile sled = ShippedSledFixture.sledWithAuthority(0.45F, MotorResponse.NONE);

        final VehicleDriveSim.Trace flatOut = cornerTrace(0.45F, FLAT_OUT);
        final VehicleDriveSim.Trace braked = cornerTrace(0.45F, BRAKING_INTO_THE_CORNER);

        assertAll(
                () -> assertEquals(0.42F, flatOut.step(STRAIGHT_STEPS).incomingSpeed(), 1.0E-6F,
                        "both runs enter the corner at the shipped top speed"),
                () -> assertEquals(0.15F, braked.step(STRAIGHT_STEPS + CORNER_STEPS - 1)
                        .incomingSpeed(), 1.0E-6F, "and the braked one is still going forwards at the"
                        + " end of the window, so the measurement is a corner and not a stop"),
                () -> assertEquals(15.75D, Math.abs(
                                flatOut.sweptDegrees(STRAIGHT_STEPS, STRAIGHT_STEPS + CORNER_STEPS)),
                        0.01D, "half a second of flat-out cornering turns the sled this far"),
                () -> assertEquals(21.94D, Math.abs(
                                braked.sweptDegrees(STRAIGHT_STEPS, STRAIGHT_STEPS + CORNER_STEPS)),
                        0.01D, "and braking into it turns the sled this much further"),
                () -> assertEquals(15.28D,
                        flatOut.arcRadiusBlocks(STRAIGHT_STEPS, STRAIGHT_STEPS + CORNER_STEPS),
                        0.01D, "the flat-out line is this wide over that half second"),
                () -> assertEquals(6.66D,
                        braked.arcRadiusBlocks(STRAIGHT_STEPS, STRAIGHT_STEPS + CORNER_STEPS),
                        0.01D, "against this, braked: the owner's requirement, in blocks"),
                () -> assertEquals(sled.turnRateDegreesPerTick(), 3.5F, 0F,
                        "on a chassis whose nominal rate never changed"));
    }

    /**
     * The same comparison before the change, which is where the term earns its whole place.
     *
     * <p>This is the measurement that answers the probe. Geometry alone already made braking tighten the
     * line — the radius is linear in speed — so the honest test of a new term is whether it made the
     * help bigger. On <strong>heading</strong> the answer is stark: before the change braking bought
     * exactly <em>nothing</em>, because the rate was constant and a corner is taken by turning. The
     * vehicle got slower and traced a tighter arc, but it did not point anywhere it would not have
     * pointed anyway, which is why the owner could only say <em>"ya se siente un poco asi"</em>. After
     * the change braking buys 39 per cent more heading over the same ten ticks.
     */
    @Test
    void beforeTheChangeBrakingBoughtNoExtraHeadingAtAllAndNowItBuysFortyPerCentMore() {
        assertAll(
                () -> assertEquals(1.000D, cornerAdvantage(1F), 1.0E-9D,
                        "before: braking bought exactly no extra heading, to the last bit"),
                () -> assertEquals(1.393D, cornerAdvantage(0.45F), 0.002D,
                        "after: it buys this much more heading over the same ten ticks, four tenths again"),
                () -> assertEquals(1.647D, radiusAdvantage(1F), 0.002D,
                        "before: braking tightened the ten-tick radius by this factor, by geometry"),
                () -> assertEquals(2.294D, radiusAdvantage(0.45F), 0.002D,
                        "after: by this — the term amplifying the geometry rather than fighting it"));
    }

    // ----------------------------------------------------------------- the parked case

    /**
     * A parked vehicle still pivots on the spot, at the full rate, and that is deliberate.
     *
     * <p>Full authority at zero speed is the documented decision and it is the right one: the geometry
     * that makes speed-sensitive steering work at all — a radius proportional to speed — hands a
     * stationary vehicle a radius of exactly zero, so there is no radius left to widen and the only thing
     * an authority could take away is the rate at which a driver manoeuvres in a space they are already
     * crawling through. It is also the one speed at which the behaviour is bit-identical to every build
     * before 2.1.0, which is what the first assertion says.
     */
    @Test
    void aParkedVehicleStillPivotsOnTheSpotAtExactlyTheFullRate() {
        final VehicleProfile sled = ShippedSledFixture.sledWithAuthority(0.45F, MotorResponse.NONE);
        final VehicleProfile speedBlind = ShippedSledFixture.sledWithAuthority(1F, MotorResponse.NONE);

        final VehicleDriveSim.Trace pivoted = VehicleDriveSim.drive(sled, VehicleState.STOPPED, 100,
                index -> VehicleDriveSim.turning(TURN_ONLY));
        final VehicleDriveSim.Trace before = VehicleDriveSim.drive(speedBlind, VehicleState.STOPPED,
                100, index -> VehicleDriveSim.turning(TURN_ONLY));

        assertAll(
                () -> assertEquals(3.5F, Math.abs(pivoted.step(0).yawDeltaDegrees()), 0F,
                        "the whole rate, on the first step"),
                () -> assertEquals(350.0D, Math.abs(pivoted.sweptDegrees(0, 100)), 1.0E-4D,
                        "a hundred ticks of the turn key is very nearly a full revolution"),
                () -> assertEquals(0.0D, pivoted.pathLengthBlocks(0, 100), 0.0D,
                        "and it has not moved one block doing it"),
                () -> assertEquals(before.sweptDegrees(0, 100), pivoted.sweptDegrees(0, 100), 0.0D,
                        "identical to the behaviour before the change, bit for bit"));
    }

    // ----------------------------------------------------------------- heat, boost and the drift

    /**
     * The radius at the four conditions the specification tabulated, driven rather than multiplied.
     *
     * <p>The specification's own table is arithmetic over {@code turnRateDegreesPerTick}; this is the
     * path. They agree, which is worth having once: it means the three sites heat reaches the speed
     * through and the one site it reaches the turn through compose into the motion the table claimed.
     *
     * <p>The row to read twice is the boosted one. The authority is measured against the
     * <em>unboosted</em> top speed and clamps there, so the boost costs no turn <em>rate</em> — which is
     * the documented intent. It still costs radius, and it has to: the vehicle is going 73 per cent
     * faster at the same rate.
     */
    @Test
    void theRadiusAtFullHeatAtTheBoostAndInADriftIsWhatTheTableClaimed() {
        final StringBuilder table = new StringBuilder();
        table.append("condition           speed  rate    radius\n");
        appendRow(table, "cold flat out", coldFlatOut());
        appendRow(table, "hot flat out", hotFlatOut());
        appendRow(table, "hot boosted", hotBoosted());
        appendRow(table, "hot boosted drift", hotBoostedDrifting());

        assertEquals("""
                condition           speed  rate    radius
                cold flat out       0.420  1.575   15.28
                hot flat out        0.483  1.575   17.57
                hot boosted         0.725  1.575   26.36
                hot boosted drift   0.725  2.677   15.50
                """, table.toString());
    }

    /**
     * A full furnace widens the flat-out radius by exactly the speed it bought, and no more.
     *
     * <p>The parent's question about the 15 per cent envelope, asked of the turn rather than of the
     * speed: {@code heat.maxSpeedMultiplier} is 1.15 because {@code simulation.yml maxStepBlocks} leaves
     * no more, and the consequence for cornering is a radius 15 per cent wider at redline. Two and a
     * quarter blocks on a fifteen-block sweep is at the edge of perception on its own — but it is not
     * delivered on its own, because the heat that bought it is also what the boost's impulse tops up,
     * and the boosted row above is 73 per cent.
     */
    @Test
    void aFullFurnaceWidensTheRadiusByExactlyTheSpeedItBought() {
        final double cold = coldFlatOut().radius();
        final double hot = hotFlatOut().radius();

        assertAll(
                () -> assertEquals(1.15D, hot / cold, 0.002D,
                        "the rate is unchanged, so the radius grows by the speed ratio exactly"),
                () -> assertEquals(2.29D, hot - cold, 0.01D,
                        "which is this many blocks at the sled's shipped top speed"));
    }

    /**
     * The slope of radius against speed breaks at the unboosted top speed, and it is a slope break only.
     *
     * <p>Not a defect, and worth pinning so that a future reader does not read it as one. Below the
     * unboosted top speed the authority is still falling, so the radius grows faster than linearly in
     * speed; at and above it the authority is clamped at its floor and the radius is linear again. The
     * radius itself is continuous — the two columns meet — but its slope drops by a factor of about
     * {@code 1 / authority}, which is the one place in the curve where accelerating stops widening the
     * line as quickly as it just was.
     */
    @Test
    void theRadiusIsContinuousAtTheTopSpeedButItsSlopeBreaksThere() {
        final double belowLow = radiusAtSeededSpeed(0.40F);
        final double belowHigh = radiusAtSeededSpeed(0.42F);
        final double aboveLow = radiusAtSeededSpeed(0.42F);
        final double aboveHigh = radiusAtSeededSpeed(0.44F);

        final double slopeBelow = (belowHigh - belowLow) / 0.02D;
        final double slopeAbove = (aboveHigh - aboveLow) / 0.02D;

        assertAll(
                () -> assertEquals(15.28D, belowHigh, 0.01D, "the two halves meet at the same radius"),
                () -> assertEquals(76.39D, slopeBelow, 0.05D, "blocks of radius per block a tick, below"),
                () -> assertEquals(36.36D, slopeAbove, 0.05D, "and above, which is 1/0.45 of the base"),
                () -> assertEquals(2.100D, slopeBelow / slopeAbove, 0.005D,
                        "a slope discontinuity of about one over the authority"));
    }

    /**
     * A drift just above its gate is a pirouette, and the authority makes it marginally less of one.
     *
     * <p>{@code drift_min_speed_blocks_per_tick} exists because "below it a drift would be a sled
     * pirouetting on the spot at 6 degrees a tick". Measured at the gate, it still is: the radius is
     * about the length of the sled. The authority widens it, so the new term improves this case rather
     * than worsening it — which is the opposite of the "tighter rate times a tighter radius" hazard, and
     * is worth recording because the hazard is the obvious thing to fear from a speed term.
     */
    @Test
    void aDriftAtItsGateIsAPirouetteBeforeAndAfterAndSlightlyLessOfOneAfter() {
        assertAll(
                () -> assertEquals(1.37D, driftRadiusAtGate(0.45F), 0.01D,
                        "the sled's own length, give or take, with the authority"),
                () -> assertEquals(1.16D, driftRadiusAtGate(1F), 0.01D,
                        "and tighter still without it"));
    }

    // ----------------------------------------------------------------- what a driver buys

    /**
     * How far off its line the sled can get within five blocks of ground, which is the cost side.
     *
     * <p>Stated in the unit a track designer uses, and over a <em>distance</em> rather than a time,
     * because that is the shape of the question a wall asks. Three figures worth having:
     *
     * <ul>
     *   <li>flat out, before and after: the term more than halves the room a driver has at top speed.
     *       That is the price of the feature and it is paid at exactly the speed the owner wanted it
     *       paid at;</li>
     *   <li>the drift key buys most of it back on the same chassis, which is the design's own stated
     *       emergent property — "drift to get round a corner at speed" with no extra term;</li>
     *   <li>the boosted row is the one that qualifies a claim. {@code VehicleProfile}'s javadoc says the
     *       authority is measured against the unboosted top speed so that "neither the boost nor a hot
     *       motor costs extra steering", with the stated reason that "a boosted vehicle that could not
     *       avoid the wall it was heading for is the opposite of what a boost is for". The clamp does
     *       hold the <em>rate</em> — but the room still falls, by a further fifth, because the
     *       vehicle covers the ten blocks sooner. The claim is true of the rate and the reason is about
     *       the wall, so the reason is only half delivered.</li>
     * </ul>
     */
    @Test
    void theRoomADriverHasAtSpeedMoreThanHalvedAndTheBoostTakesMoreStill() {
        assertAll(
                () -> assertEquals(2.52D, avoidanceOverFiveBlocks(1F, MotorResponse.NONE, FLAT_OUT),
                        0.01D, "blocks off the line within five blocks, flat out, before the change"),
                () -> assertEquals(1.04D, avoidanceOverFiveBlocks(0.45F, MotorResponse.NONE, FLAT_OUT),
                        0.01D, "and after it"),
                () -> assertEquals(1.68D,
                        avoidanceOverFiveBlocks(0.45F, MotorResponse.NONE, FLAT_OUT_DRIFTING),
                        0.01D, "which the drift key buys most of back, as the design intended"),
                () -> assertEquals(0.83D, avoidanceOverFiveBlocks(0.45F, ShippedSledFixture.furnace(),
                                FLAT_OUT_BOOSTING), 0.01D,
                        "and a boosted full furnace takes a further fifth of it, at the same"
                                + " unchanged turn rate"));
    }

    // ----------------------------------------------------------------- the underflow, now refused

    /**
     * An authority that is positive but vanishes in {@code 1F - a} is refused, and the first survivor is
     * {@code 0x1.0p-24F}.
     *
     * <h2>The defect this replaces, because the shape is worth recognising elsewhere</h2>
     * The compact constructor refused {@code turnAuthorityAtTopSpeed <= 0F} and its message stated the
     * reason — "zero would make the model's lean a zero over zero" — but the figure the solver and the
     * bank denominator divide by is not the component. It is
     * {@code 1F - fraction * (1F - turnAuthorityAtTopSpeed)}, and in single precision {@code 1F - a} is
     * exactly {@code 1F} for every positive {@code a} at or below {@code 2^-25} ({@code 2.9802322e-8},
     * the tie round-to-even settles upward). So at or above the unboosted top speed, where the fraction is
     * exactly one, the authority underflowed to {@code 0F} <em>for a component the check accepted</em>:
     * the guard read the input and the hazard was in the output.
     *
     * <p>Reachability is what made it worth repairing rather than noting. The only other check is
     * {@code requireWithin} against {@link VehicleBounds#minTurnAuthorityAtTopSpeed()}, and every
     * <em>compatibility</em> constructor of {@link VehicleBounds} supplies {@code 0F} for that floor —
     * deliberately, so a pre-2.1.0 configuration admits every profile it used to. A consumer on the
     * six-argument bounds therefore had no floor at all, and {@code requireBankIsDrivable} could not
     * catch it because it reads the <em>nominal</em> rate, which is positive. The symptom was a vehicle
     * that drove correctly below its top speed and then threw out of every control step at or above it.
     * The shipped sled was never affected ({@code sled.yml} declares 0.45 against a 0.25 floor); this is
     * about what the published api guarantees a second consumer.
     */
    @Test
    void anAuthorityThatVanishesInTheSubtractionIsRefusedAndTheEdgeIsExact() {
        final float belowTheUlp = 1.0E-8F;
        final VehicleProfile.Builder admitsNoFloor = VehicleProfile.builder(
                        // The six-argument form, whose authority floor is 0F for backwards
                        // compatibility, so requireWithin has nothing to refuse this against.
                        new VehicleBounds(2F, 1F, 45F, 4F, 3F, VehicleFixtures.TERRAIN_BOUNDS))
                .forwardSpeed(1F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F);

        final IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> admitsNoFloor.turnAuthority(belowTheUlp).build());
        final VehicleProfile smallestUsable =
                admitsNoFloor.turnAuthority(0x1.0p-24F).build();

        assertAll(
                () -> assertTrue(belowTheUlp > 0F, "the component itself is positive"),
                () -> assertEquals(1F, 1F - belowTheUlp, 0F,
                        "but it is below the ulp of one, so subtracting it from one changes nothing"),
                () -> assertTrue(refused.getMessage().contains("turnAuthorityAtTopSpeed"),
                        "refused by name: " + refused.getMessage()),
                () -> assertTrue(refused.getMessage().contains("zero degrees per tick at top speed"),
                        "and by consequence: " + refused.getMessage()),
                // The tie, which is the value a repair picking a round number would have let through.
                () -> assertThrows(IllegalArgumentException.class,
                        () -> admitsNoFloor.turnAuthority(0x1.0p-25F).build(),
                        "2^-25 ties and rounds to one, so it underflows too"),
                // And one ulp up is already safe, end to end: a rate in force that is positive at the
                // top speed is all the bank denominator needs.
                () -> assertTrue(smallestUsable.turnRateDegreesPerTick(1F, false) > 0F),
                () -> assertTrue(smallestUsable.turnRateDegreesPerTick(2F, false) > 0F,
                        "including above the top speed, where the fraction clamps"),
                () -> assertTrue(smallestUsable.turnRateDegreesPerTick(-1F, false) > 0F,
                        "and reversing, which uses the magnitude"));
    }

    // ----------------------------------------------------------------- the two readers agree

    /**
     * The lean's denominator and the integrated heading agree at every speed, which is the stated hazard.
     *
     * <p>{@code TerrainSolver.bankTarget} divides the achieved yaw rate by
     * {@link VehicleProfile#turnRateDegreesPerTick(float, boolean)} at the <em>incoming</em> speed, which
     * is the same call and the same speed {@link VehicleSolver#advance} integrates with. So a rider
     * holding the key fully gets a fraction of exactly one at every speed, and the lean does not saturate
     * or under-read. Computed here from the published state rather than from the internal solver, because
     * both halves of the division are api.
     */
    @Test
    void theBankFractionIsExactlyOneAtEverySpeedThroughTheWholeAcceleration() {
        final VehicleProfile sled = ShippedSledFixture.sledWithAuthority(0.45F, ShippedSledFixture.furnace());
        final VehicleDriveSim.Trace trace = VehicleDriveSim.drive(sled, VehicleState.STOPPED, 400,
                index -> VehicleDriveSim.turning(FLAT_OUT));

        for (int index = 1; index < trace.size(); index++) {
            final VehicleDriveSim.Step step = trace.step(index);
            final float rate = sled.turnRateDegreesPerTick(
                    step.incomingSpeed(), step.after().isDrifting());
            final float fraction = step.yawDeltaDegrees() / step.elapsedTicks() / rate;
            assertEquals(1F, fraction, 1.0E-5F,
                    "step " + index + " at " + step.incomingSpeed() + " b/t");
        }
    }

    /**
     * One four-tick step agrees with four one-tick steps once the speed has settled.
     *
     * <p>The regime caveat, pinned as the property it is rather than chased as a bug: the solver decides
     * its regime once per step from that step's own inputs, so a window where the speed is changing
     * legitimately disagrees. A settled circle is one regime, and there the turn is a rate times a tick
     * count and the agreement is exact to the fit's own precision.
     */
    @Test
    void aSettledCircleIsTheSameRadiusAtOneTickPerStepAndAtFour() {
        final VehicleProfile sled = ShippedSledFixture.sledWithAuthority(0.45F, MotorResponse.NONE);
        final VehicleDriveSim.Trace fine = VehicleDriveSim.drive(sled, VehicleState.STOPPED,
                SETTLE_STEPS, 1F, index -> VehicleDriveSim.turning(FLAT_OUT), index -> 0F);
        final VehicleDriveSim.Trace coarse = VehicleDriveSim.drive(sled, VehicleState.STOPPED,
                SETTLE_STEPS / 4, 4F, index -> VehicleDriveSim.turning(FLAT_OUT), index -> 0F);

        assertEquals(fine.arcRadiusBlocks(SETTLE_STEPS - WINDOW_STEPS, SETTLE_STEPS),
                coarse.arcRadiusBlocks(SETTLE_STEPS / 4 - WINDOW_STEPS / 4, SETTLE_STEPS / 4),
                0.01D);
    }

    /**
     * The circle fit and the arc measurement agree, which is how the harness proves it traced a circle.
     *
     * <p>Two independent measurements of one path: one assumes the path is a circle and finds its centre,
     * the other does not and divides arc length by swept angle. They agree to a part in ten thousand,
     * so the settled path is a circle and the radii above are radii.
     */
    @Test
    void theFittedCircleAndTheArcLengthAgreeSoThePathReallyIsACircle() {
        final VehicleProfile sled = ShippedSledFixture.sledWithAuthority(0.45F, MotorResponse.NONE);
        final VehicleDriveSim.Trace trace = VehicleDriveSim.drive(sled, VehicleState.STOPPED,
                SETTLE_STEPS, index -> VehicleDriveSim.turning(FLAT_OUT));

        assertEquals(trace.arcRadiusBlocks(SETTLE_STEPS - WINDOW_STEPS, SETTLE_STEPS),
                trace.fittedRadiusBlocks(SETTLE_STEPS - WINDOW_STEPS, SETTLE_STEPS),
                0.002D);
    }

    // ----------------------------------------------------------------- measurement helpers

    /** One measured condition: the speed held, the rate achieved and the radius traced. */
    private record Cornering(double speed, double rate, double radius) {
    }

    private static void appendRow(StringBuilder table, String label, Cornering measured) {
        // An escaped newline, not %n; see the sweep above for why.
        table.append(String.format(Locale.ROOT, "%-19s %5.3f  %5.3f %7.2f\n",
                label, measured.speed(), measured.rate(), measured.radius()));
    }

    /**
     * The radius of the circle a sled traces holding {@code throttle} and the turn key, settled.
     *
     * <p>A fractional throttle is the only way to hold a real solver at a chosen fraction of its top
     * speed; see {@link VehicleDriveSim#throttleAndTurn(float)} for why that is a measurement and not a
     * cheat. A parked sled traces no circle, so zero throttle answers a radius of zero directly rather
     * than dividing a zero path length by a non-zero sweep.
     */
    private static double steadyRadius(float authority, float throttle) {
        if (throttle == 0F) {
            return 0.0D;
        }
        return steadyTrace(authority, throttle)
                .arcRadiusBlocks(SETTLE_STEPS - WINDOW_STEPS, SETTLE_STEPS);
    }

    /**
     * How many ticks a settled vehicle needs to put {@code degrees} of heading on, counted not computed.
     *
     * <p>Counted from a settled window so the speed is not changing inside the measurement, which would
     * make the answer a function of where in the acceleration it started.
     */
    private static int ticksToSweep(float authority, float throttle, float degrees) {
        final VehicleDriveSim.Trace trace = steadyTrace(authority, throttle);
        double swept = 0.0D;
        for (int index = SETTLE_STEPS - WINDOW_STEPS; index < SETTLE_STEPS; index++) {
            swept += Math.abs(trace.step(index).yawDeltaDegrees());
            if (swept >= degrees) {
                return index - (SETTLE_STEPS - WINDOW_STEPS) + 1;
            }
        }
        throw new IllegalStateException("The window never swept " + degrees + " degrees");
    }

    /** The rate in force once the sweep above has settled, measured off the path. */
    private static double steadyRate(float authority, float throttle) {
        final VehicleDriveSim.Trace trace = steadyTrace(authority, throttle);
        return Math.abs(trace.sweptDegrees(SETTLE_STEPS - WINDOW_STEPS, SETTLE_STEPS)) / WINDOW_STEPS;
    }

    /** The speed the sweep above settled at, which the throttle chose. */
    private static double steadySpeed(float throttle) {
        return steadyTrace(0.45F, throttle).finalState().forwardSpeedBlocksPerTick();
    }

    private static VehicleDriveSim.Trace steadyTrace(float authority, float throttle) {
        // No furnace: a sled holding the throttle earns heat, and heat would move the speed this sweep
        // is holding constant. The hot cases are measured separately and on purpose.
        return VehicleDriveSim.drive(ShippedSledFixture.sledWithAuthority(authority, MotorResponse.NONE),
                VehicleState.STOPPED, SETTLE_STEPS,
                index -> VehicleDriveSim.throttleAndTurn(throttle));
    }

    /** Flat out with no furnace fitted, settled. */
    private static Cornering coldFlatOut() {
        return settled(ShippedSledFixture.sledWithAuthority(0.45F, MotorResponse.NONE), FLAT_OUT, 600);
    }

    /** Flat out with the shipped furnace, held long enough for the heat to reach the ceiling. */
    private static Cornering hotFlatOut() {
        return settled(ShippedSledFixture.sledWithAuthority(0.45F), FLAT_OUT, 600);
    }

    /**
     * Flat out, hot, inside a boost burst.
     *
     * <p>The shipped furnace pulses — thirty ticks on, a hundred off — so the boosted top speed is a
     * transient by construction and a settled window cannot find it. The window is therefore the tail of
     * a burst, located by asking the published state which phase it is in.
     */
    private static Cornering hotBoosted() {
        return inABurst(FLAT_OUT_BOOSTING);
    }

    /** The same, with the drift key down as well. */
    private static Cornering hotBoostedDrifting() {
        return inABurst(FLAT_OUT_DRIFTING);
    }

    private static Cornering inABurst(int bits) {
        final VehicleProfile sled = ShippedSledFixture.sledWithAuthority(0.45F);
        final VehicleDriveSim.Trace trace = VehicleDriveSim.drive(sled, VehicleState.STOPPED, 1_200,
                index -> VehicleDriveSim.turning(bits));
        // The last burst the run contains, taken from its tail so the speed has reached the boosted rail.
        int end = trace.size();
        while (!trace.step(end - 1).after().isBoostActive()) {
            end--;
        }
        final int from = end - 10;
        return new Cornering(
                trace.step(end - 1).after().forwardSpeedBlocksPerTick(),
                Math.abs(trace.sweptDegrees(from, end)) / (end - from),
                trace.arcRadiusBlocks(from, end));
    }

    private static Cornering settled(VehicleProfile profile, int bits, int steps) {
        final VehicleDriveSim.Trace trace = VehicleDriveSim.drive(profile, VehicleState.STOPPED, steps,
                index -> VehicleDriveSim.turning(bits));
        final int from = steps - 100;
        return new Cornering(
                trace.finalState().forwardSpeedBlocksPerTick(),
                Math.abs(trace.sweptDegrees(from, steps)) / 100D,
                trace.arcRadiusBlocks(from, steps));
    }

    /**
     * The radius one step after seeding the state at {@code speed} with the turn held.
     *
     * <p>Seeded rather than driven, because the two points of a slope have to be at exactly the two
     * speeds named and a throttle can only hold a speed the profile's own arithmetic reaches. The turn
     * rate is chosen from the incoming speed, so one step of a seeded state is the rate in force at that
     * speed exactly — which is the figure the slope is about.
     */
    private static double radiusAtSeededSpeed(float speed) {
        final VehicleProfile sled = ShippedSledFixture.sledWithAuthority(0.45F, MotorResponse.NONE);
        final VehicleDriveSim.Trace trace = VehicleDriveSim.drive(sled,
                new VehicleState(speed, 0F, 0F), 1,
                index -> VehicleDriveSim.throttleAndTurn(1F));
        final VehicleDriveSim.Step step = trace.step(0);
        // From the rate in force and the speed that chose it, which is the osculating radius at that
        // speed; the step's own chord is already a tick of acceleration away from it.
        return speed / Math.abs(Math.toRadians(step.yawDeltaDegrees()));
    }

    /** How much further round a corner braking gets the sled, as a ratio of swept heading. */
    private static double cornerAdvantage(float authority) {
        return corner(authority, BRAKING_INTO_THE_CORNER) / corner(authority, FLAT_OUT);
    }

    /** How much tighter braking makes the ten-tick arc, as a ratio of radii. */
    private static double radiusAdvantage(float authority) {
        return cornerRadius(authority, FLAT_OUT) / cornerRadius(authority, BRAKING_INTO_THE_CORNER);
    }

    private static double corner(float authority, int bits) {
        return Math.abs(cornerTrace(authority, bits)
                .sweptDegrees(STRAIGHT_STEPS, STRAIGHT_STEPS + CORNER_STEPS));
    }

    private static double cornerRadius(float authority, int bits) {
        return cornerTrace(authority, bits)
                .arcRadiusBlocks(STRAIGHT_STEPS, STRAIGHT_STEPS + CORNER_STEPS);
    }

    private static VehicleDriveSim.Trace cornerTrace(float authority, int bits) {
        final VehicleProfile sled = ShippedSledFixture.sledWithAuthority(authority, MotorResponse.NONE);
        return VehicleDriveSim.drive(sled, VehicleState.STOPPED, STRAIGHT_STEPS + CORNER_STEPS,
                index -> VehicleDriveSim.turning(
                        index < STRAIGHT_STEPS ? RiderIntent.FORWARD_BIT : bits));
    }

    /**
     * Blocks off the line by the time the vehicle has covered five blocks of ground, from a settled run.
     *
     * <p>Five blocks, not one second: an obstacle sits at a distance, so a boosted vehicle covering more
     * ground per tick is being asked a <em>harder</em> question and a per-second figure would hide that.
     * The straight phase is long enough for the speed, and where a furnace is fitted the heat, to settle
     * before the turn goes on.
     */
    private static double avoidanceOverFiveBlocks(float authority, MotorResponse motor, int bits) {
        final VehicleProfile sled = ShippedSledFixture.sledWithAuthority(authority, motor);
        final VehicleDriveSim.Trace trace = VehicleDriveSim.drive(sled, VehicleState.STOPPED, 400,
                index -> VehicleDriveSim.turning(
                        index < STRAIGHT_STEPS ? RiderIntent.FORWARD_BIT : bits));
        return trace.lateralOffsetAfterForwardBlocks(STRAIGHT_STEPS - 1, 5.0D);
    }

    /** The radius of a drift held at the gate speed exactly, measured off one step. */
    private static double driftRadiusAtGate(float authority) {
        final VehicleProfile sled = ShippedSledFixture.sledWithAuthority(authority, MotorResponse.NONE);
        final VehicleDriveSim.Trace trace = VehicleDriveSim.drive(sled,
                new VehicleState(0.12F, 0F, 0F), 1,
                index -> VehicleDriveSim.turning(FLAT_OUT | RiderIntent.JUMP_BIT));
        final VehicleDriveSim.Step step = trace.step(0);
        assertTrue(step.after().isDrifting(), "the gate has to be open for this to measure a drift");
        return 0.12D / Math.abs(Math.toRadians(step.yawDeltaDegrees()));
    }
}
