package pandastic.studio.models.internal.sim;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The publishing seam: what changes, what does not, and what the no-change answer is worth. */
class ViewerBoneHoldHolderTest {

    private static final UUID ANA = new UUID(1L, 1L);
    private static final UUID BEN = new UUID(2L, 2L);

    private final ViewerBoneHoldHolder holder = new ViewerBoneHoldHolder();

    @Test
    void itStartsEmptyAtTheIdentityValue() {
        assertAll(
                () -> assertSame(ViewerBoneHolds.NONE, this.holder.current()),
                () -> assertEquals(0, this.holder.viewerCount()),
                () -> assertFalse(this.holder.isHeld(ANA, 0)));
    }

    @Test
    @DisplayName("an unchanged hold publishes nothing, and the published instance does not move")
    void anUnchangedHoldPublishesNothing() {
        assertTrue(this.holder.hold(ANA, 1, 0F, 30F, 0F));
        final ViewerBoneHolds published = this.holder.current();

        assertAll(
                () -> assertFalse(this.holder.hold(ANA, 1, 0F, 30F, 0F),
                        "the second identical call must report no change"),
                // The identity, not just the answer: the render layer compares the published value
                // against what it last staged from, so an equal-but-distinct value would cost the whole
                // owned subtree a re-emission to every viewer.
                () -> assertSame(published, this.holder.current()));
    }

    @Test
    void twoViewersBothSurviveWhichIsWhyThisIsNotAVolatileWrite() {
        this.holder.hold(ANA, 1, 0F, 30F, 0F);
        this.holder.hold(BEN, 1, 0F, -30F, 0F);

        assertAll(
                () -> assertEquals(2, this.holder.viewerCount()),
                () -> assertTrue(this.holder.isHeld(ANA, 1)),
                () -> assertTrue(this.holder.isHeld(BEN, 1)));
    }

    @Test
    void releasingReportsWhetherAnythingWasInForce() {
        this.holder.hold(ANA, 1, 0F, 30F, 0F);

        assertAll(
                () -> assertFalse(this.holder.release(ANA, 2), "a bone that was never held"),
                () -> assertFalse(this.holder.release(BEN, 1), "a viewer who was never holding"),
                () -> assertTrue(this.holder.release(ANA, 1)),
                () -> assertSame(ViewerBoneHolds.NONE, this.holder.current(),
                        "the last release returns to the identity value"));
    }

    @Test
    void forgettingAViewerReportsHowManyHoldsWentWithThem() {
        this.holder.hold(ANA, 1, 0F, 30F, 0F);
        this.holder.hold(ANA, 2, 0F, 0F, 5F);
        this.holder.hold(BEN, 1, 0F, -30F, 0F);

        assertAll(
                () -> assertEquals(2, this.holder.forget(ANA)),
                () -> assertEquals(0, this.holder.forget(ANA), "and is idempotent"),
                () -> assertEquals(1, this.holder.viewerCount(), "nobody else is touched"));
    }
}
