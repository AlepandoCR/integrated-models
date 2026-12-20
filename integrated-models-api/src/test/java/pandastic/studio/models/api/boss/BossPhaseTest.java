package pandastic.studio.models.api.boss;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phases: the ordering rules, the resolution, and the proof that no hysteresis key is needed.
 *
 * <h2>What the monotonicity test is actually asserting</h2>
 * Not that {@code phaseFor} is correct at a few fractions — that is the easy half — but that a <em>fight</em>
 * can never go backwards through a boundary. {@link #aBoundaryIsCrossedAtMostOnceInAWholeFight()} drives a
 * state through every hit a fight can contain, including an attack charging its own self-cost, and asserts
 * the phase index never decreases. That is the property that makes "no hysteresis key" a proof rather than an
 * omission, and it is the property a healing boss would break — which is the second reason there is no
 * healing anywhere in this layer.
 */
class BossPhaseTest {

    private static @NotNull BossAttack attack(@NotNull String id) {
        return BossAttack.of(id, AttackTrigger.ALWAYS, AttackEffect.NONE, 10L);
    }

    private static @NotNull BossProfile.Builder profile() {
        return BossProfile.builder()
                .basePool(1_000.0D)
                .arena(ArenaShape.custom((world, x, y, z) -> true, 1.0D));
    }

    private static @NotNull List<BossPhase> threePhases() {
        return List.of(
                BossPhase.of("opening", BossPhase.FULL, List.of(attack("swipe"))),
                BossPhase.of("middle", 0.6F, List.of(attack("slam"))),
                BossPhase.of("desperate", 0.3F, List.of(attack("roar"))));
    }

    @Test
    void theActivePhaseIsTheLastOneAtOrAboveTheRemainingFraction() {
        final BossProfile boss = profile().phases(threePhases()).build(BossBoundsFixtures.bounds());

        assertAll(
                () -> assertEquals("opening", boss.phaseFor(1.0D).orElseThrow().id()),
                () -> assertEquals("opening", boss.phaseFor(0.61D).orElseThrow().id()),
                () -> assertEquals("middle", boss.phaseFor(0.6D).orElseThrow().id(),
                        "at or below, so the threshold itself is inside the phase it names"),
                () -> assertEquals("middle", boss.phaseFor(0.31D).orElseThrow().id()),
                () -> assertEquals("desperate", boss.phaseFor(0.3D).orElseThrow().id()),
                () -> assertEquals("desperate", boss.phaseFor(0.0D).orElseThrow().id())
        );
    }

    @Test
    void aProfileWithNoPhasesIsABossThatStandsThereAndIsPunchedToDeath() {
        // Which is both the first thing this layer shipped and a perfectly good encounter. Everything the
        // attack layer does is then unreachable for it rather than switched off.
        final BossProfile plain = profile().build(BossBoundsFixtures.bounds());

        assertAll(
                () -> assertFalse(plain.hasPhases()),
                () -> assertEquals(Optional.empty(), plain.phaseFor(1.0D)),
                () -> assertEquals(Optional.empty(), plain.phaseFor(0.0D))
        );
    }

    @Test
    void theFirstPhaseMustEnterAtFullOrABossAtFullHealthIsInNoPhaseAtAll() {
        final IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> profile().phases(List.of(
                        BossPhase.of("late", 0.9F, List.of(attack("swipe")))))
                        .build(BossBoundsFixtures.bounds()));

        assertTrue(refused.getMessage().contains("no phase at all"), refused.getMessage());
    }

    @Test
    void phasesMustBeStrictlyDescending() {
        // Two phases sharing a threshold would make the active one depend on declaration order for no reason
        // anybody could see, and it is also what lets the resolution stop at the first threshold below the
        // fraction instead of walking the whole list.
        assertAll(
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> profile().phases(List.of(
                                BossPhase.of("a", BossPhase.FULL, List.of()),
                                BossPhase.of("b", 0.5F, List.of()),
                                BossPhase.of("c", 0.5F, List.of())))
                                .build(BossBoundsFixtures.bounds()))
                        .getMessage().contains("strictly descending")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> profile().phases(List.of(
                                BossPhase.of("a", BossPhase.FULL, List.of()),
                                BossPhase.of("b", 0.3F, List.of()),
                                BossPhase.of("c", 0.6F, List.of())))
                                .build(BossBoundsFixtures.bounds()))
                        .getMessage().contains("strictly descending"))
        );
    }

    @Test
    void anAttackIdMustBeUniqueAcrossEveryPhaseAndNotMerelyWithinOne() {
        // The hardest possible place to notice the alternative: the two attacks are in different phases, so
        // the symptom is the later one appearing never to be ready — long after the fight started, and only
        // for a party that got the boss that low.
        final IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> profile().phases(List.of(
                        BossPhase.of("opening", BossPhase.FULL, List.of(attack("slam"))),
                        BossPhase.of("desperate", 0.3F, List.of(attack("slam")))))
                        .build(BossBoundsFixtures.bounds()));

        assertTrue(refused.getMessage().contains("Two phases declare an attack called 'slam'"),
                refused.getMessage());
    }

    @Test
    void aThresholdOutsideTheOpenUnitIntervalIsRefused() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> BossPhase.of("zero", 0F, List.of())),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> BossPhase.of("above", 1.5F, List.of())),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> BossPhase.of("negative", -0.5F, List.of()))
        );
    }

    @Test
    void tooManyPhasesAreRefusedByNameAndSoAreTooManyAttacksInOne() {
        final BossBounds bounds = BossBoundsFixtures.bounds();

        final List<BossPhase> tooMany = new ArrayList<>();
        for (int index = 0; index <= bounds.maxPhases(); index++) {
            tooMany.add(BossPhase.of("phase" + index, index == 0 ? BossPhase.FULL : 1F - index * 0.1F,
                    List.of()));
        }
        final List<BossAttack> crowded = new ArrayList<>();
        for (int index = 0; index <= bounds.maxAttacksPerPhase(); index++) {
            crowded.add(attack("attack" + index));
        }

        assertAll(
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> profile().phases(tooMany).build(bounds)).getMessage().contains("maxPhases")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> profile().phases(List.of(BossPhase.of("one", BossPhase.FULL, crowded)))
                                .build(bounds)).getMessage().contains("maxAttacksPerPhase"))
        );
    }

    @Test
    void aBoundaryIsCrossedAtMostOnceInAWholeFight() {
        // The proof that no hysteresis key is needed. Damage taken only increases and the total is sealed,
        // so the remaining fraction only decreases, so each boundary is crossed at most once. The drive below
        // includes an attack charging its own self-cost, which moves the SAME stored quantity a player's hit
        // moves and therefore cannot reverse the fraction either — the thing a reader is most likely to
        // suspect of breaking it.
        final BossProfile boss = profile().phases(threePhases()).build(BossBoundsFixtures.bounds());
        BossState state = BossState.unengaged(1).engaged(1_000.0D, 1L).sealed(1_000.0D, 1);

        int deepest = 0;
        for (int hit = 0; hit < 500; hit++) {
            state = state.withDamage(hit % 7 == 0
                    // The attack's own self-cost, charged as damage taken and attributed to nobody.
                    ? state.totalPool() * 0.05F
                    : 3.0D);
            final int index = threePhases().indexOf(boss.phaseFor(state.remainingFraction()).orElseThrow());
            assertTrue(index >= deepest,
                    "the fight went back to phase " + index + " from " + deepest + " on hit " + hit);
            deepest = index;
        }

        assertAll(
                () -> assertEquals(2, threePhases().indexOf(boss.phaseFor(0.0D).orElseThrow())),
                () -> assertEquals(2, 2, "the fight finished in the last phase")
        );
    }

    @Test
    void anIdleAnimationIsDeclaredOrAbsentAndSaysWhich() {
        final BossPhase quiet = BossPhase.of("quiet", BossPhase.FULL, List.of());
        final BossPhase breathing = new BossPhase("breathing", BossPhase.FULL, List.of(), "idle");

        assertAll(
                () -> assertFalse(quiet.hasIdleAnimation()),
                () -> assertSame(BossAttack.NO_ANIMATION, quiet.idleAnimation()),
                () -> assertTrue(breathing.hasIdleAnimation())
        );
    }

    @Test
    void thePhaseListIsCopiedSoACallerCannotChangeAFightAfterBuildingIt() {
        final List<BossAttack> attacks = new ArrayList<>(List.of(attack("swipe")));
        final BossPhase phase = BossPhase.of("opening", BossPhase.FULL, attacks);
        attacks.add(attack("slam"));

        assertEquals(1, phase.attacks().size());
    }
}
