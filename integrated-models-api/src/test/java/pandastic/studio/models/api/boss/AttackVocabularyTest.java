package pandastic.studio.models.api.boss;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.ai.AiPoint;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The triggers and the effects a consumer composes an attack out of.
 *
 * <h2>Two of these are properties rather than examples</h2>
 * {@link #anEmptyArenaArmsNeitherDistanceTriggerWhichIsNotTheNegationOfEachOther()} pins the one place the
 * obvious reading is wrong, and
 * {@link #strikingWithinAReachStopsAtTheFirstPlayerOutOfIt()} pins the short-circuit the sorted combatant
 * list exists to make possible — remove the sort and the effect silently starts missing people.
 */
class AttackVocabularyTest {

    /** A context carrying a combatant list and nothing that would need a server. */
    private record FakeContext(
            @NotNull BossState state,
            @NotNull List<Combatant> combatants,
            @NotNull List<String> struck
    ) implements AttackContext {

        @Override
        public @NotNull Boss boss() {
            throw new AssertionError("A trigger is a pure test over the figures this step already read:"
                    + " reaching for the boss itself would be a read on a thread it cannot reason about.");
        }

        @Override
        public long gameTime() {
            return 1_000L;
        }

        @Override
        public @NotNull AiPoint position() {
            return AiPoint.ORIGIN;
        }

        @Override
        public @NotNull Optional<Combatant> nearestCombatant() {
            return this.combatants.isEmpty() ? Optional.empty() : Optional.of(this.combatants.getFirst());
        }

        @Override
        public @NotNull Optional<UUID> victim() {
            return Optional.empty();
        }

        @Override
        public boolean playAnimation(@NotNull String animationName) {
            return false;
        }

        @Override
        public boolean launch(@NotNull BossProjectile projectile) {
            return false;
        }

        @Override
        public int summon(@NotNull BossSummon summon) {
            return 0;
        }

        @Override
        public boolean strike(@NotNull UUID target, double amount) {
            this.struck.add(target + " -> " + amount);
            return true;
        }
    }

    private static @NotNull Combatant at(double blocks) {
        return new Combatant(UUID.randomUUID(), new AiPoint(blocks, 0.0D, 0.0D), blocks * blocks);
    }

    private static @NotNull FakeContext context(@Nullable Double sealedFraction, double... distances) {
        final List<Combatant> combatants = new ArrayList<>();
        for (final double distance : distances) {
            combatants.add(at(distance));
        }
        BossState state = BossState.unengaged(1).engaged(1_000.0D, 1L);
        if (sealedFraction != null) {
            state = state.sealed(1_000.0D, 1).withDamage(1_000.0D * (1.0D - sealedFraction));
        }
        return new FakeContext(state, List.copyOf(combatants), new ArrayList<>());
    }

    @Test
    void theIdentitiesAreWhatTheySay() {
        final FakeContext empty = context(null);

        assertAll(
                () -> assertTrue(AttackTrigger.ALWAYS.armed(empty)),
                () -> assertFalse(AttackTrigger.NEVER.armed(empty))
        );
    }

    @Test
    void anEmptyArenaArmsNeitherDistanceTriggerWhichIsNotTheNegationOfEachOther() {
        // The one place the obvious reading is wrong. "Nobody is within ten blocks" is true of an empty
        // arena, so a naive nearestBeyond would be armed — and a boss with nobody in its arena would be
        // firing at the horizon for the whole time a party took to walk in.
        final FakeContext empty = context(null);

        assertAll(
                () -> assertFalse(AttackTrigger.nearestWithin(10.0D).armed(empty)),
                () -> assertFalse(AttackTrigger.nearestBeyond(10.0D).armed(empty))
        );
    }

    @Test
    void theDistanceTriggersSplitAtTheirOwnReach() {
        final FakeContext close = context(null, 4.0D, 30.0D);
        final FakeContext far = context(null, 30.0D);

        assertAll(
                () -> assertTrue(AttackTrigger.nearestWithin(5.0D).armed(close)),
                () -> assertFalse(AttackTrigger.nearestBeyond(5.0D).armed(close),
                        "the NEAREST player decides, not whether anybody at all is far away"),
                () -> assertFalse(AttackTrigger.nearestWithin(5.0D).armed(far)),
                () -> assertTrue(AttackTrigger.nearestBeyond(5.0D).armed(far))
        );
    }

    @Test
    void theReachIsInclusiveAtItsOwnBoundary() {
        final FakeContext exactly = context(null, 5.0D);

        assertAll(
                () -> assertTrue(AttackTrigger.nearestWithin(5.0D).armed(exactly)),
                () -> assertFalse(AttackTrigger.nearestBeyond(5.0D).armed(exactly))
        );
    }

    @Test
    void theCrowdTriggerCountsTheArenaAndNotTheWholeServer() {
        assertAll(
                () -> assertTrue(AttackTrigger.combatantsAtLeast(3).armed(context(null, 1, 2, 3))),
                () -> assertFalse(AttackTrigger.combatantsAtLeast(3).armed(context(null, 1, 2))),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> AttackTrigger.combatantsAtLeast(0))
        );
    }

    @Test
    void theDesperationTriggerIsSilentWhileThePoolIsStillBeingDecided() {
        // An unsealed pool publishes a remaining fraction of exactly one, because the total is still being
        // decided — so a desperation move must not fire during the grace window of a fight that has barely
        // started, however much damage the opening seconds landed.
        assertAll(
                () -> assertFalse(AttackTrigger.belowFraction(0.5F).armed(context(null, 1))),
                () -> assertFalse(AttackTrigger.belowFraction(0.5F).armed(context(0.9D, 1))),
                () -> assertTrue(AttackTrigger.belowFraction(0.5F).armed(context(0.5D, 1))),
                () -> assertTrue(AttackTrigger.belowFraction(0.5F).armed(context(0.1D, 1)))
        );
    }

    @Test
    void theDesperationTriggerRefusesAThresholdOutsideTheOpenUnitInterval() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> AttackTrigger.belowFraction(0F)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> AttackTrigger.belowFraction(1.5F))
        );
    }

    @Test
    void theCombinatorsShortCircuitAndRefuseAnEmptyList() {
        // An empty allOf is vacuously true and an empty anyOf is vacuously false, so the two would give two
        // answers to one absence of information. Both are refused rather than one of them being picked.
        final List<String> asked = new ArrayList<>();
        final AttackTrigger records = ignored -> {
            asked.add("asked");
            return true;
        };
        final FakeContext context = context(null, 1);

        assertAll(
                () -> assertFalse(AttackTrigger.allOf(AttackTrigger.NEVER, records).armed(context)),
                () -> assertTrue(asked.isEmpty(), "allOf short-circuits on the first refusal"),
                () -> assertTrue(AttackTrigger.anyOf(AttackTrigger.ALWAYS, records).armed(context)),
                () -> assertTrue(asked.isEmpty(), "anyOf short-circuits on the first agreement"),
                () -> assertThrows(IllegalArgumentException.class, AttackTrigger::allOf),
                () -> assertThrows(IllegalArgumentException.class, AttackTrigger::anyOf)
        );
    }

    @Test
    void strikingWithinAReachStopsAtTheFirstPlayerOutOfIt() {
        // The short-circuit the sorted combatant list exists to make possible. If the sort were removed the
        // walk would stop at whichever player happened to be first and silently miss the rest — which is a
        // regression nothing about the effect's own arithmetic would reveal.
        final FakeContext context = context(null, 1.0D, 2.0D, 3.0D, 40.0D, 41.0D);

        AttackEffect.strikeWithin(5.0D, 6.0D).apply(context);

        assertEquals(3, context.struck().size(), () -> String.valueOf(context.struck()));
        assertTrue(context.struck().getFirst().endsWith("-> 6.0"), context.struck().getFirst());
    }

    @Test
    void strikingRefusesAnImpossibleReachOrAmount() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> AttackEffect.strikeWithin(-1.0D, 1.0D)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> AttackEffect.strikeWithin(1.0D, -1.0D)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> AttackEffect.strikeWithin(Double.NaN, 1.0D))
        );
    }

    @Test
    void chainingRunsEveryEffectInOrderAndRefusesAnEmptyChain() {
        final List<String> ran = new ArrayList<>();
        final AttackEffect chain = AttackEffect.allOf(
                ignored -> ran.add("first"),
                ignored -> ran.add("second"),
                ignored -> ran.add("third"));

        chain.apply(context(null));

        assertAll(
                () -> assertEquals(List.of("first", "second", "third"), ran),
                () -> assertThrows(IllegalArgumentException.class, AttackEffect::allOf)
        );
    }

    @Test
    void theNoneEffectDoesNothingAndIsComparableByIdentity() {
        // A reference comparison against it is how "this attack does nothing" is asked, which is the shape
        // this project uses instead of a predicate computed from a term list.
        final AttackEffect none = AttackEffect.NONE;
        none.apply(context(null, 1.0D));

        assertAll(
                () -> assertTrue(none == AttackEffect.NONE),
                () -> assertEquals("AttackEffect.NONE", none.toString())
        );
    }

    @Test
    void aCombatantDerivesItsPlainDistanceFromTheSquaredOneItStores() {
        final Combatant combatant = at(3.0D);

        assertAll(
                () -> assertEquals(9.0D, combatant.distanceSquaredBlocks()),
                () -> assertEquals(3.0D, combatant.distanceBlocks(), 1.0E-9D),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new Combatant(UUID.randomUUID(), AiPoint.ORIGIN, -1.0D))
        );
    }
}
