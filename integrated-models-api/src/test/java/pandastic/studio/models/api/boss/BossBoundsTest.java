package pandastic.studio.models.api.boss;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bounds that cannot admit any boss at all, refused where the operator's file is still the subject.
 *
 * <p>{@code ConfigMapper} refuses the same combinations with a message naming the keys; this is the other
 * half, for a programmatic caller and for the case where a default in one of the declarations violates the
 * validator in the same package.
 */
class BossBoundsTest {

    private static BossBounds with(long minCooldown, long maxCooldown, long defaultCooldown) {
        return new BossBounds(
                1.0E9D, 100, 1.0D, 2.0D, 0.0D, 2.0D, 128.0D,
                minCooldown, maxCooldown, defaultCooldown, 1000.0D, 4.0D,
                8, 16, 5L, 6000L, 200L, 200L, 0.25D,
                8, 64, 600L, 16, 16.0D);
    }

    @Test
    void theDefaultHasToBeInsideItsOwnPair() {
        // Otherwise a boss that states no cooldown is refused by the very bounds this configuration gave
        // it, which reads as a bug in the plugin rather than in the file.
        assertAll(
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> with(5L, 100L, 1L)).getMessage().contains("defaultHitCooldownTicks")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> with(1L, 10L, 50L)).getMessage().contains("defaultHitCooldownTicks"))
        );
    }

    @Test
    void anInvertedCooldownPairLeavesNoLegalCooldown() {
        assertTrue(assertThrows(IllegalArgumentException.class, () -> with(50L, 10L, 20L))
                .getMessage().contains("minHitCooldownTicks"));
    }

    @Test
    void anInvertedExponentPairLeavesNoLegalExponent() {
        final IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> new BossBounds(1.0E9D, 100, 1.0D, 2.0D, 2.0D, 0.5D, 128.0D,
                        1L, 100L, 10L, 1000.0D, 4.0D,
                        8, 16, 5L, 6000L, 200L, 200L, 0.25D,
                        8, 64, 600L, 16, 16.0D));

        assertTrue(refused.getMessage().contains("minPlayerHealthExponent"), refused.getMessage());
    }

    @Test
    void aConversionCeilingBelowTheNeutralMultiplierWouldRefuseEveryBoss() {
        // One, not zero, is the floor for a multiplier's ceiling: below it even a profile that converts
        // nothing is refused.
        assertAll(
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> new BossBounds(1.0E9D, 100, 1.0D, 2.0D, 0.0D, 2.0D, 128.0D,
                                1L, 100L, 10L, 0.5D, 4.0D,
                                8, 16, 5L, 6000L, 200L, 200L, 0.25D,
                                8, 64, 600L, 16, 16.0D)).getMessage()
                        .contains("maxVanillaToBossDamage")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> new BossBounds(1.0E9D, 100, 1.0D, 2.0D, 0.0D, 2.0D, 128.0D,
                                1L, 100L, 10L, 1000.0D, 0.0D,
                                8, 16, 5L, 6000L, 200L, 200L, 0.25D,
                                8, 64, 600L, 16, 16.0D)).getMessage()
                        .contains("maxRecoveryVulnerability"))
        );
    }

    @Test
    void aZeroPhaseOrAttackCeilingWouldRefuseEveryBoss() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new BossBounds(1.0E9D, 100, 1.0D, 2.0D, 0.0D, 2.0D, 128.0D,
                                1L, 100L, 10L, 1000.0D, 4.0D,
                                0, 16, 5L, 6000L, 200L, 200L, 0.25D,
                                8, 64, 600L, 16, 16.0D)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new BossBounds(1.0E9D, 100, 1.0D, 2.0D, 0.0D, 2.0D, 128.0D,
                                1L, 100L, 10L, 1000.0D, 4.0D,
                                8, 0, 5L, 6000L, 200L, 200L, 0.25D,
                                8, 64, 600L, 16, 16.0D))
        );
    }

    @Test
    void theRetainedTaskCountIsTheProductAcrossTwoFiles() {
        // The figure no single key an operator opens says, which is why the enable log states it and why it
        // is computed in one place rather than restated.
        assertAll(
                () -> assertEquals(64L, with(1L, 100L, 10L).worstSummonTaskCount(4)),
                () -> assertEquals(0L, with(1L, 100L, 10L).worstSummonTaskCount(0)),
                () -> assertEquals(0L, with(1L, 100L, 10L).worstSummonTaskCount(-1),
                        "a negative sensor ceiling is already refused by ai.yml; it must not produce a"
                                + " negative task count here")
        );
    }

    @Test
    void aZeroProjectileLifetimeIsRefusedBecauseNothingElseCanEndAnOrphan() {
        assertThrows(IllegalArgumentException.class,
                () -> new BossBounds(1.0E9D, 100, 1.0D, 2.0D, 0.0D, 2.0D, 128.0D,
                        1L, 100L, 10L, 1000.0D, 4.0D,
                        8, 16, 5L, 6000L, 200L, 200L, 0.25D,
                        8, 64, 0L, 16, 16.0D));
    }
}
