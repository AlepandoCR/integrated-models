package pandastic.studio.models.api.boss;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The published value, and the one representation choice the whole scaling design rests on.
 *
 * <p>{@code damageTaken} is stored and {@code remaining} is derived. Store the remaining instead and every
 * recomputation of the total has to decide what happens to it, and every answer is wrong: keep the fraction
 * and a joiner heals the boss, keep the absolute and the displayed bar falls because reinforcements turned
 * up. These tests pin the consequence rather than the field — that a pool raise cannot give back a point of
 * damage the players already dealt.
 */
class BossStateTest {

    @Test
    void aRaisedPoolCannotHealTheBoss() {
        final BossState engaged = BossState.unengaged(1).engaged(1_000.0D, 100L);
        final BossState hurt = engaged.withDamage(400.0D);

        final BossState raised = hurt.sealed(5_000.0D, 10);

        assertAll(
                () -> assertEquals(400.0D, raised.damageTaken(),
                        "the raise moves the finish line, not the runner"),
                () -> assertEquals(5_000.0D, raised.totalPool()),
                () -> assertEquals(4_600.0D, raised.remaining())
        );
    }

    @Test
    void aLeaverCannotShrinkASealedPool() {
        // sealed() takes the larger of the two, so the second of the two write sites can only ever raise.
        final BossState engaged = BossState.unengaged(1).engaged(5_000.0D, 100L);

        assertEquals(5_000.0D, engaged.sealed(1_000.0D, 1).totalPool());
    }

    @Test
    void theFractionIsOneWhileThePoolIsStillBeingDecided() {
        // Not a guard against dividing by zero but the honest reading: before the seal the total is still
        // being decided, so "untouched" is the only thing a bar can truthfully show.
        final BossState engaged = BossState.unengaged(1).engaged(1_000.0D, 100L).withDamage(400.0D);

        assertAll(
                () -> assertFalse(engaged.poolSealed()),
                () -> assertEquals(1.0D, engaged.remainingFraction()),
                () -> assertEquals(0.6D, engaged.sealed(1_000.0D, 1).remainingFraction(), 1.0E-12D)
        );
    }

    @Test
    void aBossCannotBeSpentBeforeItIsSealed() {
        // Which is why the sealing step itself has to ask: a party that out-damages the opening pool inside
        // the grace window survives it and dies on the step that makes the total final.
        final BossState overKilled = BossState.unengaged(1).engaged(100.0D, 10L).withDamage(500.0D);

        assertAll(
                () -> assertFalse(overKilled.isSpent()),
                () -> assertTrue(overKilled.sealed(100.0D, 1).isSpent())
        );
    }

    @Test
    void theRemainingNeverGoesBelowZeroHoweverLargeTheOverkill() {
        final BossState dead = BossState.unengaged(1).engaged(100.0D, 10L)
                .sealed(100.0D, 1).withDamage(1.0E9D);

        assertAll(
                () -> assertEquals(0.0D, dead.remaining()),
                () -> assertEquals(0.0D, dead.remainingFraction())
        );
    }

    @Test
    void anUnengagedBossSaysSo() {
        final BossState fresh = BossState.unengaged(3);

        assertAll(
                () -> assertFalse(fresh.isEngaged()),
                () -> assertEquals(3, fresh.level()),
                () -> assertEquals(0.0D, fresh.totalPool()),
                () -> assertEquals(1.0D, fresh.remainingFraction()),
                () -> assertFalse(fresh.isSpent()),
                () -> assertEquals(BossState.NO_PHASE, fresh.phaseId()),
                () -> assertEquals(BossState.IDLE, fresh.activeAttackId())
        );
    }

    @Test
    void thePauseFlagIsIdentityStableWhenItDoesNotChange() {
        // A controller may push its current value every tick for free, which is the BoneHolds argument
        // applied to a flag: an unchanged publication allocates nothing.
        final BossState engaged = BossState.unengaged(1).engaged(100.0D, 10L);

        assertAll(
                () -> org.junit.jupiter.api.Assertions.assertSame(engaged, engaged.withPaused(false)),
                () -> assertTrue(engaged.withPaused(true).paused())
        );
    }

    @Test
    void anImpossibleStateIsRefusedRatherThanPublished() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new BossState(-1.0D, 0.0D, true, 1, 1, "", "", 0L, 0L, false)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new BossState(1.0D, -1.0D, true, 1, 1, "", "", 0L, 0L, false)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new BossState(1.0D, 0.0D, true, 1, 0, "", "", 0L, 0L, false)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new BossState(Double.NaN, 0.0D, true, 1, 1, "", "", 0L, 0L, false))
        );
    }

    @Test
    void damageIsMonotonicAcrossEverySequenceOfSteps() {
        // Monotonicity is what will make a phase boundary crossable at most once, and it is a property of
        // there being no healing anywhere in this layer rather than of a check somewhere.
        BossState state = BossState.unengaged(1).engaged(10_000.0D, 1L);
        double previous = 0.0D;
        for (int step = 0; step < 1_000; step++) {
            state = state.withDamage(step % 7);
            if (step == 500) {
                state = state.sealed(50_000.0D, 20);
            }
            assertTrue(state.damageTaken() >= previous, "damage went backwards at step " + step);
            previous = state.damageTaken();
        }
    }
}
