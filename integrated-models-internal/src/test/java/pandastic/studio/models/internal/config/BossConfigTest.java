package pandastic.studio.models.internal.config;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pandastic.studio.models.api.boss.BossBounds;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code boss.yml}: its validation, its five cross-file checks, and the trip from a declared default through
 * a file and back.
 *
 * <h2>Why the cross-file checks get a test each</h2>
 * Because four of the five are about a <em>product</em> or a <em>pair</em>, so no single key's own range
 * could catch them, and the fifth — the grace window against the sampling interval — is the one whose
 * absence would have been completely silent: the window would still be configured, still documented, and
 * read by nothing. That is exactly the shape this project has found four times already
 * ({@code staleAfterMillis}, {@code useDefaultActivity}, {@code driftAngleBlendPerTick},
 * {@code animationOwnedBonePolicy}), so it is worth the one test that stops it being a fifth.
 */
class BossConfigTest {

    @TempDir
    Path directory;

    /** The validator, with {@code boss.yml} overridden and every other file at its declared defaults. */
    private static @NotNull ConfigMapper.Result mapBoss(@NotNull BossSettings boss) {
        return ConfigMapper.map(new PhysicsSettings() {
        }, new GaitSettings() {
        }, new RenderSettings() {
        }, new SimulationSettings() {
        }, new DiagnosticsSettings() {
        }, new AiSettings() {
        }, new VehicleSettings() {
        }, new MenuSettings() {
        }, new ViewSettings() {
        }, new BindingSettings() {
        }, new CommandSettings() {
        }, new InputSettings() {
        }, boss);
    }

    /** The validator with both {@code boss.yml} and {@code view.yml} overridden, for check D. */
    private static @NotNull ConfigMapper.Result mapBossAndView(
            @NotNull BossSettings boss,
            @NotNull ViewSettings view
    ) {
        return ConfigMapper.map(new PhysicsSettings() {
        }, new GaitSettings() {
        }, new RenderSettings() {
        }, new SimulationSettings() {
        }, new DiagnosticsSettings() {
        }, new AiSettings() {
        }, new VehicleSettings() {
        }, new MenuSettings() {
        }, view, new BindingSettings() {
        }, new CommandSettings() {
        }, new InputSettings() {
        }, boss);
    }

    private static boolean complainsAbout(@NotNull ConfigMapper.Result result, @NotNull String key) {
        return result.diagnostics().stream()
                .anyMatch(diagnostic -> diagnostic.file() == ConfigFile.BOSS
                        && key.equals(diagnostic.key()));
    }

    @Test
    void theDeclaredDefaultsMapAndReachTheSnapshot() {
        final ConfigMapper.Result result = mapBoss(new BossSettings() {
        });
        final BossBounds bounds = result.snapshotOrThrow().boss().bounds();

        assertAll(
                () -> assertTrue(result.isSuccess(), () -> result.diagnostics().toString()),
                () -> assertEquals(1.0E9D, bounds.maxBasePool()),
                () -> assertEquals(100, bounds.maxLevel()),
                () -> assertEquals(0.25D, bounds.minPlayerHealthExponent()),
                () -> assertEquals(128.0D, bounds.maxArenaRadiusBlocks()),
                () -> assertEquals(10L, bounds.defaultHitCooldownTicks()),
                () -> assertEquals(16, bounds.maxLiveSummonsPerBoss()),
                () -> assertEquals(100, result.snapshotOrThrow().boss().rosterGraceTicks()),
                () -> assertEquals(1, result.snapshotOrThrow().boss().stepPeriodTicks()),
                () -> assertEquals(5, result.snapshotOrThrow().boss().faultsBeforeDisable())
        );
    }

    @Test
    void theTwelveArgumentOverloadTakesTheDeclaredBossDefaults() {
        // The overload exists so every other file's tests are not made to construct a configuration they do
        // not care about. It has to agree with the long form about everything it does not say.
        final ConfigSnapshot viaOverload = ConfigMapper.map(new PhysicsSettings() {
        }, new GaitSettings() {
        }, new RenderSettings() {
        }, new SimulationSettings() {
        }, new DiagnosticsSettings() {
        }, new AiSettings() {
        }, new VehicleSettings() {
        }, new MenuSettings() {
        }, new ViewSettings() {
        }, new BindingSettings() {
        }, new CommandSettings() {
        }, new InputSettings() {
        }).snapshotOrThrow();

        assertEquals(mapBoss(new BossSettings() {
        }).snapshotOrThrow().boss(), viaOverload.boss());
    }

    @Test
    void theFaultIntervalIsConvertedToTheUnitTheThrottleComparesIn() {
        assertEquals(5_000_000_000L,
                mapBoss(new BossSettings() {
                }).snapshotOrThrow().boss().faultLogIntervalNanos());
    }

    // =================================================================================================
    // Check A: one hit must not kill any boss this file admits
    // =================================================================================================

    @Test
    void theShippedDefaultsLeaveOneHitFourOrdersOfMagnitudeShortOfAnyPool() {
        // 1000 x 4 x 20 = 80 000 against 1e9: 0.008% of the headroom used.
        assertTrue(mapBoss(new BossSettings() {
        }).isSuccess());
    }

    @Test
    void aConversionCeilingThatLetsOneSwingSpendAnyPoolIsRefused() {
        final ConfigMapper.Result result = mapBoss(new BossSettings() {
            @Override
            public double maxBasePool() {
                return 1_000.0D;
            }

            @Override
            public double maxVanillaToBossDamage() {
                return 100.0D;
            }
        });

        assertAll(
                () -> assertFalse(result.isSuccess()),
                () -> assertTrue(complainsAbout(result, "maxVanillaToBossDamage"),
                        () -> result.diagnostics().toString()),
                () -> assertTrue(result.diagnostics().stream()
                                .anyMatch(d -> d.message().contains("maxRecoveryVulnerability")),
                        () -> "the product is of two keys and the complaint has to name both: "
                                + result.diagnostics())
        );
    }

    // =================================================================================================
    // Check B: the cooldown has to be the binding constraint
    // =================================================================================================

    @Test
    void aTelegraphAndRecoveryLongerThanTheCooldownCeilingIsRefused() {
        final ConfigMapper.Result result = mapBoss(new BossSettings() {
            @Override
            public int maxAttackCooldownTicks() {
                return 100;
            }

            @Override
            public int maxTelegraphTicks() {
                return 80;
            }

            @Override
            public int maxRecoveryTicks() {
                return 80;
            }
        });

        assertAll(
                () -> assertFalse(result.isSuccess()),
                () -> assertTrue(complainsAbout(result, "maxTelegraphTicks"),
                        () -> result.diagnostics().toString()),
                () -> assertTrue(result.diagnostics().stream()
                        .anyMatch(d -> d.message().contains("maxAttackCooldownTicks")))
        );
    }

    @Test
    void aTelegraphAndRecoveryExactlyEqualToTheCooldownCeilingIsAccepted() {
        assertTrue(mapBoss(new BossSettings() {
            @Override
            public int maxAttackCooldownTicks() {
                return 160;
            }

            @Override
            public int maxTelegraphTicks() {
                return 80;
            }

            @Override
            public int maxRecoveryTicks() {
                return 80;
            }
        }).isSuccess());
    }

    // =================================================================================================
    // Check C: the inherited cooldown has to be inside its own pair
    // =================================================================================================

    @Test
    void aDefaultCooldownOutsideItsOwnPairIsRefused() {
        // Without this a boss that states no cooldown is refused by the very bounds this file supplied,
        // which reads as a bug in the plugin rather than in the file.
        final ConfigMapper.Result below = mapBoss(new BossSettings() {
            @Override
            public int minHitCooldownTicks() {
                return 20;
            }
        });
        final ConfigMapper.Result above = mapBoss(new BossSettings() {
            @Override
            public int maxHitCooldownTicks() {
                return 5;
            }
        });

        assertAll(
                () -> assertTrue(complainsAbout(below, "defaultHitCooldownTicks"),
                        () -> below.diagnostics().toString()),
                () -> assertTrue(complainsAbout(above, "defaultHitCooldownTicks"),
                        () -> above.diagnostics().toString())
        );
    }

    @Test
    void anInvertedCooldownPairIsReportedAsThePairRatherThanAsTheDefault() {
        final ConfigMapper.Result result = mapBoss(new BossSettings() {
            @Override
            public int minHitCooldownTicks() {
                return 50;
            }

            @Override
            public int maxHitCooldownTicks() {
                return 10;
            }
        });

        assertAll(
                () -> assertTrue(complainsAbout(result, "minHitCooldownTicks")),
                () -> assertFalse(complainsAbout(result, "defaultHitCooldownTicks"),
                        "one defect, one complaint: the default is outside the pair because the pair is"
                                + " inverted, and naming both would send the operator to the wrong key")
        );
    }

    // =================================================================================================
    // Check D: the grace window has to contain a roster sample — the one that would have been silent
    // =================================================================================================

    @Test
    void aGraceWindowShorterThanTheSamplingIntervalIsRefusedNamingBothKeys() {
        final ConfigMapper.Result result = mapBossAndView(new BossSettings() {
            @Override
            public int rosterGraceTicks() {
                return 1;
            }
        }, new ViewSettings() {
            @Override
            public int sampleIntervalTicks() {
                return 4;
            }

            @Override
            public double exitMarginBlocks() {
                // The view layer refuses a margin a viewer can cross between two samples, so raising the
                // interval raises the margin the validator demands. Not part of what is under test here.
                return 32.0D;
            }
        });

        assertAll(
                () -> assertFalse(result.isSuccess()),
                () -> assertTrue(complainsAbout(result, "rosterGraceTicks"),
                        () -> result.diagnostics().toString()),
                () -> assertTrue(result.diagnostics().stream()
                                .anyMatch(d -> d.message().contains("sampleIntervalTicks")),
                        () -> "the operator edited one of the two and the fix might be in either: "
                                + result.diagnostics()),
                () -> assertTrue(result.diagnostics().stream()
                                .anyMatch(d -> d.message().contains("read by nothing")),
                        () -> "the complaint has to say what the key would become: " + result.diagnostics())
        );
    }

    @Test
    void aGraceWindowExactlyOneSamplingIntervalLongIsAccepted() {
        assertTrue(mapBossAndView(new BossSettings() {
            @Override
            public int rosterGraceTicks() {
                return 2;
            }
        }, new ViewSettings() {
        }).isSuccess(), "the live server's own sampleIntervalTicks is 2");
    }

    @Test
    void theShippedDefaultsClearCheckDByFiftyTimesOver() {
        // 100 ticks of window against a 2-tick sampling interval.
        final ConfigSnapshot defaults = ConfigSnapshot.defaults();

        assertTrue(defaults.boss().rosterGraceTicks() >= defaults.view().sampleIntervalTicks() * 50);
    }

    // =================================================================================================
    // Check E: a set of bounds that cannot admit any boss at all
    // =================================================================================================

    @Test
    void anInvertedExponentPairIsRefusedNamingTheFloor() {
        final ConfigMapper.Result result = mapBoss(new BossSettings() {
            @Override
            public double minPlayerHealthExponent() {
                return 2.0D;
            }

            @Override
            public double maxPlayerHealthExponent() {
                return 0.5D;
            }
        });

        assertAll(
                () -> assertFalse(result.isSuccess()),
                () -> assertTrue(complainsAbout(result, "minPlayerHealthExponent")),
                () -> assertTrue(result.diagnostics().stream()
                        .anyMatch(d -> d.message().contains("maxPlayerHealthExponent")))
        );
    }

    @Test
    void anInvertedAttackCooldownPairIsRefused() {
        final ConfigMapper.Result result = mapBoss(new BossSettings() {
            @Override
            public int minAttackCooldownTicks() {
                return 500;
            }

            @Override
            public int maxAttackCooldownTicks() {
                return 100;
            }
        });

        assertTrue(complainsAbout(result, "minAttackCooldownTicks"),
                () -> result.diagnostics().toString());
    }

    // =================================================================================================
    // Per-key refusals
    // =================================================================================================

    @Test
    void aZeroStepPeriodIsRefusedBecauseThePlatformWouldRoundItUp() {
        assertTrue(complainsAbout(mapBoss(new BossSettings() {
            @Override
            public int stepPeriodTicks() {
                return 0;
            }
        }), "stepPeriodTicks"));
    }

    @Test
    void aZeroPoolCeilingIsRefusedBecauseItAdmitsNoBossAtAll() {
        assertTrue(complainsAbout(mapBoss(new BossSettings() {
            @Override
            public double maxBasePool() {
                return 0.0D;
            }
        }), "maxBasePool"));
    }

    @Test
    void aMisplacedDecimalPointInThePoolCeilingIsCaught() {
        assertTrue(complainsAbout(mapBoss(new BossSettings() {
            @Override
            public double maxBasePool() {
                return 1.0E30D;
            }
        }), "maxBasePool"));
    }

    @Test
    void aNegativeExponentFloorIsRefusedBecauseABiggerPartyWouldGetASmallerBoss() {
        assertTrue(complainsAbout(mapBoss(new BossSettings() {
            @Override
            public double minPlayerHealthExponent() {
                return -1.0D;
            }
        }), "minPlayerHealthExponent"));
    }

    @Test
    void anArenaWiderThanAnyViewDistanceIsRefusedAsAMisplacedDecimalPoint() {
        assertTrue(complainsAbout(mapBoss(new BossSettings() {
            @Override
            public double maxArenaRadiusBlocks() {
                return 12_800.0D;
            }
        }), "maxArenaRadiusBlocks"));
    }

    @Test
    void aZeroArenaCeilingIsRefusedBecauseEveryArenaWouldBeRefused() {
        assertTrue(complainsAbout(mapBoss(new BossSettings() {
            @Override
            public double maxArenaRadiusBlocks() {
                return 0.0D;
            }
        }), "maxArenaRadiusBlocks"));
    }

    @Test
    void aConversionCeilingBelowTheNeutralMultiplierIsRefused() {
        // One, not zero, is the floor for a multiplier's ceiling: below it even a boss that converts
        // nothing would be refused.
        assertAll(
                () -> assertTrue(complainsAbout(mapBoss(new BossSettings() {
                    @Override
                    public double maxVanillaToBossDamage() {
                        return 0.5D;
                    }
                }), "maxVanillaToBossDamage")),
                () -> assertTrue(complainsAbout(mapBoss(new BossSettings() {
                    @Override
                    public double maxRecoveryVulnerability() {
                        return 0.0D;
                    }
                }), "maxRecoveryVulnerability"))
        );
    }

    @Test
    void aZeroProjectileLifetimeIsRefusedBecauseNothingElseCanEndAnOrphan() {
        // An entity scheduler task does not run while its entity is not ticking, so a projectile in an
        // unloaded chunk stops checking its own lifetime; the lifetime is the only thing that can end it.
        assertTrue(complainsAbout(mapBoss(new BossSettings() {
            @Override
            public int maxProjectileLifetimeTicks() {
                return 0;
            }
        }), "maxProjectileLifetimeTicks"));
    }

    @Test
    void aZeroFaultLimitIsRefusedBecauseABodyHasToBeAllowedToFailOnce() {
        assertTrue(complainsAbout(mapBoss(new BossSettings() {
            @Override
            public int faultsBeforeDisable() {
                return 0;
            }
        }), "faultsBeforeDisable"));
    }

    @Test
    void anAttackCostAboveTheWholePoolIsRefused() {
        assertTrue(complainsAbout(mapBoss(new BossSettings() {
            @Override
            public double maxAttackPoolFractionCost() {
                return 1.5D;
            }
        }), "maxAttackPoolFractionCost"));
    }

    // =================================================================================================
    // The file itself
    // =================================================================================================

    @Test
    void theFileIsCreatedWithItsCommentsAndReadBackExactly() {
        final ConfigService service = ConfigService.inDirectory(this.directory.toFile());
        assertTrue(service.reloadNow().applied(), "the first load creates the files");

        final ConfigSnapshot reread = service.reloadNow().snapshot();
        final ConfigSnapshot declared = ConfigSnapshot.defaults();

        assertAll(
                () -> assertTrue(ConfigFixture.read(this.directory, ConfigFile.BOSS)
                                .contains("# Largest BASE pool any boss may describe"),
                        "boss.yml lost the comment above maxBasePool"),
                () -> assertTrue(ConfigFixture.read(this.directory, ConfigFile.BOSS)
                                .contains("The base and NOT the total"),
                        "the one sentence an operator needs beside this key, because the key's own name"
                                + " used to say the opposite and the growth ceilings are reasoned from it"),
                () -> assertTrue(ConfigFixture.read(this.directory, ConfigFile.BOSS)
                                .contains("sampleIntervalTicks"),
                        "the grace window's comment has to name the key it is checked against, because"
                                + " that relationship is the one an operator cannot see from either file"),
                () -> assertEquals(declared.boss(), reread.boss(),
                        "a value changed somewhere between the declaration and the parsed file")
        );
    }

    @Test
    void anEditedKeyIsReadBackAndTheOtherFilesAreUndisturbed() {
        ConfigFixture.write(this.directory, ConfigFile.BOSS, "maxLevel: 7");

        final ConfigSnapshot snapshot =
                ConfigService.inDirectory(this.directory.toFile()).reloadNow().snapshot();
        final ConfigSnapshot declared = ConfigSnapshot.defaults();

        assertAll(
                () -> assertEquals(7, snapshot.boss().bounds().maxLevel()),
                () -> assertEquals(declared.boss().rosterGraceTicks(),
                        snapshot.boss().rosterGraceTicks(),
                        "a key the file omits must come from the declaration"),
                () -> assertEquals(declared.physics(), snapshot.physics()),
                () -> assertEquals(declared.view(), snapshot.view())
        );
    }

    @Test
    void aBrokenBossFileRefusesTheWholeReloadAndLeavesThePreviousValuesLive() {
        final ConfigService service = ConfigService.inDirectory(this.directory.toFile());
        service.reloadNow();
        final ConfigSnapshot before = service.snapshot();

        ConfigFixture.corrupt(this.directory, ConfigFile.BOSS);
        final ConfigReloadResult refused = service.reloadNow();

        assertAll(
                () -> assertFalse(refused.applied()),
                () -> assertEquals(before, service.snapshot(),
                        "a half-applied reload leaves the server in a state no file describes"),
                () -> assertTrue(refused.diagnostics().stream()
                        .anyMatch(diagnostic -> diagnostic.file() == ConfigFile.BOSS))
        );
    }

    @Test
    void theServiceExposesTheBossBundleAsASourceAndItsIdentityIsStable() {
        // Nothing in the boss layer compares this by identity today, so an allocating source would be
        // merely wasteful rather than destructive — unlike the simulation's solver, where the comparison
        // IS the guard. The assertion is here anyway, because that hazard has cost this project a release
        // and the guarantee is free: the snapshot stores the value whole.
        final ConfigService service = ConfigService.inDirectory(this.directory.toFile());

        assertAll(
                () -> assertSame(service.boss(), service.boss()),
                () -> assertSame(service.snapshot().boss(), service.boss())
        );
    }

    @Test
    void theBossFileIsTheThirteenth() {
        // Its ordinal rather than the enum's length, which is what this test is actually about: boss.yml
        // was the thirteenth file and still is. The length moved to fourteen when animation.yml was
        // appended, and asserting it here made a second file's arrival fail a test about this one.
        assertEquals(12, ConfigFile.BOSS.ordinal(), "boss.yml is the thirteenth file declared");
        assertTrue(ConfigFile.values().length >= 13,
                "and nothing has been removed from in front of it");
    }
}
