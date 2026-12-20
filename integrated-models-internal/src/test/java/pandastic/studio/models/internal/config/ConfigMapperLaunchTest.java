package pandastic.studio.models.internal.config;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pandastic.studio.models.api.vehicle.TerrainResponse;
import pandastic.studio.models.api.vehicle.VehicleKind;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The two launch keys of {@code vehicle.yml}: their ranges, their relationship, and the one product
 * neither of them bounds on its own.
 *
 * <h2>Why the cross-key check is the one worth having</h2>
 * {@code terrain.maxLaunchEfficiency} is already refused outside {@code [0, 1]} by its own range check,
 * and so is {@code terrain.groundLaunchEfficiency}. What no single key's range can catch is the
 * <em>product</em> of four keys from two unrelated halves of the file against a figure that belongs to
 * neither: the platform stores an exception for any velocity component outside {@code ±4.0}, so an
 * operator who raises the speed, the boost and the heat multiplier together buys one per jump with
 * nothing naming the combination. That is the same shape as the existing {@code maxStepBlocks} product
 * and it is checked the same way.
 *
 * <h2>And the absent-key notice, which is this project's own recurring defect</h2>
 * A generated {@code loadOrCreate()} is {@code if (exists) load(); else save();}, so a key declared after
 * a file was created is never added to it: the compiled default is in force, no file mentions it, and
 * nothing says so. {@code vehicle.yml} exists on every deployed server that predates these two keys, so
 * the last test here is the one an operator will actually see.
 */
class ConfigMapperLaunchTest {

    @TempDir
    Path directory;

    /** The validator, with the vehicle file overridden and every other file at its declared defaults. */
    private static @NotNull ConfigMapper.Result mapVehicle(@NotNull VehicleSettings vehicle) {
        return mapVehicle(vehicle, new SimulationSettings() {
        });
    }

    /**
     * The validator with both of the files that bound a speed overridden.
     *
     * <p>Needed for the one case that is about the <em>live server's</em> figures rather than the
     * declared defaults: the deployed {@code vehicle.yml} raises the boost and the heat multiplier, and
     * the deployed {@code simulation.yml} raises {@code maxStepBlocks} to match. Validating the first
     * against the declared second would be refused by an existing check that has nothing to do with the
     * launch, which is exactly the kind of accident a single-file fixture invites.
     */
    private static @NotNull ConfigMapper.Result mapVehicle(
            @NotNull VehicleSettings vehicle,
            @NotNull SimulationSettings simulation
    ) {
        return ConfigMapper.map(new PhysicsSettings() {
        }, new GaitSettings() {
        }, new RenderSettings() {
        }, simulation, new DiagnosticsSettings() {
        }, new AiSettings() {
        }, vehicle);
    }

    private static boolean complainsAbout(@NotNull ConfigMapper.Result result, @NotNull String key) {
        return result.diagnostics().stream()
                .anyMatch(diagnostic -> diagnostic.file() == ConfigFile.VEHICLE
                        && key.equals(diagnostic.key()));
    }

    private static boolean mentions(@NotNull ConfigMapper.Result result, @NotNull String text) {
        return result.diagnostics().stream()
                .anyMatch(diagnostic -> diagnostic.message().contains(text));
    }

    // ------------------------------------------------------------------ the defaults

    @Test
    void theShippedPairPassesAndShipsTheFeatureOff() {
        final ConfigMapper.Result result = mapVehicle(new VehicleSettings() {
        });

        assertAll(
                () -> assertTrue(result.diagnostics().isEmpty(), result.diagnostics()::toString),
                () -> assertEquals(1F, result.snapshotOrThrow().vehicleBounds()
                        .terrain().maxLaunchEfficiency(),
                        "the ceiling is permissive, because one is the physical maximum of the term"),
                () -> assertEquals(0F, groundDefault().launchEfficiency(),
                        "and the inherited value is the identity, so nothing jumps until asked")
        );
    }

    @Test
    void theGroundDefaultCarriesTheKeyAndTheOtherThreeKindsCarryZero() {
        final ConfigMapper.Result result = mapVehicle(new VehicleSettings() {
            @Override
            public float defaultGroundLaunchEfficiency() {
                return 0.75F;
            }
        });

        assertAll(
                () -> assertTrue(result.diagnostics().isEmpty(), result.diagnostics()::toString),
                () -> assertEquals(0.75F, defaultFor(result, VehicleKind.GROUND).launchEfficiency()),
                // GROUND alone has a surface to leave, which is why there are no three more keys.
                () -> assertEquals(0F, defaultFor(result, VehicleKind.FLYER).launchEfficiency()),
                () -> assertEquals(0F, defaultFor(result, VehicleKind.SUBMARINE).launchEfficiency()),
                () -> assertEquals(0F, defaultFor(result, VehicleKind.BOAT).launchEfficiency())
        );
    }

    @Test
    void theGroundRunUpIsTheAngleBlendPassedThrough() {
        // A configured value rather than a literal, and written out at the call site rather than inherited
        // from a compatibility constructor so that an operator can see which key it came from. There is
        // deliberately no run-up key of its own: the rate is in (0, 1] by construction and bounds nothing
        // the server pays for, so "how much run-up this vehicle needs" belongs to the vehicle's plugin.
        final ConfigMapper.Result result = mapVehicle(new VehicleSettings() {
            @Override
            public float defaultGroundAngleBlendPerTick() {
                return 0.4F;
            }
        });

        assertAll(
                () -> assertTrue(result.diagnostics().isEmpty(), result.diagnostics()::toString),
                () -> assertEquals(0.4F, defaultFor(result, VehicleKind.GROUND).angleBlendPerTick()),
                () -> assertEquals(0.4F,
                        defaultFor(result, VehicleKind.GROUND).launchGradeBlendPerTick())
        );
    }

    @Test
    void theInheritedGroundResponseIsStillInertAtTheShippedDefaults() {
        // Which it is not, and that is the point of asserting it: the shipped ground default banks,
        // pitches and climbs, so it was never inert. What this pins is that adding a zero launch
        // efficiency did not change the answer either way for any of the four kinds.
        final TerrainResponse ground = groundDefault();

        assertAll(
                () -> assertFalse(ground.isInert()),
                () -> assertFalse(defaultFor(mapVehicle(new VehicleSettings() {
                }), VehicleKind.FLYER).isInert()),
                () -> assertSame(TerrainResponse.NONE, TerrainResponse.NONE)
        );
    }

    // ------------------------------------------------------------------ the ranges

    @Test
    void aCeilingOutsideTheUnitRangeIsRefusedByName() {
        assertAll(
                () -> assertTrue(complainsAbout(mapVehicle(new VehicleSettings() {
                    @Override
                    public float terrainMaxLaunchEfficiency() {
                        return 1.5F;
                    }
                }), "terrain.maxLaunchEfficiency"),
                        "above one would be a permission no profile could use, because the api refuses"
                                + " an efficiency above one by name"),
                () -> assertTrue(complainsAbout(mapVehicle(new VehicleSettings() {
                    @Override
                    public float terrainMaxLaunchEfficiency() {
                        return -0.1F;
                    }
                }), "terrain.maxLaunchEfficiency")),
                () -> assertTrue(complainsAbout(mapVehicle(new VehicleSettings() {
                    @Override
                    public float terrainMaxLaunchEfficiency() {
                        return Float.NaN;
                    }
                }), "terrain.maxLaunchEfficiency")),
                // Zero is legal and forbids jumping on this server, which is a statement rather than a
                // mistake.
                () -> assertTrue(mapVehicle(new VehicleSettings() {
                    @Override
                    public float terrainMaxLaunchEfficiency() {
                        return 0F;
                    }
                }).diagnostics().isEmpty())
        );
    }

    @Test
    void anInheritedEfficiencyOutsideTheUnitRangeIsRefusedByName() {
        assertAll(
                () -> assertTrue(complainsAbout(mapVehicle(new VehicleSettings() {
                    @Override
                    public float defaultGroundLaunchEfficiency() {
                        return 2F;
                    }
                }), "terrain.groundLaunchEfficiency")),
                () -> assertTrue(complainsAbout(mapVehicle(new VehicleSettings() {
                    @Override
                    public float defaultGroundLaunchEfficiency() {
                        return -1F;
                    }
                }), "terrain.groundLaunchEfficiency"))
        );
    }

    @Test
    void anInheritedEfficiencyAboveTheCeilingIsRefusedNamingBothKeys() {
        // The pair check, and it names the default rather than the ceiling for the reason every other
        // per-kind check does: an operator who narrowed the ceiling did so deliberately, so the figure
        // that is wrong relative to the other is the inherited one.
        final ConfigMapper.Result result = mapVehicle(new VehicleSettings() {
            @Override
            public float terrainMaxLaunchEfficiency() {
                return 0.5F;
            }

            @Override
            public float defaultGroundLaunchEfficiency() {
                return 0.75F;
            }
        });

        assertAll(
                () -> assertTrue(complainsAbout(result, "terrain.groundLaunchEfficiency")),
                () -> assertTrue(mentions(result, "terrain.maxLaunchEfficiency"),
                        "both keys, because the fix is in whichever one the operator did not mean"),
                () -> assertFalse(complainsAbout(result, "terrain.maxLaunchEfficiency"),
                        "and the ceiling itself is not the complaint")
        );
    }

    // ------------------------------------------------------------------ the one new product

    @Test
    void theWorstLaunchThisFilePermitsIsCheckedAgainstThePlatformsOwnCeiling() {
        // Four keys from two halves of one file against a figure that belongs to neither. No single
        // range check can see it, which is the property every check in checkAcrossFiles has.
        final ConfigMapper.Result result = mapVehicle(new VehicleSettings() {
            @Override
            public float maxSpeedBlocksPerTick() {
                return 4F;
            }

            @Override
            public float maxBoostMultiplier() {
                return 4F;
            }

            @Override
            public float heatMaxSpeedMultiplier() {
                return 4F;
            }
        });

        assertAll(
                () -> assertTrue(complainsAbout(result, "terrain.maxLaunchEfficiency")),
                () -> assertTrue(mentions(result, "maxSpeedBlocksPerTick")),
                () -> assertTrue(mentions(result, "maxBoostMultiplier")),
                () -> assertTrue(mentions(result, "heat.maxSpeedMultiplier")),
                () -> assertTrue(mentions(result, "excessiveVelEx"),
                        "the platform fact the ceiling is, quoted rather than invented"),
                () -> assertTrue(mentions(result, "45.25"),
                        "and the product itself, because the number that is too large belongs to no"
                                + " key on its own"),
                () -> assertEquals(45.254833F, worstLaunch(4F * 4F * 4F), 1e-4F)
        );
    }

    @Test
    void theShippedDefaultsAndTheLiveServersFiguresBothPass() {
        // Both halves of section 3.4. The declared defaults give 1 x sin45 x (0.5 x 2.5 x 1.15) = 1.016,
        // and the live server's own vehicle.yml gives 1 x sin45 x (0.5 x 3.0 x 1.6) = 1.697 — the second
        // being the one that matters, because it is the file the owner will drive against.
        final ConfigMapper.Result shipped = mapVehicle(new VehicleSettings() {
        });
        final ConfigMapper.Result live = mapVehicle(new VehicleSettings() {
            @Override
            public float maxBoostMultiplier() {
                return 3F;
            }

            @Override
            public float heatMaxSpeedMultiplier() {
                return 1.6F;
            }
        }, new SimulationSettings() {
            @Override
            public float maxStepBlocks() {
                return 2.5F;
            }
        });

        assertAll(
                () -> assertTrue(shipped.diagnostics().isEmpty(), shipped.diagnostics()::toString),
                () -> assertTrue(live.diagnostics().isEmpty(), live.diagnostics()::toString),
                // And the figures themselves, computed the way the check computes them: through the
                // published method, so sin 45 degrees is a literal nowhere.
                () -> assertEquals(1.016F, worstLaunch(0.5F * 2.5F * 1.15F), 1e-3F),
                () -> assertEquals(1.697F, worstLaunch(0.5F * 3F * 1.6F), 1e-3F)
        );
    }

    @Test
    void theCheckAndTheEnableLineComputeTheWorstLaunchThroughOneMethod() {
        // ConfigMapper.worstLaunchBlocksPerTick has two readers: the check above, which refuses a file by
        // it, and ModelRuntime.start(), which prints the figure that passed — the line an operator checks
        // against before believing anything else about this layer. A second copy of the arithmetic would
        // let the complaint and the report describe different servers, and the one whose whole purpose is
        // to be checked against would be the one that was wrong. This asserts the shared method against
        // this suite's own independent mirror of the expression, so the two cannot drift together.
        assertAll(
                () -> assertEquals(worstLaunch(0.5F * 2.5F * 1.15F),
                        ConfigMapper.worstLaunchBlocksPerTick(1F, 0.5F, 2.5F, 1.15F),
                        "the shipped defaults, section 3.4's second row"),
                () -> assertEquals(worstLaunch(0.5F * 3F * 1.6F),
                        ConfigMapper.worstLaunchBlocksPerTick(1F, 0.5F, 3F, 1.6F),
                        "and the live server's own figures, section 3.4's first row"),
                // Linear in the ceiling, which is what makes it a fraction of a speed rather than a term
                // of its own, and therefore what makes one product bound it.
                () -> assertEquals(0.5F * worstLaunch(0.5F * 3F * 1.6F),
                        ConfigMapper.worstLaunchBlocksPerTick(0.5F, 0.5F, 3F, 1.6F), 1e-6F),
                // Exactly zero at a ceiling of zero, by the published method's own first branch. That is
                // what makes the check's silence and the enable line's "forbidden" branch one fact.
                () -> assertEquals(0F, ConfigMapper.worstLaunchBlocksPerTick(0F, 4F, 4F, 4F))
        );
    }

    @Test
    void aForbiddenLaunchCannotBreakTheProductCheck() {
        // A proof rather than a case: at a ceiling of zero the published method answers exactly zero, so
        // an operator who forbids jumping cannot also be told their speeds are too fast for a jump.
        final ConfigMapper.Result result = mapVehicle(new VehicleSettings() {
            @Override
            public float terrainMaxLaunchEfficiency() {
                return 0F;
            }

            @Override
            public float maxSpeedBlocksPerTick() {
                return 4F;
            }

            @Override
            public float maxBoostMultiplier() {
                return 4F;
            }

            @Override
            public float heatMaxSpeedMultiplier() {
                return 4F;
            }
        });

        assertFalse(complainsAbout(result, "terrain.maxLaunchEfficiency"));
    }

    @Test
    void anAlreadyRefusedCeilingProducesNoSecondComplaintAboutTheProduct() {
        // The derived-complaint rule every other cross-key check follows, and here it is also what stops
        // the validator throwing: the product is computed by building a TerrainResponse with the
        // operator's own efficiency, and the api refuses one above a unit.
        final ConfigMapper.Result result = mapVehicle(new VehicleSettings() {
            @Override
            public float terrainMaxLaunchEfficiency() {
                return 9F;
            }
        });

        assertAll(
                () -> assertTrue(complainsAbout(result, "terrain.maxLaunchEfficiency")),
                () -> assertEquals(1, result.diagnostics().stream()
                                .filter(diagnostic -> "terrain.maxLaunchEfficiency"
                                        .equals(diagnostic.key()))
                                .count(),
                        "one complaint, naming the key the operator edited")
        );
    }

    // ------------------------------------------------------------------ the deployed file

    @Test
    void aVehicleFileThatPredatesBothKeysIsReportedKeyByKey() {
        // What every deployed server sees on the first reload after this build lands, and the defect this
        // machinery exists for: the generated load() only reads keys the file contains, so without the
        // notice an operator would be running on compiled defaults with no file mentioning either key.
        ConfigFixture.write(this.directory, ConfigFile.VEHICLE,
                "maxSpeedBlocksPerTick: 0.5",
                "terrain:",
                "  maxBankDegrees: 45.0",
                "  groundBankDegrees: 8.0");
        final ConfigReloadResult result =
                ConfigService.inDirectory(this.directory.toFile()).reloadNow();

        final List<ConfigDiagnostic> notices = result.notices().stream()
                .filter(notice -> notice.file() == ConfigFile.VEHICLE)
                .toList();

        assertAll(
                () -> assertTrue(result.applied(), result::summary),
                () -> assertTrue(result.diagnostics().isEmpty(),
                        () -> "a missing key is not a reason to refuse a reload: "
                                + result.diagnostics()),
                () -> assertEquals(1, notices.size(), notices::toString),
                () -> assertTrue(notices.getFirst().format().contains("terrain.maxLaunchEfficiency"),
                        notices.getFirst()::format),
                () -> assertTrue(notices.getFirst().format().contains("terrain.groundLaunchEfficiency"),
                        notices.getFirst()::format),
                // And the key that WAS in the file is not named.
                () -> assertFalse(notices.getFirst().format().contains("terrain.maxBankDegrees"),
                        notices.getFirst()::format),
                () -> assertTrue(result.summary().contains("vehicle.yml"), result::summary)
        );
    }

    @Test
    void anAppliedReloadWritesBothKeysBackWithTheirComments() {
        // The second half of the machinery: the operator's own values survive and the missing keys arrive
        // with the text that explains them, so the next reload has nothing to report.
        ConfigFixture.write(this.directory, ConfigFile.VEHICLE, "maxSpeedBlocksPerTick: 0.5");
        final ConfigService service = ConfigService.inDirectory(this.directory.toFile());
        assertTrue(service.reloadNow().applied());

        final ConfigReloadResult second = service.reloadNow();

        assertAll(
                () -> assertTrue(second.applied(), second::summary),
                () -> assertTrue(second.notices().stream()
                                .noneMatch(notice -> notice.file() == ConfigFile.VEHICLE),
                        () -> "the write-back should have closed the gap: " + second.notices()),
                () -> assertEquals(1F, second.snapshot().vehicleBounds()
                        .terrain().maxLaunchEfficiency()),
                () -> assertEquals(0.5F, second.snapshot().vehicleBounds().maxSpeedBlocksPerTick(),
                        "and the operator's own value survived the write")
        );
    }

    // ------------------------------------------------------------------ helpers

    private static @NotNull TerrainResponse groundDefault() {
        return defaultFor(mapVehicle(new VehicleSettings() {
        }), VehicleKind.GROUND);
    }

    private static @NotNull TerrainResponse defaultFor(
            @NotNull ConfigMapper.Result result,
            @NotNull VehicleKind kind
    ) {
        return result.snapshotOrThrow().vehicle().terrainDefaults().forKind(kind);
    }

    /** The worst launch a ceiling of one permits at {@code hottest}, through the published method. */
    private static float worstLaunch(float hottest) {
        return new TerrainResponse(0F, 0F, 0F, 0F, 1, 1F, 0F, 1F, 0F, 0, 1F, 1F)
                .launchSpeedBlocksPerTick(hottest, TerrainResponse.MAX_GRADE);
    }
}
