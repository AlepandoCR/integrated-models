package pandastic.studio.models.api.animation;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

import java.util.Locale;

/**
 * One instant of one channel: a value the curve passes through, at a whole tick.
 *
 * <h2>Whole ticks, and the evaluation is still continuous</h2>
 * The grid is integral because every duration in this project is already in ticks — the interpolation
 * window, the blend times, {@code boostDurationTicks}, {@code driftFlipTicks}, {@code stepDurationTicks} —
 * and the client's own quantum is a tick. Seconds would have an author write {@code 0.35} and get seven.
 * A keyframe at {@code t: 10} is nevertheless a <em>point the curve passes through</em> and not a frame
 * that is displayed: the stage samples at the simulation rate, which is three times the client's, so
 * every segment is evaluated at fractional tick positions.
 *
 * <h2>Three shapes, because the channels carry three kinds of value</h2>
 * Sealed rather than one record with a nullable payload for each kind, so that "a glow keyframe with a
 * rotation in it" is unrepresentable rather than refused: the loader builds the shape the channel
 * declares, and a stage switching on the channel cannot reach a value of the wrong type. {@link Flag} and
 * {@link Tint} report {@link Easing#STEP} rather than refusing an easing, because a stepped channel is
 * already a step — the loader warns about a declared one instead, since the file still means exactly one
 * thing.
 */
public sealed interface Keyframe permits Keyframe.Vector, Keyframe.Flag, Keyframe.Tint {

    /**
     * When this keyframe happens, in ticks from the animation's start.
     *
     * @return the tick, at or above zero
     */
    int tick();

    /**
     * How the segment <em>ending</em> at this keyframe gets here.
     *
     * @return the easing; always {@link Easing#STEP} for a stepped channel
     */
    @NotNull Easing easing();

    /**
     * A keyframe of a continuous channel: three components, in the channel's own unit.
     *
     * <p>Degrees for {@link PoseChannel#ROTATE}, a multiplier for {@link PoseChannel#SCALE}. Components a
     * file does not name arrive here already filled with {@link PoseChannel#neutral()}, because a keyframe
     * is a pose of its channel rather than a patch on the previous one — so this type never has to
     * represent "unset", and nothing downstream has to decide what unset means.
     *
     * @param tick   when it happens
     * @param easing how the segment ending here gets here
     * @param x      the first component: pitch, or the x scale
     * @param y      the second component: yaw, or the y scale
     * @param z      the third component: roll, or the z scale
     */
    record Vector(int tick, @NotNull Easing easing, float x, float y, float z) implements Keyframe {

        public Vector {
            requireTick(tick);
            requireFinite("x", x);
            requireFinite("y", y);
            requireFinite("z", z);
        }

        /**
         * The component at {@code axis}.
         *
         * @param axis 0, 1 or 2
         * @return the component
         * @throws IndexOutOfBoundsException if {@code axis} names no component
         */
        @Contract(pure = true)
        public float component(int axis) {
            return switch (axis) {
                case 0 -> this.x;
                case 1 -> this.y;
                case 2 -> this.z;
                default -> throw new IndexOutOfBoundsException(
                        "A continuous keyframe has three components, asked for " + axis);
            };
        }
    }

    /**
     * A keyframe of {@link PoseChannel#GLOW} or {@link PoseChannel#VISIBLE}.
     *
     * @param tick  when it happens
     * @param value what the state becomes at that tick, and stays until the next keyframe
     */
    record Flag(int tick, boolean value) implements Keyframe {

        public Flag {
            requireTick(tick);
        }

        @Override
        public @NotNull Easing easing() {
            return Easing.STEP;
        }
    }

    /**
     * A keyframe of {@link PoseChannel#TINT}.
     *
     * <p>The colour is packed as {@code 0xRRGGBB} rather than carried as a string, so that two spellings
     * of one colour are one value and a comparison for "did the tint change" is an {@code int} compare. A
     * file writes {@code #rrggbb}, with or without the hash, or {@code none}.
     *
     * @param tick when it happens
     * @param rgb  the colour as {@code 0xRRGGBB}, or {@link #NONE} to clear
     */
    record Tint(int tick, int rgb) implements Keyframe {

        /**
         * The value of {@link #rgb()} meaning "no tint".
         *
         * <p>A negative sentinel rather than a nullable box, which is the structural-literal category this
         * project already uses for {@code RigBone.NO_PARENT}: no legal {@code 0xRRGGBB} is negative, so the
         * sign carries the distinction and nothing has to allocate to express "cleared".
         */
        public static final int NONE = -1;

        /** The largest legal colour, i.e. white. */
        public static final int MAX_RGB = 0xFFFFFF;

        public Tint {
            requireTick(tick);
            if (rgb != NONE && (rgb < 0 || rgb > MAX_RGB)) {
                throw new IllegalArgumentException(
                        "A tint must be 0x000000..0xFFFFFF or NONE but was " + rgb);
            }
        }

        /**
         * Whether this keyframe clears the tint rather than setting one.
         *
         * @return {@code true} when there is no colour
         */
        public boolean isNone() {
            return this.rgb == NONE;
        }

        /**
         * The colour as a file writes it.
         *
         * @return {@code "none"}, or {@code "#rrggbb"} lower-cased
         */
        @Contract(pure = true)
        public @NotNull String format() {
            return this.rgb == NONE
                    ? "none"
                    : String.format(Locale.ROOT, "#%06x", this.rgb);
        }

        @Override
        public @NotNull Easing easing() {
            return Easing.STEP;
        }
    }

    /**
     * Refuses a tick that is not a tick.
     *
     * <p>Declared once, here, because all three shapes owe the same refusal and a negative tick is the one
     * mistake that would otherwise be silent: a keyframe before the start is never reached by the sampler,
     * so the author's first pose would simply not be the pose they see.
     *
     * @param tick the tick to check
     * @throws IllegalArgumentException if it is negative
     */
    static void requireTick(int tick) {
        if (tick < 0) {
            throw new IllegalArgumentException(
                    "A keyframe happens at or after the animation's start, but t was " + tick);
        }
    }

    /**
     * Refuses a component that is not a number.
     *
     * <p>Declared here for the reason {@code Model.requireFiniteRotation} is declared on {@code Model}: a
     * {@code NaN} accepted at load surfaces as a bone that vanishes or swallows the screen, on a thread
     * that is not this one, with nothing left that names the file.
     *
     * @param axis  the component's name, for the message
     * @param value the value to check
     * @throws IllegalArgumentException if it is not finite
     */
    static void requireFinite(@NotNull String axis, float value) {
        if (!Float.isFinite(value)) {
            throw new IllegalArgumentException(
                    "A keyframe component must be finite but " + axis + " was " + value);
        }
    }
}
