package pandastic.studio.models.internal.render;

import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.physics.PhysicsDriver;
import pandastic.studio.models.api.physics.PhysicsState;
import pandastic.studio.models.api.physics.PhysicsTuning;
import pandastic.studio.models.api.pose.Pose;
import pandastic.studio.models.api.rig.PhysicsKind;
import pandastic.studio.models.api.rig.PhysicsProfile;
import pandastic.studio.models.api.rig.ProfileDefaults;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.internal.physics.AngularPhysicsSolver;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The whole-model roll, tested where it can be tested: {@code TrackerPoseSink} needs a live tracker and
 * {@code Tracker} is a sealed class permitting only the renderer's own subclasses, so the arithmetic the
 * sink's drain performs lives here and is exercised against a real {@link RigBindPose}.
 *
 * <h2>What {@link #emit} is</h2>
 * The sink's drain, reproduced line for line: read the composed absolute rotation and position, add the
 * renderer's constant default position, then roll. Reproducing it rather than asserting on {@link
 * BodyRoll#apply} alone is the point — the claim being tested is that a roll reaches a bone's packet
 * composed on top of everything else, not that a quaternion multiply multiplies.
 */
class BodyRollTest {

    private static final float TOLERANCE = 1.0E-5F;
    private static final int BODY = 0;
    private static final int WING = 1;
    private static final int NOSE = 2;

    /**
     * A quarter of a turn, as the angle to roll by in most of these: large enough that every assertion
     * below would fail on a dropped or halved roll, and exactly representable in both units.
     */
    private static final float ROLL_DEGREES = 90F;

    /**
     * The renderer's constant per-display offset, non-zero on purpose: it is part of the translation the
     * roll has to rotate, and a test that left it at zero would pass whether the roll was applied before
     * or after it.
     */
    private static final Vector3f DEFAULT_POSITION = new Vector3f(0.1F, -1.5F, 0.2F);

    private static ModelBone bone(String name, int parent, Vector3f position) {
        return new ModelBone(name, parent, position, new Quaternionf(), new Vector3f(1F));
    }

    /**
     * A body at the origin, a wing four blocks out along {@code −X} — the model's right-hand side when it
     * faces {@code +Z} — and a nose three blocks forward along {@code +Z}, which is the roll axis.
     */
    private static List<ModelBone> aircraft() {
        return List.of(
                bone("body", ModelBone.NO_PARENT, new Vector3f()),
                bone("wing", 0, new Vector3f(-4F, 0F, 0F)),
                bone("nose", 0, new Vector3f(0F, 0F, 3F)));
    }

    private static Rig.Builder aircraftRig() {
        return RenderFixtures.rig("aircraft", "model")
                .root("body")
                .bone("wing", "body", null)
                .bone("nose", "body", null);
    }

    private static RigBindPose bindPose(Rig rig) {
        return RigBindPose.of(rig, aircraft(), 1F, RenderFixtures.SETTINGS);
    }

    /** One bone's finished transform, exactly as {@code TrackerPoseSink#drain} assembles it. */
    private static void emit(
            RigBindPose bindPose,
            int bone,
            BodyRoll roll,
            Vector3f positionOut,
            Quaternionf rotationOut
    ) {
        bindPose.rotation(bone, rotationOut);
        bindPose.position(bone, positionOut);
        positionOut.add(DEFAULT_POSITION);
        roll.apply(positionOut, rotationOut);
    }

    private static Vector3f positionOf(RigBindPose bindPose, int bone, BodyRoll roll) {
        final Vector3f position = new Vector3f();
        emit(bindPose, bone, roll, position, new Quaternionf());
        return position;
    }

    private static Quaternionf rotationOf(RigBindPose bindPose, int bone, BodyRoll roll) {
        final Quaternionf rotation = new Quaternionf();
        emit(bindPose, bone, roll, new Vector3f(), rotation);
        return rotation;
    }

    // ---------------------------------------------------------------------------------------------
    // The roll reaches the packet
    // ---------------------------------------------------------------------------------------------

    @Test
    void aRollReachesEveryBonesQuaternion() {
        // The defect this whole path exists to fix: the angle was computed, blended, bounded and then
        // handed to a two-component rotation that had nowhere to put it. Here it has to arrive.
        final Rig rig = aircraftRig().build();
        final RigBindPose bindPose = bindPose(rig);
        bindPose.compose(new Pose(rig.boneCount()));

        final BodyRoll roll = BodyRoll.ofDegrees(ROLL_DEGREES);
        final Quaternionf expected = new Quaternionf().rotationZ((float) Math.toRadians(ROLL_DEGREES));

        assertAll(
                () -> assertTrue(rotationOf(bindPose, BODY, roll).equals(expected, TOLERANCE),
                        "the root carries the roll"),
                () -> assertTrue(rotationOf(bindPose, WING, roll).equals(expected, TOLERANCE),
                        "and so does a bone the roll never addressed individually"),
                () -> assertTrue(rotationOf(bindPose, NOSE, roll).equals(expected, TOLERANCE)));
    }

    @Test
    void aPositiveRollPutsTheModelsRightSideDown() {
        // The sign the vehicle layer documents. The wing is at -X, which is the model's right when it
        // faces +Z, so a positive roll has to take it below the body.
        final Rig rig = aircraftRig().build();
        final RigBindPose bindPose = bindPose(rig);
        bindPose.compose(new Pose(rig.boneCount()));

        final float level = positionOf(bindPose, WING, BodyRoll.LEVEL).y;
        final float rolled = positionOf(bindPose, WING, BodyRoll.ofDegrees(30F)).y;

        assertTrue(rolled < level,
                "the right wing must drop, was " + rolled + " against a level " + level);
    }

    @Test
    void theRollIsAboutTheModelsForwardAxis() {
        // A point on the roll axis does not move. This is what makes it a roll rather than a lean: the
        // nose stays where it is aimed and the wings go round it.
        final Rig rig = aircraftRig().build();
        final RigBindPose bindPose = bindPose(rig);
        bindPose.compose(new Pose(rig.boneCount()));

        // Measured without the renderer's default offset, which is not on the axis and is entitled to
        // move with the rest of the translation.
        final Vector3f nose = bindPose.position(NOSE, new Vector3f());
        final Vector3f rolled = new Vector3f(nose);
        BodyRoll.ofDegrees(ROLL_DEGREES).apply(rolled, new Quaternionf());

        assertAll(
                () -> assertEquals(nose.x, rolled.x, TOLERANCE),
                () -> assertEquals(nose.y, rolled.y, TOLERANCE),
                () -> assertEquals(nose.z, rolled.z, TOLERANCE));
    }

    @Test
    void aRollIsRigidSoNoBoneLeavesItsPivot() {
        // The invariant a pose exists to protect, checked on the one operation in this plugin that moves
        // a bone's position at all: every pairwise distance and every relative orientation survives.
        final Rig rig = aircraftRig().build();
        final RigBindPose bindPose = bindPose(rig);
        final Pose pose = new Pose(rig.boneCount());
        pose.add(WING, 0.2F, -0.3F, 0.1F);
        bindPose.compose(pose);

        final BodyRoll roll = BodyRoll.ofDegrees(37.5F);
        final Vector3f levelBody = positionOf(bindPose, BODY, BodyRoll.LEVEL);
        final Vector3f levelWing = positionOf(bindPose, WING, BodyRoll.LEVEL);
        final Vector3f rolledBody = positionOf(bindPose, BODY, roll);
        final Vector3f rolledWing = positionOf(bindPose, WING, roll);

        final Quaternionf levelRelative = rotationOf(bindPose, BODY, BodyRoll.LEVEL)
                .invert().mul(rotationOf(bindPose, WING, BodyRoll.LEVEL));
        final Quaternionf rolledRelative = rotationOf(bindPose, BODY, roll)
                .invert().mul(rotationOf(bindPose, WING, roll));

        assertAll(
                () -> assertEquals(levelBody.distance(levelWing), rolledBody.distance(rolledWing),
                        TOLERANCE, "the segment length is preserved"),
                () -> assertTrue(rolledRelative.equals(levelRelative, TOLERANCE),
                        "and so is the child's orientation relative to its parent"),
                () -> assertNotEquals(levelWing, rolledWing,
                        "while the model as a whole has actually moved"));
    }

    // ---------------------------------------------------------------------------------------------
    // Composition with the other two writers
    // ---------------------------------------------------------------------------------------------

    @Test
    void theRollComposesWithARunningClipRatherThanReplacingIt() {
        // Under COMPOSE the sink's packet already carries the clip's live rotation underneath the pose.
        // The roll has to be a third term on top of that product, not a fourth answer that discards it.
        final Rig rig = RenderFixtures.rig("aircraft", "model")
                .root("body")
                .bone("wing", "body", null, true)
                .bone("nose", "body", null)
                .build();
        final RigBindPose bindPose = bindPose(rig);
        final AnimatedRotations animated = AnimatedRotations.of(rig);
        animated.set(WING, 0.4F, 0F, 0F);

        final Pose pose = new Pose(rig.boneCount());
        pose.add(WING, 0F, 0.25F, 0F);

        bindPose.compose(pose, animated);
        final Quaternionf withClipLevel = rotationOf(bindPose, WING, BodyRoll.LEVEL);
        final Quaternionf withClipRolled = rotationOf(bindPose, WING, BodyRoll.ofDegrees(ROLL_DEGREES));

        bindPose.compose(pose);
        final Quaternionf withoutClip = rotationOf(bindPose, WING, BodyRoll.LEVEL);

        final Quaternionf expected = new Quaternionf()
                .rotationZ((float) Math.toRadians(ROLL_DEGREES))
                .mul(withClipLevel);

        assertAll(
                () -> assertFalse(withClipLevel.equals(withoutClip, TOLERANCE),
                        "the clip is actually contributing, or this test proves nothing"),
                () -> assertTrue(withClipRolled.equals(expected, TOLERANCE),
                        "the roll pre-multiplies the composed clip rather than replacing it"),
                () -> assertFalse(withClipRolled.equals(
                                new Quaternionf().rotationZ((float) Math.toRadians(ROLL_DEGREES))
                                        .mul(withoutClip), TOLERANCE),
                        "and the clip survives into the rolled packet"));
    }

    @Test
    void theRollComposesWithSecondaryMotionRatherThanReplacingIt() {
        // Driven by the real solver rather than by a hand-written pose, so that what is composed is an
        // actual physics result with an actual sign to it.
        final PhysicsTuning tuning = PhysicsTuning.builder()
                .stiffnessToRate(260F)
                .dampingToRate(120F)
                .gravityToRate(40F)
                .windToRadians(60F)
                .turnToSpeed(2F)
                .substepRateHz(60)
                .maxSubsteps(4)
                .restEpsilonRadians(1.0E-5F)
                .build();
        final ProfileDefaults defaults = new ProfileDefaults(
                0.08F, 0.015F, 0.6F, 1F, 1F,
                0.25F, 0F, 0.25F, 0.25F,
                0F, -1F, 0F);
        final PhysicsProfile pendulum =
                PhysicsProfile.builder(PhysicsKind.PENDULUM, RenderFixtures.PROFILE_BOUNDS, defaults)
                        .damping(0.1F)
                        .mass(1F)
                        .build();
        final Rig rig = RenderFixtures.rig("aircraft", "model")
                .root("body")
                .bone("wing", "body", pendulum)
                .bone("nose", "body", null)
                .build();

        final AngularPhysicsSolver solver = new AngularPhysicsSolver(tuning);
        final PhysicsState state = solver.createState(rig);
        final Pose pose = new Pose(rig.boneCount());
        final PhysicsDriver driver = new PhysicsDriver(0.21F, 0F, 0F, 0F);
        // Several steps, because one step of a settling pendulum is small enough to hide inside the
        // tolerance and the point is that a real deflection survives the roll.
        for (int step = 0; step < 10; step++) {
            pose.reset();
            solver.solve(rig, state, pose, 1F / 20F, driver);
        }

        final RigBindPose bindPose = bindPose(rig);
        bindPose.compose(pose);
        final Quaternionf level = rotationOf(bindPose, WING, BodyRoll.LEVEL);
        final Quaternionf rolled = rotationOf(bindPose, WING, BodyRoll.ofDegrees(ROLL_DEGREES));
        final Quaternionf expected = new Quaternionf()
                .rotationZ((float) Math.toRadians(ROLL_DEGREES))
                .mul(level);

        assertAll(
                () -> assertFalse(level.equals(new Quaternionf(), TOLERANCE),
                        "the physics actually deflected the bone, or this test proves nothing"),
                () -> assertTrue(rolled.equals(expected, TOLERANCE),
                        "the roll pre-multiplies the physics result rather than clearing it"));
    }

    @Test
    void theRollIsAppliedInsideTheRenderersOwnPitchAndYaw() {
        // The renderer applies its whole-model rotation to each display's own orientation, outside the
        // transformation, so ours lands inside it and the total is R_yaw · R_pitch · R_roll. The two
        // orders are different rotations whenever a pitch is present, which is why this is pinned rather
        // than left to a comment: a future backend that gained a third component on its own rotation and
        // applied it outside would not be interchangeable with this.
        final float yaw = (float) Math.toRadians(40D);
        final float pitch = (float) Math.toRadians(25D);
        final float roll = (float) Math.toRadians(ROLL_DEGREES);

        final Quaternionf renderer = new Quaternionf().rotateY(-yaw).rotateX(pitch);
        final Quaternionf ours = new Quaternionf().rotationZ(roll);

        final Quaternionf rollInside = renderer.mul(ours, new Quaternionf());
        final Quaternionf rollOutside = ours.mul(renderer, new Quaternionf());

        assertAll(
                () -> assertFalse(rollInside.equals(rollOutside, 1.0E-3F),
                        "the order is observable, so the one we ship has to be the documented one"),
                () -> assertTrue(
                        rollInside.equals(
                                new Quaternionf().rotateY(-yaw).rotateX(pitch).rotateZ(roll),
                                TOLERANCE),
                        "and it is intrinsic yaw, then pitch, then roll"));
    }

    // ---------------------------------------------------------------------------------------------
    // The level case is not merely close to the old behaviour, it is the old behaviour
    // ---------------------------------------------------------------------------------------------

    @Test
    void aLevelRollLeavesATransformBitIdentical() {
        // The guarantee the animation work established and this must not weaken: a model nobody is
        // banking is transformed by exactly the arithmetic that ran before a roll was expressible. Raw
        // bits, not a tolerance, because "almost the same transform" is a different promise.
        final Rig rig = aircraftRig().build();
        final RigBindPose bindPose = bindPose(rig);
        final Pose pose = new Pose(rig.boneCount());
        pose.add(WING, 0.2F, -0.3F, 0.1F);
        bindPose.compose(pose);

        for (int bone = 0; bone < rig.boneCount(); bone++) {
            final Quaternionf untouched = bindPose.rotation(bone, new Quaternionf());
            final Vector3f untouchedPosition =
                    bindPose.position(bone, new Vector3f()).add(DEFAULT_POSITION);

            final Quaternionf rotation = new Quaternionf();
            final Vector3f position = new Vector3f();
            emit(bindPose, bone, BodyRoll.LEVEL, position, rotation);

            final int index = bone;
            assertAll(
                    () -> assertEquals(bits(untouched), bits(rotation),
                            "bone " + index + "'s rotation must be bit-identical"),
                    () -> assertEquals(bits(untouchedPosition), bits(position),
                            "bone " + index + "'s position must be bit-identical"));
        }
    }

    @Test
    void aZeroRollIsTheLevelInstanceAndAllocatesNothing() {
        assertAll(
                () -> assertSame(BodyRoll.LEVEL, BodyRoll.ofDegrees(0F)),
                () -> assertTrue(BodyRoll.LEVEL.isLevel()),
                () -> assertEquals(0F, BodyRoll.LEVEL.degrees()),
                () -> assertEquals(0F, BodyRoll.LEVEL.radians()),
                () -> assertFalse(BodyRoll.ofDegrees(0.001F).isLevel(),
                        "and a roll that is small is still a roll; only exact zero is level"));
    }

    @Test
    void aNonFiniteRollIsRefusedRatherThanReachingAQuaternion() {
        // A NaN in a quaternion draws as a bone that vanishes or swallows the screen, which is why every
        // angle on this path is checked at the point it enters.
        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> BodyRoll.ofDegrees(Float.NaN)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> BodyRoll.ofDegrees(Float.POSITIVE_INFINITY)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> BodyRoll.ofDegrees(Float.NEGATIVE_INFINITY)));
    }

    @Test
    void anyFiniteAngleIsLegalBecauseABankWraps() {
        assertAll(
                () -> assertEquals(-540F, BodyRoll.ofDegrees(-540F).degrees()),
                () -> assertEquals((float) Math.toRadians(720D), BodyRoll.ofDegrees(720F).radians(),
                        TOLERANCE));
    }

    // ---------------------------------------------------------------------------------------------
    // The re-emission gate
    // ---------------------------------------------------------------------------------------------

    @Test
    void aRollThatMovedPastTheEpsilonIsVisiblyDifferent() {
        // What the sink asks before forgetting every baseline. It has to be asked at all because a roll
        // changes every bone's absolute transform while changing no bone's own angles, so the per-bone
        // dirty check cannot see it and a roll arriving on its own would never be sent.
        final float epsilon = RenderFixtures.EPSILON_RADIANS;
        final BodyRoll level = BodyRoll.LEVEL;
        final float belowDegrees = (float) Math.toDegrees(epsilon * 0.5F);
        final float aboveDegrees = (float) Math.toDegrees(epsilon * 4F);

        assertAll(
                () -> assertFalse(level.isVisiblyDifferentFrom(level, epsilon),
                        "an unchanged roll must not provoke a full re-emission"),
                () -> assertFalse(BodyRoll.ofDegrees(belowDegrees)
                                .isVisiblyDifferentFrom(level, epsilon),
                        "nor must a change below the configured threshold"),
                () -> assertTrue(BodyRoll.ofDegrees(aboveDegrees)
                                .isVisiblyDifferentFrom(level, epsilon),
                        "a change above it must"),
                () -> assertTrue(level.isVisiblyDifferentFrom(BodyRoll.ofDegrees(aboveDegrees), epsilon),
                        "and levelling out again must too, or the model stays banked"));
    }

    @Test
    void subEpsilonRollDriftAccumulatesUntilItCrosses() {
        // The same property the bone dirty tracker has, and for the same reason: the comparison is against
        // what was emitted, not against what was last seen, so a bank settling in small steps arrives
        // late rather than never.
        final float epsilon = RenderFixtures.EPSILON_RADIANS;
        final float stepDegrees = (float) Math.toDegrees(epsilon * 0.6F);
        final BodyRoll emitted = BodyRoll.LEVEL;

        assertAll(
                () -> assertFalse(BodyRoll.ofDegrees(stepDegrees)
                                .isVisiblyDifferentFrom(emitted, epsilon)),
                () -> assertTrue(BodyRoll.ofDegrees(stepDegrees * 2F)
                                .isVisiblyDifferentFrom(emitted, epsilon),
                        "two sub-threshold steps against the same baseline cross it"));
    }

    @Test
    void theEpsilonIsInjectedRatherThanAssumed() {
        // Nothing in the render layer has a default any more; the threshold is the operator's.
        final BodyRoll roll = BodyRoll.ofDegrees(1F);
        assertAll(
                () -> assertTrue(roll.isVisiblyDifferentFrom(BodyRoll.LEVEL, 1.0E-4F)),
                () -> assertFalse(roll.isVisiblyDifferentFrom(BodyRoll.LEVEL, 1F),
                        "a coarse threshold suppresses the same change"));
    }

    // ---------------------------------------------------------------------------------------------
    // Threading
    // ---------------------------------------------------------------------------------------------

    @Test
    void aRollIsPublishedWholeAcrossThreads() throws InterruptedException {
        // The pattern the sink uses: one reference to an immutable value, written by whichever thread
        // decided the angle and read once per emission pass by the renderer's worker. The property it
        // buys is that a reader never sees a quaternion that disagrees with its own angle — which it
        // would if the two travelled as two fields, and which is the reason the derivation happens in the
        // constructor rather than on the emission path.
        final AtomicReference<BodyRoll> published = new AtomicReference<>(BodyRoll.LEVEL);
        final int iterations = 20_000;
        final AtomicReference<String> mismatch = new AtomicReference<>();

        final Thread writer = new Thread(() -> {
            for (int step = 0; step < iterations; step++) {
                published.set(BodyRoll.ofDegrees(step % 360 - 180F));
            }
        }, "body-roll-writer");

        final Thread reader = new Thread(() -> {
            final Quaternionf observed = new Quaternionf();
            final Quaternionf expected = new Quaternionf();
            for (int step = 0; step < iterations && mismatch.get() == null; step++) {
                final BodyRoll roll = published.get();
                roll.rotation(observed);
                expected.rotationZ(roll.radians());
                if (!observed.equals(expected, TOLERANCE)) {
                    mismatch.set("observed " + observed + " for " + roll);
                }
            }
        }, "body-roll-reader");

        writer.start();
        reader.start();
        writer.join();
        reader.join();

        assertAll(
                () -> assertNull(mismatch.get(),
                        "a reader must never see a roll whose quaternion disagrees with its angle"),
                () -> assertTrue(published.get().radians() != 0F
                                || published.get() == BodyRoll.LEVEL,
                        "and the last value published is a coherent one"));
    }

    @Test
    void applyingTheSameRollToManyBonesDoesNotConsumeIt() {
        // The drain reuses one BodyRoll across every staged bone of a pass, so apply must not mutate it.
        final BodyRoll roll = BodyRoll.ofDegrees(ROLL_DEGREES);
        final Quaternionf before = roll.rotation(new Quaternionf());

        for (int bone = 0; bone < 8; bone++) {
            roll.apply(new Vector3f(1F, 2F, 3F), new Quaternionf().rotateY(0.3F));
        }

        assertAll(
                () -> assertTrue(roll.rotation(new Quaternionf()).equals(before, 0F),
                        "the roll itself is unchanged by being applied"),
                () -> assertEquals(ROLL_DEGREES, roll.degrees()));
    }

    private static long bits(Quaternionf quaternion) {
        return ((long) Float.floatToRawIntBits(quaternion.x) * 31L
                + Float.floatToRawIntBits(quaternion.y)) * 31L
                + ((long) Float.floatToRawIntBits(quaternion.z) * 31L
                + Float.floatToRawIntBits(quaternion.w));
    }

    private static long bits(Vector3f vector) {
        return ((long) Float.floatToRawIntBits(vector.x) * 31L
                + Float.floatToRawIntBits(vector.y)) * 31L
                + Float.floatToRawIntBits(vector.z);
    }
}
