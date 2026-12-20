package pandastic.studio.models.internal.sim;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.pose.Pose;
import pandastic.studio.models.api.rig.ProfileBounds;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.api.rig.RigBounds;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The per-viewer hold value: its identity contract, its ownership mask, and what it does to a pose. */
class ViewerBoneHoldsTest {

    private static final UUID ANA = new UUID(1L, 1L);
    private static final UUID BEN = new UUID(2L, 2L);

    private static final float RADIANS_PER_DEGREE = (float) (Math.PI / 180.0);

    /** head → hat, plus an unrelated tail, so the descendant propagation has something to prove. */
    private static Rig shopkeeper() {
        return Rig.builder("shopkeeper", "shopkeeper",
                        new RigBounds(256), new ProfileBounds(0.05F, 10F, 4F, 4F, 2F, 1.7F, 45F))
                .root("body")
                .bone("head", "body", null)
                .bone("hat", "head", null)
                .bone("tail", "body", null)
                .build();
    }

    @Test
    void nothingHeldIsTheIdentityValue() {
        assertAll(
                () -> assertTrue(ViewerBoneHolds.NONE.isEmpty()),
                () -> assertEquals(0, ViewerBoneHolds.NONE.viewerCount()),
                () -> assertSame(BoneHolds.NONE, ViewerBoneHolds.NONE.forViewer(ANA)),
                () -> assertSame(ViewerBoneHolds.NONE, ViewerBoneHolds.NONE.releasing(ANA, 1)),
                () -> assertSame(ViewerBoneHolds.NONE, ViewerBoneHolds.NONE.forgetting(ANA)));
    }

    @Test
    @DisplayName("an unchanged angle answers the very same value, which is what makes pushing it every"
            + " tick free")
    void anUnchangedAngleAnswersThis() {
        // The whole bandwidth argument for the feature rests on this: a controller pushing forty
        // players' current head angles every tick must publish nothing, or a shopkeeper nobody is
        // looking at costs more than one that is.
        final ViewerBoneHolds held = ViewerBoneHolds.NONE.holdingDegrees(ANA, 1, 0F, 30F, 0F);

        assertAll(
                () -> assertSame(held, held.holdingDegrees(ANA, 1, 0F, 30F, 0F),
                        "the same viewer, bone and angles must answer this"),
                () -> assertNotSame(held, held.holdingDegrees(ANA, 1, 0F, 31F, 0F),
                        "a moved angle is a new value"),
                () -> assertNotSame(held, held.holdingDegrees(BEN, 1, 0F, 30F, 0F),
                        "the same angle for a different viewer is a new value"));
    }

    @Test
    void twoViewersAreIndependentAndOrderDoesNotMatter() {
        final ViewerBoneHolds first = ViewerBoneHolds.NONE
                .holdingDegrees(ANA, 1, 0F, 30F, 0F)
                .holdingDegrees(BEN, 1, 0F, -30F, 0F);
        final ViewerBoneHolds second = ViewerBoneHolds.NONE
                .holdingDegrees(BEN, 1, 0F, -30F, 0F)
                .holdingDegrees(ANA, 1, 0F, 30F, 0F);

        assertAll(
                () -> assertEquals(2, first.viewerCount()),
                () -> assertEquals(ANA, first.viewerAt(0), "viewers are stored in UUID order"),
                () -> assertEquals(ANA, second.viewerAt(0),
                        "so two values built by different call orders agree"),
                () -> assertTrue(first.isHeld(ANA, 1)),
                () -> assertTrue(first.isHeld(BEN, 1)),
                () -> assertFalse(first.isHeld(ANA, 2)));
    }

    @Test
    void releasingAViewersLastHoldDropsTheViewerEntirely() {
        final ViewerBoneHolds one = ViewerBoneHolds.NONE.holdingDegrees(ANA, 1, 0F, 30F, 0F);
        final ViewerBoneHolds two = one.holdingDegrees(ANA, 2, 0F, 0F, 5F);

        assertAll(
                () -> assertEquals(2, two.countFor(ANA)),
                () -> assertEquals(1, two.releasing(ANA, 2).countFor(ANA)),
                // Not "a viewer holding an empty BoneHolds": isEmpty() has to mean what it says, or the
                // render layer keeps per-viewer resources for somebody who is holding nothing.
                () -> assertSame(ViewerBoneHolds.NONE, one.releasing(ANA, 1)),
                () -> assertSame(one, one.releasing(ANA, 7), "releasing what was never held answers this"),
                () -> assertSame(one, one.releasing(BEN, 1)));
    }

    @Test
    void forgettingAViewerDropsAllOfTheirHoldsAndNobodyElses() {
        final ViewerBoneHolds both = ViewerBoneHolds.NONE
                .holdingDegrees(ANA, 1, 0F, 30F, 0F)
                .holdingDegrees(ANA, 2, 0F, 0F, 5F)
                .holdingDegrees(BEN, 1, 0F, -30F, 0F);

        final ViewerBoneHolds without = both.forgetting(ANA);

        assertAll(
                () -> assertEquals(0, without.countFor(ANA)),
                () -> assertEquals(1, without.countFor(BEN)),
                () -> assertSame(both, both.forgetting(new UUID(9L, 9L))));
    }

    @Test
    @DisplayName("the owned mask carries every rig descendant of a held bone, because a transform is"
            + " absolute")
    void theOwnedMaskPropagatesDownTheHierarchy() {
        final Rig rig = shopkeeper();
        final int head = rig.indexOf("head").orElseThrow();
        final boolean[] mask = new boolean[rig.boneCount()];

        final boolean any = ViewerBoneHolds.NONE
                .holdingDegrees(ANA, head, 0F, 30F, 0F)
                .ownedBones(rig, mask);

        // body, head, hat, tail — in declaration order, which Rig guarantees is topological. Turning
        // the head moves the hat's absolute transform even though the hat's own angles did not change,
        // so a packet carrying the head alone would leave the hat on everybody else's transform.
        assertAll(
                () -> assertTrue(any),
                () -> assertArrayEquals(new boolean[]{false, true, true, false}, mask));
    }

    @Test
    void theMaskIsClearedByTheCallSoACallerCannotForget() {
        final Rig rig = shopkeeper();
        final boolean[] mask = new boolean[rig.boneCount()];
        java.util.Arrays.fill(mask, true);

        final boolean any = ViewerBoneHolds.NONE.ownedBones(rig, mask);

        assertAll(
                () -> assertFalse(any, "nothing held means nothing owned"),
                () -> assertArrayEquals(new boolean[]{false, false, false, false}, mask,
                        "a reused buffer must not leave the previous pass's ownership in force"));
    }

    @Test
    @DisplayName("a per-viewer hold ADDS to the pose and cannot reach a PhysicsState at all")
    void itAddsToWhateverTheSimulationDecided() {
        final Pose pose = new Pose(4);
        // Stand in for everything the model's own simulation produced: a gait, a per-model hold and the
        // physics have all already written this bone by the time a per-viewer angle is composed.
        pose.set(1, 0F, 12F * RADIANS_PER_DEGREE, 0F);

        ViewerBoneHolds.NONE.holdingDegrees(ANA, 1, 0F, 20F, 0F).forViewer(ANA).addTo(pose);

        // 12 + 20, which is the answer the published javadoc promises a reader: the two layers compose.
        assertEquals(32F * RADIANS_PER_DEGREE, pose.yaw(1), 1.0E-6F);
    }
}
