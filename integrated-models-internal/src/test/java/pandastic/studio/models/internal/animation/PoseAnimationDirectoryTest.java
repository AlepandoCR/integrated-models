package pandastic.studio.models.internal.animation;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pandastic.studio.models.api.animation.PoseAnimation;
import pandastic.studio.models.api.rig.AnimationOwnership;
import pandastic.studio.models.api.rig.Rig;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reading a whole folder: what one broken file costs, and what a name collision costs.
 *
 * <h2>The behaviour animations live in their own files for</h2>
 * <strong>An animation that fails to load is absent, and everything else still loads.</strong> That is
 * only possible because they are separate documents — the first of the three reasons
 * {@code docs/pose-animations.md} § 4.1 gives for not putting them inside the rig file, and the same
 * behaviour a rig among rigs already has. A format where one bad keyframe cost the folder would make an
 * agent authoring an attack able to break a boss that was working.
 */
class PoseAnimationDirectoryTest {

    @TempDir
    Path directory;

    private static final String ONE_TRACK = """
            rig: krampus
            tracks:
              head:
                rotate:
                  - { t: 0,  pitch: 0 }
                  - { t: 10, pitch: 9 }
            """;

    private void write(@NotNull String fileName, @NotNull String yaml) {
        try {
            Files.writeString(this.directory.resolve(fileName), yaml, StandardCharsets.UTF_8);
        } catch (final IOException unwritable) {
            throw new UncheckedIOException("Could not write " + fileName, unwritable);
        }
    }

    private @NotNull PoseAnimationLoader.Directory load(@NotNull Map<String, Rig> rigs) {
        return PoseAnimationLoader.loadDirectory(this.directory, AnimationFixtures.loose(), 10, rigs,
                AnimationOwnership.RENDERER);
    }

    @Test
    @DisplayName("one broken file is absent and every other file still loads")
    void oneBrokenFileIsAbsent() {
        write("good.yml", ONE_TRACK);
        write("broken.yml", "tracks:\n  head:\n    rotate:\n      - { t: 0, pitch: 0 }\n");
        write("alsogood.yml", "name: second\n" + ONE_TRACK);

        final PoseAnimationLoader.Directory loaded = load(Map.of());

        assertAll(
                () -> assertEquals(2, loaded.library().size(),
                        () -> "the two readable files should have loaded: " + render(
                                loaded.diagnostics())),
                () -> assertTrue(loaded.library().contains("good")),
                () -> assertTrue(loaded.library().contains("second")),
                () -> assertFalse(loaded.library().contains("broken")),
                // And the failure is reported rather than swallowed, naming the file.
                () -> assertTrue(render(loaded.diagnostics()).contains("broken.yml"),
                        () -> render(loaded.diagnostics()))
        );
    }

    @Test
    @DisplayName("a file is named by its own `name` key, not by its file name")
    void aFileIsNamedByItsOwnNameKey() {
        write("krampus_slam.yml", "name: slam\n" + ONE_TRACK);
        final PoseAnimationLibrary library = load(Map.of()).library();

        assertAll(
                () -> assertTrue(library.contains("slam"), "the name a consumer plays it by"),
                () -> assertFalse(library.contains("krampus_slam"),
                        "the file name is only the fallback for a file that declares none"),
                () -> assertEquals(10, library.lengthTicks("slam"))
        );
    }

    @Test
    @DisplayName("two files claiming one name are reported rather than silently last-one-wins")
    void twoFilesClaimingOneNameAreReported() {
        // A rename somebody forgot to finish. Without the notice a consumer playing that name would get
        // whichever the directory listing happened to reach second, which is not a property of the files.
        write("a.yml", "name: slam\n" + ONE_TRACK);
        write("b.yml", "name: slam\n" + ONE_TRACK);

        final PoseAnimationLoader.Directory loaded = load(Map.of());

        assertAll(
                () -> assertEquals(1, loaded.library().size()),
                () -> assertTrue(render(loaded.diagnostics()).contains("another file in this folder"),
                        () -> render(loaded.diagnostics()))
        );
    }

    @Test
    @DisplayName("an animation naming a rig nobody loaded still loads, with the rig checks skipped")
    void anAnimationNamingAnAbsentRigStillLoads() {
        // Animations are readable long before the renderer has its assets, and a server with a model pack
        // uninstalled would otherwise refuse every animation written against it.
        write("orphan.yml", ONE_TRACK);
        final PoseAnimationLoader.Directory loaded = load(Map.of());

        assertAll(
                () -> assertEquals(1, loaded.library().size()),
                () -> assertTrue(loaded.diagnostics().isEmpty(),
                        () -> "an absent rig is not a complaint: " + render(loaded.diagnostics()))
        );
    }

    @Test
    @DisplayName("a check error withdraws that animation and leaves the rest")
    void aCheckErrorWithdrawsThatAnimationOnly() {
        // The one later check that can change the outcome: a model assertion disagreeing with the rig's
        // means the file is about a different model, and nothing can tell which of the two names is wrong.
        write("wrong.yml", "model: moose\n" + ONE_TRACK);
        write("right.yml", "name: fine\nmodel: krampus\n" + ONE_TRACK);
        final Rig krampus = AnimationFixtures.shippedRig("krampus");

        final PoseAnimationLoader.Directory loaded = load(Map.of("krampus", krampus));

        assertAll(
                () -> assertEquals(1, loaded.library().size(),
                        () -> render(loaded.diagnostics())),
                () -> assertTrue(loaded.library().contains("fine")),
                () -> assertFalse(loaded.library().contains("wrong")),
                () -> assertTrue(render(loaded.diagnostics()).contains("drives 'krampus'"),
                        () -> render(loaded.diagnostics()))
        );
    }

    @Test
    @DisplayName("an empty folder is an empty library rather than a failure")
    void anEmptyFolderIsAnEmptyLibrary() {
        final PoseAnimationLoader.Directory loaded = load(Map.of());

        assertAll(
                () -> assertTrue(loaded.library().isEmpty()),
                () -> assertTrue(loaded.diagnostics().isEmpty()),
                () -> assertEquals(PoseAnimation.UNKNOWN_LENGTH_TICKS,
                        loaded.library().lengthTicks("anything"))
        );
    }

    @Test
    @DisplayName("a folder that is not there is reported, not thrown")
    void anAbsentFolderIsReported() {
        final PoseAnimationLoader.Directory loaded = PoseAnimationLoader.loadDirectory(
                this.directory.resolve("nope"), AnimationFixtures.loose(), 10, Map.of(),
                AnimationOwnership.RENDERER);

        assertAll(
                () -> assertTrue(loaded.library().isEmpty()),
                () -> assertEquals(1, loaded.diagnostics().size()),
                () -> assertTrue(loaded.diagnostics().getFirst().isError())
        );
    }

    @Test
    @DisplayName("the library is ordered and immutable, so a report of it reads the same on two servers")
    void theLibraryIsOrderedAndImmutable() {
        write("z.yml", "name: zebra\n" + ONE_TRACK);
        write("a.yml", "name: aardvark\n" + ONE_TRACK);
        write("m.yml", "name: moose\n" + ONE_TRACK);

        final PoseAnimationLibrary library = load(Map.of()).library();

        assertEquals(List.of("aardvark", "moose", "zebra"), List.copyOf(library.names()),
                "a HashMap's order depends on the hashes of whatever an operator named their files, which"
                        + " would make a diagnostic listing them differ between two servers with one folder");
    }

    private static @NotNull String render(@NotNull List<PoseAnimationDiagnostic> diagnostics) {
        final StringBuilder rendered = new StringBuilder();
        for (final PoseAnimationDiagnostic diagnostic : diagnostics) {
            rendered.append("\n  ").append(diagnostic.format());
        }
        return rendered.toString();
    }
}
