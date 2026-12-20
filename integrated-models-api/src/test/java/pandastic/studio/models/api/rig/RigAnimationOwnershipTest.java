package pandastic.studio.models.api.rig;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A rig may answer the animation-ownership question for itself, and saying nothing is a third answer.
 */
class RigAnimationOwnershipTest {

    private static Rig.Builder builder() {
        return Rig.builder("doll", "doll",
                new RigBounds(256), new ProfileBounds(0.05F, 10F, 4F, 4F, 2F, 1.7F, 45F));
    }

    @Test
    @DisplayName("a rig that says nothing is empty, NOT renderer — the two follow a reload differently")
    void silenceIsNotTheDefault() {
        final Rig silent = builder().root("body").build();

        assertAll(
                () -> assertEquals(Optional.empty(), silent.animationOwnership()),
                // The distinction is the whole point of the feature: an absent key follows render.yml
                // for ever, a declared one does not. Collapsing them would make a rig author's silence
                // into a decision.
                () -> assertSame(AnimationOwnership.COMPOSE,
                        silent.animationOwnershipOr(AnimationOwnership.COMPOSE)),
                () -> assertSame(AnimationOwnership.OVERRIDE,
                        silent.animationOwnershipOr(AnimationOwnership.OVERRIDE)));
    }

    @Test
    void aDeclaredPolicyWinsOverWhateverTheServerSays() {
        final Rig declared = builder()
                .animationOwnership(AnimationOwnership.COMPOSE)
                .root("body")
                .build();

        assertAll(
                () -> assertTrue(declared.animationOwnership().isPresent()),
                () -> assertSame(AnimationOwnership.COMPOSE, declared.animationOwnership().orElseThrow()),
                () -> assertSame(AnimationOwnership.COMPOSE,
                        declared.animationOwnershipOr(AnimationOwnership.RENDERER),
                        "the rig's own answer is not overridden by configuration"),
                () -> assertSame(AnimationOwnership.COMPOSE,
                        declared.animationOwnershipOr(AnimationOwnership.OVERRIDE)));
    }

    @Test
    void aDerivedModelOnlyRigDeclaresNothing() {
        // A rig nobody wrote cannot have an opinion about how somebody authored it.
        assertAll(
                () -> assertEquals(Optional.empty(), Rig.modelOnly("banner").animationOwnership()),
                () -> assertEquals(Optional.empty(),
                        Rig.modelOnly("banner", "pole").animationOwnership()));
    }

    @Test
    void everyPolicyRoundTripsThroughItsFileSpelling() {
        assertAll(() -> {
            for (final AnimationOwnership policy : AnimationOwnership.values()) {
                assertSame(policy, AnimationOwnership.parse(policy.key()));
                assertSame(policy, AnimationOwnership.parse(" " + policy.key().toUpperCase() + " "));
            }
        });
    }
}
