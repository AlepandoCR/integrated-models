package pandastic.studio.models.internal.binding;

import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pandastic.studio.models.api.locomotion.AuthoredGait;
import pandastic.studio.models.api.locomotion.GaitRole;
import pandastic.studio.models.api.locomotion.LocomotionBinding;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.internal.config.ConfigService;
import pandastic.studio.models.internal.render.ModelBone;
import pandastic.studio.models.internal.render.ModelSkeleton;
import pandastic.studio.models.internal.sim.LocomotionStage;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Which bones a gait ends up driving, and where that answer came from.
 *
 * <h2>Why this suite needs a skeleton seam</h2>
 * The segment measurement reads the live model's rest geometry, which production takes from the
 * renderer's process-wide registry — a registry that does not exist off a server. So the source takes a
 * {@link DerivedLocomotionStageSource.SkeletonSource}, and these cases hand it a model built out of
 * plain {@link ModelBone} records. Without that, the only part of this class with arithmetic in it
 * would be unreachable from any test.
 *
 * <h2>What is actually being defended</h2>
 * The precedence rule, in all four of its cases. Every one of them fails <em>silently</em> if it is got
 * wrong: a rig that is quietly handed to the name convention after stating its own roles binds bones
 * nobody asked it to, and a rig whose {@code enabled: false} is ignored walks with limbs its own clips
 * are already posing. Neither throws, and neither is visible in a log.
 */
class DerivedLocomotionStageSourceTest {

    private static final float EPSILON = 1.0E-5F;

    /** The model id every rig here points at. */
    private static final String MODEL = "doll_model";

    @TempDir
    Path directory;

    private static ModelBone bone(String name, int parent, float y) {
        // Rotation and scale are irrelevant here: a segment length is a distance between two pivots.
        return new ModelBone(name, parent, new Vector3f(0F, y, 0F), new Quaternionf(), new Vector3f(1F));
    }

    /**
     * A biped whose right leg is 0.8 blocks of thigh and 0.5 of shin, both inside the stock range.
     *
     * <p>Deliberately unequal, so that a measurement reaching the wrong pair of bones is visible rather
     * than merely plausible.
     */
    private static ModelSkeleton skeleton() {
        return ModelSkeleton.of(MODEL, List.of(
                bone("body", ModelBone.NO_PARENT, 2F),
                bone("head", 0, 2.5F),
                bone("left_leg", 0, 1.3F),
                bone("left_leg_joint", 2, 0.5F),
                bone("left_foot", 3, 0F),
                bone("right_leg", 0, 1.3F),
                bone("right_leg_joint", 5, 0.5F),
                bone("right_foot", 6, 0F)));
    }

    private DerivedLocomotionStageSource source() {
        return new DerivedLocomotionStageSource(
                ConfigService.inDirectory(this.directory.toFile()),
                modelId -> MODEL.equals(modelId) ? Optional.of(skeleton()) : Optional.empty());
    }

    /** A rig over the whole skeleton, with whatever gait the case is about. */
    private Rig rig(AuthoredGait gait) {
        final ConfigService configs = ConfigService.inDirectory(this.directory.toFile());
        return Rig.builder("doll", MODEL, configs.rigBounds(), configs.profileBounds())
                .gait(gait)
                .root("body")
                .bone("head", "body", null)
                .bone("left_leg", "body", null)
                .bone("left_leg_joint", "left_leg", null)
                .bone("left_foot", "left_leg_joint", null)
                .bone("right_leg", "body", null)
                .bone("right_leg_joint", "right_leg", null)
                .bone("right_foot", "right_leg_joint", null)
                .build();
    }

    private static int boneOf(LocomotionStage stage, GaitRole role) {
        return stage.binding().boneOf(role);
    }

    // ------------------------------------------------------------------------------------------
    // 1. A rig that says nothing behaves exactly as it did before the section existed
    // ------------------------------------------------------------------------------------------

    @Test
    void derivesTheWholeTableFromTheConventionalNamesWhenTheRigSaysNothing() {
        final LocomotionStage stage = source().stageFor(rig(AuthoredGait.UNSTATED));

        assertNotNull(stage);
        final LocomotionBinding binding = stage.binding();
        assertAll(
                () -> assertEquals(0, binding.boneOf(GaitRole.TORSO)),
                () -> assertEquals(1, binding.boneOf(GaitRole.HEAD)),
                () -> assertEquals(2, binding.boneOf(GaitRole.LEFT_THIGH)),
                () -> assertEquals(3, binding.boneOf(GaitRole.LEFT_SHIN)),
                () -> assertEquals(4, binding.boneOf(GaitRole.LEFT_FOOT)),
                () -> assertEquals(5, binding.boneOf(GaitRole.RIGHT_THIGH)),
                // Measured off the model, hip to knee and knee to ankle.
                () -> assertEquals(0.8F, binding.thighLength(), EPSILON),
                () -> assertEquals(0.5F, binding.shinLength(), EPSILON),
                // Neither facing nor knee bend is stated, so both are the identity they always were.
                () -> assertEquals(0F, binding.facingDegrees(), EPSILON),
                () -> assertEquals(1F, binding.kneeBendSign(), EPSILON));
    }

    @Test
    void refusesToGuessForARigWithNoBoneTheConventionRecognises() {
        final ConfigService configs = ConfigService.inDirectory(this.directory.toFile());
        final Rig banner = Rig.builder("banner", MODEL, configs.rigBounds(), configs.profileBounds())
                .root("pole")
                .build();

        // A decoration has no gait, and that is a normal answer rather than a failure.
        assertNull(source().stageFor(banner));
    }

    // ------------------------------------------------------------------------------------------
    // 2. enabled: false means no gait, and NOT "fall back to the convention"
    // ------------------------------------------------------------------------------------------

    @Test
    void aDisabledGaitIsNotHandedBackToTheConvention() {
        // The bug this rule exists to prevent: the rig's bones are spelled exactly the way the
        // convention looks for, so anything short of refusing outright would drive all eight of them.
        final Rig rig = rig(AuthoredGait.builder().enabled(false).build());

        assertNull(source().stageFor(rig));
    }

    @Test
    void aDisabledGaitThatStillStatesRolesIsStillRefused() {
        final Rig rig = rig(AuthoredGait.builder()
                .enabled(false)
                .bone(GaitRole.TORSO, "body")
                .build());

        assertNull(source().stageFor(rig));
    }

    // ------------------------------------------------------------------------------------------
    // 3. A stated role table replaces the convention's, whole
    // ------------------------------------------------------------------------------------------

    @Test
    void aStatedRoleTableIsNotMergedWithTheConventionsOne() {
        // The precedence that matters most, because the merge is the plausible-looking alternative:
        // this rig's bones all match the convention, so a per-role merge would fill in a head, two
        // arms-as-forelegs and two shins the file deliberately left out.
        final LocomotionStage stage = source().stageFor(rig(AuthoredGait.builder()
                .bone(GaitRole.TORSO, "body")
                .bone(GaitRole.LEFT_THIGH, "left_leg")
                .bone(GaitRole.RIGHT_THIGH, "right_leg")
                .build()));

        assertNotNull(stage);
        assertAll(
                () -> assertEquals(3, stage.binding().boundRoleCount()),
                () -> assertEquals(0, boneOf(stage, GaitRole.TORSO)),
                () -> assertEquals(LocomotionBinding.UNBOUND, boneOf(stage, GaitRole.HEAD)),
                () -> assertEquals(LocomotionBinding.UNBOUND, boneOf(stage, GaitRole.LEFT_SHIN)),
                () -> assertEquals(LocomotionBinding.UNBOUND, boneOf(stage, GaitRole.LEFT_FOOT)),
                () -> assertFalse(stage.binding().isKneed(GaitRole.LEFT_THIGH),
                        "a one-piece leg, because the file stated no shin"));
    }

    @Test
    void aStatedTableMayPointARoleAtAnotherBoneEntirely() {
        // What the convention cannot express at all: the torso role on a bone the convention would
        // have called a head, which is the shape of every rig whose rigger named things their own way.
        final LocomotionStage stage = source().stageFor(rig(AuthoredGait.builder()
                .bone(GaitRole.TORSO, "head")
                .build()));

        assertNotNull(stage);
        assertAll(
                () -> assertEquals(1, boneOf(stage, GaitRole.TORSO)),
                () -> assertEquals(1, stage.binding().boundRoleCount()));
    }

    @Test
    void measuresTheSegmentsBetweenTheStatedBonesRatherThanTheGuessedOnes() {
        final LocomotionStage stage = source().stageFor(rig(AuthoredGait.builder()
                .bone(GaitRole.RIGHT_THIGH, "right_leg")
                .bone(GaitRole.RIGHT_SHIN, "right_leg_joint")
                .bone(GaitRole.RIGHT_FOOT, "right_foot")
                .build()));

        assertNotNull(stage);
        assertAll(
                () -> assertTrue(stage.binding().isKneed(GaitRole.RIGHT_THIGH)),
                () -> assertEquals(0.8F, stage.binding().thighLength(), EPSILON),
                () -> assertEquals(0.5F, stage.binding().shinLength(), EPSILON));
    }

    // ------------------------------------------------------------------------------------------
    // 4. The scalars override on their own, whoever owns the role table
    // ------------------------------------------------------------------------------------------

    @Test
    void appliesTheStatedScalarsOverATableTheConventionDerived() {
        final LocomotionStage stage = source().stageFor(rig(AuthoredGait.builder()
                .facing(180F)
                .kneeBendSign(-1F)
                .quadruped(false)
                .build()));

        assertNotNull(stage);
        assertAll(
                // The role table is still the convention's: a scalar cannot collide with anything, so
                // there is nothing to make all-or-nothing about it.
                () -> assertEquals(0, boneOf(stage, GaitRole.TORSO)),
                () -> assertEquals(1, boneOf(stage, GaitRole.HEAD)),
                () -> assertEquals(180F, stage.binding().facingDegrees(), EPSILON),
                () -> assertEquals(-1F, stage.binding().kneeBendSign(), EPSILON),
                () -> assertEquals(1F, stage.binding().elbowBendSign(), EPSILON),
                () -> assertFalse(stage.binding().isQuadruped()));
    }

    @Test
    void aStatedQuadrupedFlagOverridesTheNameConventionsGuess() {
        // The guess this corrects, and the reason the key exists: a rig carrying both `left_leg` and
        // `right_leg` is read as the front half of a quadruped, which is exactly what a biped built
        // out of those two names looks like from outside.
        assertAll(
                () -> assertTrue(source().stageFor(rig(AuthoredGait.UNSTATED)).binding().isQuadruped(),
                        "the convention's guess, which is what makes the override necessary"),
                () -> assertFalse(source()
                        .stageFor(rig(AuthoredGait.builder().quadruped(false).build()))
                        .binding().isQuadruped()),
                () -> assertTrue(source()
                        .stageFor(rig(AuthoredGait.builder().quadruped(true).build()))
                        .binding().isQuadruped()));
    }

    // ------------------------------------------------------------------------------------------
    // 5. Stated segment lengths beat the measurement, and a wrong pair is loud
    // ------------------------------------------------------------------------------------------

    @Test
    void statedSegmentLengthsWinOverTheMeasurement() {
        // The model says 0.8 and 0.5. The file says otherwise, and the file is the rigger's statement
        // about the asset they built.
        final LocomotionStage stage = source().stageFor(rig(AuthoredGait.builder()
                .bone(GaitRole.LEFT_THIGH, "left_leg")
                .bone(GaitRole.LEFT_SHIN, "left_leg_joint")
                .segments(1.25F, 0.75F)
                .build()));

        assertNotNull(stage);
        assertAll(
                () -> assertEquals(1.25F, stage.binding().thighLength(), EPSILON),
                () -> assertEquals(0.75F, stage.binding().shinLength(), EPSILON),
                () -> assertEquals(2F, stage.binding().legReach(), EPSILON));
    }

    @Test
    void refusesAStatedPairOutsideTheOperatorsRangeRatherThanMeasuringInstead() {
        // The decision this defends: a measurement is nobody's typo and degrades quietly, but a stated
        // length that this server cannot accept is a content error, and LocomotionStageSource documents
        // bind time as where one surfaces. Silently measuring instead would leave a file whose numbers
        // nothing reads and nothing mentions.
        final Rig rig = rig(AuthoredGait.builder()
                .bone(GaitRole.LEFT_THIGH, "left_leg")
                .bone(GaitRole.LEFT_SHIN, "left_leg_joint")
                .segments(900F, 900F)
                .build());

        final DerivedLocomotionStageSource source = source();
        final IllegalArgumentException thrown =
                assertThrows(IllegalArgumentException.class, () -> source.stageFor(rig));
        assertTrue(thrown.getMessage().contains("thighLength"), thrown::getMessage);
    }

    @Test
    void dropsAKneeTheModelGivesNoUsableLengthsFor() {
        // The convention's quiet degradation, kept exactly as it was: a leg whose two pivots sit on
        // top of each other measures nothing, so the leg swings as one piece instead of being solved.
        final DerivedLocomotionStageSource flat = new DerivedLocomotionStageSource(
                ConfigService.inDirectory(this.directory.toFile()),
                modelId -> Optional.of(ModelSkeleton.of(MODEL, List.of(
                        bone("body", ModelBone.NO_PARENT, 0F),
                        bone("left_leg", 0, 0F),
                        bone("left_leg_joint", 1, 0F),
                        bone("right_leg", 0, 0F),
                        bone("right_leg_joint", 3, 0F)))));

        final ConfigService configs = ConfigService.inDirectory(this.directory.toFile());
        final Rig rig = Rig.builder("doll", MODEL, configs.rigBounds(), configs.profileBounds())
                .root("body")
                .bone("left_leg", "body", null)
                .bone("left_leg_joint", "left_leg", null)
                .bone("right_leg", "body", null)
                .bone("right_leg_joint", "right_leg", null)
                .build();

        final LocomotionStage stage = flat.stageFor(rig);
        assertNotNull(stage);
        assertAll(
                () -> assertEquals(1, boneOf(stage, GaitRole.LEFT_THIGH)),
                () -> assertEquals(LocomotionBinding.UNBOUND, boneOf(stage, GaitRole.LEFT_SHIN)),
                () -> assertFalse(stage.binding().isKneed(GaitRole.LEFT_THIGH)));
    }

    @Test
    void returnsNothingForAModelTheRendererDoesNotHave() {
        final ConfigService configs = ConfigService.inDirectory(this.directory.toFile());
        final Rig rig = Rig.builder("doll", "absent_model",
                        configs.rigBounds(), configs.profileBounds())
                .root("body")
                .build();

        assertNull(source().stageFor(rig));
    }
}
