package pandastic.studio.models.api.boss;

import org.jetbrains.annotations.NotNull;

/**
 * One set of bounds the attack, phase, projectile and summon suites are driven against.
 *
 * <h2>Never the production defaults</h2>
 * {@code VehicleFixtures}' rule, for its reason: a fixture built from the shipped configuration cannot
 * distinguish a layer that reads its configuration from one that ignores it and agrees with the default by
 * accident. Every figure below is chosen to be wrong if it were hardcoded — four phases rather than eight, a
 * telegraph ceiling of sixty rather than two hundred, three modelled projectiles rather than eight.
 *
 * <p>Deliberately the same figures the internal module's own {@code BossFixtures} uses, and that duplication
 * is named rather than hidden: a test in one module cannot see a test class in another, which is the same
 * constraint the vehicle layer's shipped-sled fixture already records in both of the places it is written
 * down. What the sharing buys is that a figure asserted on one side of the api boundary and read on the other
 * cannot quietly be two different figures.
 */
final class BossBoundsFixtures {

    private BossBoundsFixtures() {
    }

    /** Bounds wide enough to admit the suites' profiles and narrow enough to be a real check. */
    static @NotNull BossBounds bounds() {
        return new BossBounds(
                1.0E6D,   // maxBasePool
                50,       // maxLevel
                2.0D,     // maxLevelHealthGrowth
                3.0D,     // maxPlayerHealthGrowth
                0.25D,    // minPlayerHealthExponent
                2.0D,     // maxPlayerHealthExponent
                64.0D,    // maxArenaRadiusBlocks
                2L,       // minHitCooldownTicks
                40L,      // maxHitCooldownTicks
                4L,       // defaultHitCooldownTicks
                100.0D,   // maxVanillaToBossDamage
                3.0D,     // maxRecoveryVulnerability
                4,        // maxPhases
                6,        // maxAttacksPerPhase
                3L,       // minAttackCooldownTicks
                400L,     // maxAttackCooldownTicks
                60L,      // maxTelegraphTicks
                40L,      // maxRecoveryTicks
                0.5D,     // maxAttackPoolFractionCost
                3,        // maxLiveModelledProjectilesPerBoss
                30,       // maxLiveVanillaProjectilesPerBoss
                200L,     // maxProjectileLifetimeTicks
                5,        // maxLiveSummonsPerBoss
                12.0D);   // maxSummonSpreadBlocks
    }
}
