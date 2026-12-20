package pandastic.studio.models.api.input;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

/**
 * The three durations a combination is judged against, as one immutable value.
 *
 * <h2>Why they are not on the combination</h2>
 * Because they are the operator's, not the consumer's. How long two taps may be apart and still count
 * as a double tap is a statement about human hands and about the server's latency, which the plugin
 * shipping a vehicle cannot know and the operator can measure. So a combination declares its
 * <em>shape</em> and this declares the <em>timing</em>, and the two meet in
 * {@link InputCombination#matches(InputTrace, InputTuning)}.
 *
 * <p>A consumer that genuinely needs its own figure can still state one —
 * {@link InputCombination#doubleTap(InputKey, long)} and {@link InputCombination#hold(InputKey, long)}
 * take an explicit duration, and that is the same kind of declaration a vehicle profile's coefficients
 * are: a statement about <em>this</em> control scheme rather than about the server. What is not
 * available is a default written in a source file, which is why there is no no-argument constructor
 * here and no constant holding "the usual" window.
 *
 * <h2>Nanoseconds</h2>
 * The file is in milliseconds, because an operator thinks in milliseconds; the conversion happens once
 * where the file is read. Everything downstream compares against a monotonic clock, and a millisecond
 * figure would have to be widened on every comparison.
 *
 * <h2>There is no staleness window here, and that is deliberate</h2>
 * There was one until 2.0.0 and it was a design fault, not a mistuning. It measured the age of the last
 * <em>publication</em>, and a publication happens only when the input changes — so a player holding
 * forward steadily produced no new timestamp and their input was discarded as "stale" while they were
 * sitting there holding it. No value could have separated the two cases, because at the packet level
 * "held steadily" and "client gone" look identical: neither sends anything. Connection liveness is
 * answered by the player leaving the server and seat occupancy by the seat emptying, both of which are
 * events rather than durations. See {@code PlayerInputController.snapshot}.
 *
 * @param doubleTapWindowNanos longest gap between two presses of a key that still counts as a double
 *                             tap
 * @param holdThresholdNanos   how long a key must be down for an unqualified
 *                             {@link InputCombination#hold(InputKey)} to match
 * @param repeatIntervalNanos  shortest interval at which a still-matching combination is dispatched
 *                             again. A combination that keeps matching across a run of publications —
 *                             "sneak held" while the player turns, taps and jumps — would otherwise be
 *                             dispatched on every one of them
 */
public record InputTuning(
        long doubleTapWindowNanos,
        long holdThresholdNanos,
        long repeatIntervalNanos
) {

    /**
     * Nanoseconds in a millisecond.
     *
     * <p>A mathematical fact — an SI unit conversion — in the same category as
     * {@code NANOS_PER_SECOND}.
     */
    public static final long NANOS_PER_MILLISECOND = 1_000_000L;

    public InputTuning {
        requirePositive(doubleTapWindowNanos, "doubleTapWindowNanos");
        requirePositive(holdThresholdNanos, "holdThresholdNanos");
        requirePositive(repeatIntervalNanos, "repeatIntervalNanos");
    }

    private static void requirePositive(long value, @NotNull String name) {
        if (value <= 0L) {
            // Zero is not a weaker setting, it is a different behaviour: a zero double-tap window can
            // never match and a zero repeat interval dispatches on every publication, which is the
            // flood this field exists to bound. Refusing it keeps the configured number and the
            // observed behaviour the same statement.
            throw new IllegalArgumentException(name + " must be positive but was " + value);
        }
    }

    /**
     * The tuning these three millisecond figures describe.
     *
     * <p>The form the configuration layer uses, and the form a test reads: {@code ofMillis(250, 500,
     * 250)} is legible where three nine-digit nanosecond literals are not.
     *
     * @param doubleTapWindowMillis the double-tap window
     * @param holdThresholdMillis   the default hold threshold
     * @param repeatIntervalMillis  the repeat interval
     * @return the tuning
     */
    @Contract(value = "_, _, _ -> new", pure = true)
    public static @NotNull InputTuning ofMillis(
            long doubleTapWindowMillis,
            long holdThresholdMillis,
            long repeatIntervalMillis
    ) {
        return new InputTuning(
                doubleTapWindowMillis * NANOS_PER_MILLISECOND,
                holdThresholdMillis * NANOS_PER_MILLISECOND,
                repeatIntervalMillis * NANOS_PER_MILLISECOND);
    }
}
