package pandastic.studio.models.api.model;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.animation.PoseAnimation;
import pandastic.studio.models.api.rig.Rig;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The two pose-animation readers the bossfight framework asked for, on a kind that cannot answer them.
 *
 * <h2>What is being pinned, and why it is a {@code default} rather than an override of nothing</h2>
 * The discriminator this project uses is whether the operation can be <em>expressed</em>. An
 * {@link EntityModel} assembled out of components has no rig, no {@code Pose} and no simulation, so it
 * genuinely cannot carry a pose animation — the {@code Vehicle.setRotation} shape, not the
 * {@code Vehicle.relocate} shape, where a silent {@code false} would hide a missing override.
 *
 * <h2>The property the boss layer actually depends on</h2>
 * <strong>One call answers two questions and they cannot disagree.</strong> A loaded animation is
 * validated to last at least one tick, so {@link PoseAnimation#UNKNOWN_LENGTH_TICKS} cannot collide with
 * an answer about one that exists — which is what lets a profile builder refuse a typo at bind instead of
 * discovering it as a boss that silently never animates. The sentinel being strictly below every legal
 * answer is the whole mechanism, so it is asserted rather than assumed.
 *
 * <p>The model below implements only the four methods {@link Model} leaves abstract, so it is exactly what
 * a kind that has adopted none of the vocabulary looks like. If a future change makes either reader
 * abstract, this stops compiling — which is the point.
 */
class PoseAnimationReaderDefaultsTest {

    /** A model that is nothing but an identity: every defaulted operation is still a default. */
    private static final class BareModel implements Model {

        private final @NotNull Rig rig = Rig.modelOnly("krampus");

        @Override
        public @NotNull UUID getUniqueIdentifier() {
            return new UUID(3L, 4L);
        }

        @Override
        public @NotNull Rig getRig() {
            return this.rig;
        }

        @Override
        public boolean isSpawned() {
            return true;
        }

        @Override
        public void despawn() {
        }
    }

    private final Model model = new BareModel();

    @Test
    @DisplayName("a kind with no pose pipeline answers 'unknown' rather than throwing")
    void aKindWithNoPosePipelineAnswersUnknown() {
        assertAll(
                () -> assertEquals(PoseAnimation.UNKNOWN_LENGTH_TICKS,
                        this.model.poseAnimationLengthTicks("slam")),
                () -> assertEquals(PoseAnimation.UNKNOWN_LENGTH_TICKS,
                        this.model.poseAnimationLengthTicks("")),
                () -> assertFalse(this.model.isPoseAnimationLooping("slam")),
                () -> assertFalse(this.model.isPoseAnimationLooping(""))
        );
    }

    @Test
    @DisplayName("the unknown sentinel is outside every legal answer, which is what fuses the two questions")
    void theSentinelIsOutsideEveryLegalAnswer() {
        assertTrue(PoseAnimation.UNKNOWN_LENGTH_TICKS < 1,
                "a loaded animation lasts at least one tick, so the sentinel has to be below one for the"
                        + " length reader to double as an existence check");
        assertEquals(-1, PoseAnimation.UNKNOWN_LENGTH_TICKS,
                "and the value is part of the published contract: the bossfight design's AnimationCue"
                        + " declares the same -1 for the same reason");
    }

    @Test
    @DisplayName("the pose vocabulary is distinct from the renderer's clip vocabulary")
    void theTwoVocabulariesAreDistinct() {
        // Collapsing them would make one method decide whether "slam" names a .bbmodel clip or an
        // animations/*.yml file, on a model that may have both - the two-writer defect one layer up. The
        // clip side has its own defaults and they stay independent of these two.
        assertAll(
                () -> assertFalse(this.model.playAnimation("slam")),
                () -> assertFalse(this.model.playAnimationOnce("slam")),
                () -> assertTrue(this.model.getAnimationNames().isEmpty()),
                () -> assertEquals(PoseAnimation.UNKNOWN_LENGTH_TICKS,
                        this.model.poseAnimationLengthTicks("slam"))
        );
    }
}
