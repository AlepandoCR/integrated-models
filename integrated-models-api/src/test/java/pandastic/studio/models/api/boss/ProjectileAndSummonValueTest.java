package pandastic.studio.models.api.boss;

import org.bukkit.entity.EntityType;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.rig.Rig;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a projectile and a summon are allowed to be, and the one bound among them that is about correctness
 * rather than about balance.
 *
 * <h2>Why {@code maxSummonSpreadBlocks} gets its own test and the others do not</h2>
 * Because violating it is a <em>region</em> fault rather than a balance one. A summon placed outside the
 * boss's own chunk has to be created on the thread that owns its chunk, and on the Paper fork this server runs
 * the platform's own entity-add thread check ignores the chunk coordinates entirely — so a wrong-region spawn
 * passes silently here and throws on Folia. That ceiling is what keeps the reach inside the arithmetic the
 * spawn is dispatched by, and the refusal has to say so where somebody reads it.
 */
class ProjectileAndSummonValueTest {

    private static @NotNull BossProjectile.Vanilla arrow(long lifetime) {
        return new BossProjectile.Vanilla(EntityType.ARROW, 2.0D, AttackEffect.NONE, lifetime);
    }

    private static @NotNull BossSummon wave(int count, double spread) {
        return new BossSummon(null, EntityType.ZOMBIE, null, count, spread, SummonPolicy.DESPAWN);
    }

    @Test
    void aProjectileThatDoesNotMoveIsNotAProjectile() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class, () -> new BossProjectile.Vanilla(
                        EntityType.ARROW, 0.0D, AttackEffect.NONE, 100L)),
                () -> assertThrows(IllegalArgumentException.class, () -> new BossProjectile.Vanilla(
                        EntityType.ARROW, -1.0D, AttackEffect.NONE, 100L)),
                () -> assertThrows(IllegalArgumentException.class, () -> new BossProjectile.Vanilla(
                        EntityType.ARROW, Double.NaN, AttackEffect.NONE, 100L))
        );
    }

    @Test
    void aModelledProjectileNeedsAHitRadiusBecauseACarrierHasNoCollisionWorthSpeakingOf() {
        // Zero would be a projectile that can only hit a player standing on exactly its own coordinates,
        // which is a projectile that never hits anything.
        assertThrows(IllegalArgumentException.class, () -> new BossProjectile.Modelled(
                Rig.modelOnly("fireball"), EntityType.ARMOR_STAND, 2.0D, 0.0D, AttackEffect.NONE, 100L));
    }

    @Test
    void aLifetimeOfZeroIsRefusedForBothForms() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class, () -> arrow(0L)),
                () -> assertThrows(IllegalArgumentException.class, () -> new BossProjectile.Modelled(
                        Rig.modelOnly("fireball"), EntityType.ARMOR_STAND, 2.0D, 1.0D, AttackEffect.NONE,
                        0L))
        );
    }

    @Test
    void theLifetimeCeilingIsCheckedForBothFormsAndTheRefusalNamesItsKey() {
        final BossBounds bounds = BossBoundsFixtures.bounds();

        final IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> arrow(bounds.maxProjectileLifetimeTicks() + 1L).requireWithin(bounds, "slam"));

        assertAll(
                () -> assertTrue(refused.getMessage().contains("maxProjectileLifetimeTicks"),
                        refused.getMessage()),
                () -> assertTrue(refused.getMessage().contains("slam"),
                        "the message names the attack, because that is what a consumer has to go and fix"),
                () -> arrow(bounds.maxProjectileLifetimeTicks()).requireWithin(bounds, "slam")
        );
    }

    @Test
    void aSummonOfNoneIsRefusedBecauseAConsumerMeaningNoneLeavesTheEffectOut() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class, () -> wave(0, 4.0D)),
                () -> assertThrows(IllegalArgumentException.class, () -> wave(-1, 4.0D))
        );
    }

    @Test
    void aSpreadOfZeroIsLegalAndPutsThemAllOnTheBoss() {
        // Which is what a consumer wanting a single add on top of the boss asks for, so it is admitted rather
        // than refused as a mistake.
        final BossSummon onTop = wave(1, 0.0D);

        assertEquals(0.0D, onTop.spreadBlocks());
    }

    @Test
    void theSpreadCeilingIsRefusedByNameAndTheMessageSaysWhyThatKeyIsDifferent() {
        final BossBounds bounds = BossBoundsFixtures.bounds();

        final IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> wave(1, bounds.maxSummonSpreadBlocks() + 1.0D).requireWithin(bounds, "call"));

        assertAll(
                () -> assertTrue(refused.getMessage().contains("maxSummonSpreadBlocks"),
                        refused.getMessage()),
                () -> assertTrue(refused.getMessage().contains("correctness bound"),
                        "a region ceiling has to say that it is one: " + refused.getMessage()),
                () -> wave(1, bounds.maxSummonSpreadBlocks()).requireWithin(bounds, "call")
        );
    }

    @Test
    void theLiveCountCeilingBoundsAWaveAtBuildAsWellAsAtSpawn() {
        final BossBounds bounds = BossBoundsFixtures.bounds();

        assertAll(
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> wave(bounds.maxLiveSummonsPerBoss() + 1, 4.0D).requireWithin(bounds, "call"))
                        .getMessage().contains("maxLiveSummonsPerBoss")),
                () -> wave(bounds.maxLiveSummonsPerBoss(), 4.0D).requireWithin(bounds, "call")
        );
    }

    @Test
    void aSummonCarriesNoAttacksAndNoPhasesSoTheRecursionIsUnrepresentable() {
        // The observable form of "a summon cannot summon", and the reason maxSummonDepth is a key that does
        // not exist. This is a statement about the record's own shape: there is no component through which a
        // summoned creature could reach AttackEffect.summon, so there is no depth counter anywhere to get
        // wrong. A summon that needs attacks IS a second boss, which the consumer binds like the first one.
        final java.lang.reflect.RecordComponent[] components = BossSummon.class.getRecordComponents();
        final StringBuilder names = new StringBuilder();
        for (final java.lang.reflect.RecordComponent component : components) {
            names.append(component.getName()).append(' ');
        }

        assertAll(
                () -> assertEquals("rig type plan count spreadBlocks onBossEnd ", names.toString()),
                () -> assertTrue(java.util.Arrays.stream(components)
                        .noneMatch(component -> BossAttack.class.equals(component.getType())
                                || BossPhase.class.equals(component.getType())
                                || AttackEffect.class.equals(component.getType())),
                        "a summon that could carry an attack, a phase or an effect would be a boss")
        );
    }

    @Test
    void aSummonWithNoRigIsACreatureWithNoModelOfOursWhichIsAnOrdinaryAdd() {
        final BossSummon plain = wave(3, 4.0D);

        assertAll(
                () -> assertEquals(null, plain.rig()),
                () -> assertEquals(SummonPolicy.DESPAWN, plain.onBossEnd())
        );
    }
}
