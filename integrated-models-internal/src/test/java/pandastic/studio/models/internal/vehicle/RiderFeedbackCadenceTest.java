package pandastic.studio.models.internal.vehicle;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The HUD's divider: measured rather than counted, primed while off, and reset rather than subtracted.
 *
 * <p>Each of those three is a decision whose opposite also "works" and produces a visibly worse HUD, so
 * each is pinned on its own.
 */
class RiderFeedbackCadenceTest {

    /** Four sends a second is a five-tick period, which is exact in binary. */
    private static final float FOUR_HZ = 4F;

    @Test
    void thePeriodIsDerivedFromTheRateAndNotFromAKeyOfItsOwn() {
        assertAll(
                () -> assertEquals(5F, RiderFeedbackCadence.periodTicks(4F)),
                () -> assertEquals(1F, RiderFeedbackCadence.periodTicks(20F)),
                () -> assertEquals(20F, RiderFeedbackCadence.periodTicks(1F))
        );
    }

    @Test
    void theFirstArmedStepSendsBecauseTheCadenceStartsPrimed() {
        // The whole of why it starts primed: the first line has to land on the step a rider mounts
        // rather than up to a fifth of a second later, because a HUD that appears a moment after the
        // seat reads as a glitch.
        final RiderFeedbackCadence cadence = new RiderFeedbackCadence();

        assertTrue(cadence.due(1F, true, FOUR_HZ));
    }

    @Test
    void itThenWaitsTheWholePeriodMeasuredRatherThanCounted() {
        final RiderFeedbackCadence cadence = new RiderFeedbackCadence();
        cadence.due(1F, true, FOUR_HZ);

        assertAll(
                () -> assertFalse(cadence.due(1F, true, FOUR_HZ)),
                () -> assertFalse(cadence.due(1F, true, FOUR_HZ)),
                () -> assertFalse(cadence.due(1F, true, FOUR_HZ)),
                () -> assertFalse(cadence.due(1F, true, FOUR_HZ)),
                // Five measured ticks after the last send, not five calls.
                () -> assertTrue(cadence.due(1F, true, FOUR_HZ))
        );
    }

    @Test
    void aLoadedServerStillSendsAtTheConfiguredRate() {
        // The reason it measures: the platform drops missed iterations rather than replaying them, so on
        // a loaded server a one-tick period genuinely delivers more than a tick. A cadence counting steps
        // would thin out exactly when somebody is wondering what is happening.
        final RiderFeedbackCadence counting = new RiderFeedbackCadence();
        counting.due(1F, true, FOUR_HZ);

        assertAll(
                () -> assertFalse(counting.due(2.5F, true, FOUR_HZ)),
                () -> assertTrue(counting.due(2.5F, true, FOUR_HZ),
                        "five measured ticks have passed in two steps, so it is due")
        );
    }

    @Test
    void aStalledStepNeverYieldsTwoSendsInARow() {
        // Reset rather than subtract. An action bar has nothing to catch up on — each send replaces the
        // last — so carrying a stall's overshoot forward would only ever produce two packets a client
        // cannot distinguish from one.
        final RiderFeedbackCadence cadence = new RiderFeedbackCadence();
        cadence.due(1F, true, FOUR_HZ);

        assertAll(
                () -> assertTrue(cadence.due(40F, true, FOUR_HZ), "the stalled step is due"),
                () -> assertFalse(cadence.due(1F, true, FOUR_HZ),
                        "and the next step is not, because the overshoot was discarded")
        );
    }

    @Test
    void anUnarmedStepPrimesRatherThanAdvancing() {
        // An empty vehicle parked for a minute does not owe sixty sends the instant somebody boards, and
        // a rider who boards does not wait for a period that started while the seat was free.
        final RiderFeedbackCadence cadence = new RiderFeedbackCadence();
        cadence.due(1F, true, FOUR_HZ);

        assertAll(
                () -> assertFalse(cadence.due(1F, false, FOUR_HZ)),
                () -> assertFalse(cadence.due(100F, false, FOUR_HZ)),
                () -> assertTrue(cadence.due(0F, true, FOUR_HZ),
                        "primed, so the first armed step sends whatever its elapsed time was")
        );
    }

    @Test
    void zeroNegativeAndNonFiniteDeltasAdvanceNothing() {
        final RiderFeedbackCadence cadence = new RiderFeedbackCadence();
        cadence.due(1F, true, FOUR_HZ);

        assertAll(
                () -> assertFalse(cadence.due(0F, true, FOUR_HZ)),
                () -> assertFalse(cadence.due(-50F, true, FOUR_HZ)),
                () -> assertFalse(cadence.due(Float.NaN, true, FOUR_HZ)),
                () -> assertFalse(cadence.due(Float.POSITIVE_INFINITY, true, FOUR_HZ)),
                () -> assertTrue(cadence.due(5F, true, FOUR_HZ),
                        "and the interval is exactly where it was before those four")
        );
    }

    @Test
    void aRateThatPermitsNoSendIsTreatedAsSwitchedOffRatherThanThrowing() {
        // It arrives from a file, through a clamp, inside a control step. Throwing here would fail a
        // whole step over a number an operator typed, and a rate of zero is indistinguishable from the
        // switch they already have.
        final RiderFeedbackCadence cadence = new RiderFeedbackCadence();

        assertAll(
                () -> assertFalse(cadence.due(1F, true, 0F)),
                () -> assertFalse(cadence.due(1F, true, -4F)),
                () -> assertFalse(cadence.due(1F, true, Float.NaN)),
                () -> assertTrue(cadence.due(0F, true, FOUR_HZ),
                        "and it was left primed, so a rate restored mid-flight sends at once")
        );
    }

    @Test
    void theRateInForceIsReadPerCallSoAReloadTakesEffectWithNoRebuild() {
        // Both halves of the rate are hot-reloadable — the consumer's file and the operator's clamp — so
        // the period cannot be captured at construction. A cadence that had to be rebuilt would be one
        // more thing a reload path had to know about.
        final RiderFeedbackCadence cadence = new RiderFeedbackCadence();
        cadence.due(1F, true, 1F);

        assertAll(
                () -> assertFalse(cadence.due(5F, true, 1F), "a one-a-second rate is a 20-tick period"),
                () -> assertTrue(cadence.due(0F, true, FOUR_HZ),
                        "but five ticks is already past a four-a-second period")
        );
    }

    @Test
    void primingFromOutsideForgetsWhereInTheIntervalItWas() {
        // What a teardown calls, so a cadence belonging to a vehicle that is gone cannot be the reason a
        // later one is not due.
        final RiderFeedbackCadence cadence = new RiderFeedbackCadence();
        cadence.due(1F, true, FOUR_HZ);
        cadence.prime();

        assertTrue(cadence.due(0F, true, FOUR_HZ));
    }

    @Test
    void aVeryLongPrimedWaitDoesNotSaturateIntoNotBeingDue() {
        // The interval starts at the largest finite float, so adding to it has to stay a comparison that
        // answers "overdue" rather than becoming an infinity or wrapping negative.
        final RiderFeedbackCadence cadence = new RiderFeedbackCadence();

        assertAll(
                () -> assertTrue(cadence.due(Float.MAX_VALUE, true, FOUR_HZ)),
                () -> assertFalse(cadence.due(1F, true, FOUR_HZ))
        );
    }
}
