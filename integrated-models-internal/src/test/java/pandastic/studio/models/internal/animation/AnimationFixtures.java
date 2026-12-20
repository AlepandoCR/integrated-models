package pandastic.studio.models.internal.animation;

import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.animation.PoseAnimationBounds;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.internal.config.ConfigMapper;
import pandastic.studio.models.internal.config.ConfigSnapshot;
import pandastic.studio.models.internal.rig.RigLoadResult;
import pandastic.studio.models.internal.rig.RigLoadSettings;
import pandastic.studio.models.internal.rig.RigLoader;
import pandastic.studio.models.internal.physics.AngularPhysicsSolver;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the animation suites load against, and where the shipped files are.
 *
 * <h2>The shipped configuration, not invented numbers</h2>
 * {@link #shippedSettings()} is every key of {@code animation.yml} at its declared default, assembled
 * through the real validator — the state a server that has never been configured is in. That matters here
 * in the way it matters to {@code ShippedRigsTest}: the ceilings are what decide whether a shipped file
 * loads clean, and a fixture carrying figures "chosen to match" the shipped configuration is exactly the
 * agreement that stops being true silently.
 *
 * <p>{@link #loose()} exists for the format tests, which are about one rule each and must not fail because
 * a document exercising a rule happens to be large.
 */
final class AnimationFixtures {

    /** Set by {@code integrated-models-internal/build.gradle.kts}; see {@link #animationsDirectory()}. */
    private static final String ANIMATIONS_DIRECTORY_PROPERTY = "integratedModels.animationsDir";

    /** Set by the same build file, and read here to resolve the rig a shipped animation is checked against. */
    private static final String RIGS_DIRECTORY_PROPERTY = "integratedModels.rigsDir";

    private AnimationFixtures() {
    }

    /** Every key of {@code animation.yml} at its declared default, through the real validator. */
    static @NotNull AnimationLoadSettings shippedSettings() {
        final ConfigSnapshot snapshot = defaults();
        return new AnimationLoadSettings(
                snapshot.animationBounds(),
                snapshot.animation().blendInTicks(),
                snapshot.animation().blendOutTicks());
    }

    /** The declared defaults of every file, which is what a never-configured server runs on. */
    static @NotNull ConfigSnapshot defaults() {
        return ConfigMapper.map(
                new pandastic.studio.models.internal.config.PhysicsSettings() {
                },
                new pandastic.studio.models.internal.config.GaitSettings() {
                },
                new pandastic.studio.models.internal.config.RenderSettings() {
                },
                new pandastic.studio.models.internal.config.SimulationSettings() {
                },
                new pandastic.studio.models.internal.config.DiagnosticsSettings() {
                }).snapshotOrThrow();
    }

    /**
     * Ceilings high enough that no format test can trip one by accident.
     *
     * <p>Deliberately not the shipped figures: a test about an unknown easing must fail for the easing and
     * for nothing else, and a ceiling reached incidentally is the kind of cross-talk that makes a suite
     * report the wrong cause.
     */
    static @NotNull AnimationLoadSettings loose() {
        return new AnimationLoadSettings(new PoseAnimationBounds(64, 128, 8, 20), 3, 4);
    }

    /** Settings whose only unusual value is {@code bounds}, for a test about one ceiling. */
    static @NotNull AnimationLoadSettings with(@NotNull PoseAnimationBounds bounds) {
        return new AnimationLoadSettings(bounds, 3, 4);
    }

    /** Where the shipped animations live, failing loudly rather than skipping when it was not handed in. */
    static @NotNull Path animationsDirectory() {
        return directory(ANIMATIONS_DIRECTORY_PROPERTY);
    }

    /** Where the shipped rigs live. */
    static @NotNull Path rigsDirectory() {
        return directory(RIGS_DIRECTORY_PROPERTY);
    }

    /** Every {@code .yml} under {@code animations/}, sorted, and never an empty list. */
    static @NotNull List<Path> shippedAnimations() {
        final Path directory = animationsDirectory();
        final List<Path> files = new ArrayList<>();
        try (Stream<Path> listing = Files.list(directory)) {
            listing.filter(file -> file.getFileName().toString()
                            .endsWith(PoseAnimationLoader.EXTENSION))
                    .sorted(Comparator.comparing(Path::toString))
                    .forEach(files::add);
        } catch (final IOException unreadable) {
            throw new UncheckedIOException("Could not list " + directory, unreadable);
        }
        // Guards the vacuous pass: a dynamic-test factory that yields nothing reports success.
        assertFalse(files.isEmpty(),
                () -> "no " + PoseAnimationLoader.EXTENSION + " animations under " + directory);
        return files;
    }

    /**
     * The shipped rig called {@code name}, loaded through the real rig loader against the real defaults.
     *
     * <p>Loaded rather than hand-built because the checks it feeds are about the rig as an operator has it:
     * which bones exist, which are {@code animation-owned}, and which the gait drives are all facts about
     * the file in {@code rigs/}, and a hand-built stand-in would be a second copy of it.
     */
    static @NotNull Rig shippedRig(@NotNull String name) {
        final ConfigSnapshot snapshot = defaults();
        final RigLoadSettings settings = new RigLoadSettings(
                new AngularPhysicsSolver(snapshot.physics()),
                snapshot.rigBounds(),
                snapshot.seatBounds(),
                snapshot.profileBounds(),
                snapshot.profileDefaults(),
                snapshot.rig().stabilityMargin(),
                snapshot.rig().minReachLengthBlocks());
        final Path file = rigsDirectory().resolve(name + ".yml");
        assertTrue(Files.isRegularFile(file), () -> "no shipped rig at " + file);
        final RigLoadResult result = RigLoader.loadFile(file, settings);
        assertTrue(result.isSuccess(), () -> "shipped rig " + name + " did not load: "
                + result.diagnostics());
        return result.rigOrThrow();
    }

    private static @NotNull Path directory(@NotNull String property) {
        final String configured = System.getProperty(property);
        assertTrue(configured != null && !configured.isBlank(),
                () -> "-D" + property + " was not set; see integrated-models-internal/build.gradle.kts");
        final Path directory = Path.of(configured);
        assertTrue(Files.isDirectory(directory), () -> "not a directory: " + directory);
        return directory;
    }
}
