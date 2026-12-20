package pandastic.studio.models.internal.animation;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import pandastic.studio.models.api.animation.PoseAnimation;
import pandastic.studio.models.api.rig.AnimationOwnership;
import pandastic.studio.models.api.rig.Rig;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The exit criterion of this phase, as a test: <strong>the Java loader and
 * {@code tools/pose-animation} agree, keyframe for keyframe, on both shipped examples.</strong>
 *
 * <h2>Why this is a fixture comparison rather than a test that runs the tool</h2>
 * {@code docs/pose-animations.md} § 12 states the criterion and § 4 states why the tool exists: it is the
 * specification's <em>executable half</em>, and where the two disagree one of them is a defect. That is
 * only a real statement if somebody can run it, so the tool's own canonical dump of each example is
 * committed under {@code src/test/resources/animation-agreement/} and this suite asserts that the loader
 * reproduces it byte for byte from the same YAML.
 *
 * <p>Shelling out to Node instead was considered and declined. It would make the whole suite depend on a
 * toolchain the build does not otherwise need, it would skip silently on a machine without it — which is
 * the failure mode {@code ShippedRigsTest} exists to refuse — and it would turn a disagreement into an
 * environment problem rather than into a diff. The cost is that the fixture has to be regenerated when the
 * format changes, which is <em>correct</em>: a format change that was not reviewed against the tool is
 * exactly what this is here to catch.
 *
 * <p>Regenerate with, from the repository root:
 * <pre>
 * node tools/pose-animation/visualise.js animations/krampus_ear_twitch.yml --dump \
 *     &gt; integrated-models-internal/src/test/resources/animation-agreement/krampus_ear_twitch.dump
 * node tools/pose-animation/visualise.js animations/krampus_slam.yml --dump \
 *     &gt; integrated-models-internal/src/test/resources/animation-agreement/krampus_slam.dump
 * </pre>
 *
 * <h2>What the dump covers, and what it deliberately does not</h2>
 * It carries every value <em>read from the file</em>: the identity, the whole playback block, every track
 * with its blend mode, every channel in canonical order, and every keyframe with its tick, its easing and
 * its value to six decimals. It does not carry evaluated samples, blend weights or diagnostic prose —
 * those are where two implementations are allowed to differ in wording, and a sample would have to survive
 * two arithmetics to compare equal. The diagnostics are nonetheless checked, by locus rather than by text,
 * in {@link #theDiagnosticsAgreeWithTheToolsOwnReport()}.
 */
class PoseAnimationToolAgreementTest {

    /** Where the tool's committed dumps live, relative to the test classpath root. */
    private static final String FIXTURES = "/animation-agreement/";

    private static final String DUMP_EXTENSION = ".dump";

    /**
     * One dynamic test per shipped example, so a disagreement names the file.
     *
     * @return a test per {@code .yml} under {@code animations/}
     */
    @TestFactory
    @DisplayName("every shipped animation reads exactly as the visualiser reads it")
    Stream<DynamicTest> everyShippedAnimationMatchesTheToolsDump() {
        final AnimationLoadSettings settings = AnimationFixtures.shippedSettings();
        return AnimationFixtures.shippedAnimations().stream().map(file -> DynamicTest.dynamicTest(
                file.getFileName().toString(),
                () -> {
                    final PoseAnimationLoadResult result =
                            PoseAnimationLoader.loadFile(file, settings);
                    assertTrue(result.isSuccess(), () -> file.getFileName() + " did not load: "
                            + render(result.diagnostics()));
                    final String expected = fixture(file);
                    assertEquals(expected, PoseAnimationDump.of(result.animationOrThrow()),
                            () -> file.getFileName() + " reads differently from "
                                    + "tools/pose-animation; one of the two is wrong. See this suite's "
                                    + "javadoc for how to regenerate the fixture once you know which.");
                }));
    }

    /**
     * The fixtures are not stale: every committed dump belongs to an animation that still ships.
     *
     * <p>Without this, deleting {@code animations/krampus_slam.yml} would leave its dump behind and the
     * factory above would simply stop asserting anything about it — a suite that quietly covers less than
     * it did, which is the same vacuous pass {@code shippedAnimations()} guards the other direction of.
     */
    @Test
    @DisplayName("every committed dump belongs to an animation that still ships")
    void noFixtureOutlivesItsAnimation() {
        final List<String> shipped = new ArrayList<>();
        for (final Path file : AnimationFixtures.shippedAnimations()) {
            shipped.add(baseName(file));
        }
        for (final String base : shipped) {
            assertNotNull(PoseAnimationToolAgreementTest.class
                            .getResourceAsStream(FIXTURES + base + DUMP_EXTENSION),
                    () -> "animations/" + base + ".yml ships with no committed dump under "
                            + FIXTURES + "; run the tool and commit it, or this file is untested");
        }
    }

    /**
     * The rig-dependent and rate-dependent diagnostics agree with what the tool reports.
     *
     * <h2>Asserted by locus and severity, never by prose</h2>
     * The two implementations write their messages for two audiences — a console log and a terminal report
     * — so pinning the text would make every wording improvement a test failure and would say nothing about
     * whether the two <em>found the same things</em>. What is pinned is the thing that would actually
     * diverge: which track, at which severity, and how many.
     *
     * <p>The expected sets are the tool's own output at the shipped emission rate of 10 Hz, from
     * {@code node tools/pose-animation/visualise.js animations/<file> --check}: the twitch reports nothing
     * at all, and the slam reports exactly two warnings, on {@code body} and {@code head}, both of which
     * {@code docs/pose-animations.md} § 4.9 records as expected and acted on — an {@code add} rotation on a
     * bone the gait drives is what a lean into a swing is supposed to be.
     */
    @Test
    @DisplayName("the diagnostics agree with the visualiser's own report, by locus")
    void theDiagnosticsAgreeWithTheToolsOwnReport() {
        final Rig krampus = AnimationFixtures.shippedRig("krampus");
        final AnimationLoadSettings settings = AnimationFixtures.shippedSettings();
        // 10 Hz is render.yml's shipped emissionHz, which is also the tool's own default.
        final AnimationCheckContext context = new AnimationCheckContext(10, krampus,
                krampus.animationOwnershipOr(AnimationOwnership.RENDERER));

        assertEquals(List.of(), loci("krampus_ear_twitch.yml", settings, context),
                "the twitch is the clean case and the tool reports nothing on it");
        assertEquals(List.of("WARNING track 'body'", "WARNING track 'head'"),
                loci("krampus_slam.yml", settings, context),
                "the slam's two expected warnings are the add-on-a-gait-bone pair the specification names");
    }

    /** Every diagnostic of one shipped file as "SEVERITY where", in the order it was produced. */
    private static @NotNull List<String> loci(
            @NotNull String fileName,
            @NotNull AnimationLoadSettings settings,
            @NotNull AnimationCheckContext context
    ) {
        final Path file = AnimationFixtures.animationsDirectory().resolve(fileName);
        final PoseAnimationLoadResult result =
                PoseAnimationLoader.load(file, settings, context);
        assertTrue(result.isSuccess(),
                () -> fileName + " did not load: " + render(result.diagnostics()));
        final PoseAnimation animation = result.animationOrThrow();
        assertTrue(animation.durationTicks() >= 1, "a loaded animation lasts at least one tick");
        final List<String> loci = new ArrayList<>();
        for (final PoseAnimationDiagnostic diagnostic : result.diagnostics()) {
            loci.add(diagnostic.severity() + " "
                    + (diagnostic.where() == null ? "the file" : diagnostic.where()));
        }
        return loci;
    }

    /** The committed dump for one animation file. */
    private static @NotNull String fixture(@NotNull Path animation) {
        final String resource = FIXTURES + baseName(animation) + DUMP_EXTENSION;
        try (InputStream stream =
                     PoseAnimationToolAgreementTest.class.getResourceAsStream(resource)) {
            assertNotNull(stream, () -> "no committed dump at " + resource
                    + "; see this suite's javadoc for how to produce one");
            // Line endings are normalised on read rather than trusted: the repository carries no
            // .gitattributes, so a checkout on Windows may well hand this back with CRLF, and a test that
            // failed for that would be reporting a disagreement that does not exist.
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (final IOException unreadable) {
            throw new UncheckedIOException("Could not read " + resource, unreadable);
        }
    }

    private static @NotNull String baseName(@NotNull Path file) {
        final String name = file.getFileName().toString();
        final int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static @NotNull String render(@NotNull List<PoseAnimationDiagnostic> diagnostics) {
        final StringBuilder rendered = new StringBuilder();
        for (final PoseAnimationDiagnostic diagnostic : diagnostics) {
            rendered.append("\n  ").append(diagnostic.format());
        }
        return rendered.toString();
    }
}
