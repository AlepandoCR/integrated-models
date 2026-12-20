package pandastic.studio.models.api.vehicle;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the operator's ranges themselves have to be before any profile is measured against them. */
class VehicleBoundsTest {

    @Test
    void aCeilingOfZeroWouldRefuseEveryProfile() {
        assertAll(
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> VehicleBounds.withoutTerrain(0F, 1F, 45F, 2F)).getMessage()
                        .contains("maxSpeedBlocksPerTick")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> VehicleBounds.withoutTerrain(1F, 0F, 45F, 2F)).getMessage()
                        .contains("maxAccelerationBlocksPerTickSquared")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> VehicleBounds.withoutTerrain(1F, 1F, 0F, 2F)).getMessage()
                        .contains("maxTurnRateDegreesPerTick"))
        );
    }

    @Test
    void theBoostCeilingFloorIsTheNeutralMultiplierRatherThanZero() {
        // A ceiling below one would refuse even a profile that declares no boost at all, which is every
        // profile a plugin writes before it thinks about boosting.
        assertAll(
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> VehicleBounds.withoutTerrain(1F, 1F, 45F, 0.5F)).getMessage()
                        .contains("maxBoostMultiplier")),
                () -> assertEquals(1F,
                        VehicleBounds.withoutTerrain(1F, 1F, 45F, 1F).maxBoostMultiplier(),
                        "exactly one is legal and means the boost key does nothing")
        );
    }

    @Test
    void aNonFiniteCeilingIsRefused() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> VehicleBounds.withoutTerrain(Float.NaN, 1F, 45F, 2F)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> VehicleBounds.withoutTerrain(1F, 1F, 45F, Float.POSITIVE_INFINITY))
        );
    }

    @Test
    void theFourArgumentFactoryAdmitsExactlyTheInertResponse() {
        // What a configuration that declares no terrain ceilings permits, and the reason it is stated as
        // a test: the ceiling it supplies has to accept every profile that was legal before the terrain
        // layer existed — all of which carry TerrainResponse.NONE — and refuse the first one that asks
        // for a lean nobody permitted, by name.
        final VehicleBounds ported = VehicleBounds.withoutTerrain(1F, 1F, 45F, 2F);

        assertAll(
                () -> assertSame(VehicleBounds.NO_TERRAIN, ported.terrain()),
                () -> assertDoesNotThrow(() -> TerrainResponse.NONE.requireWithin(ported.terrain())),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> TerrainResponse.banking(10F, 0.25F).requireWithin(ported.terrain()))
                        .getMessage().contains("bankDegrees"),
                        "a refusal naming the term, not a silently flattened vehicle")
        );
    }

    @Test
    void theTerrainCeilingsAreCarriedRatherThanOptional() {
        // Nested rather than flattened, so there is one place the six terrain ceilings live; and
        // required rather than nullable, so no reader has to decide what a missing half means.
        final TerrainBounds terrain = new TerrainBounds(30F, 25F, 20F, 1F, 8, 0.05F);

        assertAll(
                () -> assertSame(terrain,
                        new VehicleBounds(1F, 1F, 45F, 2F, terrain).terrain()),
                () -> assertThrows(NullPointerException.class,
                        () -> new VehicleBounds(1F, 1F, 45F, 2F, null))
        );
    }

    @Test
    void theShorterFormsRefuseEveryDrift() {
        // The neutral multiplier, not a chosen tuning. An operator whose configuration has not been
        // taught about drifting has not permitted one, and the complaint names the key.
        final TerrainBounds terrain = new TerrainBounds(30F, 25F, 20F, 1F, 8, 0.05F);
        final VehicleBounds nested = new VehicleBounds(1F, 1F, 45F, 2F, terrain);
        final VehicleBounds flat = VehicleBounds.withoutTerrain(1F, 1F, 45F, 2F);

        assertAll(
                () -> assertEquals(1F, nested.maxDriftTurnMultiplier()),
                () -> assertEquals(1F, flat.maxDriftTurnMultiplier()),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> VehicleProfile.builder(nested)
                                .forwardSpeed(1F).acceleration(1F).braking(1F).turnRate(10F)
                                .driftTurn(1.5F)
                                .build())
                        .getMessage().contains("maxDriftTurnMultiplier"))
        );
    }

    @Test
    void aDriftCeilingBelowTheNeutralMultiplierIsRefused() {
        // Below one it would refuse every profile including one that declares no drift at all, which is
        // the same argument the boost ceiling's floor rests on.
        final TerrainBounds terrain = new TerrainBounds(30F, 25F, 20F, 1F, 8, 0.05F);

        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> new VehicleBounds(1F, 1F, 45F, 2F, 0.5F, terrain))
                .getMessage().contains("neutral multiplier"));
    }

    @Test
    void theSixArgumentTerrainFormPermitsNoLaunchAtAll() {
        // ZERO, and the asymmetry with TerrainResponse's own compatibility forms is the point: a
        // response that has not been taught about launches produces none, while a BOUND that has not
        // been taught about them has not PERMITTED one. That is maxDriftTurnMultiplier's own argument.
        final TerrainBounds ported = new TerrainBounds(30F, 25F, 20F, 1F, 8, 0.05F);

        assertAll(
                () -> assertEquals(0F, ported.maxLaunchEfficiency()),
                () -> assertEquals(0F, VehicleBounds.NO_TERRAIN.maxLaunchEfficiency()),
                () -> assertEquals(0F,
                        VehicleBounds.withoutTerrain(1F, 1F, 45F, 2F).terrain().maxLaunchEfficiency())
        );
    }

    @Test
    void theInertTerrainCeilingsStillAdmitExactlyTheInertResponse() {
        // The claim NO_TERRAIN's own javadoc makes, re-checked now that it has a seventh component: it
        // inherits the zero through the six-argument form, so the only efficiency it accepts is the one
        // every compatibility response carries.
        final TerrainBounds inert = VehicleBounds.NO_TERRAIN;

        assertAll(
                () -> assertDoesNotThrow(() -> TerrainResponse.NONE.requireWithin(inert)),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> new TerrainResponse(0F, 0F, 0F, 0F, 1, 1F, 0F, 1F, 0F, 0, 0.01F, 1F)
                                .requireWithin(inert))
                        .getMessage().contains("launchEfficiency"),
                        "and the first response that asks to jump is refused by name")
        );
    }

    @Test
    void aLaunchCeilingOutsideTheUnitRangeIsRefused() {
        // Above one it would be a permission no profile could ever use, because the api refuses an
        // efficiency above one by name. That is the shape minTurnAuthorityAtTopSpeed's own bound exists
        // to refuse, and it is the only ceiling in this record with an upper bound of its own.
        assertAll(
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> new TerrainBounds(30F, 25F, 20F, 1F, 8, 0.05F, 1.5F))
                        .getMessage().contains("maxLaunchEfficiency")),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new TerrainBounds(30F, 25F, 20F, 1F, 8, 0.05F, -0.1F)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new TerrainBounds(30F, 25F, 20F, 1F, 8, 0.05F, Float.NaN)),
                () -> assertEquals(1F,
                        new TerrainBounds(30F, 25F, 20F, 1F, 8, 0.05F, 1F).maxLaunchEfficiency())
        );
    }
}
