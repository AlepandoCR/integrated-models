package pandastic.studio.models.api.boss;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The scaling law: {@code basePool × levelFactor × rosterFactor}, and the three decisions inside it.
 *
 * <p>Each one is a requirement rather than a tuning choice, and each one is asserted here because none of
 * them is visible from a single number: the solo case being exact, the level being linear, and the roster
 * being a power of the <em>extra</em> player count.
 */
class BossScalingTest {

    private static BossBounds bounds() {
        return new BossBounds(
                1.0E9D, 100, 1.0D, 2.0D, 0.0D, 2.0D, 128.0D,
                1L, 100L, 10L, 1000.0D, 4.0D,
                8, 16, 5L, 6000L, 200L, 200L, 0.25D,
                8, 64, 600L, 16, 16.0D);
    }

    private static BossProfile.Builder scaling() {
        return BossProfile.builder()
                .basePool(10_000.0D)
                .levelHealthGrowth(1.0D)
                .playerHealthGrowth(1.0D)
                .playerHealthExponent(1.0D)
                .arena(ArenaShape.custom((world, x, y, z) -> true, 1.0D));
    }

    @Test
    void aSoloFightIsExactlyTheDesignersOwnNumber() {
        // (roster - 1) and not roster: a law reading roster makes the single-player case depend on a
        // coefficient, which means tuning a solo encounter tunes two things at once.
        // At the operator's own ceiling for the per-player growth, so the assertion is not passing because
        // the coefficient happens to be small.
        final BossProfile profile = scaling().playerHealthGrowth(2.0D).build(bounds());

        assertAll(
                () -> assertEquals(10_000.0D, profile.poolFor(1, 1)),
                () -> assertEquals(10_000.0D, profile.poolFor(1, 0),
                        "nobody present is nobody extra, so a roster of zero reads as a solo fight")
        );
    }

    @Test
    void aSoloFightIsExactAtEveryExponentIncludingZero() {
        // Math.pow(0, 0) is 1 in Java, so a naive law would make a solo fight (1 + growth) times the
        // designer's number at an exponent of exactly zero. The short circuit is what stops that, and an
        // exponent of zero is reachable: it is only the FILE's floor that forbids it, not the api's.
        final BossProfile profile = scaling()
                .playerHealthGrowth(2.0D)
                .playerHealthExponent(0.0D)
                .build(bounds());

        assertAll(
                () -> assertEquals(10_000.0D, profile.poolFor(1, 1)),
                () -> assertEquals(30_000.0D, profile.poolFor(1, 2),
                        "at an exponent of zero every party size past one adds the same share")
        );
    }

    @Test
    void theLevelIsLinearBecauseADesignerExpectsTenTimesTheFight() {
        final BossProfile profile = scaling().build(bounds());

        assertAll(
                () -> assertEquals(10_000.0D, profile.poolFor(1, 1)),
                () -> assertEquals(100_000.0D, profile.poolFor(10, 1)),
                () -> assertEquals(1_000_000.0D, profile.poolFor(100, 1))
        );
    }

    @Test
    void theRosterIsAPowerOfTheExtraPlayerCount() {
        final BossProfile linear = scaling().build(bounds());
        final BossProfile rewarding = scaling().playerHealthExponent(0.5D).build(bounds());
        final BossProfile punishing = scaling().playerHealthExponent(2.0D).build(bounds());

        assertAll(
                // Party damage is linear in the party size, so at exponent 1 ten players face ten times the
                // pool and the fight is the same length at every size.
                () -> assertEquals(100_000.0D, linear.poolFor(1, 10)),
                () -> assertEquals(10_000.0D * (1.0D + Math.sqrt(9.0D)), rewarding.poolFor(1, 10)),
                () -> assertEquals(10_000.0D * 82.0D, punishing.poolFor(1, 10)),
                () -> assertTrue(rewarding.poolFor(1, 10) < linear.poolFor(1, 10),
                        "below 1 a big party kills faster, which is the reward for organising"),
                () -> assertTrue(punishing.poolFor(1, 10) > linear.poolFor(1, 10))
        );
    }

    @Test
    void theLevelAndTheRosterMultiplyRatherThanAdd() {
        final BossProfile profile = scaling().build(bounds());

        assertEquals(10_000.0D * 10.0D * 10.0D, profile.poolFor(10, 10));
    }

    @Test
    void aLevelBelowOneIsRefusedRatherThanClamped() {
        final BossProfile profile = scaling().build(bounds());

        assertAll(
                () -> assertThrows(IllegalArgumentException.class, () -> profile.poolFor(0, 1)),
                () -> assertThrows(IllegalArgumentException.class, () -> profile.poolFor(-1, 1)),
                () -> assertThrows(IllegalArgumentException.class, () -> profile.poolFor(1, -1))
        );
    }

    @Test
    void aProfileOutsideTheOperatorsBoundsIsRefusedByName() {
        final BossBounds tight = bounds();

        assertAll(
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> scaling().basePool(2.0E9D).build(tight)).getMessage()
                        .contains("maxBasePool")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> scaling().levelHealthGrowth(2.0D).build(tight)).getMessage()
                        .contains("maxLevelHealthGrowth")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> scaling().playerHealthGrowth(3.0D).build(tight)).getMessage()
                        .contains("maxPlayerHealthGrowth")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> scaling().playerHealthExponent(2.5D).build(tight)).getMessage()
                        .contains("maxPlayerHealthExponent")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> scaling().vanillaToBossDamage(2_000.0D).build(tight)).getMessage()
                        .contains("maxVanillaToBossDamage"))
        );
    }

    @Test
    void anArenaWiderThanTheOperatorPermitsIsRefusedByName() {
        // A correctness bound rather than a cost one: an arena wider than the simulation distance counts
        // players who cannot see the fight, so the pool is scaled for a party that is not in it.
        final IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> scaling()
                        .arena(ArenaShape.custom((world, x, y, z) -> true, 200.0D))
                        .build(bounds()));

        assertTrue(refused.getMessage().contains("maxArenaRadiusBlocks"), refused.getMessage());
    }

    @Test
    void anExponentBelowTheOperatorsFloorIsRefusedBecauseABiggerPartyWouldGetASmallerBoss() {
        final BossBounds floored = new BossBounds(
                1.0E9D, 100, 1.0D, 2.0D, 0.25D, 2.0D, 128.0D,
                1L, 100L, 10L, 1000.0D, 4.0D,
                8, 16, 5L, 6000L, 200L, 200L, 0.25D,
                8, 64, 600L, 16, 16.0D);

        final IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> scaling().playerHealthExponent(0.1D).build(floored));

        assertTrue(refused.getMessage().contains("minPlayerHealthExponent"), refused.getMessage());
    }

    @Test
    void aProfileThatStatesNoCooldownInheritsTheOperatorsDefault() {
        // So a boss that configures nothing feels like a vanilla mob: the shipped default is exactly
        // vanilla's own half-window, which is the threshold its damage routine tests.
        final BossProfile profile = scaling().build(bounds());

        assertEquals(10L, profile.hitCooldownTicks());
    }

    @Test
    void aCooldownOutsideTheConfiguredRangeIsRefused() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> scaling().hitCooldownTicks(0L).build(new BossBounds(
                                1.0E9D, 100, 1.0D, 2.0D, 0.0D, 2.0D, 128.0D,
                                5L, 100L, 10L, 1000.0D, 4.0D,
                                8, 16, 5L, 6000L, 200L, 200L, 0.25D,
                                8, 64, 600L, 16, 16.0D))),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> scaling().hitCooldownTicks(500L).build(bounds()))
        );
    }

    @Test
    void theNeutralReadingOfEveryCoefficientIsRawPlatformDamageAndNoScaling() {
        // The MotorResponse.NONE identity argument: a profile that configures nothing has to be exactly
        // the designer's base pool at every party size and every level, so an existing encounter cannot be
        // changed by a coefficient arriving with a default other than its identity.
        final BossProfile neutral = BossProfile.builder()
                .basePool(500.0D)
                .arena(ArenaShape.custom((world, x, y, z) -> true, 1.0D))
                .build(bounds());

        assertAll(
                () -> assertEquals(1.0D, neutral.vanillaToBossDamage()),
                () -> assertEquals(0.0D, neutral.levelHealthGrowth()),
                () -> assertEquals(0.0D, neutral.playerHealthGrowth()),
                () -> assertEquals(500.0D, neutral.poolFor(1, 1)),
                () -> assertEquals(500.0D, neutral.poolFor(100, 40))
        );
    }
}
