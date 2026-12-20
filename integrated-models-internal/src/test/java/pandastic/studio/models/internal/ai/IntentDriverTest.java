package pandastic.studio.models.internal.ai;

import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.ai.AiIntent;
import pandastic.studio.models.api.ai.AiPoint;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The engine's own intent driver: one pass, and what it reaches in which order.
 *
 * <h2>Why this layer exists at all, restated where a reader of the test meets it</h2>
 * A plan publishes a decision and something else applies it. That something else used to be every
 * consumer's own forty lines, and it cannot stay there for anything this plugin has to be able to hold
 * still: the platform's look call writes a creature's rotation directly and never touches the look control,
 * so making a creature unaware — which is what makes its brain, its navigation and its controls all
 * unreachable — does not stop a consumer's driver turning it.
 *
 * <p>So the gate is the subject of this suite, and the assertion is about reads that <strong>do not
 * happen</strong>: a held pass must not reach the intent at all, because the moment it does, "a held
 * creature is not driven" stops being the absence of a term and becomes a flag somebody has to remember.
 */
class IntentDriverTest {

    private final FakeAiHost host = new FakeAiHost();
    private final AtomicBoolean held = new AtomicBoolean();
    private final AtomicBoolean installed = new AtomicBoolean(true);
    private final AtomicInteger intentReads = new AtomicInteger();
    private final AtomicReference<AiIntent> intent = new AtomicReference<>(AiIntent.NONE);

    private IntentDriver driver() {
        return new IntentDriver(
                this.host,
                () -> {
                    this.intentReads.incrementAndGet();
                    return this.intent.get();
                },
                this.held::get,
                this.installed::get);
    }

    @Test
    void thePeriodIsTheRateItsInputIsPublishedAt() {
        // Not a configuration key, and the reason is that its legal range is one value: the brain publishes
        // at most one intent per creature tick, and the platform rounds anything faster than a tick up to
        // one. A key here would be a key with nothing to choose between.
        assertTrue(this.driver().start());

        assertAll(
                () -> assertEquals(1L, IntentDriver.PERIOD_TICKS),
                () -> assertEquals(1, this.host.scheduled.size()),
                () -> assertEquals(IntentDriver.PERIOD_TICKS, this.host.scheduled.getFirst().periodTicks(),
                        "the driver is dispatched at the rate its input is published at")
        );
    }

    @Test
    void anUnheldPassAppliesBothHalvesOfTheDecision() {
        this.intent.set(new AiIntent(new AiPoint(4.0D, 64.0D, 8.0D), 1.25D,
                new AiPoint(10.0D, 70.0D, 10.0D)));
        final IntentDriver driver = this.driver();

        driver.drive();

        assertAll(
                () -> assertEquals(List.of("(4.0, 64.0, 8.0) at 1.25"), this.host.moves,
                        "the destination and the speed reach the seam exactly as the intent carried them"),
                () -> assertEquals(List.of(new AiPoint(10.0D, 70.0D, 10.0D)), this.host.looks),
                () -> assertEquals(0, this.host.stops, "a pass with a move target does not stop the path")
        );
    }

    @Test
    void aHeldPassWritesNothingAndDoesNotEvenReadTheDecision() {
        // The gate is the first line, so the intent read is below it. That is the assertion: a gate placed
        // one line lower would still hold the creature still today and would stop doing so the moment
        // somebody added a term above it.
        this.intent.set(AiIntent.lookAt(new AiPoint(1.0D, 1.0D, 1.0D)));
        final IntentDriver driver = this.driver();
        this.held.set(true);

        for (int pass = 0; pass < 25; pass++) {
            driver.drive();
        }

        assertAll(
                () -> assertEquals(0, this.intentReads.get(),
                        "a held pass must not read the decision either"),
                () -> assertTrue(this.host.looks.isEmpty(), "and must write no rotation"),
                () -> assertTrue(this.host.moves.isEmpty()),
                () -> assertEquals(0, this.host.stops,
                        "a hold does not clear the path: the creature's own navigation is already"
                                + " unreachable, and clearing it would make a release forget where the"
                                + " creature was going")
        );
    }

    @Test
    void theDecisionIsReadExactlyOncePerPass() {
        // Two reads could straddle a publication, leaving the move target and the look target describing
        // two different decisions — the same hazard the pose pipeline's one-sample-per-step rule exists for.
        this.intent.set(new AiIntent(new AiPoint(1.0D, 2.0D, 3.0D), 1.0D, new AiPoint(4.0D, 5.0D, 6.0D)));
        final IntentDriver driver = this.driver();

        driver.drive();
        driver.drive();
        driver.drive();

        assertEquals(3, this.intentReads.get());
    }

    @Test
    void anIntentWithNoMoveTargetStopsThePath() {
        // "Stop deciding where to go" and "walk to where you already are" are different instructions, and
        // the second keeps the navigation busy. A driver that ignored the first would leave a creature
        // walking to the last place a behaviour named.
        this.intent.set(AiIntent.moveTo(new AiPoint(2.0D, 64.0D, 2.0D), 1.0D));
        final IntentDriver driver = this.driver();
        driver.drive();

        this.intent.set(AiIntent.NONE);
        driver.drive();

        assertAll(
                () -> assertEquals(1, this.host.moves.size()),
                () -> assertEquals(1, this.host.stops),
                () -> assertTrue(this.host.looks.isEmpty(), "an intent with no look target turns nothing")
        );
    }

    @Test
    void aDriverWhosePlanHasGoneCancelsItselfRatherThanStoppingThePathForEver() {
        // A driver that outlived its plan would read AiIntent.NONE for ever and stop the restored
        // creature's own path on every tick: a creature that cannot walk, with nothing to point at.
        final IntentDriver driver = this.driver();
        assertTrue(driver.start());
        this.installed.set(false);

        driver.drive();
        driver.drive();

        assertAll(
                () -> assertFalse(driver.isRunning()),
                () -> assertEquals(0, this.host.stops, "it cancels instead of stopping the path"),
                () -> assertEquals(0, this.intentReads.get(), "and reads nothing on the way out"),
                () -> assertEquals(0L, this.host.liveTaskCount())
        );
    }

    @Test
    void startingIsIdempotentAndStoppingIsFinal() {
        final IntentDriver driver = this.driver();

        assertAll(
                () -> assertTrue(driver.start()),
                () -> assertTrue(driver.start(), "a second start answers true and schedules nothing"),
                () -> assertEquals(1, this.host.scheduled.size())
        );

        driver.stop();
        driver.stop();

        assertAll(
                () -> assertFalse(driver.isRunning()),
                () -> assertFalse(driver.start(), "a stopped driver cannot be restarted"),
                () -> assertEquals(1, this.host.scheduled.size())
        );
    }

    @Test
    void aCreatureThatHasAlreadyGoneCannotBeDriven() {
        this.host.schedulable = false;

        assertAll(
                () -> assertFalse(this.driver().start()),
                () -> assertTrue(this.host.scheduled.isEmpty())
        );
    }

    @Test
    void theRetiredCallbackCancelsTheDriver() {
        // For an entity this is the only notification the platform gives that it is gone, which is what
        // makes it the authoritative teardown trigger rather than a courtesy.
        final IntentDriver driver = this.driver();
        assertTrue(driver.start());

        this.host.retire();

        assertFalse(driver.isRunning());
    }
}
