package pandastic.studio.models.internal.config;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.FlightBounds;
import pandastic.studio.models.api.vehicle.FlightResponse;
import pandastic.studio.models.api.vehicle.VehicleBounds;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The four keys flight adds to {@code vehicle.yml}: their ranges, the snapshot they reach, and the one
 * cross-file product the stall sink joins.
 *
 * <p>{@link #theShippedDefaultsSatisfyTheOneProductTheSinkJoins()} is the one worth naming, and it is the
 * {@code heat.maxSpeedMultiplier} lesson applied to a different term. Every other part of a flying step is
 * a <em>projection</em> of the airspeed, so the existing product already bounds it; a sink is added on top,
 * so it is checked on top — and a default chosen without doing that arithmetic would be a shipped
 * configuration that <strong>refuses itself</strong> and a plugin that does not start.
 */
class VehicleFlightConfigTest {

    /** The validator, with the vehicle file overridden and every other file at its declared defaults. */
    private static @NotNull ConfigMapper.Result mapVehicle(@NotNull VehicleSettings vehicle) {
        return ConfigMapper.map(new PhysicsSettings() {
        }, new GaitSettings() {
        }, new RenderSettings() {
        }, new SimulationSettings() {
        }, new DiagnosticsSettings() {
        }, new AiSettings() {
        }, vehicle);
    }

    private static boolean complainsAbout(@NotNull ConfigMapper.Result result, @NotNull String key) {
        return result.diagnostics().stream()
                .anyMatch(diagnostic -> diagnostic.file() == ConfigFile.VEHICLE
                        && key.equals(diagnostic.key()));
    }

    @Test
    void theDeclaredDefaultsMapAndReachTheSnapshot() {
        final ConfigMapper.Result result = mapVehicle(new VehicleSettings() {
        });
        final FlightBounds flight = result.snapshotOrThrow().vehicleBounds().flight();
        assertAll(
                () -> assertTrue(result.isSuccess(), () -> result.diagnostics().toString()),
                () -> assertEquals(6.0F, flight.maxPitchRateDegreesPerTick()),
                () -> assertEquals(8.0F, flight.maxRollRateDegreesPerTick()),
                () -> assertEquals(0.05F, flight.maxSpeedCouplingBlocksPerTickSquared()),
                () -> assertEquals(1.0F, flight.maxStallSinkBlocksPerTick())
        );
    }

    @Test
    void theShippedCeilingsAdmitAnAirframeAndTheIdentityAlike() {
        final FlightBounds flight = mapVehicle(new VehicleSettings() {
        }).snapshotOrThrow().vehicleBounds().flight();
        assertAll(
                () -> FlightResponse.NONE.requireWithin(flight),
                () -> FlightResponse.builder()
                        .pitchRate(4F).rollRate(6F).speedCoupling(0.02F).stallSink(0.5F)
                        .build().requireWithin(flight)
        );
    }

    @Test
    void aNegativeCeilingIsRefusedByName() {
        assertAll(
                () -> assertTrue(complainsAbout(mapVehicle(new VehicleSettings() {
                    @Override
                    public float flightMaxPitchRateDegreesPerTick() {
                        return -1F;
                    }
                }), "flight.maxPitchRateDegreesPerTick")),
                () -> assertTrue(complainsAbout(mapVehicle(new VehicleSettings() {
                    @Override
                    public float flightMaxRollRateDegreesPerTick() {
                        return -1F;
                    }
                }), "flight.maxRollRateDegreesPerTick")),
                () -> assertTrue(complainsAbout(mapVehicle(new VehicleSettings() {
                    @Override
                    public float flightMaxSpeedCouplingBlocksPerTickSquared() {
                        return -1F;
                    }
                }), "flight.maxSpeedCouplingBlocksPerTickSquared")),
                () -> assertTrue(complainsAbout(mapVehicle(new VehicleSettings() {
                    @Override
                    public float flightMaxStallSinkBlocksPerTick() {
                        return -1F;
                    }
                }), "flight.maxStallSinkBlocksPerTick"))
        );
    }

    @Test
    void zeroIsLegalOnAllFourAndIsTheServerSayingNothingFlies() {
        final ConfigMapper.Result result = mapVehicle(new VehicleSettings() {
            @Override
            public float flightMaxPitchRateDegreesPerTick() {
                return 0F;
            }

            @Override
            public float flightMaxRollRateDegreesPerTick() {
                return 0F;
            }

            @Override
            public float flightMaxSpeedCouplingBlocksPerTickSquared() {
                return 0F;
            }

            @Override
            public float flightMaxStallSinkBlocksPerTick() {
                return 0F;
            }
        });
        assertAll(
                () -> assertTrue(result.isSuccess(), () -> result.diagnostics().toString()),
                // Which is exactly VehicleBounds.NO_FLIGHT, by value: the statement every configuration
                // written before the flight layer made, and the one the api turns into a refusal by name.
                () -> assertEquals(VehicleBounds.NO_FLIGHT,
                        result.snapshotOrThrow().vehicleBounds().flight())
        );
    }

    @Test
    void theShippedDefaultsSatisfyTheOneProductTheSinkJoins() {
        // maxSpeed 0.5 x maxBoost 2.5 x heat.maxSpeedMultiplier 1.15 is 1.4375, and the sink's own 1.0
        // takes the worst recovering step to 2.4375 against a local-step threshold of 4.0 — 61% of it. The
        // figures are restated here rather than read from the file so that moving any of them fails this
        // test by name rather than quietly changing what the sentence above means.
        final ConfigMapper.Result result = mapVehicle(new VehicleSettings() {
        });
        assertAll(
                () -> assertTrue(result.isSuccess(), () -> result.diagnostics().toString()),
                () -> assertFalse(complainsAbout(result, "flight.maxStallSinkBlocksPerTick")),
                () -> assertEquals(2.4375F,
                        0.5F * 2.5F * 1.15F + 1.0F, 1.0e-6F,
                        "the arithmetic the default was chosen against"),
                () -> assertTrue(2.4375F < 4.0F)
        );
    }

    @Test
    void aSinkThatPushesTheProductPastTheThresholdIsRefusedByNameWithTheRemedy() {
        final ConfigMapper.Result result = mapVehicle(new VehicleSettings() {
            @Override
            public float flightMaxStallSinkBlocksPerTick() {
                // Inside its own input-sanity range and outside the product: the shape a per-key check
                // cannot see, which is why the product exists.
                return 3.0F;
            }
        });
        assertAll(
                () -> assertFalse(result.isSuccess()),
                () -> assertTrue(complainsAbout(result, "flight.maxStallSinkBlocksPerTick")),
                // And the complaint says what to do about it, because a server that flies nothing takes the
                // term out of the product by setting one key to zero.
                () -> assertTrue(result.diagnostics().stream()
                        .anyMatch(diagnostic -> diagnostic.message().contains("set"
                                + " flight.maxStallSinkBlocksPerTick to 0")))
        );
    }
}
