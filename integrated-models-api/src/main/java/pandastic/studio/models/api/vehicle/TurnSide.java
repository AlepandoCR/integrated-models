package pandastic.studio.models.api.vehicle;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

/**
 * Which way round a vehicle is going: nowhere, to its left, or to its right.
 *
 * <h2>Why an enum and not the sign of a float</h2>
 * Because the thing being published is a <em>decision</em> and not a magnitude. A drift is on or off and
 * has a side; expressed as a float it would be a value nothing bounds, three of whose states mean
 * something and whose other four billion mean nothing, and {@code -0.0} would be a fourth state that
 * compares unequal to zero while being arithmetically indistinguishable from it. An enum has exactly the
 * three values the question has, and a {@code switch} over it is exhaustive.
 *
 * <h2>The sign convention is Minecraft's yaw, everywhere</h2>
 * {@link #sign()} answers {@code +1} for {@link #RIGHT}, because the server measures yaw clockwise from
 * due south and turning right is therefore an <em>increase</em>. That is the same convention
 * {@link VehicleSteering#turn()} uses, so a side and a turn axis can be multiplied together without
 * either one being flipped first — which is the whole reason the convention is stated here rather than
 * left to each reader. It is deliberately <em>not</em> the body-frame convention
 * {@link VehicleSteering#strafe()} uses, where left is positive; see
 * {@link VehicleSteering#steeredSide()} for the one place the two meet.
 */
public enum TurnSide {

    /** Not going round either way: straight ahead, stopped, or two opposing keys held together. */
    NONE,

    /** Round to the vehicle's left, which is a decreasing yaw. */
    LEFT,

    /** Round to the vehicle's right, which is an increasing yaw. */
    RIGHT;

    /**
     * This side as a multiplier in the yaw convention: {@code +1} right, {@code -1} left, {@code 0}
     * neither.
     *
     * <p>Not a tunable and not a lookup table: the three values are the multiplicative identity, its
     * negation and the additive identity, which is {@link VehicleSteering#turn()}'s own alphabet.
     *
     * @return {@code -1}, {@code 0} or {@code +1}
     */
    @Contract(pure = true)
    public int sign() {
        return switch (this) {
            case NONE -> 0;
            case LEFT -> -1;
            case RIGHT -> 1;
        };
    }

    /**
     * Whether this names a side at all, which is what "is drifting" reduces to once a side is published.
     *
     * @return whether this is not {@link #NONE}
     */
    @Contract(pure = true)
    public boolean isSide() {
        return this != NONE;
    }

    /**
     * The side {@code signed} points to, in the yaw convention.
     *
     * <p>Zero, negative zero and {@code NaN} all answer {@link #NONE}. The first two because they are the
     * same number and a side taken from the sign bit of a zero would be a side nobody asked for — exactly
     * the hazard {@link VehicleSteering} folds its own negative zeroes for; the third because a side
     * derived from an undefined input is undefined, and {@link #NONE} is the only answer that cannot
     * make something downstream lean.
     *
     * @param signed any float, in the convention where positive is to the right
     * @return the side, or {@link #NONE} for zero, negative zero and {@code NaN}
     */
    @Contract(pure = true)
    public static @NotNull TurnSide ofSign(float signed) {
        if (!Float.isFinite(signed) || signed == 0F) {
            return NONE;
        }
        return signed > 0F ? RIGHT : LEFT;
    }
}
