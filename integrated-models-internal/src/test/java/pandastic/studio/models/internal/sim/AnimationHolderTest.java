package pandastic.studio.models.internal.sim;

import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.animation.PoseAnimation;
import pandastic.studio.models.internal.animation.PoseAnimationLibrary;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The seam a consumer reaches the animation stage through: what it accepts, what it refuses, and what it
 * answers while a step is in flight.
 *
 * <h2>The property most of this suite is about is that there is no window</h2>
 * The obvious arrangement — pending instructions in one reference and the live set in another — has a race
 * a consumer can see: between the stage draining at the top of a step and reporting at the bottom, a
 * just-played animation is in neither, so {@code isPoseAnimationPlaying} answers {@code false} about one
 * that is about to play and a consumer polling it starts the animation twice. Half the tests below are
 * there to make that unrepresentable rather than unlikely.
 */
class AnimationHolderTest {

    private static final String RIG = "krampus";

    /** A holder whose ceiling never moves, which is every test here but the two about the ceiling. */
    private AnimationHolder holder() {
        return new AnimationHolder(() -> AnimationFixtures.BOUNDS.maxConcurrentAnimations());
    }

    private static PoseAnimation animation(String name) {
        return AnimationFixtures.sweep(name, RIG, "arm", 20, 90F);
    }

    // ------------------------------------------------------------------ accepting and answering

    @Test
    void aPlayIsVisibleToTheCallerBeforeAnyStepHasRun() {
        final AnimationHolder holder = holder();

        assertTrue(holder.play(animation("slam")));

        assertTrue(holder.isPlaying("slam"),
                "a consumer that just started something must not be told it is not playing, or it starts"
                        + " it twice");
    }

    @Test
    void aPlayStaysVisibleAcrossTheDrainThatConsumesIt() {
        final AnimationHolder holder = holder();
        holder.play(animation("slam"));

        final AnimationRequests drained = holder.drain();

        assertEquals(1, drained.pendingCount());
        assertTrue(holder.isPlaying("slam"),
                "THE window: the drain applies its own instructions to the live set in the value it stores,"
                        + " so there is no instant at which the animation is in neither");
        assertEquals(Set.of("slam"), holder.playing());
    }

    @Test
    void twoPlaysInOneStepBothArrive() {
        final AnimationHolder holder = holder();
        holder.play(animation("left"));
        holder.play(animation("right"));

        final AnimationRequests drained = holder.drain();

        assertEquals(2, drained.pendingCount(),
                "append-only, because two plugins starting two animations inside one step is ordinary and"
                        + " last-write-wins would drop one of them silently");
        assertEquals(Set.of("left", "right"), holder.playing());
    }

    @Test
    void aPlayOfSomethingAlreadyPlayingIsStillAnInstruction() {
        final AnimationHolder holder = holder();
        holder.play(animation("slam"));
        holder.drain();

        assertTrue(holder.play(animation("slam")));

        assertEquals(1, holder.drain().pendingCount(),
                "a restart is a real instruction, which is the one place this seam differs from a bone"
                        + " hold — whose whole contract is that an unchanged hold publishes nothing");
    }

    @Test
    void aDrainWithNothingPendingStoresNothingAndReturnsTheSameValue() {
        final AnimationHolder holder = holder();
        final AnimationRequests before = holder.current();

        final AnimationRequests drained = holder.drain();

        assertSame(before, drained,
                "the quiet case is one volatile read and no store at all, which is what keeps the step"
                        + " allocation-free");
        assertSame(before, holder.current());
    }

    // ------------------------------------------------------------------ stopping

    @Test
    void aStopOfSomethingThatIsNotPlayingIsRefused() {
        assertFalse(holder().stop("nothing"));
    }

    @Test
    void aStopIsVisibleToTheCallerImmediatelyAndReachesTheStage() {
        final AnimationHolder holder = holder();
        holder.play(animation("slam"));
        holder.drain();

        assertTrue(holder.stop("slam"));

        assertFalse(holder.isPlaying("slam"));
        assertEquals(1, holder.drain().pendingCount());
    }

    @Test
    void aStopOfAPlayTheStageHasNotSeenYetStillWorks() {
        final AnimationHolder holder = holder();
        holder.play(animation("slam"));

        assertTrue(holder.stop("slam"),
                "the two instructions are drained in the order they were given, so the net effect is that"
                        + " nothing plays");

        final AnimationRequests drained = holder.drain();
        assertEquals(2, drained.pendingCount());
        assertFalse(holder.isPlaying("slam"));
    }

    @Test
    void stopAllStopsEverythingInOneSwap() {
        final AnimationHolder holder = holder();
        holder.play(animation("one"));
        holder.play(animation("two"));
        holder.drain();

        assertEquals(2, holder.stopAll());

        assertEquals(Set.of(), holder.playing());
        assertEquals(2, holder.drain().pendingCount(),
                "one instruction per name, published together, so the stage sees every stop in the same"
                        + " step");
        assertEquals(0, holder.stopAll());
    }

    // ------------------------------------------------------------------ the ceiling

    @Test
    void aPlayPastTheConcurrencyCeilingIsRefusedAtTheDoor() {
        final AnimationHolder holder = new AnimationHolder(() -> 2);
        assertTrue(holder.play(animation("one")));
        assertTrue(holder.play(animation("two")));

        assertFalse(holder.play(animation("three")),
                "refused with a FALSE the published api can report, rather than accepted and dropped a"
                        + " step later by a stage that answers nobody");

        assertEquals(Set.of("one", "two"), holder.playing());
    }

    @Test
    void theCeilingCountsWhatIsPendingAsWellAsWhatIsPlaying() {
        final AnimationHolder holder = new AnimationHolder(() -> 1);
        holder.play(animation("one"));

        assertFalse(holder.play(animation("two")),
                "counted against the projection, so the ceiling holds for a model whose simulation has not"
                        + " stepped yet — a deferred spawn, where the reported set is still empty");
    }

    @Test
    void restartingSomethingAlreadyPlayingConsumesNoSlot() {
        final AnimationHolder holder = new AnimationHolder(() -> 1);
        holder.play(animation("slam"));
        holder.drain();

        assertTrue(holder.play(animation("slam")),
                "a restart occupies the slot it already had, so a boss at the ceiling can still swing"
                        + " again");
    }

    @Test
    void theCeilingIsReReadOnEveryPlaySoAReloadTakesEffect() {
        final AtomicInteger ceiling = new AtomicInteger(1);
        final AnimationHolder holder = new AnimationHolder(ceiling::get);
        holder.play(animation("one"));
        assertFalse(holder.play(animation("two")));

        ceiling.set(4);

        assertTrue(holder.play(animation("two")),
                "configuration is hot-reloadable, and the read is on the play rather than on the step, so"
                        + " nothing was added to the hot path to get it");
    }

    @Test
    void loweringTheCeilingKillsNothingAlreadyPlaying() {
        final AtomicInteger ceiling = new AtomicInteger(4);
        final AnimationHolder holder = new AnimationHolder(ceiling::get);
        holder.play(animation("one"));
        holder.play(animation("two"));
        holder.play(animation("three"));
        holder.drain();

        ceiling.set(1);

        assertEquals(Set.of("one", "two", "three"), holder.playing(),
                "stopping a boss mid-swing because an operator edited a budget is a half-applied change"
                        + " nobody asked for; the new ceiling governs the next play");
        assertFalse(holder.play(animation("four")));
    }

    // ------------------------------------------------------------------ reporting back

    @Test
    void aReportReplacesTheLiveSetAndKeepsAnythingThatArrivedSince() {
        final AnimationHolder holder = holder();
        holder.play(animation("slam"));
        holder.drain();
        holder.play(animation("twitch"));

        holder.report(Set.of("slam"));

        assertTrue(holder.isPlaying("twitch"),
                "a play racing a report is not lost: the report replaces the live set and leaves the"
                        + " instruction queue alone");
        assertTrue(holder.isPlaying("slam"));
    }

    @Test
    void aReportEqualToWhatIsAlreadyPublishedStoresNothing() {
        final AnimationHolder holder = holder();
        holder.play(animation("slam"));
        holder.drain();
        final Set<String> published = holder.playing();

        holder.report(Set.of("slam"));

        assertSame(published, holder.playing(),
                "identity-stable while nothing changes, so a consumer may read playingPoseAnimations()"
                        + " every tick and a steadily playing model republishes nothing");
    }

    @Test
    void aReportOfNothingEmptiesTheLiveSet() {
        final AnimationHolder holder = holder();
        holder.play(animation("slam"));
        holder.drain();

        holder.report(Set.of());

        assertFalse(holder.isPlaying("slam"));
        assertEquals(0, holder.count());
    }

    // ------------------------------------------------------------------ names

    /**
     * The holder keys a name exactly as {@link PoseAnimationLibrary} looks one up.
     *
     * <p>Asserted <strong>behaviourally</strong> rather than by comparing two copies of one expression,
     * because that is the thing that can drift: the library's lookup is private to it, so this fetches an
     * animation from a real library under one spelling and then stops it under another. A canonicalisation
     * that diverged would make {@code stopPoseAnimation} silently fail for every name whose file was not
     * written in lower case.
     */
    @Test
    void aNameIsKeyedTheWayTheLibraryKeysIt() {
        final PoseAnimation slam = AnimationFixtures.sweep("Slam", RIG, "arm", 20, 90F);
        final PoseAnimationLibrary library = new PoseAnimationLibrary(Map.of("slam", slam));
        final AnimationHolder holder = holder();

        holder.play(library.get("SLAM").orElseThrow());

        assertTrue(holder.isPlaying("slam"));
        assertTrue(holder.isPlaying("SLAM"));
        assertTrue(holder.isPlaying("  Slam  "));
        assertEquals(library.names(), holder.playing(),
                "and the published set is in the library's own keying, so the two cannot disagree about"
                        + " what a consumer may ask for");
        assertTrue(holder.stop("sLaM"));
    }
}
