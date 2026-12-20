package pandastic.studio.models.internal.config;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pandastic.studio.models.api.vehicle.MotorResponse;
import pandastic.studio.models.api.vehicle.VehicleBounds;
import pandastic.studio.models.internal.vehicle.HudSettings;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The seven keys the motor and the rider HUD add to {@code vehicle.yml}: their ranges, the two cross-file
 * products they join, and the one assertion that would catch a figure chosen without doing the arithmetic.
 *
 * <p>{@link #theShippedDefaultsStillSatisfyBothCrossChecks()} is the one worth naming. The binding
 * constraint on {@code heat.maxSpeedMultiplier} is not taste: {@code simulation.yml maxStepBlocks} ships
 * at 1.5 and the two existing factors already consume exactly 1.25, which leaves a hard ceiling of
 * {@code 1.5 / 1.25 = 1.2}. One part in a thousand above it and the shipped configuration
 * <strong>refuses itself</strong>, which means the plugin does not start —
 * {@link #theDefaultProductSitsUnderTheTighterOfTheTwoThresholds()} measures exactly where that edge is,
 * including the float accident that makes 1.2 itself legal by one rounding decision.
 */
class VehicleMotorConfigTest {

    @TempDir
    Path directory;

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

    // ------------------------------------------------------------------ the defaults

    @Test
    void theDeclaredDefaultsMapAndReachTheSnapshot() {
        final ConfigMapper.Result result = mapVehicle(new VehicleSettings() {
        });
        final ConfigSnapshot snapshot = result.snapshotOrThrow();
        final VehicleBounds bounds = snapshot.vehicleBounds();
        final HudSettings hud = snapshot.vehicle().hud();

        assertAll(
                () -> assertTrue(result.isSuccess(), () -> result.diagnostics().toString()),
                () -> assertEquals(1.15F, bounds.motor().maxSpeedMultiplier()),
                () -> assertEquals(3.0F, bounds.motor().maxTorqueMultiplier()),
                () -> assertEquals(0.25F, bounds.minTurnAuthorityAtTopSpeed()),
                () -> assertTrue(hud.enabled()),
                () -> assertEquals(5.0F, hud.maxSendsPerSecond()),
                () -> assertEquals(120, hud.maxLineWidth()),
                () -> assertEquals(16, hud.maxElements())
        );
    }

    @Test
    void theShippedDefaultsStillSatisfyBothCrossChecks() {
        // The regression that catches a heat.maxSpeedMultiplier above 1.2. ConfigSnapshot.defaults()
        // throws if the declared defaults are a configuration this validator refuses, and the plugin
        // cannot start at all — so this is also the test that would have caught the 1.5 and 2.0 figures
        // three candidate designs proposed.
        assertAll(
                () -> assertTrue(mapVehicle(new VehicleSettings() {
                }).isSuccess()),
                () -> ConfigSnapshot.defaults()
        );
    }

    @Test
    void theDefaultProductSitsUnderTheTighterOfTheTwoThresholds() {
        // Spelled out, because the figure is the whole reason the default is 1.15: the arithmetic is
        // what a future editor has to redo, not the number.
        final float maxSpeed = new VehicleSettings() {
        }.maxSpeedBlocksPerTick();
        final float maxBoost = new VehicleSettings() {
        }.maxBoostMultiplier();
        final float maxHeat = new VehicleSettings() {
        }.heatMaxSpeedMultiplier();
        final float maxStep = new SimulationSettings() {
        }.maxStepBlocks();

        assertAll(
                () -> assertEquals(1.25F, maxSpeed * maxBoost, 1.0E-6F),
                () -> assertEquals(1.5F, maxStep),
                () -> assertEquals(1.4375F, maxSpeed * maxBoost * maxHeat, 1.0E-6F),
                () -> assertTrue(maxSpeed * maxBoost * maxHeat <= maxStep),
                // Where the edge actually is, measured rather than assumed. 1.2 is the exact quotient and
                // it is admitted — but only because 1.25f x 1.2f lands precisely half way between 1.5 and
                // the next float, and round-to-even returns 1.5. A default resting on that would be one
                // float bit away from a configuration that refuses itself, which is why the shipped
                // figure is 1.15 and not the quotient.
                () -> assertEquals(1.5F, maxSpeed * maxBoost * 1.2F, 0F,
                        "the tie rounds to even, so the product is exactly the threshold"),
                () -> assertFalse(maxSpeed * maxBoost * 1.2F > maxStep,
                        "and therefore 1.2 is not refused, by one rounding decision"),
                // One part in a thousand past the quotient and the shipped configuration is refused.
                () -> assertTrue(maxSpeed * maxBoost * 1.201F > maxStep,
                        "the product is " + (maxSpeed * maxBoost * 1.201F))
        );
    }

    @Test
    void aHeatCeilingJustPastTheQuotientRefusesTheOtherwiseShippedConfiguration() {
        // The same edge through the validator rather than through the arithmetic, so that the figure and
        // the check cannot drift apart. Everything else in this configuration is the shipped default.
        final ConfigMapper.Result result = mapVehicle(new VehicleSettings() {
            @Override
            public float heatMaxSpeedMultiplier() {
                return 1.201F;
            }
        });

        assertAll(
                () -> assertFalse(result.isSuccess()),
                () -> assertTrue(complainsAbout(result, "maxSpeedBlocksPerTick"),
                        () -> result.diagnostics().toString())
        );
    }

    // ------------------------------------------------------------------ the heat ranges

    @Test
    void bothHeatCeilingsAreRefusedBelowTheNeutralMultiplier() {
        // One rather than zero, by the same argument the boost ceiling's floor uses: a ceiling below the
        // identity would refuse even a profile that declares no motor at all.
        assertAll(
                () -> assertTrue(complainsAbout(mapVehicle(new VehicleSettings() {
                    @Override
                    public float heatMaxSpeedMultiplier() {
                        return 0.5F;
                    }
                }), "heat.maxSpeedMultiplier")),
                () -> assertTrue(complainsAbout(mapVehicle(new VehicleSettings() {
                    @Override
                    public float heatMaxTorqueMultiplier() {
                        return 0F;
                    }
                }), "heat.maxTorqueMultiplier"))
        );
    }

    @Test
    void bothHeatCeilingsAreRefusedAboveTheirInputSanityFigures() {
        assertAll(
                () -> assertTrue(complainsAbout(mapVehicle(new VehicleSettings() {
                    @Override
                    public float heatMaxSpeedMultiplier() {
                        return 100F;
                    }
                }), "heat.maxSpeedMultiplier")),
                () -> assertTrue(complainsAbout(mapVehicle(new VehicleSettings() {
                    @Override
                    public float heatMaxTorqueMultiplier() {
                        return 1_000F;
                    }
                }), "heat.maxTorqueMultiplier"))
        );
    }

    @Test
    void theNeutralMultiplierIsAdmittedAndAdmitsExactlyTheIdentityMotor() {
        // At one, the operator has forbidden a furnace that goes faster — but not a furnace: every rate
        // still passes, because none of them costs the server anything.
        final ConfigMapper.Result result = mapVehicle(new VehicleSettings() {
            @Override
            public float heatMaxSpeedMultiplier() {
                return 1F;
            }

            @Override
            public float heatMaxTorqueMultiplier() {
                return 1F;
            }
        });

        assertAll(
                () -> assertTrue(result.isSuccess(), () -> result.diagnostics().toString()),
                () -> MotorResponse.NONE.requireWithin(
                        result.snapshotOrThrow().vehicleBounds().motor()),
                () -> assertThrows(IllegalArgumentException.class, () -> MotorResponse.builder()
                        .speedMultiplier(1.01F).build()
                        .requireWithin(result.snapshotOrThrow().vehicleBounds().motor()))
        );
    }

    // ------------------------------------------------------------------ the two cross-file products

    @Test
    void theHeatFactorJoinsTheLocalStepProduct() {
        // Unpatched, a heat multiplier is a silent per-tick scheduled teleport at top heat. The two
        // factors below are inside the threshold on their own and the three of them together are not.
        final ConfigMapper.Result result = mapVehicle(new VehicleSettings() {
            @Override
            public float maxSpeedBlocksPerTick() {
                return 0.3F;
            }

            @Override
            public float maxBoostMultiplier() {
                return 2F;
            }

            @Override
            public float heatMaxSpeedMultiplier() {
                return 2F;
            }

            @Override
            public float maxLocalStepBlocks() {
                return 1F;
            }

            @Override
            public float maxStepTicks() {
                return 4F;
            }
        });

        assertAll(
                () -> assertFalse(result.isSuccess()),
                () -> assertTrue(complainsAbout(result, "maxBoostMultiplier"),
                        () -> result.diagnostics().toString()),
                () -> assertTrue(result.diagnostics().stream()
                                .anyMatch(diagnostic ->
                                        diagnostic.format().contains("heat.maxSpeedMultiplier")),
                        "the complaint has to spell the product out, because the figure that is too"
                                + " large belongs to no key on its own")
        );
    }

    @Test
    void theHeatFactorJoinsTheSimulationStepProductToo() {
        // The tighter of the two, against simulation.yml. Reported against the speed, as it already was.
        final ConfigMapper.Result result = mapVehicle(new VehicleSettings() {
            @Override
            public float heatMaxSpeedMultiplier() {
                return 2F;
            }
        });

        assertAll(
                () -> assertFalse(result.isSuccess()),
                () -> assertTrue(complainsAbout(result, "maxSpeedBlocksPerTick"),
                        () -> result.diagnostics().toString()),
                () -> assertTrue(result.diagnostics().stream()
                                .anyMatch(diagnostic -> diagnostic.format().contains("maxStepBlocks")),
                        "and name the other file's key, because the fix might be there"),
                () -> assertTrue(result.diagnostics().stream()
                                .anyMatch(diagnostic ->
                                        diagnostic.format().contains("heat.maxSpeedMultiplier")),
                        "and name the factor that is new, because that is the one an operator just"
                                + " changed")
        );
    }

    @Test
    void aNaNFactorShortCircuitsBothProductsRatherThanAddingNoise() {
        // Already rejected on its own key; a derived complaint about a product involving NaN would only
        // add noise, and every comparison against NaN is false so the product check cannot fire anyway.
        final ConfigMapper.Result result = mapVehicle(new VehicleSettings() {
            @Override
            public float heatMaxSpeedMultiplier() {
                return Float.NaN;
            }
        });

        assertAll(
                () -> assertFalse(result.isSuccess()),
                () -> assertTrue(complainsAbout(result, "heat.maxSpeedMultiplier")),
                () -> assertEquals(1L, result.diagnostics().stream()
                                .filter(diagnostic -> diagnostic.file() == ConfigFile.VEHICLE)
                                .count(),
                        () -> "one complaint, not three: " + result.diagnostics())
        );
    }

    @Test
    void theTorqueProductIsCheckedByTheApiAgainstTheAccelerationCeiling() {
        // Not a cross-file check — both halves are in this file — but the same shape, and the api is where
        // it belongs because the product is a property of one profile rather than of the server.
        final ConfigSnapshot snapshot = mapVehicle(new VehicleSettings() {
        }).snapshotOrThrow();
        final VehicleBounds bounds = snapshot.vehicleBounds();

        final IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> pandastic.studio.models.api.vehicle.VehicleProfile.builder(bounds)
                        .forwardSpeed(0.4F)
                        .acceleration(0.1F)
                        .braking(0.1F)
                        .turnRate(3F)
                        .motor(MotorResponse.builder().torqueMultiplier(3F).build())
                        .build());

        assertAll(
                () -> assertTrue(refused.getMessage()
                                .contains("accelerationBlocksPerTickSquared * heatTorqueMultiplier"),
                        refused.getMessage()),
                () -> assertTrue(refused.getMessage()
                                .contains("maxAccelerationBlocksPerTickSquared"),
                        refused.getMessage())
        );
    }

    // ------------------------------------------------------------------ the turn authority floor

    @Test
    void theAuthorityFloorIsAFractionAndBothEndsAreLegal() {
        assertAll(
                () -> assertTrue(mapVehicle(new VehicleSettings() {
                    @Override
                    public float minTurnAuthorityAtTopSpeed() {
                        return 0F;
                    }
                }).isSuccess(), "zero is the permissive value"),
                () -> assertTrue(mapVehicle(new VehicleSettings() {
                    @Override
                    public float minTurnAuthorityAtTopSpeed() {
                        return 1F;
                    }
                }).isSuccess(), "one forbids speed-sensitive steering outright"),
                () -> assertTrue(complainsAbout(mapVehicle(new VehicleSettings() {
                    @Override
                    public float minTurnAuthorityAtTopSpeed() {
                        return 1.5F;
                    }
                }), "minTurnAuthorityAtTopSpeed"),
                        "above one there is nothing to demand, so it would refuse every profile"),
                () -> assertTrue(complainsAbout(mapVehicle(new VehicleSettings() {
                    @Override
                    public float minTurnAuthorityAtTopSpeed() {
                        return -0.1F;
                    }
                }), "minTurnAuthorityAtTopSpeed"))
        );
    }

    // ------------------------------------------------------------------ the HUD cost keys

    @Test
    void theSendCeilingIsRefusedAtZeroAndAboveTheClientTickRate() {
        assertAll(
                () -> assertTrue(complainsAbout(mapVehicle(new VehicleSettings() {
                    @Override
                    public float hudMaxSendsPerSecond() {
                        return 0F;
                    }
                }), "hud.maxSendsPerSecond")),
                () -> assertTrue(complainsAbout(mapVehicle(new VehicleSettings() {
                    @Override
                    public float hudMaxSendsPerSecond() {
                        return 60F;
                    }
                }), "hud.maxSendsPerSecond"),
                        "above the client tick rate a send cannot change anything at all")
        );
    }

    @Test
    void theSendCeilingIsAClampAndNotARefusalForAConsumersRequest() {
        // The distinction the key's own comment makes. The operator's ceiling is validated as a range;
        // what a CONSUMER asks for is clamped to it, because a rate is a cost the server pays rather
        // than behaviour the consumer described — the shape maxStepTicks has.
        final HudSettings hud = mapVehicle(new VehicleSettings() {
        }).snapshotOrThrow().vehicle().hud();

        assertAll(
                () -> assertEquals(4F, hud.sendsPerSecond(4F), "inside the ceiling, untouched"),
                () -> assertEquals(5F, hud.sendsPerSecond(20F), "outside it, clamped rather than thrown"),
                () -> assertEquals(5F, hud.sendsPerSecond(5F))
        );
    }

    @Test
    void theLineWidthIsRefusedAtZeroBecauseItWouldDropEveryContribution() {
        assertAll(
                () -> assertTrue(complainsAbout(mapVehicle(new VehicleSettings() {
                    @Override
                    public int hudMaxLineWidth() {
                        return 0;
                    }
                }), "hud.maxLineWidth")),
                () -> assertTrue(complainsAbout(mapVehicle(new VehicleSettings() {
                    @Override
                    public int hudMaxLineWidth() {
                        return 10_000;
                    }
                }), "hud.maxLineWidth"))
        );
    }

    @Test
    void anElementCeilingOfZeroIsLegalAndIsNotTheSameAsTurningTheHudOff() {
        // Zero refuses third-party contributions while a consumer's own template keeps working, which is
        // a configuration an operator running one trusted vehicle plugin might well want.
        final ConfigMapper.Result result = mapVehicle(new VehicleSettings() {
            @Override
            public int hudMaxElements() {
                return 0;
            }
        });

        assertAll(
                () -> assertTrue(result.isSuccess(), () -> result.diagnostics().toString()),
                () -> assertEquals(0, result.snapshotOrThrow().vehicle().hud().maxElements()),
                () -> assertTrue(result.snapshotOrThrow().vehicle().hud().enabled(),
                        "and the HUD itself is still on"),
                () -> assertTrue(complainsAbout(mapVehicle(new VehicleSettings() {
                    @Override
                    public int hudMaxElements() {
                        return -1;
                    }
                }), "hud.maxElements"))
        );
    }

    @Test
    void theEnableSwitchGoesStraightThroughAndSilencesTheWholeServer() {
        final ConfigMapper.Result result = mapVehicle(new VehicleSettings() {
            @Override
            public boolean hudEnabled() {
                return false;
            }
        });

        assertAll(
                () -> assertTrue(result.isSuccess()),
                () -> assertFalse(result.snapshotOrThrow().vehicle().hud().enabled())
        );
    }

    // ------------------------------------------------------------------ the file an operator reads

    @Test
    void theSevenKeysReachTheFileAsTwoSectionsWithTheirComments() {
        // The dotted-section mechanism the terrain keys already use, and the one thing a key cannot do
        // without: be reachable. A key that exists and cannot be reached IS the defect, by this project's
        // own rule, and the comments are the half of a key an operator actually consumes.
        final ConfigService service = ConfigService.inDirectory(this.directory.toFile());
        assertTrue(service.reloadNow().applied());

        final String written = ConfigFixture.read(this.directory, ConfigFile.VEHICLE);
        assertAll(
                () -> assertTrue(written.contains("heat:"), written),
                () -> assertTrue(written.contains("  maxSpeedMultiplier:"), written),
                () -> assertTrue(written.contains("  maxTorqueMultiplier:"), written),
                () -> assertTrue(written.contains("hud:"), written),
                () -> assertTrue(written.contains("  enabled:"), written),
                () -> assertTrue(written.contains("  maxSendsPerSecond:"), written),
                () -> assertTrue(written.contains("  maxLineWidth:"), written),
                () -> assertTrue(written.contains("  maxElements:"), written),
                () -> assertTrue(written.contains("minTurnAuthorityAtTopSpeed:"), written),
                // And the three comments that carry a reason an operator cannot work out from the value.
                () -> assertTrue(written.contains("fastest single step this server will ever see"),
                        "the speed ceiling has to say why it is checked as a product"),
                () -> assertTrue(written.contains("one shared slot with no priority in the protocol"),
                        "the HUD switch has to say why it exists at all"),
                () -> assertTrue(written.contains("zero over zero"),
                        "the authority floor has to say that zero is refused whatever it says")
        );
    }

    @Test
    void theSilentIdentityIsWhatACallerWithNothingToSayAboutAHudGets() {
        // The compatibility constructor's substitution, and it is a genuine identity: a server where no
        // vehicle shows an action bar is what every server was before one could be sent.
        assertAll(
                () -> assertFalse(HudSettings.SILENT.enabled()),
                () -> assertEquals(0, HudSettings.SILENT.maxElements()),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new HudSettings(true, 0F, 1, 0)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new HudSettings(true, 1F, 0, 0)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new HudSettings(true, 1F, 1, -1))
        );
    }
}
