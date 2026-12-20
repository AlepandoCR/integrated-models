package pandastic.studio.models.internal.vehicle;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The three bounds on carrying a refused terrain reading, each driven on its own.
 *
 * <h2>Why each bound is tested in isolation and what that costs to arrange</h2>
 * The bounds overlap on any realistic trajectory: a vehicle that climbs a remembered step has both taken
 * it and travelled a block, and a vehicle that drives through one has both arrived and turned a little.
 * A suite that drove a plausible approach would therefore pass with any two of the three implemented, and
 * the missing one would be found by a server. So every test here chooses a run long enough that the
 * distance bound cannot fire, or a remembered surface that the step-taken bound cannot be about, and says
 * which bound it is pinning in its own name.
 *
 * <p>Nothing here touches a platform type. The memory is arithmetic over seven numbers, which is the
 * whole reason it is a class of its own rather than three fields inside
 * {@code EntityVehicleHost.probeTerrain}; see {@code TerrainRegionCarryTest} for the same behaviour
 * driven through the real probe and the real ownership guard.
 */
@DisplayName("the carried terrain reading: what keeps it and what spends it")
final class TerrainAheadMemoryTest {

    /** Where the readings below are taken from. */
    private static final double READ_X = 100.5D;

    /** @see #READ_X */
    private static final double READ_Y = 64.0D;

    /** @see #READ_X */
    private static final double READ_Z = 200.5D;

    /** Yaw zero faces {@code +Z}, so the probe's aim is {@code (0, 1)}. */
    private static final double NORTH_X = 0.0D;

    /** @see #NORTH_X */
    private static final double NORTH_Z = 1.0D;

    /** A one-block step up, which is the reading the whole feature exists to carry. */
    private static final double STEP_SURFACE = 65.0D;

    /** Long enough that no travel in these tests can reach it, so the distance bound stays quiet. */
    private static final double LONG_RUN = 4.0D;

    private final TerrainAheadMemory memory = new TerrainAheadMemory();

    /** The aim a vehicle turned {@code degrees} off north points along. */
    private static double aimX(double degrees) {
        // The probe's own convention: Minecraft yaw grows clockwise from +Z, so the facing is (-sin, cos).
        return -Math.sin(Math.toRadians(degrees));
    }

    /** @see #aimX */
    private static double aimZ(double degrees) {
        return Math.cos(Math.toRadians(degrees));
    }

    /** Remembers a one-block step {@code run} blocks ahead with {@code clearance} blocks of travel left. */
    private void rememberStep(double run, double clearance) {
        this.memory.remember(READ_X, READ_Y, READ_Z, NORTH_X, NORTH_Z, STEP_SURFACE, run, clearance);
    }

    /** Whether the memory would answer for a vehicle standing here, still facing north. */
    private boolean recallAt(double x, double y, double z) {
        return this.memory.describesGroundAhead(x, y, z, NORTH_X, NORTH_Z);
    }

    // ------------------------------------------------------------------ what is remembered at all

    @Test
    @DisplayName("nothing is carried before anything has been read")
    void nothingIsCarriedBeforeAnythingIsRead() {
        assertAll(
                () -> assertFalse(this.memory.isHeld()),
                () -> assertFalse(recallAt(READ_X, READ_Y, READ_Z),
                        "a vehicle's first refused step has nothing to fall back on, which is exactly "
                                + "what this layer reported for every refusal before the memory existed")
        );
    }

    @Test
    @DisplayName("a column that was read and held no surface deletes what was remembered")
    void aReadColumnWithNoSurfaceDeletesTheMemory() {
        rememberStep(LONG_RUN, 2.0D);
        assertTrue(this.memory.isHeld(), "the step was remembered");

        // The ledge. A measurement supersedes a memory in BOTH directions, and this is the direction that
        // is easy to leave out: the launch and the climb cancel one layer up both hang off a ledge
        // reading as a ledge, so a remembered block that outlived the block would make a vehicle refuse
        // to leave a ramp it is standing on the lip of.
        this.memory.remember(READ_X, READ_Y, READ_Z, NORTH_X, NORTH_Z,
                TerrainSample.NO_SURFACE, TerrainSample.PROBE_RUN_BLOCKS, TerrainSample.NO_CLEARANCE);

        assertAll(
                () -> assertFalse(this.memory.isHeld()),
                () -> assertFalse(recallAt(READ_X, READ_Y, READ_Z))
        );
    }

    @Test
    @DisplayName("a reading whose own distance is unknown is not remembered")
    void aReadingWithNoUsableRunIsNotRemembered() {
        // The run is the denominator of two of the three bounds, so a reading without one cannot be
        // bounded by them. Refusing it here is what keeps those bounds from having to answer for a NaN.
        this.memory.remember(READ_X, READ_Y, READ_Z, NORTH_X, NORTH_Z, STEP_SURFACE, 0.0D, 1.0D);
        assertFalse(this.memory.isHeld(), "a run of zero names no column");

        this.memory.remember(READ_X, READ_Y, READ_Z, NORTH_X, NORTH_Z,
                STEP_SURFACE, Double.NaN, 1.0D);
        assertFalse(this.memory.isHeld(), "and neither does a NaN one");
    }

    @Test
    @DisplayName("forgetting leaves nothing to carry")
    void forgettingLeavesNothingToCarry() {
        rememberStep(LONG_RUN, 2.0D);
        this.memory.forget();

        assertAll(
                () -> assertFalse(this.memory.isHeld()),
                () -> assertFalse(recallAt(READ_X, READ_Y, READ_Z))
        );
    }

    // ------------------------------------------------------------------ the reading closes on the vehicle

    @Test
    @DisplayName("a refusal one step later carries the reading unchanged")
    void aRefusalCarriesTheReading() {
        rememberStep(LONG_RUN, 2.5D);

        assertAll(
                () -> assertTrue(recallAt(READ_X, READ_Y, READ_Z)),
                () -> assertEquals(STEP_SURFACE, this.memory.surfaceYAhead()),
                () -> assertEquals(LONG_RUN, this.memory.runBlocksFrom(READ_X, READ_Z)),
                () -> assertEquals(2.5D, this.memory.clearanceBlocksFrom(READ_X, READ_Z))
        );
    }

    @Test
    @DisplayName("the run and the clearance close with the approach, which is what makes a climb arm")
    void theRunAndTheClearanceCloseWithTheApproach() {
        rememberStep(LONG_RUN, 2.5D);

        // One block nearer along the heading the reading was taken on.
        assertAll(
                () -> assertTrue(recallAt(READ_X, READ_Y, READ_Z + 1.0D)),
                () -> assertEquals(3.0D, this.memory.runBlocksFrom(READ_X, READ_Z + 1.0D),
                        "the run is the grade's denominator, so a remembered step steepens the model's "
                                + "nose as the vehicle closes on it, exactly as the walk's own answer does"),
                // The one that matters. TerrainSolver.arrivesWithinTheClimb arms only once the clearance
                // is down to the travel the rise takes, so a clearance reported as it was measured would
                // never fall to that figure while the memory lived and the climb would never be armed at
                // all — the memory would expire having bought nothing.
                () -> assertEquals(1.5D, this.memory.clearanceBlocksFrom(READ_X, READ_Z + 1.0D))
        );
    }

    @Test
    @DisplayName("the run is floored at one column and the clearance at zero")
    void theReducedNumbersStayInTheRangeAMeasurementOccupies() {
        rememberStep(LONG_RUN, 2.5D);

        assertAll(
                () -> assertEquals((double) TerrainSample.PROBE_RUN_BLOCKS,
                        this.memory.runBlocksFrom(READ_X, READ_Z + 3.9D),
                        "one column is the shortest run any measured reading reports, so a carried one "
                                + "stays inside the range this layer was written against rather than "
                                + "relying on the grade clamp two classes away"),
                () -> assertEquals(0.0D, this.memory.clearanceBlocksFrom(READ_X, READ_Z + 3.0D),
                        "zero is 'already touching', which is the answer that gets a wedged vehicle its "
                                + "one-tick rise")
        );
    }

    @Test
    @DisplayName("a reading that carried no clearance carries none out")
    void anUnmeasuredClearanceIsNotInvented() {
        this.memory.remember(READ_X, READ_Y, READ_Z, NORTH_X, NORTH_Z,
                STEP_SURFACE, LONG_RUN, TerrainSample.NO_CLEARANCE);

        assertAll(
                () -> assertTrue(recallAt(READ_X, READ_Y, READ_Z + 1.0D)),
                () -> assertTrue(Double.isNaN(this.memory.clearanceBlocksFrom(READ_X, READ_Z + 1.0D)),
                        "NO_CLEARANCE says the distance was not measured; subtracting from it would "
                                + "invent a measurement, and a climb armed against one takes its whole "
                                + "configured duration on purpose")
        );
    }

    @Test
    @DisplayName("travel across the heading closes nothing, and travel backwards does not lengthen it")
    void onlyTheApproachAlongTheHeadingCounts() {
        rememberStep(LONG_RUN, 2.5D);

        assertAll(
                () -> assertEquals(LONG_RUN, this.memory.runBlocksFrom(READ_X + 1.0D, READ_Z),
                        "a vehicle that moved sideways is no nearer the column"),
                () -> assertEquals(2.5D, this.memory.clearanceBlocksFrom(READ_X + 1.0D, READ_Z)),
                () -> assertEquals(LONG_RUN, this.memory.runBlocksFrom(READ_X, READ_Z - 1.0D),
                        "and one that backed away has not negatively approached it: a run that GREW "
                                + "would be a number no reading ever reported"),
                () -> assertEquals(2.5D, this.memory.clearanceBlocksFrom(READ_X, READ_Z - 1.0D))
        );
    }

    // ------------------------------------------------------------------ bound one: spent by being taken

    @Test
    @DisplayName("a climb spends the step it delivered, so one remembered step is one climb")
    void aClimbSpendsTheStepItDelivered() {
        // A long run, so the distance bound cannot be what fires: a block of rise is a quarter of it.
        rememberStep(LONG_RUN, 0.0D);

        assertAll(
                () -> assertTrue(recallAt(READ_X, READ_Y + 0.9D, READ_Z),
                        "part way up, the reading is still what the climb is being delivered against"),
                () -> assertFalse(recallAt(READ_X, STEP_SURFACE, READ_Z),
                        "and at the surface it described, it is spent. Without this a vehicle pressed "
                                + "against a kerb it cannot advance past re-arms the same remembered "
                                + "step every time the previous climb completes, and climbs on a memory"),
                () -> assertFalse(recallAt(READ_X, STEP_SURFACE + 2.0D, READ_Z),
                        "and it stays spent above it")
        );
    }

    @Test
    @DisplayName("a level reading has no step to spend, so rising does not drop it")
    void aLevelReadingIsNotSpendableByRising() {
        // The contrast that makes the previous test about the STEP rather than about the vehicle's y.
        this.memory.remember(READ_X, READ_Y, READ_Z, NORTH_X, NORTH_Z, READ_Y, LONG_RUN, 2.0D);

        assertTrue(recallAt(READ_X, READ_Y + 1.0D, READ_Z),
                "a reading of level ground cannot arm a climb at all — its rise is zero — so there is "
                        + "nothing for a climb to have taken, and dropping it would cost the model's "
                        + "nose a hillside it is still on");
    }

    // ------------------------------------------------------------------ bound two: the run covered

    @Test
    @DisplayName("a reading is dropped once the vehicle has covered the run it described")
    void aReadingIsDroppedOnceItsRunIsCovered() {
        // A step far above anything reached here, so the step-taken bound cannot be what fires.
        this.memory.remember(READ_X, READ_Y, READ_Z, NORTH_X, NORTH_Z, 80.0D, 3.0D, 2.7D);

        assertAll(
                () -> assertTrue(recallAt(READ_X, READ_Y, READ_Z + 2.9D)),
                () -> assertFalse(recallAt(READ_X, READ_Y, READ_Z + 3.0D),
                        "TerrainSampleGate's own override, restated: a vehicle that has travelled the "
                                + "run is standing where the reading said 'ahead' was, so the reading is "
                                + "not stale, it is about somewhere else"),
                () -> assertFalse(recallAt(READ_X + 3.5D, READ_Y, READ_Z),
                        "left behind sideways is as much 'somewhere else' as driven through")
        );
    }

    @Test
    @DisplayName("the vertical counts toward the run, so a memory cannot be levitated on")
    void theVerticalCountsTowardTheRun() {
        // One column of run and a step far above, so only the distance bound can fire. The gate measures
        // its own override in three dimensions for exactly this reason: a climb moves the vehicle
        // vertically and almost not at all horizontally, so a horizontal-only budget would be no budget.
        this.memory.remember(READ_X, READ_Y, READ_Z, NORTH_X, NORTH_Z,
                80.0D, TerrainSample.PROBE_RUN_BLOCKS, 0.0D);

        assertAll(
                () -> assertTrue(recallAt(READ_X, READ_Y + 0.5D, READ_Z)),
                () -> assertFalse(recallAt(READ_X, READ_Y + 1.0D, READ_Z),
                        "a block of rise off a one-column reading has spent its whole budget")
        );
    }

    // ------------------------------------------------------------------ bound three: the aim

    @Test
    @DisplayName("a turn that aims the probe a whole column away drops the reading")
    void aTurnThatAimsAtADifferentColumnDropsTheReading() {
        rememberStep(LONG_RUN, 2.0D);

        // Four blocks out, 2 · run · sin(Δ/2) passes one column between 14 and 15 degrees. Without this
        // bound a vehicle that spun on the spot beside a region boundary would climb a remembered step
        // that is now behind it — one hop, bounded by the step-taken rule, with nothing to point at.
        assertAll(
                () -> assertTrue(this.memory.describesGroundAhead(
                        READ_X, READ_Y, READ_Z, aimX(14.0D), aimZ(14.0D)),
                        "a 14 degree turn still aims at the same column four blocks out"),
                () -> assertFalse(this.memory.describesGroundAhead(
                        READ_X, READ_Y, READ_Z, aimX(15.0D), aimZ(15.0D)),
                        "a 15 degree one does not"),
                () -> assertFalse(this.memory.describesGroundAhead(
                        READ_X, READ_Y, READ_Z, aimX(180.0D), aimZ(180.0D)),
                        "and a reversal is the case a sine of the raw angle would have let through: "
                                + "sin(180) is zero, the chord between two unit aims is not")
        );
    }

    @Test
    @DisplayName("the tolerance scales with the distance, because the aim does")
    void theAimToleranceScalesWithTheRun() {
        // The same turn, judged against a reading about the adjacent column: the probe's target has moved
        // about a quarter of a block, which is not a different column.
        this.memory.remember(READ_X, READ_Y, READ_Z, NORTH_X, NORTH_Z,
                STEP_SURFACE, TerrainSample.PROBE_RUN_BLOCKS, 0.0D);

        assertTrue(this.memory.describesGroundAhead(
                READ_X, READ_Y, READ_Z, aimX(15.0D), aimZ(15.0D)),
                "one column out, 15 degrees moves the aim 0.26 blocks; four columns out it moves it "
                        + "1.04, which is why the bound is a distance rather than an angle");
    }
}
