package pandastic.studio.models.internal.vehicle;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.RiderIntent;
import pandastic.studio.models.api.vehicle.TerrainResponse;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The four figures the owner judges a jump by: the launch, the apex, the air time and the range.
 *
 * <h2>Two halves, because two different things can be wrong</h2>
 * <ul>
 *   <li><strong>The arc</strong> — given a launch of v₀, does the flight reach the apex, last the ticks
 *       and cover the blocks the requirement describes. That is the published expression plus the
 *       platform's own recurrence, and it is asserted through {@link BallisticFlightSim#arcFrom}.</li>
 *   <li><strong>The run-up</strong> — does the pipeline present that expression with the grade it is
 *       supposed to. That is the grade carry, and it is asserted by driving a scripted ramp and a
 *       scripted lip through the real {@code VehicleStepper.plan}.</li>
 * </ul>
 * Collapsing them would mean a run-up defect and an arc defect failed the same assertion. Splitting them
 * is also what found the one place the specification's own figures are not reached; see
 * {@link #specTheLipStepBlendsTheGradeTowardZeroOnceSoASaturatedRampArrivesShort}.
 */
@DisplayName("drive: the arc a launch flies")
class LaunchArcDriveTest {

    /** The shipped sled's peak horizontal: {@code 0.42 x 1.5 boost x 1.6 heat}. */
    private static final float PEAK_SPEED = 1.008F;

    /**
     * Forward and the boost held.
     *
     * <p>Both, and that is not decoration: the one grounded step of a flight is the lag tick, and
     * {@code approach} is a fixed point there only while the forced speed <em>is</em> the target the held
     * keys and the forced heat ask for. The sled's peak is its top speed times the boost times a full
     * furnace, so reaching it needs the boost held and the furnace full.
     */
    private static final int FLAT_OUT = RiderIntent.FORWARD_BIT | RiderIntent.SPRINT_BIT;

    /** A response whose only live term is the launch, for asking the published method directly. */
    private static @NotNull TerrainResponse expression() {
        return new TerrainResponse(0F, 0F, 0F, 0F, 1, 1F, 0F, 1F, 0F, 0, 1F, 1F);
    }

    private static @NotNull BallisticFlightSim.Arc arc(float launch, double drop, double speed) {
        return BallisticFlightSim.arcFrom(launch,
                BallisticFlightSim.EARTH_GRAVITY_BLOCKS_PER_TICK_SQUARED,
                BallisticFlightSim.EARTH_AIR_DRAG, drop, speed);
    }

    // ------------------------------------------------------------------ the headline: three ramps

    @Test
    @DisplayName("three ramps a builder can build, at the sled's peak speed, to the launch height")
    void theThreeRampsReachTheirStatedApexAirTimeAndRange() {
        final TerrainResponse response = expression();
        final float gentle = response.launchSpeedBlocksPerTick(PEAK_SPEED, 0.25F);
        final float slab = response.launchSpeedBlocksPerTick(PEAK_SPEED, 0.5F);
        final float steep = response.launchSpeedBlocksPerTick(PEAK_SPEED, 1F);

        final BallisticFlightSim.Arc gentleArc = arc(gentle, 0.0D, PEAK_SPEED);
        final BallisticFlightSim.Arc slabArc = arc(slab, 0.0D, PEAK_SPEED);
        final BallisticFlightSim.Arc steepArc = arc(steep, 0.0D, PEAK_SPEED);

        assertAll(
                // 1-in-4, 14.04 degrees.
                () -> assertEquals(0.2445F, gentle, 1e-4F),
                () -> assertEquals(0.41D, gentleArc.apexBlocks(), 5e-3D),
                () -> assertEquals(8, gentleArc.airTicks()),
                () -> assertEquals(8.06D, gentleArc.distanceBlocks(), 5e-3D),

                // A slab staircase, 1-in-2, 26.57 degrees.
                () -> assertEquals(0.4508F, slab, 1e-4F),
                () -> assertEquals(1.35D, slabArc.apexBlocks(), 5e-3D),
                () -> assertEquals(13, slabArc.airTicks()),
                () -> assertEquals(13.10D, slabArc.distanceBlocks(), 5e-3D),

                // 45 degrees, which is the steepest grade a block grid expresses.
                () -> assertEquals(0.7128F, steep, 1e-4F),
                () -> assertEquals(3.15D, steepArc.apexBlocks(), 5e-3D),
                () -> assertEquals(19, steepArc.airTicks()),
                () -> assertEquals(19.15D, steepArc.distanceBlocks(), 5e-3D)
        );
    }

    @Test
    @DisplayName("and onto ground two blocks lower, which is the realistic case")
    void theSameThreeRampsOntoGroundTwoBlocksLower() {
        final TerrainResponse response = expression();
        final BallisticFlightSim.Arc gentle =
                arc(response.launchSpeedBlocksPerTick(PEAK_SPEED, 0.25F), 2.0D, PEAK_SPEED);
        final BallisticFlightSim.Arc slab =
                arc(response.launchSpeedBlocksPerTick(PEAK_SPEED, 0.5F), 2.0D, PEAK_SPEED);
        final BallisticFlightSim.Arc steep =
                arc(response.launchSpeedBlocksPerTick(PEAK_SPEED, 1F), 2.0D, PEAK_SPEED);

        assertAll(
                () -> assertEquals(13, gentle.airTicks()),
                () -> assertEquals(13.10D, gentle.distanceBlocks(), 5e-3D),
                () -> assertEquals(17, slab.airTicks()),
                () -> assertEquals(17.14D, slab.distanceBlocks(), 5e-3D),
                () -> assertEquals(22, steep.airTicks()),
                () -> assertEquals(22.18D, steep.distanceBlocks(), 5e-3D)
        );
    }

    @Test
    @DisplayName("a 1.5-block face is the 45-degree row, by structure rather than by a tuning failure")
    void aFaceSteeperThanFortyFiveDegreesIsTheFortyFiveDegreeRow() {
        final TerrainResponse response = expression();

        assertAll(
                () -> assertEquals(response.launchSpeedBlocksPerTick(PEAK_SPEED, 1F),
                        response.launchSpeedBlocksPerTick(PEAK_SPEED, 1.5F)),
                () -> assertEquals(arc(response.launchSpeedBlocksPerTick(PEAK_SPEED, 1F),
                                0.0D, PEAK_SPEED).airTicks(),
                        arc(response.launchSpeedBlocksPerTick(PEAK_SPEED, 1.5F),
                                0.0D, PEAK_SPEED).airTicks())
        );
    }

    // ------------------------------------------------------------------ the ladder

    @Test
    @DisplayName("the ladder on one 45-degree ramp: what heat and boost buy")
    void theLadderReproduces() {
        final TerrainResponse response = expression();
        final float cold = response.launchSpeedBlocksPerTick(0.420F, 1F);
        final float boosted = response.launchSpeedBlocksPerTick(0.630F, 1F);
        final float hot = response.launchSpeedBlocksPerTick(1.008F, 1F);

        final BallisticFlightSim.Arc coldArc = arc(cold, 0.0D, 0.420D);
        final BallisticFlightSim.Arc boostedArc = arc(boosted, 0.0D, 0.630D);
        final BallisticFlightSim.Arc hotArc = arc(hot, 0.0D, 1.008D);

        assertAll(
                () -> assertEquals(0.2970F, cold, 1e-4F),
                () -> assertEquals(0.61D, coldArc.apexBlocks(), 5e-3D),
                () -> assertEquals(10, coldArc.airTicks()),
                () -> assertEquals(4.20D, coldArc.distanceBlocks(), 5e-3D),

                () -> assertEquals(0.4455F, boosted, 1e-4F),
                () -> assertEquals(1.32D, boostedArc.apexBlocks(), 5e-3D),
                () -> assertEquals(13, boostedArc.airTicks()),
                () -> assertEquals(8.19D, boostedArc.distanceBlocks(), 5e-3D),

                () -> assertEquals(0.7128F, hot, 1e-4F),
                () -> assertEquals(3.15D, hotArc.apexBlocks(), 5e-3D),
                () -> assertEquals(19, hotArc.airTicks()),
                () -> assertEquals(19.15D, hotArc.distanceBlocks(), 5e-3D),

                // The ratios, which are what "a cold sled hops and a redlined one jumps" means. A
                // player's own jump reaches 1.25 blocks, so the cold row is under half of one.
                () -> assertEquals(5.2D, hotArc.apexBlocks() / coldArc.apexBlocks(), 0.05D),
                () -> assertEquals(4.6D, hotArc.distanceBlocks() / coldArc.distanceBlocks(), 0.05D),
                () -> assertTrue(coldArc.apexBlocks() < 1.25D)
        );
    }

    // ------------------------------------------------------------------ what the pipeline delivers

    @Test
    @DisplayName("the lip holds the grade it was carrying, so a saturated ramp delivers the derivation")
    void theLipHoldsTheCarriedGradeSoASaturatedRampDeliversTheDerivation() {
        // The pipeline half of section 3.1, and the test that would have caught the defect this
        // replaced.
        //
        // The step that crosses the lip is a GROUNDED control step, and the column ahead of it holds no
        // surface. For the whole of this feature's first cut the carry blended toward that absence as
        // though it were a reading of level ground, so the airborne step after it spent
        // g × (1 − launchGradeBlendPerTick): a saturated 45° ramp arrived at 1.95 blocks of apex
        // against the expression's own 3.15, and the ordering of the two keys INVERTED, because a
        // faster blend reached the lip having thrown more of the ramp away. See TerrainSolver.climb for
        // the repair, and why it is in the carry rather than in gradeAhead.
        //
        // These are therefore the SAME figures the closed form above asserts, reached through the real
        // solver, the real profile and the real sample instead of through arcFrom. The two halves of
        // the harness are deliberately independent, which is what let them disagree.
        final BallisticFlightSim recommended = BallisticFlightSim.sled(0.35F);
        recommended.climbRamp(1.0D, 20);
        recommended.forceHeat(1F);
        recommended.forceSpeed(PEAK_SPEED);
        recommended.flyUntil(0.0D, FLAT_OUT, 200);

        final BallisticFlightSim passThrough = BallisticFlightSim.sled(0.18F);
        passThrough.climbRamp(1.0D, 20);
        passThrough.forceHeat(1F);
        passThrough.forceSpeed(PEAK_SPEED);
        passThrough.flyUntil(0.0D, FLAT_OUT, 200);

        assertAll(
                () -> assertEquals(1F, recommended.gradeAtTheLip(), 1e-3F,
                        "the whole saturated grade, because the lip blends nothing"),
                () -> assertEquals(0.7127D, recommended.launchSpeed(), 1e-3D),
                () -> assertEquals(3.151D, recommended.apexBlocks(), 5e-3D),
                () -> assertEquals(19, recommended.airTicks()),
                () -> assertEquals(19.152D, recommended.flightDistanceBlocks(), 5e-3D),

                // A twenty-column ramp has converged to 0.9811 at this slower blend rather than to one,
                // and that remaining 1.9% is now the ONLY difference the two keys make here — where it
                // used to be swamped by the share each one forgot at the lip.
                () -> assertEquals(0.9811F, passThrough.gradeAtTheLip(), 1e-3F),
                () -> assertEquals(0.7059D, passThrough.launchSpeed(), 1e-3D),
                () -> assertEquals(3.095D, passThrough.apexBlocks(), 5e-3D),
                () -> assertEquals(19, passThrough.airTicks()),

                // And the ordering, which is what a retune must not undo unknowingly: the key that
                // learns a ramp faster jumps higher off it, at every ramp length. The old behaviour had
                // this backwards past about eight columns.
                () -> assertTrue(recommended.apexBlocks() > passThrough.apexBlocks(),
                        "a faster run-up has converged further by the lip and therefore jumps higher")
        );
    }

    @Test
    @DisplayName("the whole pipeline produces exactly one launch, from the grade it actually carried")
    void thePipelinesLaunchIsTheExpressionAppliedToTheGradeItCarried() {
        // The half that is about the pipeline rather than about the arc: whatever the grade turns out to
        // be, the launch is the published expression applied to it and to the speed the lag tick left.
        // So a future change to the carry moves this test's inputs rather than breaking its claim.
        final BallisticFlightSim sim = BallisticFlightSim.sled(0.35F);
        sim.climbRamp(1.0D, 12);
        sim.forceHeat(1F);
        sim.forceSpeed(PEAK_SPEED);
        sim.flyUntil(0.0D, FLAT_OUT, 200);

        final float expected = sim.profile().terrain()
                .launchSpeedBlocksPerTick(sim.speedAtTheLip(), sim.gradeAtTheLip());

        assertAll(
                () -> assertEquals(1, sim.launchCount()),
                () -> assertEquals((double) expected, sim.launchSpeed(), 1e-9D),
                () -> assertTrue(expected > 0F)
        );
    }

    @Test
    @DisplayName("a shallower ramp produces a smaller launch all the way down to nothing")
    void theGeometryReachesTheExpressionMonotonically() {
        final double steep = drivenLaunch(1.0D);
        final double slab = drivenLaunch(0.5D);
        final double gentle = drivenLaunch(0.25D);
        final double flat = drivenLaunch(0.0D);

        assertAll(
                () -> assertTrue(steep > slab, steep + " vs " + slab),
                () -> assertTrue(slab > gentle, slab + " vs " + gentle),
                () -> assertTrue(gentle > flat, gentle + " vs " + flat),
                () -> assertEquals(0.0D, flat, "flat ground launches exactly nothing")
        );
    }

    // ------------------------------------------------------------------ the run-up

    @Test
    @DisplayName("the run-up buys range, and one tick of ramp is about one block of it at full speed")
    void theRunUpCurveIsMonotoneInTheRampsLength() {
        // Section 3.3's own claim, measured through the pipeline rather than through the closed form:
        // at full speed one tick is about one block of ramp, so this is "apex against ramp length".
        final double oneColumn = drivenApex(0.35F, 1);
        final double threeColumns = drivenApex(0.35F, 3);
        final double eightColumns = drivenApex(0.35F, 8);
        final double twentyColumns = drivenApex(0.35F, 20);

        assertAll(
                () -> assertEquals(0.753D, oneColumn, 5e-3D),
                () -> assertEquals(2.232D, threeColumns, 5e-3D),
                () -> assertTrue(eightColumns > threeColumns),
                () -> assertTrue(twentyColumns > eightColumns),
                () -> assertEquals(3.151D, twentyColumns, 5e-3D,
                        "and it converges, because the grade does — on the expression's own figure"),
                // A single column at full speed is a hop and not a jump, which is the whole reason the
                // blend exists: the probe cannot tell one slab from the first column of a staircase.
                // Measured against a player's own jump of 1.25 blocks rather than against a round
                // number, because that is the comparison a circuit builder actually makes.
                () -> assertTrue(drivenApex(0.18F, 1) < 1.25D,
                        () -> "one column at the pass-through blend: " + drivenApex(0.18F, 1))
        );
    }

    @Test
    @DisplayName("a lone slab is a bump and not a jump, which is what the blend is for")
    void aLoneSlabIsABumpAndNotAJump() {
        // The figure 15-el-trineo.md states, and the sentence that justifies the key existing at all:
        // the probe cannot tell one slab from the first column of a staircase, so without a run-up a
        // kerb would launch a sled at full speed. Driven rather than computed, because what reaches the
        // expression here is one blend of half a block over one column and then the lip's own blend
        // toward zero — two multiplications nothing else in this suite exercises together.
        //
        // At the pass-through blend it barely leaves the lip at all: one blend of 0.18 applied to half
        // a block over one column is 0.09 of grade, and the lag tick has already dropped the vehicle
        // 0.0784 below the lip before the launch is spent.
        //
        // These are the absolute peak figures — full heat AND boost — so they are the worst case for the
        // claim rather than a typical one. A cold sled off the same kerb is a fraction of them.
        final double recommended = drivenApex(0.35F, 0.5D, 1);
        final double passThrough = drivenApex(0.18F, 0.5D, 1);

        assertAll(
                () -> assertEquals(0.199D, recommended, 5e-3D),
                () -> assertEquals(0.022D, passThrough, 5e-3D),
                // A sixth of a player's own jump is a bump. This is the claim, not the ratio below.
                () -> assertTrue(recommended < 0.25D,
                        () -> "a lone slab at full heat and boost is still a bump: " + recommended),

                // And the comparison that matters to a circuit builder: the same slab against the first
                // column of a 45-degree ramp, which is the thing the blend has to tell it apart from.
                () -> assertTrue(drivenApex(0.35F, 1.0D, 1) > 3.5D * recommended,
                        "one column of real ramp is several times a slab, at the same blend")
        );
    }

    @Test
    @DisplayName("and the slower run-up is slower to learn, which is the trade the key describes")
    void theSlowerRunUpLearnsLater() {
        assertAll(
                () -> assertTrue(drivenApex(0.35F, 1) > drivenApex(0.18F, 1)),
                () -> assertTrue(drivenApex(0.35F, 3) > drivenApex(0.18F, 3)),
                // AND THERE IS NO CROSSOVER, which is the half worth asserting: the faster blend is
                // ahead at every ramp length, because the only thing either key does now is decide how
                // much of the ramp has been learnt by the lip. The first cut of this feature inverted
                // here — the lip spent one blend of its own, so the key that learnt faster also forgot
                // more — and an operator turning it up got a lower jump off a long ramp. By twenty
                // columns the two are within 1.9% because both have nearly converged, which is the
                // trade the key describes and the whole of it.
                () -> assertTrue(drivenApex(0.35F, 20) > drivenApex(0.18F, 20),
                        "the dial must not invert at any ramp length")
        );
    }

    // ------------------------------------------------------------------ helpers

    /** The launch the pipeline produces off a ramp of {@code rise} per column, saturated. */
    private static double drivenLaunch(double rise) {
        final BallisticFlightSim sim = BallisticFlightSim.sled(0.35F);
        if (rise > 0.0D) {
            sim.climbRamp(rise, 20);
        } else {
            sim.runFlat(20);
        }
        sim.forceHeat(1F);
        sim.forceSpeed(PEAK_SPEED);
        sim.flyUntil(0.0D, FLAT_OUT, 200);
        return sim.launchSpeed();
    }

    /** The apex the pipeline reaches off a {@code columns}-column 45-degree ramp at {@code blend}. */
    private static double drivenApex(float blend, int columns) {
        return drivenApex(blend, 1.0D, columns);
    }

    /** The same off a ramp of {@code rise} per column, which is what a slab staircase is. */
    private static double drivenApex(float blend, double rise, int columns) {
        final BallisticFlightSim sim = BallisticFlightSim.sled(blend);
        sim.climbRamp(rise, columns);
        sim.forceHeat(1F);
        sim.forceSpeed(PEAK_SPEED);
        sim.flyUntil(0.0D, FLAT_OUT, 200);
        return sim.apexBlocks();
    }

    @Test
    @DisplayName("the throttle is not what holds the speed, so a coasting arc covers the same ground")
    void theArcIsTheSameWithTheKeysReleasedInTheAir() {
        final BallisticFlightSim held = BallisticFlightSim.sled(0.35F);
        held.climbRamp(1.0D, 20);
        held.forceHeat(1F);
        held.forceSpeed(PEAK_SPEED);
        held.flyUntil(0.0D, FLAT_OUT, 200);

        final BallisticFlightSim released = BallisticFlightSim.sled(0.35F);
        released.climbRamp(1.0D, 20);
        released.forceHeat(1F);
        released.forceSpeed(PEAK_SPEED);
        // The throttle is held through the lag tick, which is still a grounded step, and released for
        // the whole flight. That is what isolates the hold from the take-off speed.
        released.flyUntil(0.0D, FLAT_OUT, 0, 200);

        assertAll(
                () -> assertEquals(held.airTicks(), released.airTicks()),
                () -> assertEquals(held.flightDistanceBlocks(), released.flightDistanceBlocks(),
                        "bit for bit, because approach is not called while airborne"),
                () -> assertEquals(held.launchSpeed(), released.launchSpeed())
        );
    }

    @Test
    @DisplayName("and the brake does not slow it either, which is what makes the retention key-blind")
    void theArcIsTheSameOnTheBrake() {
        final BallisticFlightSim coasting = BallisticFlightSim.sled(0.35F);
        coasting.climbRamp(1.0D, 20);
        coasting.forceHeat(1F);
        coasting.forceSpeed(PEAK_SPEED);
        coasting.flyUntil(0.0D, FLAT_OUT, 0, 200);

        final BallisticFlightSim braking = BallisticFlightSim.sled(0.35F);
        braking.climbRamp(1.0D, 20);
        braking.forceHeat(1F);
        braking.forceSpeed(PEAK_SPEED);
        braking.flyUntil(0.0D, FLAT_OUT, RiderIntent.BACKWARD_BIT, 200);

        assertAll(
                () -> assertEquals(coasting.airTicks(), braking.airTicks()),
                () -> assertEquals(coasting.flightDistanceBlocks(), braking.flightDistanceBlocks())
        );
    }

    @Test
    @DisplayName("every airborne step covers exactly the take-off speed, which is the 100% retention")
    void everyAirborneStepCoversTheSameGround() {
        final BallisticFlightSim sim = BallisticFlightSim.sled(0.35F);
        sim.climbRamp(1.0D, 20);
        sim.forceHeat(1F);
        sim.forceSpeed(PEAK_SPEED);
        sim.flyUntil(2.0D, FLAT_OUT, 0, 200);

        final double expected = (double) sim.speedAtTheLip();
        for (final BallisticFlightSim.Sample taken : sim.trace()) {
            if (!taken.offGround()) {
                continue;
            }
            assertEquals(expected, taken.stepDistance(), 1e-9D,
                    () -> "airborne step " + taken.tick() + " covered " + taken.stepDistance());
        }
        assertTrue(sim.airTicks() > 10, "and the flight has to be long enough to be worth asserting");
    }

    /** Keeps the one-key fixture honest: the ramp is driven with the throttle, never coasting onto it. */
    @Test
    @DisplayName("the ramp itself is driven, so the grade is the production code's own answer")
    void theRampIsDrivenRatherThanInjected() {
        final BallisticFlightSim sim = BallisticFlightSim.sled(1F);
        sim.climbRamp(1.0D, 4);

        assertAll(
                () -> assertTrue(sim.latest().grade() > 0F,
                        "a ramp read through the real probe produces a grade"),
                () -> assertEquals(1F, sim.latest().grade(), 1e-6F,
                        "and at a snapping run-up it is the reading itself"),
                () -> assertTrue(sim.latest().deltaY() > 0.0D,
                        "while the climb is still writing a rise, which is the grounded behaviour")
        );
    }

    @Test
    @DisplayName("a vehicle driven only on the flat never launches, however fast")
    void flatGroundNeverLaunches() {
        final BallisticFlightSim sim = BallisticFlightSim.sled(0.35F);
        sim.runFlat(20);
        sim.forceHeat(1F);
        sim.forceSpeed(PEAK_SPEED);
        // Flat out, so the forced speed is the target the lag tick's own approach is a fixed point at:
        // with the boost released the target is 0.672 and that one grounded step would brake toward it,
        // which would make this a test about the brake rather than about the absence of a launch.
        sim.flyUntil(2.0D, FLAT_OUT, 200);

        assertAll(
                () -> assertEquals(0, sim.launchCount()),
                () -> assertEquals(0.0D, sim.launchSpeed()),
                // Today's figures, for the same lip: seven ticks and seven blocks to ground two blocks
                // lower, with no ascending phase at all.
                () -> assertEquals(7, sim.airTicks()),
                () -> assertEquals(7.056D, sim.flightDistanceBlocks(), 5e-3D)
        );
    }
}
