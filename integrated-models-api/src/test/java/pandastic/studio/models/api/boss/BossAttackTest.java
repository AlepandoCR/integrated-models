package pandastic.studio.models.api.boss;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What an attack is allowed to be, and what the operator's ceilings refuse by name.
 *
 * <p>Every refusal here names the component and the bound, which is the whole point of validating a profile
 * at build rather than discovering it at the step that would have used it: a boss refused by name is better
 * than one refused by a symptom.
 */
class BossAttackTest {

    private static @NotNull BossBounds bounds() {
        return BossBoundsFixtures.bounds();
    }

    private static @NotNull BossAttack attack(long telegraph, long cooldown, @NotNull AttackCost cost) {
        return new BossAttack("slam", AttackTrigger.ALWAYS, telegraph, BossAttack.NO_ANIMATION,
                AttackEffect.NONE, cooldown, cost);
    }

    @Test
    void theBusyDurationIsTheWindUpPlusTheRecoveryAndIsDerivedFromBoth() {
        // Derived rather than stored, so it cannot disagree with its two parts. It is also what the step's
        // own early return is measured against, which is why one method exists for it rather than the sum
        // being taken at each reader.
        final BossAttack slam = attack(12L, 40L, AttackCost.punishable(8L, 2F));

        assertEquals(20L, slam.busyTicks());
    }

    @Test
    void anAttackWithNoAnimationSaysSoRatherThanCarryingANull() {
        final BossAttack silent = attack(0L, 10L, AttackCost.FREE);
        final BossAttack shown = new BossAttack("shown", AttackTrigger.ALWAYS, 0L, "windup",
                AttackEffect.NONE, 10L, AttackCost.FREE);

        assertAll(
                () -> assertFalse(silent.hasAnimation()),
                () -> assertEquals("", BossAttack.NO_ANIMATION),
                () -> assertTrue(shown.hasAnimation())
        );
    }

    @Test
    void aBlankIdIsRefusedBecauseItIsTheKeyACooldownIsRememberedUnder() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class, () -> new BossAttack("",
                        AttackTrigger.ALWAYS, 0L, "", AttackEffect.NONE, 10L, AttackCost.FREE)),
                () -> assertThrows(IllegalArgumentException.class, () -> new BossAttack("   ",
                        AttackTrigger.ALWAYS, 0L, "", AttackEffect.NONE, 10L, AttackCost.FREE))
        );
    }

    @Test
    void aNegativeDurationIsRefused() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> attack(-1L, 10L, AttackCost.FREE)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> attack(0L, -1L, AttackCost.FREE)),
                () -> assertThrows(IllegalArgumentException.class, () -> new AttackCost(-1L, 0F, 1F))
        );
    }

    @Test
    void theFreeCostIsTheIdentityInEveryTermItCouldAppearIn() {
        // Nothing stands in for an absent cost: the recovery is zero so the boss is busy only for its own
        // wind-up, the self-cost is zero so nothing is charged, and the vulnerability is exactly one so the
        // conversion is the profile's factor and nothing else. The identity IS the arithmetic, which is the
        // only shape a term list cannot rot out of.
        assertAll(
                () -> assertEquals(0L, AttackCost.FREE.recoveryTicks()),
                () -> assertEquals(0F, AttackCost.FREE.poolFraction()),
                () -> assertEquals(1F, AttackCost.FREE.recoveryVulnerability()),
                () -> assertEquals(5L, attack(5L, 10L, AttackCost.FREE).busyTicks())
        );
    }

    @Test
    void aRecoveryVulnerabilityBelowOneIsRefusedBecauseItWouldInvertTheTelegraph() {
        // Below one a telegraph would make the boss HARDER to hurt, which is the opposite of the reason the
        // window exists. A consumer wanting a boss that armours itself during an attack is describing a
        // different mechanic and gets no coefficient here standing in for it.
        assertThrows(IllegalArgumentException.class, () -> new AttackCost(10L, 0F, 0.5F));
    }

    @Test
    void aSelfCostAboveTheWholePoolIsRefused() {
        // Above one the attack would cost more than the whole pool, which is a defeat expressed as a cost.
        assertThrows(IllegalArgumentException.class, () -> new AttackCost(0L, 1.5F, 1F));
    }

    @Test
    void everyCeilingIsCheckedAndEachRefusalNamesItsOwnKey() {
        final BossBounds bounds = bounds();

        assertAll(
                () -> assertTrue(message(() -> attack(bounds.maxTelegraphTicks() + 1L, 100L,
                        AttackCost.FREE).requireWithin(bounds)).contains("maxTelegraphTicks")),
                () -> assertTrue(message(() -> attack(0L, bounds.maxAttackCooldownTicks() + 1L,
                        AttackCost.FREE).requireWithin(bounds)).contains("maxAttackCooldownTicks")),
                () -> assertTrue(message(() -> attack(0L, bounds.minAttackCooldownTicks() - 1L,
                        AttackCost.FREE).requireWithin(bounds)).contains("minAttackCooldownTicks")),
                () -> assertTrue(message(() -> attack(0L, 100L,
                        AttackCost.recovering(bounds.maxRecoveryTicks() + 1L)).requireWithin(bounds))
                        .contains("maxRecoveryTicks")),
                () -> assertTrue(message(() -> attack(0L, 100L, new AttackCost(0L,
                        (float) bounds.maxAttackPoolFractionCost() + 0.1F, 1F)).requireWithin(bounds))
                        .contains("maxAttackPoolFractionCost")),
                () -> assertTrue(message(() -> attack(0L, 100L, new AttackCost(0L, 0F,
                        (float) bounds.maxRecoveryVulnerability() + 1F)).requireWithin(bounds))
                        .contains("maxRecoveryVulnerability"))
        );
    }

    @Test
    void anAttackSittingExactlyOnEveryCeilingIsAdmitted() {
        // The boundary is inclusive, which matters because an operator who wrote a ceiling expects a profile
        // that reaches it to be legal — the same reading every other bound in this project has.
        final BossBounds bounds = bounds();
        final BossAttack onTheLimit = attack(bounds.maxTelegraphTicks(), bounds.maxAttackCooldownTicks(),
                new AttackCost(bounds.maxRecoveryTicks(), (float) bounds.maxAttackPoolFractionCost(),
                        (float) bounds.maxRecoveryVulnerability()));

        onTheLimit.requireWithin(bounds);
    }

    @Test
    void theShorthandIsAnInstantFreeAttack() {
        final BossAttack quick = BossAttack.of("quick", AttackTrigger.ALWAYS, AttackEffect.NONE, 20L);

        assertAll(
                () -> assertEquals(0L, quick.telegraphTicks()),
                () -> assertSame(AttackCost.FREE, quick.cost()),
                () -> assertFalse(quick.hasAnimation()),
                () -> assertEquals(0L, quick.busyTicks(),
                        "an attack with no wind-up and no recovery starts, fires and is over in one step")
        );
    }

    @Test
    void anAttackIsReValidatedAgainstTheBoundsItIsBoundUnderRatherThanTheOnesItWasBuiltUnder() {
        // The AiPlan precedent: a profile is built once and may be bound much later, after a reload that
        // tightened something. The record itself carries no bounds, which is what makes the second check
        // possible at all.
        final BossAttack slam = attack(50L, 100L, AttackCost.FREE);
        slam.requireWithin(bounds());

        final BossBounds tightened = new BossBounds(1.0E6D, 50, 2.0D, 3.0D, 0.25D, 2.0D, 64.0D, 2L, 40L,
                4L, 100.0D, 3.0D, 4, 6, 3L, 400L, /* maxTelegraphTicks */ 10L, 40L, 0.5D, 3, 30, 200L, 5,
                12.0D);

        assertTrue(message(() -> slam.requireWithin(tightened)).contains("maxTelegraphTicks"));
    }

    @Test
    void aPhaseRefusesTwoAttacksWithOneId() {
        // The id is the key a cooldown is remembered under, so two of them would share one cooldown and the
        // second would appear never to be ready.
        assertTrue(message(() -> BossPhase.of("opening", BossPhase.FULL,
                List.of(attack(0L, 10L, AttackCost.FREE), attack(0L, 20L, AttackCost.FREE))))
                .contains("two attacks called 'slam'"));
    }

    /** The message of whatever {@code work} throws, or a sentence saying it threw nothing. */
    private static @NotNull String message(@NotNull Runnable work) {
        try {
            work.run();
        } catch (final IllegalArgumentException refused) {
            return String.valueOf(refused.getMessage());
        }
        return "nothing was refused";
    }
}
