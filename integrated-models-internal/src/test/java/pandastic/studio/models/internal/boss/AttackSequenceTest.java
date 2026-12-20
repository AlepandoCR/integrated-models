package pandastic.studio.models.internal.boss;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.boss.AttackCost;
import pandastic.studio.models.api.boss.AttackEffect;
import pandastic.studio.models.api.boss.AttackTrigger;
import pandastic.studio.models.api.boss.BossAttack;
import pandastic.studio.models.api.boss.BossPhase;
import pandastic.studio.models.api.boss.BossState;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The attack clock: one attack at a time, counted in steps rather than against the world.
 *
 * <h2>The two assertions this suite exists for</h2>
 * {@link #whileAnAttackIsRunningNoTriggerIsEvaluatedAtAll()} is "one attack at a time" as a measurement
 * rather than as a claim: the trigger counter stays at zero for every step of a running attack, which is only
 * true if the selection pass is <em>unreachable</em> rather than refused. Move the busy test inside the attack
 * walk and the counter starts climbing while the assertions about which attack is active still pass.
 *
 * <p>{@link #aTelegraphIsSuspendedByStepsNotTakenRatherThanConsumedByTheClock()} is the pause's half of the
 * same discipline, driven without a pause: the sequence is simply not advanced, and the attack is found
 * exactly where it was left. Measured against game time instead, a dialog long enough would consume a whole
 * telegraph with no step having run — the effect never firing, the boss coming back idle, and its cooldown
 * spent.
 */
class AttackSequenceTest {

    private static @NotNull BossAttack attack(
            @NotNull String id,
            long telegraph,
            long recovery,
            long cooldown
    ) {
        return new BossAttack(id, AttackTrigger.ALWAYS, telegraph, BossAttack.NO_ANIMATION,
                AttackEffect.NONE, cooldown, AttackCost.recovering(recovery));
    }

    private static @NotNull BossPhase phase(@NotNull BossAttack... attacks) {
        return BossPhase.of("only", BossPhase.FULL, List.of(attacks));
    }

    /** A predicate that records every attack it was asked about and always agrees. */
    private static final class Asked {

        private final @NotNull List<String> questions = new ArrayList<>();

        private boolean test(@NotNull BossAttack attack) {
            this.questions.add(attack.id());
            return true;
        }
    }

    @Test
    void anAttackWindsUpThenFiresThenRecoversAndTheBossIsBusyForExactlyItsBusyTicks() {
        final AttackSequence sequence = new AttackSequence();
        final BossPhase only = phase(attack("slam", 3L, 2L, 100L));
        final List<String> timeline = new ArrayList<>();

        for (int step = 0; step < 8; step++) {
            final AttackSequence.Decision decision = sequence.advance(only, 1L, ignored -> true);
            timeline.add((decision.started() != null ? "start " : "")
                    + (decision.struck() != null ? "strike " : "")
                    + (decision.finished() != null ? "finish " : "")
                    + decision.activeAttackId() + '/' + decision.busyRemainingTicks());
        }

        assertEquals(List.of(
                        "start slam/5",     // step 1: begins, busy for the whole wind-up plus recovery
                        "slam/4",
                        "slam/3",
                        "strike slam/2",    // step 4: three ticks of wind-up have elapsed, the effect fires
                        "slam/1",
                        "finish /0",        // step 6: the recovery has elapsed, the boss is idle again
                        "/0",               // step 7: still on cooldown, so nothing starts
                        "/0"),
                timeline);
    }

    @Test
    void whileAnAttackIsRunningNoTriggerIsEvaluatedAtAll() {
        // One attack at a time, measured. The selection pass is below an early return, so for every step of
        // a running attack the trigger counter does not move — which is false the moment somebody turns the
        // early return into a check inside the attack walk, and which no assertion about the active attack
        // would notice.
        final AttackSequence sequence = new AttackSequence();
        final Asked asked = new Asked();
        final BossPhase two = phase(attack("slam", 4L, 4L, 100L), attack("swipe", 0L, 0L, 5L));

        sequence.advance(two, 1L, asked::test);
        final List<String> afterTheStart = List.copyOf(asked.questions);
        for (int step = 0; step < 8; step++) {
            sequence.advance(two, 1L, asked::test);
        }

        assertAll(
                () -> assertEquals(List.of("slam"), afterTheStart,
                        "the walk stops at the first armed attack, so the second is never asked"),
                () -> assertEquals(1, asked.questions.size(),
                        () -> "a trigger was evaluated while an attack was in progress: " + asked.questions)
        );
    }

    @Test
    void aSecondAttackCannotStartUntilTheFirstHasRecovered() {
        final AttackSequence sequence = new AttackSequence();
        final BossPhase two = phase(attack("slam", 1L, 3L, 4L), attack("swipe", 0L, 0L, 3L));
        final List<String> started = new ArrayList<>();

        for (int step = 0; step < 6; step++) {
            final AttackSequence.Decision decision = sequence.advance(two, 1L, ignored -> true);
            if (decision.started() != null) {
                started.add(step + ":" + decision.started().id());
            }
        }

        // slam starts on step 0 and is busy for four ticks, so step 4 is the step its recovery elapses on —
        // and that step starts nothing, because the busy branch returns as soon as it has reported the
        // finish. So the next start is step 5. swipe never gets a turn at all, which is the documented
        // consequence of declaration order being priority order and of a cooldown shorter than the busy time.
        assertEquals(List.of("0:slam", "5:slam"), started);
    }

    @Test
    void aTelegraphIsSuspendedByStepsNotTakenRatherThanConsumedByTheClock() {
        // The pause's own discipline, driven without a pause: a boss that is held simply does not reach
        // advance(), so nothing is decremented. The attack is found exactly where it was left, however long
        // the hold lasted in real ticks.
        final AttackSequence sequence = new AttackSequence();
        final BossPhase only = phase(attack("slam", 5L, 0L, 100L));

        assertSame("slam", sequence.advance(only, 1L, ignored -> true).started().id());
        sequence.advance(only, 1L, ignored -> true);
        final long steppedBeforeTheHold = sequence.stepsTaken();

        // ... six hundred ticks of dialog, during which the step returns on its first line ...

        final AttackSequence.Decision resumed = sequence.advance(only, 1L, ignored -> true);

        assertAll(
                () -> assertEquals(2L, steppedBeforeTheHold),
                () -> assertEquals(3L, sequence.stepsTaken(),
                        "the hold cost the sequence nothing, because it was never advanced"),
                () -> assertNull(resumed.struck(),
                        "a five-tick wind-up has not elapsed after three steps, whatever the world clock did"),
                () -> assertEquals("slam", resumed.activeAttackId())
        );
    }

    @Test
    void anAttackWithNoWindUpAndNoRecoveryStartsFiresAndFinishesInOneStep() {
        // The honest reading of an instant move rather than a case anybody has to special-case: all three
        // components of one decision are present at once.
        final AttackSequence sequence = new AttackSequence();
        final BossPhase only = phase(attack("jab", 0L, 0L, 5L));

        final AttackSequence.Decision decision = sequence.advance(only, 1L, ignored -> true);

        assertAll(
                () -> assertEquals("jab", decision.started().id()),
                () -> assertEquals("jab", decision.struck().id()),
                () -> assertEquals("jab", decision.finished().id()),
                () -> assertEquals(BossState.IDLE, decision.activeAttackId()),
                () -> assertEquals(0L, decision.busyRemainingTicks())
        );
    }

    @Test
    void anAttackWithNoWindUpButSomeRecoveryFiresOnItsStartingStepAndStaysBusy() {
        final AttackSequence sequence = new AttackSequence();
        final BossPhase only = phase(attack("jab", 0L, 3L, 50L));

        final AttackSequence.Decision decision = sequence.advance(only, 1L, ignored -> true);

        assertAll(
                () -> assertEquals("jab", decision.started().id()),
                () -> assertEquals("jab", decision.struck().id()),
                () -> assertNull(decision.finished()),
                () -> assertEquals("jab", decision.activeAttackId()),
                () -> assertEquals(3L, decision.busyRemainingTicks())
        );
    }

    @Test
    void anEffectFiresExactlyOncePerAttackHoweverLongTheRecoveryIs() {
        final AttackSequence sequence = new AttackSequence();
        final BossPhase only = phase(attack("slam", 1L, 20L, 400L));
        int strikes = 0;

        for (int step = 0; step < 25; step++) {
            if (sequence.advance(only, 1L, ignored -> true).struck() != null) {
                strikes++;
            }
        }

        assertEquals(1, strikes);
    }

    @Test
    void aCooldownIsArmedWhenTheAttackStartsAndIsCountedInStepsTaken() {
        final AttackSequence sequence = new AttackSequence();
        final BossPhase only = phase(attack("jab", 0L, 0L, 10L));
        final List<Integer> startedOn = new ArrayList<>();

        for (int step = 0; step < 31; step++) {
            if (sequence.advance(only, 1L, ignored -> true).started() != null) {
                startedOn.add(step);
            }
        }

        // Started on step 0, so available again ten steps later: the period is between two STARTS, which is
        // what makes a cooldown shorter than the busy time a repeat rather than a gap.
        assertEquals(List.of(0, 10, 20, 30), startedOn);
    }

    @Test
    void aStepPeriodAboveOneQuantisesTheTelegraphAndSaysSoByArithmetic() {
        // Exactly what stepPeriodTicks' own comment says it costs. A five-tick wind-up stepped every two
        // ticks fires on the first step whose elapsed time has reached five, which is six ticks after the
        // attack started — the ceiling of the wind-up onto the step grid, and never less than it. The
        // counter reads eight because the step that starts an attack is the step it was decided on, so its
        // own ticks are not part of the wind-up: a wind-up of zero fires on that step, one of five does not.
        final AttackSequence sequence = new AttackSequence();
        final BossPhase only = phase(attack("slam", 5L, 0L, 100L));
        final List<Long> struckAt = new ArrayList<>();

        for (int step = 0; step < 6; step++) {
            if (sequence.advance(only, 2L, ignored -> true).struck() != null) {
                struckAt.add(sequence.stepsTaken());
            }
        }

        assertEquals(List.of(8L), struckAt);
    }

    @Test
    void anAttackOnCooldownIsSkippedAndTheNextOneDownTheListGetsATurn() {
        final AttackSequence sequence = new AttackSequence();
        final BossPhase two = phase(attack("jab", 0L, 0L, 10L), attack("swipe", 0L, 0L, 3L));
        final List<String> started = new ArrayList<>();

        for (int step = 0; step < 6; step++) {
            final AttackSequence.Decision decision = sequence.advance(two, 1L, ignored -> true);
            if (decision.started() != null) {
                started.add(decision.started().id());
            }
        }

        assertEquals(List.of("jab", "swipe", "swipe"), started,
                "declaration order is priority order, and a jab on cooldown lets the swipe through");
    }

    @Test
    void anUnarmedTriggerIsSkippedAndTheWalkCarriesOnPastIt() {
        final AttackSequence sequence = new AttackSequence();
        final BossPhase two = phase(attack("ranged", 0L, 0L, 100L), attack("melee", 0L, 0L, 100L));

        final AttackSequence.Decision decision = sequence.advance(two, 1L,
                attack -> "melee".equals(attack.id()));

        assertEquals("melee", decision.started().id());
    }

    @Test
    void noPhaseMeansNothingIsEvaluatedAndNothingStarts() {
        final AttackSequence sequence = new AttackSequence();
        final Asked asked = new Asked();

        final AttackSequence.Decision decision = sequence.advance(null, 1L, asked::test);

        assertAll(
                () -> assertSame(AttackSequence.Decision.IDLE, decision),
                () -> assertTrue(asked.questions.isEmpty())
        );
    }

    @Test
    void aPhaseWithNoAttacksIsABossThatStandsThereAndTakesIt() {
        final AttackSequence sequence = new AttackSequence();

        final AttackSequence.Decision decision =
                sequence.advance(BossPhase.of("quiet", BossPhase.FULL, List.of()), 1L, ignored -> true);

        assertSame(AttackSequence.Decision.IDLE, decision);
    }

    @Test
    void theRecoveryWindowOpensWhenTheEffectFiresAndClossesWhenTheRecoveryElapses() {
        // The one place recoveryVulnerability is read, and the window is exactly "an attack whose effect has
        // fired and whose recovery has not elapsed". Reading it off the wind-up as well would punish a player
        // for a blow that has not landed, which inverts the whole reason a telegraph is worth reading.
        final AttackSequence sequence = new AttackSequence();
        final BossPhase only = phase(new BossAttack("slam", AttackTrigger.ALWAYS, 3L,
                BossAttack.NO_ANIMATION, AttackEffect.NONE, 100L, AttackCost.punishable(3L, 2.5F)));
        final List<Float> window = new ArrayList<>();

        for (int step = 0; step < 8; step++) {
            sequence.advance(only, 1L, ignored -> true);
            window.add(sequence.recoveryVulnerability());
        }

        assertEquals(List.of(1F, 1F, 1F, 2.5F, 2.5F, 2.5F, 1F, 1F), window,
                "the window is the three ticks of recovery and not one tick of the wind-up");
    }

    @Test
    void anIdleBossConvertsAtExactlyOneSoAProfileWithNoAttacksIsBitIdentical() {
        final AttackSequence sequence = new AttackSequence();

        assertAll(
                () -> assertEquals(1F, sequence.recoveryVulnerability()),
                () -> assertNull(sequence.active()),
                () -> assertEquals(0L, sequence.stepsTaken())
        );
    }

    @Test
    void aStepCoveringLessThanATickIsRefusedBecauseThePlatformRoundsItUpAnyway() {
        final AttackSequence sequence = new AttackSequence();

        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> sequence.advance(null, 0L, ignored -> true)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> sequence.advance(null, -1L, ignored -> true))
        );
    }

    @Test
    void aPhaseChangeDoesNotInterruptARunningAttack() {
        // A telegraph that was shown has to be honoured, or a player who dodged it is punished for reading it
        // correctly. The sequence holds the attack itself rather than looking it up in the current phase, so
        // the attack carries on even though its phase is no longer the active one.
        final AttackSequence sequence = new AttackSequence();
        final BossAttack slam = attack("slam", 2L, 2L, 100L);
        final BossPhase opening = BossPhase.of("opening", BossPhase.FULL, List.of(slam));
        final BossPhase desperate = BossPhase.of("desperate", 0.3F,
                List.of(attack("roar", 0L, 0L, 5L)));

        assertSame(slam, sequence.advance(opening, 1L, ignored -> true).started());
        final AttackSequence.Decision crossed = sequence.advance(desperate, 1L, ignored -> true);
        final AttackSequence.Decision struck = sequence.advance(desperate, 1L, ignored -> true);

        assertAll(
                () -> assertEquals("slam", crossed.activeAttackId()),
                () -> assertNull(crossed.started(), "nothing from the new phase started"),
                () -> assertSame(slam, struck.struck(), "the outgoing phase's attack still fires")
        );
    }

    @Test
    void theDecisionsDescriptionNamesWhatIsHappening() {
        final AttackSequence sequence = new AttackSequence();
        final BossPhase only = phase(attack("slam", 2L, 2L, 100L));
        sequence.advance(only, 1L, ignored -> true);
        final String windingUp = sequence.toString();
        sequence.advance(only, 1L, ignored -> true);
        sequence.advance(only, 1L, ignored -> true);

        assertAll(
                () -> assertTrue(windingUp.contains("slam winding up"), windingUp),
                () -> assertTrue(sequence.toString().contains("slam recovering"), sequence.toString()),
                () -> assertFalse(windingUp.contains("idle"), windingUp)
        );
    }
}
