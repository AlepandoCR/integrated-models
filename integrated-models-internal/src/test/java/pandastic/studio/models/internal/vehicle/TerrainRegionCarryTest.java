package pandastic.studio.models.internal.vehicle;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.TerrainResponse;
import pandastic.studio.models.api.vehicle.VehicleKind;
import pandastic.studio.models.api.vehicle.VehicleProfile;
import pandastic.studio.models.api.vehicle.VehicleState;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the terrain probe reports when a region boundary refuses the columns ahead of a vehicle, and what
 * the rest of the layer then believes.
 *
 * <h2>The defect these pin, reported from a live Folia server</h2>
 * Three sleds racing. While the riders are near each other every sled climbs blocks correctly; when one
 * rider moves away the regions split, the boundary falls near another sled, and <em>that sled alone</em>
 * stops stepping up blocks — it still accelerates and steers perfectly and starts riding up kerbs on the
 * platform's own step-up instead. It recovers the moment the rider comes back, and nothing is logged.
 *
 * <p>The cause is one line of a correct refusal producing a wrong answer. {@code probeTerrain} stops its
 * walk at the first column {@code Bukkit.isOwnedByCurrentRegion} or {@code World.isChunkLoaded} refuses,
 * which is right — reading a column another region owns is undefined, and reading an unloaded chunk is a
 * chunk load performed inline on a ticking region. But a walk that found nothing reported
 * {@code isAheadKnown()} false, so {@code TerrainSample.rise()} was exactly zero and
 * {@code TerrainSolver} armed nothing. An unreadable column is not a flat column, and that is the whole
 * of the repair.
 *
 * <h2>What these assert that the fixture had to grow to allow</h2>
 * {@code FakeTerrainWorld} used to keep every probe inside the vehicle's own chunk, because the two
 * guards short-circuit to true there and the alternative needed a {@code Bukkit} server. The refusal is
 * now modelled — see that class — so these tests drive the <em>real</em> guard and the real walk rather
 * than a predicate of their own, which matters: the bug was never in the arithmetic, it was in which
 * branch the platform's answer sent the walk down.
 *
 * <p>Every world below is the same shape, built by {@link #worldWithAStepThreeColumnsAhead}: flat ground
 * at 64 with a one-block step three columns north. North is {@code +Z}, so the vehicle sits at
 * {@code z = 15.5} — inside chunk {@code (0, 0)} — and all three columns ahead are in chunk {@code (0, 1)}.
 * Refusing that one chunk refuses the whole look-ahead at its first column, which is precisely the
 * reported geometry.
 */
@DisplayName("terrain probe: a refused look-ahead carries the ground it last saw")
final class TerrainRegionCarryTest {

    /** Enough reach for a full block and a half, which is the shipped sled's step height. */
    private static final float REACH = 1.5F;

    /** Three columns, which is about what the shipped sled's speed asks for. */
    private static final float RUN = 3F;

    /** Yaw zero faces {@code +Z}. */
    private static final float NORTHBOUND = 0F;

    private static final int OWN_X = 8;

    /** Inside chunk {@code (0, 0)}, one block short of the boundary at {@code z = 16}. */
    private static final double OWN_Z = 15.5D;

    /** Where the ground is, and where the vehicle stands on it. */
    private static final double GROUND_Y = 64.0D;

    /** The step's top face, three columns north. */
    private static final double STEP_Y = 65.0D;

    /** The first column ahead, which is in the next chunk and is what the refusal refuses. */
    private static final int NEAR_Z = 16;

    /** The column the step is in. */
    private static final int STEP_Z = 18;

    private final TerrainSample sample = new TerrainSample();

    /**
     * Flat ground at {@link #GROUND_Y} with a one-block step three columns north of the vehicle.
     *
     * <p>Only the vehicle's own column and the nearest one ahead are given anything to find below the
     * surface, because those are the two the walk scans downward; every column past the nearest is
     * scanned upward from the vehicle's own surface, so the step is the only thing out there that has to
     * exist. The nearest column is one cube deep rather than filled, so that
     * {@link #aReadLedgeDeletesTheMemory} can mine the whole look-ahead away in two calls.
     */
    private static @NotNull FakeTerrainWorld worldWithAStepThreeColumnsAhead() {
        return new FakeTerrainWorld()
                .at((double) OWN_X + 0.5D, OWN_Z)
                .cube(OWN_X, 63, 15)
                .fillUnder(OWN_X, 15, 63, 4)
                .cube(OWN_X, 63, NEAR_Z)
                .cube(OWN_X, 64, STEP_Z);
    }

    // ------------------------------------------------------------------ the readable baseline

    @Test
    @DisplayName("a readable look-ahead is exactly what it always was, and is not carried")
    void aReadableLookAheadIsUnchanged() {
        final FakeTerrainWorld world = worldWithAStepThreeColumnsAhead();

        assertTrue(world.hostAt(GROUND_Y).probeTerrain(sample, REACH, NORTHBOUND, RUN));

        assertAll(
                () -> assertEquals(GROUND_Y, sample.surfaceY()),
                () -> assertEquals(STEP_Y, sample.surfaceYAhead()),
                () -> assertEquals(3.0D, sample.aheadRunBlocks(),
                        "the nearest column that DIFFERS is the one reported, and it is three out"),
                () -> assertEquals(1.0D, sample.rise()),
                () -> assertTrue(sample.isAheadKnown()),
                () -> assertFalse(sample.isAheadCarried(),
                        "nothing about a reading that was taken is second-hand")
        );
    }

    // ------------------------------------------------------------------ the refusal

    @Test
    @DisplayName("a refused look-ahead reports the step it last saw")
    void aRefusedLookAheadReportsTheRememberedStep() {
        final FakeTerrainWorld world = worldWithAStepThreeColumnsAhead();
        final EntityVehicleHost host = world.hostAt(GROUND_Y);

        // One reading while the rider is still near: the look-ahead is owned and the step is seen.
        assertTrue(host.probeTerrain(sample, REACH, NORTHBOUND, RUN));
        assertEquals(1.0D, sample.rise(), "the premise: the step is visible while the chunk is owned");

        // The rider leaves. The regions split and the chunk the whole look-ahead is in is no longer
        // this one's to read.
        world.unownedColumn(OWN_X, NEAR_Z);

        assertTrue(host.probeTerrain(sample, REACH, NORTHBOUND, RUN));
        assertAll(
                () -> assertTrue(sample.isAheadKnown(),
                        "before this, a refused walk reported no answer at all — and that is the whole "
                                + "bug: rise() was then exactly zero and nothing armed a climb"),
                () -> assertTrue(sample.isAheadSupported()),
                () -> assertTrue(sample.isAheadCarried(),
                        "and it says so, which is the one combination no measured reading can produce"),
                () -> assertEquals(STEP_Y, sample.surfaceYAhead()),
                () -> assertEquals(1.0D, sample.rise(), "a remembered block is still a block"),
                () -> assertEquals(GROUND_Y, sample.surfaceY(),
                        "the column UNDER the vehicle is never refused: the chunk a ticking entity is "
                                + "in is owned by the region ticking it")
        );
    }

    @Test
    @DisplayName("an unloaded chunk is refused the same way, and carried the same way")
    void anUnloadedChunkIsCarriedToo() {
        // The second guard, which is the one that must never be answered by reading: a read of an
        // unloaded chunk is a chunk LOAD performed inline on a ticking region.
        final FakeTerrainWorld world = worldWithAStepThreeColumnsAhead();
        final EntityVehicleHost host = world.hostAt(GROUND_Y);

        assertTrue(host.probeTerrain(sample, REACH, NORTHBOUND, RUN));
        world.unloadedColumn(OWN_X, NEAR_Z);

        assertTrue(host.probeTerrain(sample, REACH, NORTHBOUND, RUN));
        assertAll(
                () -> assertTrue(sample.isAheadCarried()),
                () -> assertEquals(1.0D, sample.rise())
        );
    }

    @Test
    @DisplayName("the carried step closes on the vehicle as it drives at it")
    void theCarriedStepClosesOnTheVehicle() {
        final FakeTerrainWorld world = worldWithAStepThreeColumnsAhead();
        final EntityVehicleHost host = world.hostAt(GROUND_Y);

        assertTrue(host.probeTerrain(sample, REACH, NORTHBOUND, RUN));
        final double clearanceWhenRead = sample.aheadClearanceBlocks();
        world.unownedColumn(OWN_X, NEAR_Z);

        // Four tenths of a block nearer, with the look-ahead still refused. Not a whole block, and that
        // is a property of the fixture worth knowing rather than a shortcut: the vehicle has to stay
        // inside its own chunk for the refusal to still be a refusal, because the chunk a ticking entity
        // is in is owned by definition — see crossingIntoTheRefusedChunkReadsItAgain.
        world.moveTo((double) OWN_X + 0.5D, GROUND_Y, OWN_Z + 0.4D);
        assertTrue(host.probeTerrain(sample, REACH, NORTHBOUND, RUN));

        assertAll(
                () -> assertTrue(sample.isAheadCarried()),
                () -> assertEquals(2.6D, sample.aheadRunBlocks(), 1e-9D,
                        "so the model's nose keeps coming up as it would have off a reading"),
                () -> assertEquals(clearanceWhenRead - 0.4D, sample.aheadClearanceBlocks(), 1e-9D,
                        "and the clearance keeps closing, which is what lets the climb arm at all: a "
                                + "stale one would never fall to the travel the rise takes")
        );
    }

    @Test
    @DisplayName("driving into the refused chunk reads it again, which is why the symptom is a band")
    void crossingIntoTheRefusedChunkReadsItAgain() {
        // Not the carry at all, and the reason the reported bug is a few blocks wide rather than
        // permanent: isReadable short-circuits to true for a column in the vehicle's OWN chunk, and the
        // chunk a ticking entity is in is owned by the region ticking it. So a vehicle that drives over
        // the boundary starts reading again by itself.
        final FakeTerrainWorld world = worldWithAStepThreeColumnsAhead();
        final EntityVehicleHost host = world.hostAt(GROUND_Y);

        assertTrue(host.probeTerrain(sample, REACH, NORTHBOUND, RUN));
        world.unownedColumn(OWN_X, NEAR_Z);

        world.moveTo((double) OWN_X + 0.5D, GROUND_Y, (double) NEAR_Z + 0.5D);
        assertTrue(host.probeTerrain(sample, REACH, NORTHBOUND, RUN));

        assertAll(
                () -> assertTrue(sample.isAheadKnown()),
                () -> assertFalse(sample.isAheadCarried(),
                        "a measured answer, because the refused chunk is now this vehicle's own")
        );
    }

    @Test
    @DisplayName("past the run it described, the reading is gone and the old behaviour is back")
    void pastTheRunTheReadingIsGone() {
        final FakeTerrainWorld world = worldWithAStepThreeColumnsAhead()
                // Ground three blocks east, so the vehicle has somewhere to stand.
                .cube(OWN_X + 3, 63, 15);
        final EntityVehicleHost host = world.hostAt(GROUND_Y);

        assertTrue(host.probeTerrain(sample, REACH, NORTHBOUND, RUN));
        world.unownedColumn(OWN_X, NEAR_Z);

        // Three blocks and a tenth away from where the reading was taken, which is past the three the
        // reading was about. Sideways rather than forwards, because a vehicle that drove forwards that
        // far would be inside the refused chunk and reading it again — and because "left behind
        // sideways" is as much somewhere else as "driven through". The reading is not stale; it is about
        // a column this vehicle is no longer anywhere near.
        world.moveTo((double) OWN_X + 3.5D, GROUND_Y, OWN_Z);
        assertTrue(host.probeTerrain(sample, REACH, NORTHBOUND, RUN));

        assertAll(
                () -> assertFalse(sample.isAheadKnown(),
                        "the honest fallback is what this layer did before the memory existed"),
                () -> assertFalse(sample.isAheadCarried()),
                () -> assertEquals(0.0D, sample.rise()),
                () -> assertTrue(Double.isNaN(sample.aheadClearanceBlocks()))
        );
    }

    @Test
    @DisplayName("a climb spends the remembered step, so a vehicle at a boundary cannot levitate")
    void aClimbSpendsTheRememberedStep() {
        final FakeTerrainWorld world = worldWithAStepThreeColumnsAhead();
        final EntityVehicleHost host = world.hostAt(GROUND_Y);

        assertTrue(host.probeTerrain(sample, REACH, NORTHBOUND, RUN));
        world.unownedColumn(OWN_X, NEAR_Z);

        // Part way up the step, which is the regime the carry exists to keep alive: the climb is a servo
        // and it needs the reading it was armed against to keep reading as a step.
        world.moveTo((double) OWN_X + 0.5D, GROUND_Y + 0.9D, OWN_Z);
        assertTrue(host.probeTerrain(sample, REACH, NORTHBOUND, RUN));
        assertTrue(sample.isAheadCarried(), "a climb in progress still has a step ahead of it");

        // And at the top of it, with the vehicle having gone nowhere horizontally — which is a vehicle
        // pressed against a kerb it cannot advance past. The reading is spent by having been taken.
        world.moveTo((double) OWN_X + 0.5D, STEP_Y, OWN_Z);
        assertTrue(host.probeTerrain(sample, REACH, NORTHBOUND, RUN));

        assertAll(
                () -> assertFalse(sample.isAheadKnown(),
                        "one remembered step is one climb, which is the airborne branch's own "
                                + "'clears the grade as it spends it' applied to a sample"),
                () -> assertEquals(0.0D, sample.rise())
        );
    }

    @Test
    @DisplayName("a column that WAS read and held no surface deletes the memory")
    void aReadLedgeDeletesTheMemory() {
        final FakeTerrainWorld world = worldWithAStepThreeColumnsAhead();
        final EntityVehicleHost host = world.hostAt(GROUND_Y);

        assertTrue(host.probeTerrain(sample, REACH, NORTHBOUND, RUN));
        assertEquals(STEP_Y, sample.surfaceYAhead(), "the premise: a step was remembered");

        // Somebody mines the whole look-ahead away while it is still readable. A ledge has to keep
        // reading as a ledge: the launch and the climb cancel one layer up both hang off that, so a
        // remembered block outliving the block would make a vehicle refuse to leave a lip it is on.
        world.air(OWN_X, 63, NEAR_Z).air(OWN_X, 64, STEP_Z);
        assertTrue(host.probeTerrain(sample, REACH, NORTHBOUND, RUN));
        assertAll(
                () -> assertTrue(sample.isAheadKnown(), "the columns were read"),
                () -> assertFalse(sample.isAheadSupported(), "and they hold nothing"),
                () -> assertFalse(sample.isAheadCarried())
        );

        // Then the boundary arrives. There is nothing left to carry, because the measurement deleted it.
        world.unownedColumn(OWN_X, NEAR_Z);
        assertTrue(host.probeTerrain(sample, REACH, NORTHBOUND, RUN));
        assertAll(
                () -> assertFalse(sample.isAheadKnown()),
                () -> assertFalse(sample.isAheadCarried())
        );
    }

    @Test
    @DisplayName("each vehicle carries its own reading")
    void theMemoryIsPerHost() {
        // Per host, which is per vehicle: the sample is a report and is overwritten by the next one, so
        // hanging a longer-lived history off it would put two lifetimes in one object.
        final FakeTerrainWorld world = worldWithAStepThreeColumnsAhead();
        final EntityVehicleHost seen = world.hostAt(GROUND_Y);
        assertTrue(seen.probeTerrain(sample, REACH, NORTHBOUND, RUN));

        world.unownedColumn(OWN_X, NEAR_Z);

        final FakeTerrainWorld other = worldWithAStepThreeColumnsAhead().unownedColumn(OWN_X, NEAR_Z);
        final TerrainSample freshVehicle = new TerrainSample();
        assertTrue(other.hostAt(GROUND_Y).probeTerrain(freshVehicle, REACH, NORTHBOUND, RUN));

        assertAll(
                () -> assertTrue(carriedBy(seen), "the one that saw the step carries it"),
                () -> assertFalse(freshVehicle.isAheadKnown(),
                        "a vehicle that arrived after the boundary did has nothing to carry, and gets "
                                + "the honest answer rather than its neighbour's")
        );
    }

    /** Probes {@code host} again and says whether the answer was carried. */
    private boolean carriedBy(@NotNull EntityVehicleHost host) {
        final TerrainSample probed = new TerrainSample();
        host.probeTerrain(probed, REACH, NORTHBOUND, RUN);
        return probed.isAheadCarried();
    }

    // ------------------------------------------------- what a carried reading is believed for

    @Test
    @DisplayName("a carried reading arms a climb, which is the whole point of carrying it")
    void aCarriedReadingArmsAClimb() {
        final VehicleProfile profile = climbingProfile();
        final TerrainSample carried = new TerrainSample();
        carried.set(GROUND_Y, GROUND_Y, true, STEP_Y, 1.0D, 0.0D, true);

        final TerrainSolver.Motion motion = TerrainSolver.respond(TerrainAttitude.LEVEL, carried,
                profile, VehicleState.STOPPED, VehicleState.STOPPED, 1F, true, false);

        assertTrue(motion.rise() > 0.0D,
                "TerrainSolver reads isAheadSupported() and nothing else, so a carried reading arming a "
                        + "climb is a decision taken where the reading is produced rather than one "
                        + "taken twice");
    }

    @Test
    @DisplayName("and the same reading with nothing carried arms nothing, which was the symptom")
    void aRefusedReadingWithNoMemoryArmsNothing() {
        final VehicleProfile profile = climbingProfile();
        final TerrainSample refused = new TerrainSample();
        refused.set(GROUND_Y, GROUND_Y, false, TerrainSample.NO_SURFACE,
                TerrainSample.PROBE_RUN_BLOCKS, TerrainSample.NO_CLEARANCE);

        final TerrainSolver.Motion motion = TerrainSolver.respond(TerrainAttitude.LEVEL, refused,
                profile, VehicleState.STOPPED, VehicleState.STOPPED, 1F, true, false);

        assertEquals(0.0D, motion.rise(),
                "which is the reported bug: accelerates and steers perfectly, does not step up");
    }

    @Test
    @DisplayName("a carried reading keeps a climb in flight from being read as a flight")
    void aCarriedReadingKeepsAClimbAlive() {
        // The second symptom of the same cause, and the one nobody would have guessed.
        // VehicleStepper.isAirborne's third term is `isClimbing() && isAheadSupported()`, which exists
        // because a climb's own servo lifts the root off its surface and the platform's support flag then
        // says airborne. With the column ahead refused, that term used to fail — so a boundary moving
        // under a climb in flight CANCELLED it, which is exactly the stall-and-snap the term was added
        // to delete.
        final VehicleProfile profile = climbingProfile();
        final TerrainAttitude climbing = new TerrainAttitude(0F, 0F, 0.5F, 0.25F, STEP_Y);

        final TerrainSample carried = new TerrainSample();
        carried.set(GROUND_Y + 0.5D, GROUND_Y, true, STEP_Y, 1.0D, 0.0D, true);

        final TerrainSample refused = new TerrainSample();
        refused.set(GROUND_Y + 0.5D, GROUND_Y, false, TerrainSample.NO_SURFACE,
                TerrainSample.PROBE_RUN_BLOCKS, TerrainSample.NO_CLEARANCE);

        assertAll(
                () -> assertFalse(VehicleStepper.isAirborne(profile, climbing, carried, true),
                        "a remembered block is somewhere to deliver the rise onto, so the root being "
                                + "off the ground is this layer's own doing"),
                () -> assertTrue(VehicleStepper.isAirborne(profile, climbing, refused, true),
                        "with nothing to carry the verdict is unchanged, and a ledge taken mid-climb "
                                + "still cancels — the up-to-step-height servo shove is still deleted")
        );
    }

    /**
     * A ground vehicle that climbs a whole block, with no launch and no angles in the way.
     *
     * <p>A block is the ceiling {@code VehicleFixtures.LAUNCH_TERRAIN_BOUNDS} permits, and it is all
     * these tests need: the step is one block and the question is whether it is armed at all.
     */
    private static @NotNull VehicleProfile climbingProfile() {
        final TerrainResponse terrain = VehicleFixtures.launching(0F, 0F, 1F, 4, 0F, 1F);
        return VehicleFixtures.launchProfile(VehicleKind.GROUND, terrain);
    }
}
