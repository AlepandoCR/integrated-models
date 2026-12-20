package pandastic.studio.models.internal.sim;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The seam a commanded bone rotation crosses: one publication per real change, and no lost update.
 */
class BoneHoldHolderTest {

    private final BoneHoldHolder holder = new BoneHoldHolder();

    @Test
    void startsHoldingNothingAndKeepsOneIdentityWhileNobodyCalls() {
        final BoneHolds first = this.holder.current();

        assertAll(
                () -> assertSame(BoneHolds.NONE, first),
                // The property that keeps a model nobody is holding at rest: the simulation compares the
                // published value by identity every step, so an unchanging hold has to be the very same
                // object every time it is read.
                () -> assertSame(first, this.holder.current()),
                () -> assertEquals(0, this.holder.count()));
    }

    @Test
    void aHoldPublishesOnceAndAnUnchangedOneNotAtAll() {
        assertTrue(this.holder.hold(3, 12F, 0F, 0F), "the first hold is a change");
        final BoneHolds published = this.holder.current();

        assertAll(
                () -> assertFalse(this.holder.hold(3, 12F, 0F, 0F),
                        "re-holding the same angle must report no change"),
                () -> assertSame(published, this.holder.current(),
                        "and must not store an equal-but-distinct value, which would be a spurious"
                                + " change signal and cost the rig a full emission"),
                () -> assertTrue(this.holder.hold(3, 12.5F, 0F, 0F), "a moved angle is a change"));
    }

    @Test
    void holdingZeroIsHeldAndReleasingItIsADistinctOperation() {
        assertTrue(this.holder.hold(1, 0F, 0F, 0F));
        assertAll(
                () -> assertTrue(this.holder.isHeld(1), "zero is an angle, not an absence of one"),
                () -> assertFalse(this.holder.hold(1, 0F, 0F, 0F), "still the same angle"),
                () -> assertTrue(this.holder.release(1)),
                () -> assertFalse(this.holder.isHeld(1)),
                () -> assertFalse(this.holder.release(1), "releasing twice is safe and reports nothing"),
                () -> assertSame(BoneHolds.NONE, this.holder.current()));
    }

    @Test
    void releasingEverythingIsOneSwapAndReportsHowManyItLetGo() {
        this.holder.hold(0, 1F, 0F, 0F);
        this.holder.hold(4, 2F, 0F, 0F);
        this.holder.hold(9, 3F, 0F, 0F);

        assertAll(
                () -> assertEquals(3, this.holder.releaseAll()),
                () -> assertSame(BoneHolds.NONE, this.holder.current()),
                () -> assertEquals(0, this.holder.releaseAll(),
                        "and it is safe on a model holding nothing"));
    }

    @Test
    void twoThreadsHoldingTwoBonesBothSurvive() throws InterruptedException {
        // The reason this is an AtomicReference and not a plain volatile: publishing a hold is a
        // read-modify-write of a value describing several bones, so a plain store would drop one of two
        // concurrent callers — a vehicle's control step and an input handler, say.
        final int bones = 64;
        final CountDownLatch start = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(2);

        final Runnable even = holdRange(start, done, 0, bones, 2);
        final Runnable odd = holdRange(start, done, 1, bones, 2);
        new Thread(even, "holds-even").start();
        new Thread(odd, "holds-odd").start();

        start.countDown();
        assertTrue(done.await(10L, TimeUnit.SECONDS), "the holding threads should finish promptly");
        assertEquals(bones, this.holder.count(), "no hold may be lost to a concurrent one");
    }

    private Runnable holdRange(CountDownLatch start, CountDownLatch done, int from, int to, int stride) {
        return () -> {
            try {
                start.await();
                for (int bone = from; bone < to; bone += stride) {
                    this.holder.hold(bone, bone, 0F, 0F);
                }
            } catch (final InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                done.countDown();
            }
        };
    }
}
