package pandastic.studio.models.internal.render;

import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.pose.Pose;
import pandastic.studio.models.api.rig.Rig;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Where a consumer's held bone rotation ends up in the finished transform, beside the three writers that
 * were already there: the authored bind pose, the model's own running clip, and the whole-model roll.
 *
 * <h2>Why there is nothing new in the render layer to test</h2>
 * That is the result being pinned. A hold travels in the {@link Pose}, so it reaches the renderer through
 * the arithmetic that was already here — {@code D[parent] · rest · animation · delta}, with the roll
 * pre-multiplied onto the finished absolute transform. Nothing in this package had to learn about holds,
 * which is what makes the byte-identical guarantee for an unheld bone a property of the design rather
 * than of a skipped branch.
 *
 * <p>So these tests assert the composition from the outside: that a held angle, a clip delta and a roll
 * all three survive together, that none of them replaces another, and that a bone nobody holds comes out
 * bit for bit as it would with no hold anywhere on the model.
 */
class HeldBoneCompositionTest {

    private static final float TOLERANCE = 1.0E-5F;

    private static final int BODY = 0;
    private static final int YOKE = 1;
    private static final int SKI = 2;

    /** The commanded angle, in radians: a yoke turned twelve degrees. */
    private static final float HELD_YAW = (float) Math.toRadians(12D);

    /** A clip keyframing the same bone, in its own frame. */
    private static final float CLIP_PITCH = 0.21F;
    private static final float CLIP_ROLL = -0.07F;

    /** Secondary motion on the bone nobody is holding. */
    private static final float SKI_PITCH = 0.05F;

    private static ModelBone bone(String name, int parent, Vector3f position, Quaternionf rotation) {
        return new ModelBone(name, parent, position, rotation, new Vector3f(1F));
    }

    /** A sled's worth of geometry: a chassis, a yoke standing off it, and one ski. */
    private static List<ModelBone> sledModel() {
        return List.of(
                bone("body", ModelBone.NO_PARENT, new Vector3f(0F, 1F, 0F), new Quaternionf()),
                bone("yoke", 0, new Vector3f(0F, 2F, -1.6F), new Quaternionf().rotateX(0.2F)),
                bone("ski", 0, new Vector3f(-0.5F, 0.4F, -1F), new Quaternionf().rotateZ(0.1F)));
    }

    /** {@code yoke} is animation-owned, so a clip may be composed onto it; {@code ski} is not. */
    private static Rig sledRig() {
        return RenderFixtures.rig("sled", "sled")
                .root("body")
                .bone("yoke", "body", null, true)
                .bone("ski", "body", null)
                .build();
    }

    private static RigBindPose bindPose() {
        return RigBindPose.of(sledRig(), sledModel(), 1F, RenderFixtures.SETTINGS);
    }

    private static AnimatedRotations runningClip() {
        final AnimatedRotations animated = AnimatedRotations.of(sledRig());
        animated.set(YOKE, CLIP_PITCH, 0F, CLIP_ROLL);
        return animated;
    }

    /** A pose with the ski's physics in it, and the yoke held if {@code held}. */
    private static Pose pose(boolean held) {
        final Pose pose = new Pose(3);
        pose.set(SKI, SKI_PITCH, 0F, 0F);
        if (held) {
            pose.add(YOKE, 0F, HELD_YAW, 0F);
        }
        return pose;
    }

    private static Quaternionf rotationOf(RigBindPose bindPose, int bone) {
        return bindPose.rotation(bone, new Quaternionf());
    }

    @Test
    void aHeldAngleReachesTheBoneThroughTheSameCompositionTheClipDoes() {
        final RigBindPose bindPose = bindPose();
        bindPose.compose(pose(true), runningClip());

        // rest · animation · delta, with the body's deviation the identity above a rig root. Written out
        // rather than taken from the implementation, so this says what the transform should be rather
        // than what it is.
        final Quaternionf expected = new Quaternionf().rotateX(0.2F)
                .mul(PoseQuaternions.fromEuler(CLIP_PITCH, 0F, CLIP_ROLL, new Quaternionf()))
                .mul(PoseQuaternions.fromEuler(0F, HELD_YAW, 0F, new Quaternionf()));

        final Quaternionf actual = rotationOf(bindPose, YOKE);
        assertTrue(actual.equals(expected, TOLERANCE), "expected " + expected + " got " + actual);
    }

    @Test
    void theHoldAndTheClipBothSurviveRatherThanOneReplacingTheOther() {
        final RigBindPose withBoth = bindPose();
        withBoth.compose(pose(true), runningClip());
        final Quaternionf both = rotationOf(withBoth, YOKE);

        final RigBindPose clipOnly = bindPose();
        clipOnly.compose(pose(false), runningClip());

        final RigBindPose holdOnly = bindPose();
        holdOnly.compose(pose(true), AnimatedRotations.of(sledRig()));

        assertAll(
                () -> assertFalse(both.equals(rotationOf(clipOnly, YOKE), TOLERANCE),
                        "the commanded angle has to reach the bone: the clip did not win"),
                () -> assertFalse(both.equals(rotationOf(holdOnly, YOKE), TOLERANCE),
                        "and the clip has to survive it: the hold composes rather than replacing"));
    }

    @Test
    void aHeldBoneIsRolledWithTheRestOfTheModel() {
        final RigBindPose bindPose = bindPose();
        bindPose.compose(pose(true), runningClip());

        final Quaternionf unrolled = rotationOf(bindPose, YOKE);
        final Vector3f unrolledPosition = bindPose.position(YOKE, new Vector3f());

        final BodyRoll roll = BodyRoll.ofDegrees(15F);
        final Quaternionf rolled = rotationOf(bindPose, YOKE);
        final Vector3f rolledPosition = bindPose.position(YOKE, new Vector3f());
        roll.apply(rolledPosition, rolled);

        // The roll enters as a left factor on the finished absolute transform, so it rolls the composed
        // bind pose, clip and hold together — a banking sled carries its turned yoke with it.
        final Quaternionf expected = roll.rotation(new Quaternionf()).mul(unrolled);
        assertAll(
                () -> assertTrue(rolled.equals(expected, TOLERANCE), "got " + rolled),
                () -> assertTrue(rolledPosition.equals(unrolledPosition.rotate(
                        roll.rotation(new Quaternionf())), TOLERANCE)));
    }

    @Test
    void aLevelRollLeavesAHeldBoneExactlyWhereTheCompositionPutIt() {
        final RigBindPose bindPose = bindPose();
        bindPose.compose(pose(true), runningClip());
        final Quaternionf rotation = rotationOf(bindPose, YOKE);
        final Vector3f position = bindPose.position(YOKE, new Vector3f());
        final Quaternionf before = new Quaternionf(rotation);
        final Vector3f positionBefore = new Vector3f(position);

        BodyRoll.LEVEL.apply(position, rotation);

        assertAll(
                () -> assertEquals(before, rotation, "a model nobody banks is transformed identically"),
                () -> assertEquals(positionBefore, position));
    }

    @Test
    void aBoneNobodyHoldsIsTransformedBitForBitAsItWouldBeWithNoHoldAnywhere() {
        // The guarantee the animation work established. Raw bits rather than a tolerance: "nearly the
        // same transform" is a weaker promise, and the whole argument for the pose being the right place
        // for a hold is that an unheld bone's arithmetic is untouched.
        final RigBindPose withHold = bindPose();
        withHold.compose(pose(true), runningClip());

        final RigBindPose withoutHold = bindPose();
        withoutHold.compose(pose(false), runningClip());

        final Quaternionf held = rotationOf(withHold, SKI);
        final Quaternionf unheld = rotationOf(withoutHold, SKI);
        final Vector3f heldPosition = withHold.position(SKI, new Vector3f());
        final Vector3f unheldPosition = withoutHold.position(SKI, new Vector3f());

        assertAll(
                () -> assertEquals(raw(unheld.x), raw(held.x)),
                () -> assertEquals(raw(unheld.y), raw(held.y)),
                () -> assertEquals(raw(unheld.z), raw(held.z)),
                () -> assertEquals(raw(unheld.w), raw(held.w)),
                () -> assertEquals(raw(unheldPosition.x), raw(heldPosition.x)),
                () -> assertEquals(raw(unheldPosition.y), raw(heldPosition.y)),
                () -> assertEquals(raw(unheldPosition.z), raw(heldPosition.z)),
                // And the ski really is somewhere, so the comparison is over a live transform rather
                // than over two identities.
                () -> assertFalse(held.equals(new Quaternionf(), TOLERANCE)));
    }

    @Test
    void holdingTheChassisCarriesTheBonesHangingOffIt() {
        // A hold is in the pose, so it propagates down the rig hierarchy exactly as a clip or the
        // physics does. That is the reason it goes in before the solver rather than being folded in at
        // the renderer: a held control's own children swing with it.
        final RigBindPose bindPose = bindPose();
        final Pose pose = new Pose(3);
        pose.add(BODY, 0F, HELD_YAW, 0F);

        bindPose.compose(pose);

        final Quaternionf ski = rotationOf(bindPose, SKI);
        final Quaternionf expected = PoseQuaternions.fromEuler(0F, HELD_YAW, 0F, new Quaternionf())
                .mul(new Quaternionf().rotateZ(0.1F));
        assertTrue(ski.equals(expected, TOLERANCE),
                "the ski inherits the chassis' commanded turn; expected " + expected + " got " + ski);
    }

    private static int raw(float value) {
        return Float.floatToRawIntBits(value);
    }
}
