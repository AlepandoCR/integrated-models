package pandastic.studio.models.api.animation;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * How one segment of a continuous channel gets from its start value to its end value.
 *
 * <h2>The easing belongs to the keyframe a segment ENDS at</h2>
 * Which is how an animator says "ease <em>into</em> this pose", and which makes the first keyframe's
 * easing meaningless rather than ambiguous. Read off the start instead, the same word would mean
 * "leaving" on one keyframe and "arriving" on the next.
 *
 * <h2>There is no spline, and that is a decision rather than an omission</h2>
 * A Catmull-Rom segment overshoots, and an overshoot on a bone angle can leave the per-axis
 * {@link pandastic.studio.models.api.rig.AxisLimits} the rig declared — which the solver then clamps,
 * producing a visible hitch the file does not describe. An author who wants overshoot writes the
 * overshoot as a keyframe, which is explicit, bounded and visible in a plot. This is the same argument
 * {@code driftEntryOvershoot} is a configuration key rather than a curve shape for.
 *
 * <h2>{@link #STEP} is not an easing in the usual sense</h2>
 * It holds the segment's <em>start</em> value for the segment's whole length and then jumps, which is
 * what {@code apply} returning a constant zero expresses. It exists so that an author who wants a snap
 * can say so, rather than getting one by accident from a segment shorter than the emission interval —
 * and so the loader's "this segment is shorter than one emission" warning has something to recommend.
 *
 * <p>A stepped channel ({@link PoseChannel#isStepped()}) ignores easing entirely: a glow cannot be 30%
 * on. Declaring one there is a warning rather than an error, because the file still means exactly one
 * thing.
 */
public enum Easing {

    /** Constant rate. The default for a keyframe that names no easing. */
    LINEAR("linear"),

    /** Hold the segment's start value for its whole length, then jump. A deliberate snap. */
    STEP("step"),

    /** Starts slowly. For leaving a pose. */
    EASE_IN("ease-in"),

    /** Arrives slowly. For settling into a pose. */
    EASE_OUT("ease-out"),

    /** Both ends slow, the middle fast. For a move that reads as one gesture. */
    EASE_IN_OUT("ease-in-out");

    /** How many easings there are, for a caller sizing an array. */
    public static final int COUNT = values().length;

    private final @NotNull String key;

    Easing(@NotNull String key) {
        this.key = key;
    }

    /**
     * The spelling a file uses.
     *
     * @return the key, lower-cased and hyphenated
     */
    public @NotNull String key() {
        return this.key;
    }

    /**
     * The eased position inside a segment.
     *
     * @param progress the linear position in the segment, in {@code [0, 1]}. Values outside the range
     *                 are clamped rather than extrapolated: an easing is a reparametrisation of a
     *                 segment and has no meaning past its ends, and extrapolating one would be a
     *                 silent overshoot of exactly the kind this enum declines to offer
     * @return the eased position, in {@code [0, 1]}
     */
    @Contract(pure = true)
    public float apply(float progress) {
        final float clamped = Math.clamp(progress, 0F, 1F);
        return switch (this) {
            case LINEAR -> clamped;
            // Zero for the whole segment, which holds the start value until the next keyframe replaces
            // it. Not 1 at the end: the keyframe itself is sampled by the "at or past the last key"
            // branch rather than by a segment, so a trailing 1 would only ever double-count the arrival.
            case STEP -> 0F;
            case EASE_IN -> clamped * clamped;
            case EASE_OUT -> 1F - (1F - clamped) * (1F - clamped);
            case EASE_IN_OUT -> clamped * clamped * (3F - 2F * clamped);
        };
    }

    /**
     * The easing {@code name} spells, or {@code null} if it spells none.
     *
     * <p>{@code null} rather than a fallback, and the caller is expected to make it an <strong>error</strong>:
     * an easing changes what the file <em>means</em>, so quietly substituting {@link #LINEAR} would leave
     * the author believing a curve is in force that is not. That is {@code kind:}'s rule in the rig format,
     * applied to the one other key here that selects behaviour rather than tuning it.
     *
     * @param name the spelling, in any case, with {@code -} and {@code _} interchangeable
     * @return the easing, or {@code null}
     */
    @Contract(pure = true)
    public static @Nullable Easing parse(@Nullable String name) {
        if (name == null) {
            return null;
        }
        final String canonical = canonical(name);
        for (final Easing easing : values()) {
            if (canonical(easing.key).equals(canonical)) {
                return easing;
            }
        }
        return null;
    }

    /**
     * Every spelling, for a diagnostic that has to say what was expected.
     *
     * @return the keys, comma-separated, in declaration order
     */
    @Contract(pure = true)
    public static @NotNull String keys() {
        final StringBuilder joined = new StringBuilder();
        for (final Easing easing : values()) {
            if (!joined.isEmpty()) {
                joined.append(", ");
            }
            joined.append(easing.key);
        }
        return joined.toString();
    }

    /** Lower-cased with separators stripped, so one easing has one meaning however it is typed. */
    private static @NotNull String canonical(@NotNull String name) {
        return name.trim().toLowerCase(Locale.ROOT).replace("-", "").replace("_", "");
    }
}
