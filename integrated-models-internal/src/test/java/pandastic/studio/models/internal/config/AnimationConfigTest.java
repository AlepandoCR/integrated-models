package pandastic.studio.models.internal.config;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pandastic.studio.models.api.animation.PoseAnimationBounds;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code animation.yml}: the six keys a hand-authored pose animation is loaded against.
 *
 * <h2>Every one of the six has a reader, and the seventh was withdrawn rather than kept</h2>
 * This section used to argue that three of seven were read by nothing and declared early anyway, on the
 * grounds that a generated {@code loadOrCreate()} writes a file's keys exactly once and a key declared after
 * the file exists never reaches it. Two things changed. {@code maxConcurrentAnimations} <em>is</em> read now
 * — by {@code AnimationHolder}, on the thread that calls {@code play}, through the source
 * {@code ModelRuntime} hands every bound model. And the argument itself is answered one layer up:
 * {@code ConfigService} asks {@code ConfigInspector} which declared keys a file lacks, reports them on
 * {@code ConfigReloadResult.notices()} and writes them back with their comments inside an applied reload, so
 * declaring a key beside its reader costs nothing. {@code scaleDirtyEpsilon} is therefore gone until the
 * phase that publishes a per-bone scale multiplier, because what remained of it was a key an operator could
 * tune to no effect.
 *
 * <p>So these tests assert that all six reach the snapshot and survive a trip through a file.
 */
class AnimationConfigTest {

    @TempDir
    Path directory;

    /** The validator, with the animation file overridden and every other file at its declared defaults. */
    private static @NotNull ConfigMapper.Result mapAnimation(@NotNull AnimationSettings animation) {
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
        }, new BossSettings() {
        }, animation);
    }

    private static boolean complainsAbout(@NotNull ConfigMapper.Result result, @NotNull String key) {
        return result.diagnostics().stream()
                .anyMatch(diagnostic -> diagnostic.file() == ConfigFile.ANIMATION
                        && key.equals(diagnostic.key()));
    }

    @Test
    @DisplayName("every declared default maps and reaches the snapshot")
    void theDeclaredDefaultsMapAndReachTheSnapshot() {
        final ConfigMapper.Result result = mapAnimation(new AnimationSettings() {
        });
        assertTrue(result.isSuccess(), () -> result.diagnostics().toString());
        final ConfigSnapshot snapshot = result.snapshotOrThrow();
        final PoseAnimationBounds bounds = snapshot.animationBounds();

        assertAll(
                () -> assertEquals(3, snapshot.animation().blendInTicks()),
                () -> assertEquals(4, snapshot.animation().blendOutTicks(),
                        "one longer than the ramp up, because the hand-off is the visible half"),
                () -> assertEquals(64, bounds.maxTracksPerAnimation()),
                () -> assertEquals(128, bounds.maxKeyframesPerChannel()),
                () -> assertEquals(8, bounds.maxConcurrentAnimations()),
                () -> assertEquals(8, bounds.maxBoneStateTransitionsPerSecond())
        );
    }

    @Test
    @DisplayName("the shipped transition ceiling sits under the shipped pose emission rate")
    void theTransitionCeilingSitsUnderTheEmissionRate() {
        // The derivation of the default, asserted so a retune of either number has to look at the other:
        // a stepped transition is a dispatch plus a renderer metadata update, and eight a second keeps a
        // file's metadata quieter than its own transform stream at the shipped ten.
        //
        // Deliberately NOT a cross-file check in the validator. The two rates do not measure the same
        // thing - one is per model, the other is per dirty bone - so an operator who lowers emissionHz has
        // broken nothing and must not have animation.yml refused at them.
        final ConfigSnapshot snapshot = mapAnimation(new AnimationSettings() {
        }).snapshotOrThrow();
        assertTrue(snapshot.animationBounds().maxBoneStateTransitionsPerSecond()
                        <= snapshot.render().emissionHz(),
                "the shipped pair should keep this relation even though it is not enforced");

        final ConfigMapper.Result lowered = ConfigMapper.map(new PhysicsSettings() {
        }, new GaitSettings() {
        }, new RenderSettings() {
            @Override
            public int emissionHz() {
                return 4;
            }

            @Override
            public int viewerEmissionHz() {
                return 4;
            }
        }, new SimulationSettings() {
        }, new DiagnosticsSettings() {
        }, new AiSettings() {
        }, new VehicleSettings() {
        }, new MenuSettings() {
        }, new ViewSettings() {
        }, new BindingSettings() {
        }, new CommandSettings() {
        }, new InputSettings() {
        }, new BossSettings() {
        }, new AnimationSettings() {
        });
        assertTrue(lowered.isSuccess(),
                () -> "lowering emissionHz below the transition ceiling must not refuse animation.yml: "
                        + lowered.diagnostics());
    }

    @Test
    @DisplayName("a negative ramp is refused and zero is accepted, because zero means no ramp")
    void aNegativeRampIsRefused() {
        assertTrue(complainsAbout(mapAnimation(new AnimationSettings() {
            @Override
            public int blendInTicks() {
                return -1;
            }
        }), "blendInTicks"));
        assertTrue(complainsAbout(mapAnimation(new AnimationSettings() {
            @Override
            public int blendOutTicks() {
                return 1_000;
            }
        }), "blendOutTicks"), "and a ramp past ten seconds is a figure typed in milliseconds");
        assertTrue(mapAnimation(new AnimationSettings() {
            @Override
            public int blendInTicks() {
                return 0;
            }
        }).isSuccess(), "zero is a legal ramp and means the animation snaps into its first pose");
    }

    @Test
    @DisplayName("a ceiling below one would make every animation unloadable")
    void aCeilingBelowOneIsRefused() {
        assertTrue(complainsAbout(mapAnimation(new AnimationSettings() {
            @Override
            public int maxTracksPerAnimation() {
                return 0;
            }
        }), "maxTracksPerAnimation"));
        assertTrue(complainsAbout(mapAnimation(new AnimationSettings() {
            @Override
            public int maxKeyframesPerChannel() {
                return 0;
            }
        }), "maxKeyframesPerChannel"));
        assertTrue(complainsAbout(mapAnimation(new AnimationSettings() {
            @Override
            public int maxConcurrentAnimations() {
                return 0;
            }
        }), "maxConcurrentAnimations"));
    }

    @Test
    @DisplayName("a transition ceiling of zero is legal, and one past the client tick rate is not")
    void theTransitionCeilingAcceptsZeroAndRefusesTheUnseeable() {
        assertTrue(mapAnimation(new AnimationSettings() {
            @Override
            public int maxBoneStateTransitionsPerSecond() {
                return 0;
            }
        }).isSuccess(), "zero is the honest way to forbid the stepped channels server-wide");
        assertTrue(complainsAbout(mapAnimation(new AnimationSettings() {
            @Override
            public int maxBoneStateTransitionsPerSecond() {
                return 21;
            }
        }), "maxBoneStateTransitionsPerSecond"),
                "a renderer state change is consumed once per client tick like everything else, so past"
                        + " twenty a second it buys dispatches nobody sees");
        assertTrue(complainsAbout(mapAnimation(new AnimationSettings() {
            @Override
            public int maxBoneStateTransitionsPerSecond() {
                return -1;
            }
        }), "maxBoneStateTransitionsPerSecond"));
    }

    @Test
    @DisplayName("the withdrawn scale epsilon is declared by nothing, so an operator cannot reach it")
    void theScaleEpsilonIsNotDeclared() {
        // An assertion about an ABSENCE, which this project accepts only when the absence is argued: the
        // key was mapped, validated, round-tripped and read by nothing, because no layer publishes a
        // per-bone scale multiplier. Whoever ships that layer re-declares it with the derivation
        // AnimationSettings keeps for it, and deletes this test.
        final ConfigService service = ConfigService.inDirectory(this.directory.toFile());
        service.reloadNow();

        assertFalse(ConfigFixture.read(this.directory, ConfigFile.ANIMATION)
                        .contains("scaleDirtyEpsilon"),
                "animation.yml offers an epsilon nothing compares anything against");
    }

    @Test
    @DisplayName("every value survives the trip through a file exactly")
    void everyValueSurvivesTheTripThroughAFileExactly() {
        ConfigFixture.write(this.directory, ConfigFile.ANIMATION, """
                blendInTicks: 5
                blendOutTicks: 7
                maxTracksPerAnimation: 11
                maxKeyframesPerChannel: 13
                maxConcurrentAnimations: 3
                maxBoneStateTransitionsPerSecond: 6""");
        final ConfigService service = ConfigService.inDirectory(this.directory.toFile());

        final ConfigReloadResult reloaded = service.reloadNow();

        assertAll(
                () -> assertTrue(reloaded.applied(), reloaded::summary),
                // Values chosen so that none agrees with its own default or with a neighbour's, which is
                // what a mapper that read the wrong key would otherwise pass.
                () -> assertEquals(5, service.snapshot().animation().blendInTicks()),
                () -> assertEquals(7, service.snapshot().animation().blendOutTicks()),
                () -> assertEquals(11, service.snapshot().animationBounds().maxTracksPerAnimation()),
                () -> assertEquals(13, service.snapshot().animationBounds().maxKeyframesPerChannel()),
                () -> assertEquals(3, service.snapshot().animationBounds().maxConcurrentAnimations()),
                () -> assertEquals(6,
                        service.snapshot().animationBounds().maxBoneStateTransitionsPerSecond()),
                // The loader's own settings are assembled from the two halves, so this is the one place
                // that proves they are put back together the right way round.
                () -> assertEquals(5, service.animation().blendInTicks()),
                () -> assertEquals(7, service.animation().blendOutTicks()),
                () -> assertSame(service.snapshot().animationBounds(), service.animation().bounds(),
                        "the bounds are carried whole, not rebuilt per call")
        );
    }

    @Test
    @DisplayName("a refused animation file leaves the previous snapshot live by identity")
    void aRefusedFileLeavesThePreviousSnapshotLive() {
        final ConfigService service = ConfigService.inDirectory(this.directory.toFile());
        ConfigFixture.write(this.directory, ConfigFile.ANIMATION, "blendInTicks: 6");
        assertTrue(service.reloadNow().applied());
        final ConfigSnapshot live = service.snapshot();

        ConfigFixture.write(this.directory, ConfigFile.ANIMATION, "maxConcurrentAnimations: 0");
        final ConfigReloadResult refused = service.reloadNow();

        assertAll(
                () -> assertFalse(refused.applied()),
                () -> assertSame(live, service.snapshot(),
                        "the live snapshot must be the same object, not an equal one"),
                () -> assertEquals(6, service.snapshot().animation().blendInTicks(),
                        "the previous ramp has to stay live"),
                () -> assertTrue(refused.diagnostics().stream()
                                .anyMatch(diagnostic -> diagnostic.file() == ConfigFile.ANIMATION),
                        () -> refused.diagnostics().toString())
        );
    }

    @Test
    @DisplayName("the file is created with the comment that carries each key's derivation")
    void theFileIsCreatedWithItsComments() {
        final ConfigService service = ConfigService.inDirectory(this.directory.toFile());
        service.reloadNow();
        final String written = ConfigFixture.read(this.directory, ConfigFile.ANIMATION);

        assertAll(
                () -> assertTrue(written.contains("blendInTicks"), written),
                // The derivation that says why a per-step ceiling is a per-step ceiling, which is the one
                // figure here an operator raising it would pay for on every boss.
                () -> assertTrue(written.contains("maxTracksPerAnimation"),
                        "the concurrency comment has to name the other factor of the per-step product"),
                // And the one that says why a chattering file is refused instead of throttled.
                () -> assertTrue(written.contains("refused"),
                        "the transition comment has to say that a file past it is refused, not throttled")
        );
    }
}
