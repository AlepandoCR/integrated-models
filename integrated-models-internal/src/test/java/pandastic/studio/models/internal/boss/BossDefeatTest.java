package pandastic.studio.models.internal.boss;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.boss.Boss;
import pandastic.studio.models.api.boss.BossListener;
import pandastic.studio.models.api.boss.BossProfile;
import pandastic.studio.models.api.boss.PauseReason;
import pandastic.studio.models.internal.view.ViewerIndex;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * How a boss dies, and the trap on the other side of it.
 *
 * <p>The kill goes through the platform's own kill path, which sets the health and calls the death routine
 * directly and therefore fires <strong>no damage event</strong>. The alternative a contributor reaches for
 * first — damaging the creature by a huge amount — goes <em>through</em> the damage pipeline, where this
 * engine's own listener zeroes it: a boss that can never die, with nothing in a log to point at.
 * {@link #theKillIsNotAHit()} is the assertion that stops it being "fixed" back.
 */
class BossDefeatTest {

    private final @NotNull RecordingBossHost host = new RecordingBossHost();
    private final @NotNull BossFixtures.FakeVisual visual = new BossFixtures.FakeVisual();
    private final @NotNull List<BossImpl> stopped = new ArrayList<>();

    /** The index the per-player samplers would fill; an arena is evaluated against it. */
    private final @NotNull ViewerIndex viewers = new ViewerIndex();

    /** A player whose own sampler has published, so they are inside the arena. */
    private @NotNull Player attacker(@NotNull String name) {
        final Player player = BossFixtures.player(name);
        BossFixtures.seen(this.viewers, player);
        return player;
    }

    private @NotNull BossImpl boss(@NotNull BossListener listener) {
        final BossProfile profile = BossProfile.builder()
                .basePool(100.0D)
                .vanillaToBossDamage(1.0D)
                .hitCooldownTicks(2L)
                .knockbackResistance(1.0D)
                .arena(BossFixtures.everywhere())
                .listener(listener)
                .build(BossFixtures.bounds());
        return new BossImpl(this.host, this.visual, profile, 1,
                new ArenaRoster(this.viewers),
                BossSettingsSource.fixed(BossFixtures.settings()),
                BossFixtures.faults(), BossPause.NONE, null, null, this.stopped::add);
    }

    @Test
    void theKillIsNotAHit() {
        // If this ever fails because damageCalls is non-zero, the fix is NOT to make the listener smarter.
        // The listener zeroes every hit on a boss unconditionally and must keep doing so; what has to stay
        // true is that the end of a fight never goes through it.
        final BossImpl boss = boss(BossListener.NONE);
        assertTrue(boss.engage());

        assertTrue(boss.defeat(null));

        assertAll(
                () -> assertEquals(1, this.host.kills),
                () -> assertEquals(0, this.host.damageCalls)
        );
    }

    @Test
    void theTopDamagerIsCreditedWhenTheCallerNamesNobody() {
        final BossImpl boss = boss(BossListener.NONE);
        assertTrue(boss.engage());
        final Player small = attacker("small");
        final Player big = attacker("big");
        this.host.setOnline(small);
        this.host.setOnline(big);

        boss.applyHit(boss.judge(small, null, false, BossFixtures.damageType("x"), 5.0D));
        boss.applyHit(boss.judge(big, null, false, BossFixtures.damageType("x"), 20.0D));
        assertTrue(boss.defeat(null));

        assertSame(big, this.host.lastCredit);
    }

    @Test
    void anExplicitCreditWins() {
        final BossImpl boss = boss(BossListener.NONE);
        assertTrue(boss.engage());
        final Player damager = attacker("damager");
        final Player named = attacker("named");
        this.host.setOnline(damager);
        boss.applyHit(boss.judge(damager, null, false, BossFixtures.damageType("x"), 20.0D));

        assertTrue(boss.defeat(named));

        assertSame(named, this.host.lastCredit);
    }

    @Test
    void anOfflineTopDamagerIsNoCreditRatherThanAGuess() {
        // A credit is a reference the platform has to be able to hand an advancement to, and a disconnected
        // player is not that. The ledger keeps their share either way.
        final BossImpl boss = boss(BossListener.NONE);
        assertTrue(boss.engage());
        final Player gone = attacker("gone");
        boss.applyHit(boss.judge(gone, null, false, BossFixtures.damageType("x"), 20.0D));

        assertTrue(boss.defeat(null));

        assertAll(
                () -> assertEquals(1, this.host.kills),
                () -> assertSame(null, this.host.lastCredit),
                () -> assertEquals(20.0D, boss.damageDealtBy(gone.getUniqueId()),
                        "the share survives for a consumer's reward split")
        );
    }

    @Test
    void theListenerIsToldBeforeTheCreatureIsKilledSoItStillExists() {
        final List<Integer> killsAtCallback = new ArrayList<>();
        final BossImpl boss = boss(new BossListener() {
            @Override
            public void onDefeat(@NotNull Boss boss, @Nullable Player credit) {
                killsAtCallback.add(BossDefeatTest.this.host.kills);
            }
        });
        assertTrue(boss.engage());

        assertTrue(boss.defeat(null));

        assertEquals(List.of(0), killsAtCallback);
    }

    @Test
    void aSpentPoolEndsTheFightOnTheHitThatSpentIt() {
        final BossImpl boss = boss(BossListener.NONE);
        assertTrue(boss.engage());
        // Sealed first, because isSpent() is gated on the seal.
        this.host.gameTime += 10L;
        boss.step();
        assertTrue(boss.getState().poolSealed());

        boss.applyHit(boss.judge(attacker("alep"), null, false,
                BossFixtures.damageType("x"), 100.0D));

        assertAll(
                () -> assertEquals(1, this.host.kills),
                () -> assertEquals(0, this.host.damageCalls),
                () -> assertTrue(boss.getState().isSpent()),
                () -> assertFalse(boss.isSpawned())
        );
    }

    @Test
    void theTeardownCancelsTheStepDespawnsTheVisualAndTellsTheRegistryExactlyOnce() {
        final BossImpl boss = boss(BossListener.NONE);
        boss.attach(dispatchedStep(boss));

        boss.despawn();
        boss.despawn();
        boss.despawn();

        assertAll(
                () -> assertTrue(this.host.isStepCancelled()),
                () -> assertEquals(1, this.visual.despawns,
                        "a boss owns its visual's lifetime, and owns it once"),
                () -> assertEquals(List.of(boss), this.stopped),
                () -> assertFalse(boss.isSpawned()),
                () -> assertEquals(1, this.host.restores,
                        "the three bind writes are put back once")
        );
    }

    @Test
    void theRetiredCallbackEndsTheBossWithoutRemovingAnything() {
        // The platform documents a retired callback as critical code: it must not remove entities, load
        // chunks or load worlds. So it does bookkeeping and nothing else, and in particular does not try to
        // write the creature back the way despawn() does.
        final BossImpl boss = boss(BossListener.NONE);
        boss.attach(dispatchedStep(boss));

        this.host.runRetired();

        assertAll(
                () -> assertFalse(boss.isSpawned()),
                () -> assertEquals(List.of(boss), this.stopped),
                () -> assertEquals(0, this.host.restores,
                        "nothing is written to a creature the platform has already taken away"),
                () -> assertEquals(1, this.visual.despawns)
        );
    }

    @Test
    void aDespawnedBossRefusesEverything() {
        final BossImpl boss = boss(BossListener.NONE);
        assertTrue(boss.engage());
        boss.despawn();

        assertAll(
                () -> assertFalse(boss.engage()),
                () -> assertFalse(boss.defeat(null)),
                () -> assertFalse(boss.isSpawned()),
                () -> assertTrue(boss.getCreature().isEmpty()),
                () -> assertTrue(boss.getEntity().isEmpty())
        );
    }

    @Test
    void aSecondDefeatIsRefusedRatherThanKillingTwice() {
        final BossImpl boss = boss(BossListener.NONE);
        assertTrue(boss.engage());

        assertAll(
                () -> assertTrue(boss.defeat(null)),
                () -> assertFalse(boss.defeat(null)),
                () -> assertEquals(1, this.host.kills)
        );
    }

    @Test
    void aPausedBossCanStillBeDefeatedByItsConsumer() {
        // A pause stops the boss acting and stops it being hurt; it does not stop a match state machine
        // ending the fight, which is the one instruction a consumer must always be able to give.
        final BossImpl boss = boss(BossListener.NONE);
        assertTrue(boss.engage());
        assertTrue(boss.pause(PauseReason.ADMIN));

        assertAll(
                () -> assertTrue(boss.defeat(null)),
                () -> assertEquals(1, this.host.kills)
        );
    }

    @Test
    void theAppearanceVocabularyIsRoutedToTheVisual() {
        // A boss IS a model, and the model it is made of is the rigged model the consumer bound to the
        // creature — so the component form and the flat form are one operation rather than two.
        final BossImpl boss = boss(BossListener.NONE);

        boss.setTint(0x00FF00);

        assertAll(
                () -> assertEquals(0x00FF00, this.visual.tint),
                () -> assertSame(this.visual.getRig(), boss.getRig()),
                () -> assertEquals("fixture", boss.getName())
        );
    }

    /** Dispatches a step on the recording host and hands back its handle. */
    private @NotNull BossTask dispatchedStep(@NotNull BossImpl boss) {
        final BossTask task = this.host.repeat(boss::step, boss::onCreatureRetired, 1L);
        if (task == null) {
            throw new IllegalStateException("the recording host refused a step");
        }
        return task;
    }
}
