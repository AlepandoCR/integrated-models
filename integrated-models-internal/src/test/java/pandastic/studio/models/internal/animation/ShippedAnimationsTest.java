package pandastic.studio.models.internal.animation;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import pandastic.studio.models.api.animation.PoseAnimation;
import pandastic.studio.models.api.animation.PoseAnimationBounds;
import pandastic.studio.models.api.animation.PoseTrack;
import pandastic.studio.models.api.rig.AnimationOwnership;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.internal.config.ConfigSnapshot;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Loads every pose animation this repository actually ships and demands that it is loadable, bindable and
 * affordable.
 *
 * <h2>Why this suite exists next to {@link PoseAnimationLoaderTest}</h2>
 * That one is about the <em>format</em>: it feeds the loader documents written to exercise one rule each,
 * and nothing in it reads a file an operator will ever be handed. These files are the product — they are
 * copied into a server's data folder and they are the only pose animations anyone has seen — so a typo in
 * one of them would first appear as a bone that does not move on a live server, with a warning nobody was
 * watching for.
 *
 * <p>{@code ShippedRigsTest}'s model, with one deliberate difference: it asserts an <strong>empty</strong>
 * diagnostic list, and this cannot, because {@code krampus_slam.yml} is specified to produce two warnings
 * and to have acted on them — an {@code add} rotation on a bone the gait drives is exactly what a lean into
 * a swing is. So what is asserted here is the set of facts that would be defects rather than the absence of
 * any remark: no error, a rig that exists, every track naming a bone that rig declares, and a transition
 * rate inside the shipped ceiling. The diagnostics themselves are pinned by locus in
 * {@link PoseAnimationToolAgreementTest}, which is also where the agreement with the visualiser lives.
 *
 * <h2>Why the real configuration</h2>
 * Because the ceilings are what decide whether a shipped file loads at all, and a fixture carrying figures
 * "chosen to match" the shipped configuration is the kind of agreement that stops being true silently. See
 * {@link AnimationFixtures#shippedSettings()}.
 */
class ShippedAnimationsTest {

    /**
     * One dynamic test per shipped animation, so a failure names the file.
     *
     * @return a test per {@code .yml} under {@code animations/}
     */
    @TestFactory
    @DisplayName("every shipped animation loads, binds to its rig and stays inside the ceilings")
    Stream<DynamicTest> everyShippedAnimationIsUsable() {
        final AnimationLoadSettings settings = AnimationFixtures.shippedSettings();
        final ConfigSnapshot defaults = AnimationFixtures.defaults();
        final Map<String, Rig> rigs = shippedRigs();
        return AnimationFixtures.shippedAnimations().stream().map(file -> DynamicTest.dynamicTest(
                file.getFileName().toString(),
                () -> {
                    final PoseAnimationLoadResult read =
                            PoseAnimationLoader.loadFile(file, settings);
                    assertTrue(read.isSuccess(), () -> file.getFileName() + " did not load:"
                            + render(read.diagnostics()));
                    final PoseAnimation animation = read.animationOrThrow();

                    final Rig rig = rigs.get(Rig.normalise(animation.rigName()));
                    assertTrue(rig != null, () -> file.getFileName() + " names rig '"
                            + animation.rigName() + "', which this repository does not ship. A shipped"
                            + " animation has to have a shipped skeleton to be written against.");

                    // The assertion that catches a typo, and the reason it is not left to the warning: a
                    // track naming a bone the rig does not declare loads clean and animates nothing.
                    for (final PoseTrack track : animation.tracks()) {
                        assertTrue(rig.indexOf(track.boneName()).isPresent(),
                                () -> file.getFileName() + " has a track on '" + track.boneName()
                                        + "', which rig '" + rig.getName() + "' does not declare, so"
                                        + " nothing it says can reach the renderer.");
                    }

                    final PoseAnimationBounds bounds = defaults.animationBounds();
                    assertTrue(bounds.permitsTransitions(animation.boneStateTransitionCount(),
                                    animation.durationTicks()),
                            () -> file.getFileName() + " asks for "
                                    + animation.boneStateTransitionsPerSecond()
                                    + " stepped transitions a second, past the shipped ceiling of "
                                    + bounds.maxBoneStateTransitionsPerSecond());
                    assertTrue(animation.trackCount() <= bounds.maxTracksPerAnimation(),
                            () -> file.getFileName() + " declares " + animation.trackCount()
                                    + " tracks, past the shipped ceiling");

                    // Loading the same file a second time with the rig and the operator's rate must not
                    // turn it down: an error from the second half withdraws the animation, and the only
                    // one that can is a model assertion disagreeing with the rig's.
                    final PoseAnimationLoadResult checked = PoseAnimationLoader.load(file, settings,
                            new AnimationCheckContext(defaults.render().emissionHz(), rig,
                                    rig.animationOwnershipOr(defaults.render().animationOwnership())));
                    assertTrue(checked.isSuccess(), () -> file.getFileName()
                            + " loads on its own and is refused once its rig is read:"
                            + render(checked.diagnostics(PoseAnimationDiagnostic.Severity.ERROR)));
                }));
    }

    /**
     * The whole folder loads as one library, and the two readers the boss framework asked for answer from
     * it.
     *
     * <p>The end-to-end shape of this phase: a directory of files becomes the object that can say how long
     * {@code "slam"} is and whether it loops, which is what lets a boss profile's builder refuse a typo and
     * a looping attack clip at bind — before anything in this plugin can play one.
     */
    @Test
    @DisplayName("the shipped folder loads as a library that answers the boss framework's two questions")
    void theFolderLoadsAsALibrary() {
        final ConfigSnapshot defaults = AnimationFixtures.defaults();
        final PoseAnimationLoader.Directory loaded = PoseAnimationLoader.loadDirectory(
                AnimationFixtures.animationsDirectory(),
                AnimationFixtures.shippedSettings(),
                defaults.render().emissionHz(),
                shippedRigs(),
                defaults.render().animationOwnership());

        final PoseAnimationLibrary library = loaded.library();
        assertEquals(AnimationFixtures.shippedAnimations().size(), library.size(),
                () -> "every shipped file should have produced an animation:" + render(
                        loaded.diagnostics()));

        // The names are the files' own `name:` keys rather than their file names, which is the distinction
        // a consumer plays by.
        assertTrue(library.contains("slam"), "krampus_slam.yml declares `name: slam`");
        assertTrue(library.contains("ear_twitch"), "krampus_ear_twitch.yml declares `name: ear_twitch`");
        assertTrue(library.contains("SLAM"), "animation names are matched ignoring case");

        assertEquals(44, library.lengthTicks("slam"), "the slam's declared duration");
        assertEquals(90, library.lengthTicks("ear_twitch"),
                "the twitch's declared duration, which holds for 64 ticks past its last keyframe");
        assertEquals(PoseAnimation.UNKNOWN_LENGTH_TICKS, library.lengthTicks("slaam"),
                "a typo answers -1, which is what lets one call refuse a name that does not exist");

        assertFalse(library.isLooping("slam"), "an attack is a one-shot");
        assertTrue(library.isLooping("ear_twitch"), "an idle twitch loops");
        assertFalse(library.isLooping("slaam"), "a name nothing is loaded under does not loop");

        for (final String name : library.names()) {
            assertTrue(library.lengthTicks(name) >= 1,
                    () -> "a loaded animation lasts at least one tick, which is what makes -1 unambiguous:"
                            + " " + name);
        }
    }

    /** Every shipped rig, keyed by its own name lower-cased, which is how an animation names one. */
    private static @NotNull Map<String, Rig> shippedRigs() {
        final Path directory = AnimationFixtures.rigsDirectory();
        final Map<String, Rig> rigs = new HashMap<>();
        for (final Path file : AnimationFixtures.shippedAnimations()) {
            // Only the rigs the shipped animations actually name are loaded: loading all twelve would make
            // this suite fail for a defect in a rig that no animation is written against, which
            // ShippedRigsTest already owns.
            final PoseAnimationLoadResult read =
                    PoseAnimationLoader.loadFile(file, AnimationFixtures.shippedSettings());
            final PoseAnimation animation = read.animation().orElse(null);
            if (animation == null) {
                continue;
            }
            final String name = Rig.normalise(animation.rigName());
            if (rigs.containsKey(name) || !Files.isRegularFile(directory.resolve(name + ".yml"))) {
                continue;
            }
            rigs.put(name, AnimationFixtures.shippedRig(name));
        }
        return rigs;
    }

    private static @NotNull String render(@NotNull List<PoseAnimationDiagnostic> diagnostics) {
        final StringBuilder rendered = new StringBuilder();
        for (final PoseAnimationDiagnostic diagnostic : diagnostics) {
            rendered.append("\n  ").append(diagnostic.format());
        }
        return rendered.toString();
    }
}
