package pandastic.studio.models.internal.rig;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.rig.AnimationOwnership;
import pandastic.studio.models.internal.rig.RigDiagnostic.Severity;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A rig file may answer the animation-ownership question for its own bones, overriding
 * {@code render.yml}'s server-wide key.
 *
 * <p>The case this feature exists for cannot be expressed with one server-wide value: two model packs
 * authored by two riggers have two right answers, and whichever one an operator picks the other pack is
 * wrong. The tests below pin the three things that make the per-rig key a feature rather than a
 * duplicate — that silence stays representable, that a declaration wins, and that a typo is refused
 * rather than defaulted.
 */
class RigAnimationOwnershipFileTest {

    private static final String SOURCE = "rigs/shopkeeper.yml";

    private static RigLoadResult load(String ownershipLine) {
        return RigLoader.loadText(SOURCE, """
                name: shopkeeper
                model: shopkeeper_model
                """ + ownershipLine + """
                bones:
                  body: {}
                  head:
                    parent: body
                    animation-owned: true
                """, RigFixtures.SETTINGS);
    }

    @Test
    @DisplayName("a file that omits the key declares nothing, which is not the same as 'renderer'")
    void anAbsentKeyLeavesTheRigFollowingConfiguration() {
        final RigLoadResult result = load("");

        assertAll(
                () -> assertTrue(result.isSuccess()),
                () -> assertEquals(Optional.empty(), result.rigOrThrow().animationOwnership()),
                // The consequence a reader has to be able to predict: an absent key follows a reload of
                // render.yml, so the resolved answer is whatever the server currently says.
                () -> assertSame(AnimationOwnership.COMPOSE,
                        result.rigOrThrow().animationOwnershipOr(AnimationOwnership.COMPOSE)),
                () -> assertSame(AnimationOwnership.RENDERER,
                        result.rigOrThrow().animationOwnershipOr(AnimationOwnership.RENDERER)));
    }

    @Test
    void aDeclaredPolicyIsPinnedAgainstTheServerWideOne() {
        final RigLoadResult result = load("animation-ownership: compose\n");

        assertAll(
                () -> assertTrue(result.isSuccess()),
                () -> assertSame(AnimationOwnership.COMPOSE,
                        result.rigOrThrow().animationOwnership().orElseThrow()),
                () -> assertSame(AnimationOwnership.COMPOSE,
                        result.rigOrThrow().animationOwnershipOr(AnimationOwnership.OVERRIDE),
                        "a rig that named a policy does not follow render.yml"));
    }

    @Test
    void theKeyIsReadThroughTheFormatsOwnCanonicalisation() {
        // Every key in this format is case- and separator-insensitive, and this one is no exception: a
        // file that shouts or uses an underscore means what it says.
        assertAll(
                () -> assertSame(AnimationOwnership.OVERRIDE,
                        load("animation_ownership: OVERRIDE\n").rigOrThrow()
                                .animationOwnership().orElseThrow()),
                () -> assertSame(AnimationOwnership.RENDERER,
                        load("animationOwnership: Renderer\n").rigOrThrow()
                                .animationOwnership().orElseThrow()));
    }

    @Test
    @DisplayName("an unknown spelling is an error rather than a fallback, like 'kind'")
    void aTypoIsRefusedAndNamesTheOptions() {
        // Falling back would load a file that means something other than what it says, and the shape of
        // that mistake is a model that still flickers after the operator changed the key.
        final RigLoadResult result = load("animation-ownership: render\n");

        assertAll(
                () -> assertFalse(result.isSuccess()),
                () -> assertTrue(
                        result.diagnostics(Severity.ERROR).stream().anyMatch(diagnostic -> {
                            final String message = diagnostic.format();
                            return message.contains("animation-ownership")
                                    && message.contains("renderer")
                                    && message.contains("render.yml");
                        }),
                        () -> "the error must name the key, the legal values and where the fallback"
                                + " lives: " + result.diagnostics()));
    }

    @Test
    void anEmptyValueIsSilenceRatherThanAnError() {
        // `animation-ownership:` alone on a line is a real edit and reads as a key with no value. It
        // means the same as not writing the key: the operator has said nothing yet.
        final RigLoadResult result = load("animation-ownership:\n");

        assertAll(
                () -> assertTrue(result.isSuccess(), () -> "diagnostics: " + result.diagnostics()),
                () -> assertEquals(Optional.empty(), result.rigOrThrow().animationOwnership()));
    }
}
