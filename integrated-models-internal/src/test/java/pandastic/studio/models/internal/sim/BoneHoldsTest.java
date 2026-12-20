package pandastic.studio.models.internal.sim;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.physics.PhysicsState;
import pandastic.studio.models.api.pose.Pose;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The published value a hold travels in: its identity rules, its units, and what it does to a step.
 *
 * <p>The identity assertions are the load-bearing ones. {@link ModelSimulation} treats a change of
 * identity as "a hold moved, so emit even though everything is at rest", so a value that allocated on
 * every call would wake a stationary model twenty times a second forever — the same class of defect as a
 * settings source that stopped memoising, and just as invisible to a test that only checked the numbers.
 */
class BoneHoldsTest {

    private static final float TOLERANCE = 1.0E-6F;

    /** 12° in radians, which is what the value stores. */
    private static final float TWELVE_DEGREES = (float) Math.toRadians(12D);

    /** Records what a step did to it, which is the only way to see a suspension from out here. */
    private static final class RecordingState implements PhysicsState {

        record Resumed(int bone, float pitch, float yaw, float roll) {
        }

        private final @NotNull List<Integer> suspended = new ArrayList<>();
        private final @NotNull List<Resumed> resumed = new ArrayList<>();

        @Override
        public void reset() {
        }

        @Override
        public boolean isAtRest() {
            return true;
        }

        @Override
        public boolean suspend(int boneIndex) {
            this.suspended.add(boneIndex);
            return true;
        }

        @Override
        public boolean resumeFrom(int boneIndex, float pitch, float yaw, float roll) {
            this.resumed.add(new Resumed(boneIndex, pitch, yaw, roll));
            return true;
        }
    }

    @Test
    void nothingHeldIsAnIdentityValue() {
        assertAll(
                () -> assertTrue(BoneHolds.NONE.isEmpty()),
                () -> assertEquals(0, BoneHolds.NONE.count()),
                () -> assertFalse(BoneHolds.NONE.isHeld(0)),
                () -> assertSame(BoneHolds.NONE, BoneHolds.NONE.releasing(3),
                        "releasing a bone nobody holds must not publish a change"));
    }

    @Test
    void holdingTheSameAngleTwiceAnswersTheVerySameValue() {
        final BoneHolds held = BoneHolds.NONE.holdingDegrees(2, 12F, 0F, 0F);

        assertAll(
                () -> assertNotSame(BoneHolds.NONE, held, "the first hold is a change"),
                // The whole reason a controller may push its current angle every tick unconditionally.
                () -> assertSame(held, held.holdingDegrees(2, 12F, 0F, 0F),
                        "an unchanged hold must not allocate a new value: identity is the change signal"));
    }

    @Test
    void movingAHeldAngleIsAChange() {
        final BoneHolds held = BoneHolds.NONE.holdingDegrees(2, 12F, 0F, 0F);
        final BoneHolds moved = held.holdingDegrees(2, 12.5F, 0F, 0F);

        assertAll(
                () -> assertNotSame(held, moved),
                () -> assertEquals(1, moved.count(), "moving a hold does not add a second one"),
                () -> assertEquals((float) Math.toRadians(12.5D), moved.pitchAt(0), TOLERANCE),
                () -> assertEquals(TWELVE_DEGREES, held.pitchAt(0), TOLERANCE,
                        "the value that was published is immutable"));
    }

    @Test
    void holdingZeroIsAHoldAndNotAnAbsenceOfOne() {
        // The crux of the api's shape: zero is a legitimate angle a consumer may want to pin a bone at,
        // so it has to be distinguishable from not holding the bone at all.
        final BoneHolds zero = BoneHolds.NONE.holdingDegrees(1, 0F, 0F, 0F);

        assertAll(
                () -> assertTrue(zero.isHeld(1)),
                () -> assertEquals(1, zero.count()),
                () -> assertEquals(0F, zero.pitchAt(0)),
                () -> assertNotSame(BoneHolds.NONE, zero),
                () -> assertSame(BoneHolds.NONE, zero.releasing(1),
                        "releasing the last hold returns to the shared identity value"));
    }

    @Test
    void anglesArriveInDegreesAndAreStoredInRadians() {
        final BoneHolds held = BoneHolds.NONE.holdingDegrees(0, 90F, -180F, 12F);

        assertAll(
                () -> assertEquals((float) (Math.PI / 2D), held.pitchAt(0), TOLERANCE),
                () -> assertEquals((float) -Math.PI, held.yawAt(0), TOLERANCE),
                () -> assertEquals(TWELVE_DEGREES, held.rollAt(0), TOLERANCE));
    }

    @Test
    void bonesStayInAscendingOrderHoweverTheyWereAdded() {
        final BoneHolds held = BoneHolds.NONE
                .holdingDegrees(7, 1F, 0F, 0F)
                .holdingDegrees(2, 2F, 0F, 0F)
                .holdingDegrees(5, 3F, 0F, 0F);

        assertAll(
                () -> assertEquals(3, held.count()),
                () -> assertEquals(2, held.boneAt(0)),
                () -> assertEquals(5, held.boneAt(1)),
                () -> assertEquals(7, held.boneAt(2)),
                // The angles have to travel with their bone rather than with their insertion order.
                () -> assertEquals((float) Math.toRadians(2D), held.pitchAt(0), TOLERANCE),
                () -> assertEquals((float) Math.toRadians(3D), held.pitchAt(1), TOLERANCE),
                () -> assertEquals((float) Math.toRadians(1D), held.pitchAt(2), TOLERANCE));
    }

    @Test
    void releasingTheMiddleOfThreeKeepsTheOtherTwoAndTheirAngles() {
        final BoneHolds held = BoneHolds.NONE
                .holdingDegrees(1, 10F, 0F, 0F)
                .holdingDegrees(4, 20F, 0F, 0F)
                .holdingDegrees(9, 30F, 0F, 0F);

        final BoneHolds released = held.releasing(4);

        assertAll(
                () -> assertEquals(2, released.count()),
                () -> assertEquals(1, released.boneAt(0)),
                () -> assertEquals(9, released.boneAt(1)),
                () -> assertEquals((float) Math.toRadians(10D), released.pitchAt(0), TOLERANCE),
                () -> assertEquals((float) Math.toRadians(30D), released.pitchAt(1), TOLERANCE),
                () -> assertEquals(3, held.count(), "the value that was published is immutable"));
    }

    @Test
    void applyingAddsToThePoseAndSuspendsEveryHeldBone() {
        final Pose pose = new Pose(4);
        // Something else wrote this bone first — a gait, or the head's sampled view. A hold adds to it
        // rather than replacing it, which is what keeps a held leg walking.
        pose.set(2, 0.25F, 0F, 0F);
        final RecordingState state = new RecordingState();

        BoneHolds.NONE
                .holdingDegrees(2, 12F, 0F, 0F)
                .holdingDegrees(3, 0F, 90F, 0F)
                .applyTo(pose, state);

        assertAll(
                () -> assertEquals(0.25F + TWELVE_DEGREES, pose.pitch(2), TOLERANCE),
                () -> assertEquals((float) (Math.PI / 2D), pose.yaw(3), TOLERANCE),
                () -> assertEquals(List.of(2, 3), state.suspended,
                        "a held bone's own physics stops: something is holding it"));
    }

    @Test
    void applyingNothingTouchesNeitherThePoseNorTheState() {
        final Pose pose = new Pose(2);
        pose.set(0, 1F, 2F, 3F);
        final RecordingState state = new RecordingState();

        BoneHolds.NONE.applyTo(pose, state);

        assertAll(
                () -> assertEquals(1F, pose.pitch(0)),
                () -> assertEquals(2F, pose.yaw(0)),
                () -> assertEquals(3F, pose.roll(0)),
                () -> assertTrue(state.suspended.isEmpty(),
                        "a model nobody holds must run the step it ran before holds existed"));
    }

    @Test
    void aReleasedBoneIsSeededWithTheAngleTheHoldLeftItAt() {
        final BoneHolds before = BoneHolds.NONE
                .holdingDegrees(1, 12F, 0F, 0F)
                .holdingDegrees(5, 0F, 30F, 0F);
        final BoneHolds after = before.releasing(5);
        final RecordingState state = new RecordingState();

        final int released = BoneHolds.resumeReleased(before, after, state);

        assertAll(
                () -> assertEquals(1, released),
                () -> assertEquals(1, state.resumed.size()),
                () -> assertEquals(5, state.resumed.getFirst().bone()),
                // The angle comes from the value being REPLACED: resuming from the zero the suspended
                // state carried would snap the bone to its rest pose the instant a consumer let go.
                () -> assertEquals((float) Math.toRadians(30D), state.resumed.getFirst().yaw(), TOLERANCE),
                () -> assertEquals(0F, state.resumed.getFirst().pitch()));
    }

    @Test
    void aHoldThatOnlyMovedIsNotAReleaseAndSeedsNothing() {
        final BoneHolds before = BoneHolds.NONE.holdingDegrees(1, 12F, 0F, 0F);
        final BoneHolds after = before.holdingDegrees(1, 20F, 0F, 0F);
        final RecordingState state = new RecordingState();

        assertEquals(0, BoneHolds.resumeReleased(before, after, state));
        assertTrue(state.resumed.isEmpty(),
                "a bone still held must stay suspended rather than being handed back every time the"
                        + " commanded angle moves");
    }

    @Test
    void releasingEverythingSeedsEveryBoneWithItsOwnAngle() {
        final BoneHolds before = BoneHolds.NONE
                .holdingDegrees(0, 1F, 0F, 0F)
                .holdingDegrees(1, 2F, 0F, 0F)
                .holdingDegrees(2, 3F, 0F, 0F);
        final RecordingState state = new RecordingState();

        assertEquals(3, BoneHolds.resumeReleased(before, BoneHolds.NONE, state));
        assertAll(
                () -> assertEquals((float) Math.toRadians(1D), state.resumed.get(0).pitch(), TOLERANCE),
                () -> assertEquals((float) Math.toRadians(2D), state.resumed.get(1).pitch(), TOLERANCE),
                () -> assertEquals((float) Math.toRadians(3D), state.resumed.get(2).pitch(), TOLERANCE));
    }

    @Test
    void aNewHoldAloneIsNotAReleaseOfTheOnesBesideIt() {
        final BoneHolds before = BoneHolds.NONE.holdingDegrees(4, 1F, 0F, 0F);
        final BoneHolds after = before.holdingDegrees(1, 2F, 0F, 0F);
        final RecordingState state = new RecordingState();

        assertEquals(0, BoneHolds.resumeReleased(before, after, state),
                "the merge walks both ascending arrays; a bone inserted before an existing one must not"
                        + " be mistaken for that one disappearing");
    }
}
