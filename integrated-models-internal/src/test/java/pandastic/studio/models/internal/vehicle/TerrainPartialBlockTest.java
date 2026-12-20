package pandastic.studio.models.internal.vehicle;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the terrain probe reads off a block that is not a full cube, and what the same host reports about
 * the root's own support.
 *
 * <h2>The defect these pin</h2>
 * {@code surfaceIn} returned {@code blockY + 1} for every non-passable block, so a slab, a snow layer
 * and a carpet all read as a whole block of height. It is the same addition on both sides of the probe
 * and it broke them differently, which is why the two halves are tested separately as well as together:
 * the column <em>ahead</em> over-reported its rise, and the column <em>under</em> the vehicle put its own
 * surface half a block above where the vehicle actually sat — which cancelled the next real step to
 * nothing, so a vehicle on a slab stopped climbing altogether.
 *
 * <p>Every number here is a height a vanilla block actually has, because the question is not whether the
 * arithmetic composes but whether the probe agrees with the server about where a vehicle rests.
 */
@DisplayName("terrain probe: partial blocks")
final class TerrainPartialBlockTest {

    /** Enough reach for a full block, which is what a vehicle that can step onto one is configured with. */
    private static final float REACH = 1F;

    /** One column ahead, which keeps the probe inside the vehicle's own chunk. */
    private static final float RUN = 1F;

    /** Yaw zero faces +Z, so the column ahead is the one at {@code z + 1}. */
    private static final float NORTHBOUND = 0F;

    private static final int OWN_X = 8;
    private static final int OWN_Z = 8;
    private static final int AHEAD_Z = 9;

    private final TerrainSample sample = new TerrainSample();

    @Test
    @DisplayName("a full cube still reads the top of its own cell")
    void cubeIsUnchanged() {
        final FakeTerrainWorld world = new FakeTerrainWorld()
                .cube(OWN_X, 63, OWN_Z)
                .fillUnder(OWN_X, OWN_Z, 63, 4);

        assertTrue(world.hostAt(64.0D).probeTerrain(sample, REACH, NORTHBOUND, RUN));
        assertEquals(64.0D, sample.surfaceY(),
                "a cube's collision reaches the top of its cell, which is what it always read");
    }

    @Test
    @DisplayName("a slab under the vehicle reads half a block, not a whole one")
    void slabUnderTheVehicleReadsItsRealFace() {
        final FakeTerrainWorld world = new FakeTerrainWorld()
                .slab(OWN_X, 64, OWN_Z)
                .fillUnder(OWN_X, OWN_Z, 64, 4);

        assertTrue(world.hostAt(64.5D).probeTerrain(sample, REACH, NORTHBOUND, RUN));
        assertEquals(64.5D, sample.surfaceY(),
                "the vehicle is standing on the slab's face at 64.5; reading 65 is half a block of lie");
    }

    @Test
    @DisplayName("a snow layer reads the layers it holds")
    void snowReadsItsLayers() {
        // Five layers of snow: collision ten pixels up, which is 0.625 of a block.
        final FakeTerrainWorld world = new FakeTerrainWorld()
                .put(OWN_X, 64, OWN_Z, 0.625D)
                .fillUnder(OWN_X, OWN_Z, 64, 4);

        assertTrue(world.hostAt(64.625D).probeTerrain(sample, REACH, NORTHBOUND, RUN));
        assertEquals(64.625D, sample.surfaceY(), "a snow layer is as tall as the layers in it");
    }

    @Test
    @DisplayName("a carpet reads the one pixel it is")
    void carpetReadsOnePixel() {
        final FakeTerrainWorld world = new FakeTerrainWorld()
                .put(OWN_X, 64, OWN_Z, 0.0625D)
                .fillUnder(OWN_X, OWN_Z, 64, 4);

        assertTrue(world.hostAt(64.0625D).probeTerrain(sample, REACH, NORTHBOUND, RUN));
        assertEquals(64.0625D, sample.surfaceY(),
                "a carpet has collision, so it is a surface — one sixteenth of a block of it");
    }

    @Test
    @DisplayName("a fence reads taller than its own cell, because its collision is")
    void fenceReadsAboveItsCell() {
        // A fence's collision is 24 pixels, which is the whole reason a player cannot jump one.
        final FakeTerrainWorld world = new FakeTerrainWorld()
                .put(OWN_X, 64, OWN_Z, 1.5D)
                .fillUnder(OWN_X, OWN_Z, 64, 4);

        assertTrue(world.hostAt(65.5D).probeTerrain(sample, REACH, NORTHBOUND, RUN));
        assertEquals(65.5D, sample.surfaceY(),
                "clamping to the cell would make a fence a one-block step a vehicle could take");
    }

    @Test
    @DisplayName("a slab ahead is half a step, which used to be a whole one")
    void slabAheadIsHalfAStep() {
        final FakeTerrainWorld world = new FakeTerrainWorld()
                .cube(OWN_X, 63, OWN_Z)
                .fillUnder(OWN_X, OWN_Z, 63, 4)
                .slab(OWN_X, 64, AHEAD_Z)
                .cube(OWN_X, 63, AHEAD_Z)
                .fillUnder(OWN_X, AHEAD_Z, 63, 4);

        assertTrue(world.hostAt(64.0D).probeTerrain(sample, REACH, NORTHBOUND, RUN));
        assertEquals(64.0D, sample.surfaceY());
        assertEquals(64.5D, sample.surfaceYAhead());
        assertEquals(0.5D, sample.rise(),
                "a slab is half a block of rise; reading a whole one both over-climbs it and can push "
                        + "the step past a configured step height that would have admitted it");
    }

    @Test
    @DisplayName("standing on a slab, the full block ahead is still a step")
    void aSlabDoesNotCancelTheNextStep() {
        // The reported symptom, as a world: a slab climbed, and the block beyond it never taken.
        final FakeTerrainWorld world = new FakeTerrainWorld()
                .slab(OWN_X, 64, OWN_Z)
                .fillUnder(OWN_X, OWN_Z, 64, 4)
                .cube(OWN_X, 64, AHEAD_Z)
                .fillUnder(OWN_X, AHEAD_Z, 64, 4);

        assertTrue(world.hostAt(64.5D).probeTerrain(sample, REACH, NORTHBOUND, RUN));
        assertEquals(64.5D, sample.surfaceY(), "on the slab's face");
        assertEquals(65.0D, sample.surfaceYAhead(), "the cube's face");
        assertEquals(0.5D, sample.rise(),
                "with both columns read as whole blocks this was 65 against 65 — a rise of zero, and a "
                        + "vehicle that sat on the slab for ever with nothing to point at");
    }

    @Test
    @DisplayName("a slab ahead of a slab is no step at all")
    void equalSlabsAreFlat() {
        final FakeTerrainWorld world = new FakeTerrainWorld()
                .slab(OWN_X, 64, OWN_Z)
                .fillUnder(OWN_X, OWN_Z, 64, 4)
                .slab(OWN_X, 64, AHEAD_Z)
                .fillUnder(OWN_X, AHEAD_Z, 64, 4);

        assertTrue(world.hostAt(64.5D).probeTerrain(sample, REACH, NORTHBOUND, RUN));
        assertEquals(0.0D, sample.rise(), "a slab path is flat ground, however partial each block is");
    }

    @Test
    @DisplayName("a top slab ahead is the step its walkable face is")
    void topSlabAheadIsAWholeBlock() {
        // A top slab's collision fills the upper half of its cell, so its face is the cell's own top.
        final FakeTerrainWorld world = new FakeTerrainWorld()
                .cube(OWN_X, 63, OWN_Z)
                .fillUnder(OWN_X, OWN_Z, 63, 4)
                .put(OWN_X, 64, AHEAD_Z, 1.0D)
                .fillUnder(OWN_X, AHEAD_Z, 64, 4);

        assertTrue(world.hostAt(64.0D).probeTerrain(sample, REACH, NORTHBOUND, RUN));
        assertEquals(1.0D, sample.rise(),
                "the half it is missing is underneath it, so it is a full block to climb");
    }

    @Test
    @DisplayName("a passable block is not a surface, however many there are")
    void passableBlocksAreSkipped() {
        // Nothing declared above the ground: grass, a torch and water all land here.
        final FakeTerrainWorld world = new FakeTerrainWorld()
                .cube(OWN_X, 63, OWN_Z)
                .fillUnder(OWN_X, OWN_Z, 63, 4);

        assertTrue(world.hostAt(64.9D).probeTerrain(sample, REACH, NORTHBOUND, RUN));
        assertEquals(64.0D, sample.surfaceY(), "the scan walks past them to the face below");
    }

    @Test
    @DisplayName("an empty window has no surface")
    void emptyWindowReportsNoSurface() {
        assertTrue(new FakeTerrainWorld().hostAt(64.0D)
                .probeTerrain(sample, REACH, NORTHBOUND, RUN));
        assertFalse(sample.isSupported(),
                "nothing non-passable in the window means nothing to rest on, which is a fall");
        assertEquals(0.0D, sample.rise(), "and an unsupported vehicle has no rise to take");
    }

    // ------------------------------------------------------------------ the ground state

    @Test
    @DisplayName("an ordinary root passes the platform's own support flag straight through")
    void supportIsThePlatformsOwnAnswer() {
        // A true flag is trusted without a block read; a false one is corroborated against the root's
        // own column — see VehicleGroundContactTest for why — and with no surface declared anywhere in
        // this world the corroboration finds nothing, so the false flag stands. Both directions of the
        // plain pass-through therefore still hold here.
        final VehicleSample supported = new VehicleSample();
        final VehicleSample falling = new VehicleSample();

        assertTrue(new FakeTerrainWorld().armourStand(false).onGround(true)
                .hostAt(64.0D).readInto(supported));
        assertTrue(new FakeTerrainWorld().armourStand(false).onGround(false)
                .hostAt(64.0D).readInto(falling));

        assertAll(
                () -> assertTrue(supported.onGround()),
                () -> assertFalse(falling.onGround())
        );
    }

    @Test
    @DisplayName("a root whose physics does not fall it is asked the blocks, both ways")
    void aRootWhosePhysicsDoesNotFallItIsAskedTheBlocks() {
        // A marker armour stand and a setGravity(false) one both skip the platform's travel pass entirely —
        // the 26.3 server gates ArmorStand.travel on hasPhysics(), which is !isMarker() && !isNoGravity() —
        // so nothing ever writes their support flag at all and it says whatever the last vertical move left
        // it saying. The answer is therefore taken from the blocks, which is the only thing that has one.
        //
        // It used to be an unconditional "grounded" instead, and that is the inversion this method now
        // holds the repair of: a weightless root is exactly what an AIRCRAFT root has to be, so every
        // aircraft read as standing on the ground for its whole life and flew with no pitch and no bank.
        final VehicleSample markerAloft = new VehicleSample();
        final VehicleSample weightlessAloft = new VehicleSample();
        final VehicleSample weightlessResting = new VehicleSample();

        assertTrue(new FakeTerrainWorld().armourStand(true).onGround(false)
                .hostAt(64.0D).readInto(markerAloft));
        assertTrue(new FakeTerrainWorld().gravity(false).onGround(false)
                .hostAt(64.0D).readInto(weightlessAloft));
        // The same root with a surface under its feet, which is the half the old substitution protected
        // and which survives unchanged: a weightless GROUND vehicle resting on its column keeps its
        // friction and its climb, because the geometry says so rather than because a special case does.
        assertTrue(new FakeTerrainWorld().armourStand(false).gravity(false).onGround(false)
                .slab(OWN_X, 63, OWN_Z).fillUnder(OWN_X, OWN_Z, 63, 3)
                .hostAt(63.5D).readInto(weightlessResting));

        assertAll(
                () -> assertFalse(markerAloft.onGround(),
                        "a marker stand over nothing is in the air and nothing restores its flag"),
                () -> assertFalse(weightlessAloft.onGround(),
                        "and so is one with its gravity switched off, which is an aircraft"),
                () -> assertTrue(weightlessResting.onGround(),
                        "but one standing on a slab is standing on it, flag or no flag")
        );
    }

    @Test
    @DisplayName("a root the platform reports supported is believed only when the flag means something")
    void theFlagIsBelievedOnlyWhereItIsWritten() {
        // The short-circuit's exact extent. A root whose own physics owns its vertical is believed when it
        // says grounded, with no block read at all — the healthy-server path. A marker is not believed
        // either way, because its flag is not written either way: with no surface declared below it the
        // blocks answer airborne, and the flag saying otherwise does not change that.
        final VehicleSample believed = new VehicleSample();
        final VehicleSample markerClaimingSupport = new VehicleSample();

        assertTrue(new FakeTerrainWorld().armourStand(false).onGround(true)
                .hostAt(64.0D).readInto(believed));
        assertTrue(new FakeTerrainWorld().armourStand(true).onGround(true)
                .hostAt(64.0D).readInto(markerClaimingSupport));

        assertAll(
                () -> assertTrue(believed.onGround(), "no blocks declared, so this came from the flag"),
                () -> assertFalse(markerClaimingSupport.onGround(),
                        "a flag nothing writes is not evidence in either direction")
        );
    }
}
