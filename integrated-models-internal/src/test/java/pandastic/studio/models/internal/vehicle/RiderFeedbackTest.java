package pandastic.studio.models.internal.vehicle;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The measured ground speed: the arithmetic, and the four kinds of step that cannot measure.
 *
 * <p>Pure, so none of it needs a host, an entity or a thread — which is the whole reason the measurement
 * is a static rather than four lines inside the control step.
 */
class RiderFeedbackTest {

    private static final float EPSILON = 1.0E-6F;

    /** The furthest an in-place write may reach in these tests. Deliberately not a shipped default. */
    private static final float MAX_LOCAL = 2F;

    @Test
    void aStepThatTravelledPublishesWhatItAchieved() {
        // Three blocks east over four ticks is three quarters of a block a tick.
        assertEquals(0.75F, RiderFeedback.groundSpeed(3D, 0D, 4F, 4F, 99F), EPSILON);
    }

    @Test
    void theFigureIsHorizontalOnly() {
        // There is no vertical argument at all, and that is the test: a climbing vehicle is not
        // travelling faster for rising, and the rise is spread over several steps by the terrain layer
        // rather than being motion the rider asked for.
        assertEquals(RiderFeedback.groundSpeed(1D, 1D, 1F, MAX_LOCAL, 99F),
                Math.hypot(1D, 1D), EPSILON);
    }

    @Test
    void aDiagonalIsTheHypotenuseRatherThanEitherLeg() {
        // Three east and four south over one tick is five, not three, four or seven.
        assertEquals(5F, RiderFeedback.groundSpeed(3D, 4D, 1F, 8F, 99F), EPSILON);
    }

    @Test
    void theVehiclePinnedAgainstAWallReadsBelowItsCommandedSpeed() {
        // The case this exists for. The solver commanded a block a tick and the entity moved a tenth of
        // one, because a partly applied in-place move is a normal outcome: a wall, a fence, a slab. The
        // state keeps the commanded speed either way, so without this the gauge would read full ahead.
        assertEquals(0.1F, RiderFeedback.groundSpeed(0.1D, 0D, 1F, MAX_LOCAL, 1F), EPSILON);
    }

    @Test
    void aStepThatIntegratedNoTimeKeepsThePreviousFigure() {
        // The first step of a vehicle's life, and any step that landed in the same nanosecond as the
        // last. There is nothing to divide by, so the last answer stands rather than becoming infinite.
        assertAll(
                () -> assertEquals(0.42F, RiderFeedback.groundSpeed(1D, 0D, 0F, MAX_LOCAL, 0.42F)),
                () -> assertEquals(0.42F, RiderFeedback.groundSpeed(1D, 0D, -1F, MAX_LOCAL, 0.42F)),
                () -> assertEquals(0.42F,
                        RiderFeedback.groundSpeed(1D, 0D, Float.NaN, MAX_LOCAL, 0.42F))
        );
    }

    @Test
    void aTeleportSizedDisplacementIsDiscardedRatherThanDividedOut() {
        // Beyond the figure that already decides a step cannot be written in place, so this was not
        // travel. No new key: maxLocalStepBlocks is the server's own statement about how far one step
        // carries a vehicle.
        assertAll(
                () -> assertEquals(0.42F, RiderFeedback.groundSpeed(500D, 0D, 1F, MAX_LOCAL, 0.42F)),
                () -> assertEquals(0.42F, RiderFeedback.groundSpeed(0D, -500D, 1F, MAX_LOCAL, 0.42F)),
                // And exactly at the threshold is still travel, because that is the figure the move
                // layer itself admits in place.
                () -> assertEquals(MAX_LOCAL,
                        RiderFeedback.groundSpeed(MAX_LOCAL, 0D, 1F, MAX_LOCAL, 0.42F), EPSILON)
        );
    }

    @Test
    void anIdleStepKeepsThePreviousFigureByHavingNoDisplacementToDifference() {
        // The third kind of step that cannot measure, and the one that is handled by arithmetic rather
        // than by a branch: a vehicle at a dead stop that nobody is driving produces no displacement, so
        // the figure it publishes is zero — which IS what it achieved.
        assertEquals(0F, RiderFeedback.groundSpeed(0D, 0D, 1F, MAX_LOCAL, 0.42F));
    }

    @Test
    void aNonFiniteDisplacementKeepsThePreviousFigureRatherThanPublishingOne() {
        // Nothing in this layer can produce one, which is exactly why it is worth refusing here: the
        // alternative is a NaN on a published float that every reader then has to test for.
        assertAll(
                () -> assertEquals(0.42F,
                        RiderFeedback.groundSpeed(Double.NaN, 0D, 1F, MAX_LOCAL, 0.42F)),
                () -> assertEquals(0.42F, RiderFeedback.groundSpeed(
                        Double.POSITIVE_INFINITY, 0D, 1F, MAX_LOCAL, 0.42F))
        );
    }

    @Test
    void theFigureIsNeverNegativeHoweverTheVehicleWasFacing() {
        // A magnitude, so reversing is not a negative speed. A direction belongs on the state, which
        // carries one; this answers "how fast".
        assertAll(
                () -> assertTrue(RiderFeedback.groundSpeed(-1D, 0D, 1F, MAX_LOCAL, 0F) > 0F),
                () -> assertEquals(1F, RiderFeedback.groundSpeed(-1D, 0D, 1F, MAX_LOCAL, 0F), EPSILON)
        );
    }

    @Test
    void theMeasurementIsStepSizeIndependent() {
        // Four one-tick steps of a quarter block and one four-tick step of a whole block describe the
        // same speed, because the division is by the measured ticks rather than by a count of steps.
        assertEquals(RiderFeedback.groundSpeed(0.25D, 0D, 1F, MAX_LOCAL, 0F),
                RiderFeedback.groundSpeed(1D, 0D, 4F, MAX_LOCAL, 0F), EPSILON);
    }
}
