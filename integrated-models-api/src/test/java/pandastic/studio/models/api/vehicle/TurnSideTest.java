package pandastic.studio.models.api.vehicle;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Three values and a sign, which is almost nothing — except that the sign convention is the one thing in
 * the drift that cannot be inspected at runtime.
 *
 * <p>Get it backwards and every drifting vehicle leans the wrong way, turns the wrong way and scrubs the
 * wrong ski, all consistently, which reads as a deliberate design choice rather than as a bug. So the
 * convention is pinned here against the one other place it has to agree with:
 * {@link VehicleSteering#turn()}, where positive is also a turn to the right because Minecraft measures
 * yaw clockwise.
 */
class TurnSideTest {

    @Test
    void theSignIsTheYawConvention() {
        assertAll(
                () -> assertEquals(1, TurnSide.RIGHT.sign()),
                () -> assertEquals(-1, TurnSide.LEFT.sign()),
                () -> assertEquals(0, TurnSide.NONE.sign())
        );
    }

    @Test
    void theSignAgreesWithTheTurnAxisItWasTakenFrom() {
        // The whole point of the convention. A rider holding the right-hand key under TURNING gets a
        // positive turn axis, and the side taken from it has to multiply the same way round.
        final VehicleSteering right = VehicleSteering.of(
                RiderIntent.ofBits(RiderIntent.RIGHT_BIT), ControlScheme.TURNING);

        assertAll(
                () -> assertEquals(1F, right.turn()),
                () -> assertEquals(TurnSide.RIGHT, right.steeredSide()),
                () -> assertEquals(1, right.steeredSide().sign())
        );
    }

    @Test
    void ofSignRoundTripsAndFoldsEveryKindOfZero() {
        assertAll(
                () -> assertSame(TurnSide.RIGHT, TurnSide.ofSign(1F)),
                () -> assertSame(TurnSide.LEFT, TurnSide.ofSign(-1F)),
                () -> assertSame(TurnSide.RIGHT, TurnSide.ofSign(1.0E-30F)),
                () -> assertSame(TurnSide.NONE, TurnSide.ofSign(0F)),
                // The one that would otherwise be a fourth state: negating a zero yields -0.0, and the
                // steering's turn axis is a negation of its sideways one.
                () -> assertSame(TurnSide.NONE, TurnSide.ofSign(-0.0F)),
                () -> assertSame(TurnSide.NONE, TurnSide.ofSign(Float.NaN))
        );
    }

    @Test
    void onlyNoneIsNotASide() {
        assertAll(
                () -> assertFalse(TurnSide.NONE.isSide()),
                () -> assertTrue(TurnSide.LEFT.isSide()),
                () -> assertTrue(TurnSide.RIGHT.isSide())
        );
    }
}
