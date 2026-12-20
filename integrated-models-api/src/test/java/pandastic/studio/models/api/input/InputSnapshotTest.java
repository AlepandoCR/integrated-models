package pandastic.studio.models.api.input;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A snapshot is the value that crosses a thread boundary, so the only two things worth asserting about
 * it are that it cannot be changed after publication and that it answers the timing questions a
 * combination asks.
 *
 * <p>The immutability test is not ceremony. The capture layer owns mutable per-key arrays that it folds
 * every observation into, and it publishes <em>copies</em> of them; a snapshot that aliased those
 * arrays would appear to change under a reader that was holding it for a whole control step, which is
 * precisely the mixed-generation read the whole publication design exists to make impossible.
 */
@DisplayName("InputSnapshot")
final class InputSnapshotTest {

    private static final long SECOND = 1_000_000_000L;

    /** Any tuning: every assertion below states its own duration rather than leaning on these. */
    private static final InputTuning TUNING = InputTuning.ofMillis(250L, 500L, 250L);

    @Test
    @DisplayName("the timing arrays are copied in, so a later write by the capture layer is not visible")
    void arraysAreCopied() {
        final long[] downSince = new long[InputKey.COUNT];
        final long[] gaps = new long[InputKey.COUNT];
        Arrays.fill(gaps, InputTrace.NO_EARLIER_PRESS);
        downSince[InputKey.SNEAK.bit()] = SECOND;

        final InputSnapshot snapshot = InputSnapshot.of(
                InputState.of(InputKey.SNEAK), InputState.NONE, 2L * SECOND, downSince, gaps, 1L);

        assertEquals(SECOND, snapshot.heldNanos(InputKey.SNEAK));

        // The capture layer keeps folding into its own arrays. The published snapshot must not move.
        downSince[InputKey.SNEAK.bit()] = 0L;
        gaps[InputKey.SNEAK.bit()] = 1L;

        assertEquals(SECOND, snapshot.heldNanos(InputKey.SNEAK));
        assertEquals(InputTrace.NO_EARLIER_PRESS, snapshot.lastPressGapNanos(InputKey.SNEAK));
    }

    @Test
    @DisplayName("a hold is only measured for a key that is down")
    void heldOnlyWhileDown() {
        final long[] downSince = new long[InputKey.COUNT];
        downSince[InputKey.FORWARD.bit()] = 0L;

        final InputSnapshot snapshot = InputSnapshot.of(
                InputState.NONE, InputState.of(InputKey.FORWARD), SECOND,
                downSince, new long[InputKey.COUNT], 3L);

        // The press time is still in the array; the key is up, so the answer is zero rather than "a
        // second". A released key that reported a growing hold would make hold() match after release.
        assertEquals(0L, snapshot.heldNanos(InputKey.FORWARD));
        assertTrue(snapshot.justReleased(InputKey.FORWARD));
        assertFalse(snapshot.justPressed(InputKey.FORWARD));
    }

    @Test
    @DisplayName("edges come from the state pair, with no history needed")
    void edges() {
        final InputSnapshot snapshot = InputSnapshot.ofFlags(
                InputState.of(InputKey.JUMP), InputState.of(InputKey.SNEAK), SECOND);

        assertTrue(snapshot.justPressed(InputKey.JUMP));
        assertTrue(snapshot.justReleased(InputKey.SNEAK));
        assertFalse(snapshot.justPressed(InputKey.SNEAK));
        assertFalse(snapshot.justReleased(InputKey.JUMP));
    }

    @Test
    @DisplayName("ofFlags answers no hold and no earlier press, which is honest rather than lossy")
    void flagsOnlyHasNoHistory() {
        final InputSnapshot snapshot = InputSnapshot.ofFlags(
                InputState.of(InputKey.SNEAK), InputState.NONE, SECOND);

        assertEquals(0L, snapshot.heldNanos(InputKey.SNEAK));
        assertEquals(InputTrace.NO_EARLIER_PRESS, snapshot.lastPressGapNanos(InputKey.SNEAK));
        // Which means a hold or a double tap evaluated against it does not match, and that is the
        // correct answer for a caller that has observed no history.
        assertFalse(InputCombination.hold(InputKey.SNEAK).matches(snapshot, tuning()));
        assertFalse(InputCombination.doubleTap(InputKey.SNEAK).matches(snapshot, tuning()));
    }

    @Test
    @DisplayName("the idle snapshot holds nothing and knows no slot")
    void idle() {
        assertEquals(InputState.NONE, InputSnapshot.IDLE.state());
        assertEquals(InputState.NONE, InputSnapshot.IDLE.previous());
        assertEquals(InputState.UNKNOWN_HOTBAR_SLOT, InputSnapshot.IDLE.hotbarSlot());
        assertEquals(0L, InputSnapshot.IDLE.sequence());
        for (final InputKey key : InputKey.values()) {
            assertFalse(InputSnapshot.IDLE.isDown(key));
            assertEquals(0L, InputSnapshot.IDLE.heldNanos(key));
            assertEquals(InputTrace.NO_EARLIER_PRESS, InputSnapshot.IDLE.lastPressGapNanos(key));
        }
    }

    @Test
    @DisplayName("a snapshot read later reports the longer hold, with everything else unchanged")
    void readingLaterGrowsTheHold() {
        // The defect this exists for: a publication happens when the input changes, so a key held for
        // ten seconds has a publication ten seconds old and heldNanos measured against it reads nearly
        // zero. A poller asks for the input "as of now", which is the only reading under which a hold
        // threshold can ever be reached by holding a key.
        final long[] downSince = new long[InputKey.COUNT];
        downSince[InputKey.FORWARD.bit()] = SECOND;
        final InputSnapshot published = InputSnapshot.of(
                InputState.of(InputKey.FORWARD), InputState.NONE, SECOND,
                downSince, new long[InputKey.COUNT], 7L);

        final InputSnapshot later = published.observedAt(SECOND + 10L * SECOND);

        assertAll(
                () -> assertEquals(0L, published.heldNanos(InputKey.FORWARD),
                        "at the publication the key had just gone down"),
                () -> assertEquals(10L * SECOND, later.heldNanos(InputKey.FORWARD),
                        "ten seconds later it has been down for ten seconds"),
                () -> assertEquals(published.state(), later.state()),
                () -> assertEquals(published.previous(), later.previous()),
                () -> assertEquals(7L, later.sequence(),
                        "restamping is not an observation, so it must not look like one")
        );
    }

    @Test
    @DisplayName("a lingering momentary input keeps its own duration across a restamp")
    void readingLaterDoesNotTurnAClickIntoAHold() {
        // InputKind.PULSE states, in the published api, that heldNanos for a momentary key is never more
        // than the gap between two publications and that a hold on one can never match. A pulse bit is
        // deliberately left in the published state for its visibility window so a poller can see a click
        // it would otherwise step over, so restamping the whole snapshot at the read would grow that
        // bit's hold from the click to the read — and a hold(ATTACK, anything-under-the-window) would
        // then match a single click.
        final long[] downSince = new long[InputKey.COUNT];
        downSince[InputKey.ATTACK.bit()] = SECOND;
        downSince[InputKey.FORWARD.bit()] = SECOND;
        final InputSnapshot click = InputSnapshot.of(
                InputState.of(InputKey.ATTACK, InputKey.FORWARD), InputState.of(InputKey.FORWARD),
                SECOND, downSince, new long[InputKey.COUNT], 3L);

        final InputSnapshot later = click.observedAt(SECOND + SECOND / 4L);

        assertAll(
                () -> assertEquals(0L, later.heldNanos(InputKey.ATTACK),
                        "a click has no duration, however long ago it was read"),
                () -> assertFalse(
                        InputCombination.hold(InputKey.ATTACK, SECOND / 8L).matches(later, TUNING),
                        "a hold on a momentary input must stay unsatisfiable"),
                () -> assertEquals(SECOND / 4L, later.heldNanos(InputKey.FORWARD),
                        "the held key beside it still grows"),
                () -> assertTrue(later.isDown(InputKey.ATTACK),
                        "the pulse is still visible to the poller; only its duration is pinned")
        );
    }

    @Test
    @DisplayName("restamping a snapshot with nothing down answers the same object")
    void readingLaterIsFreeWhenNothingIsHeld() {
        // Which is what keeps a vehicle whose rider is pressing nothing allocation-free, and what keeps
        // IDLE identical to itself so a caller may compare it by reference.
        assertSame(InputSnapshot.IDLE, InputSnapshot.IDLE.observedAt(10L * SECOND));

        final InputSnapshot held = InputSnapshot.ofFlags(
                InputState.of(InputKey.FORWARD), InputState.NONE, SECOND);
        assertSame(held, held.observedAt(SECOND),
                "an instant that is not later is not a new reading");
        assertSame(held, held.observedAt(SECOND - 1L),
                "nor is one that went backwards");
    }

    @Test
    @DisplayName("equality covers the timing arrays, not just the flags")
    void equality() {
        final long[] gaps = new long[InputKey.COUNT];
        final long[] otherGaps = new long[InputKey.COUNT];
        otherGaps[InputKey.FORWARD.bit()] = 42L;

        final InputSnapshot first = InputSnapshot.of(
                InputState.NONE, InputState.NONE, SECOND, new long[InputKey.COUNT], gaps, 1L);
        final InputSnapshot same = InputSnapshot.of(
                InputState.NONE, InputState.NONE, SECOND, new long[InputKey.COUNT], gaps, 1L);
        final InputSnapshot different = InputSnapshot.of(
                InputState.NONE, InputState.NONE, SECOND, new long[InputKey.COUNT], otherGaps, 1L);

        assertEquals(first, same);
        assertEquals(first.hashCode(), same.hashCode());
        assertNotEquals(first, different);
    }

    @Test
    @DisplayName("an array of the wrong length is refused")
    void lengthIsChecked() {
        assertThrows(IllegalArgumentException.class, () -> InputSnapshot.of(
                InputState.NONE, InputState.NONE, 0L, new long[1], new long[InputKey.COUNT], 0L));
        assertThrows(IllegalArgumentException.class, () -> InputSnapshot.of(
                InputState.NONE, InputState.NONE, 0L, new long[InputKey.COUNT], new long[1], 0L));
    }

    private static InputTuning tuning() {
        return InputTuning.ofMillis(250L, 500L, 250L);
    }
}
