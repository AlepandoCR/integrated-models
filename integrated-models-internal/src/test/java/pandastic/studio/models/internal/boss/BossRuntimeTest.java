package pandastic.studio.models.internal.boss;

import org.bukkit.entity.Mob;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.boss.Boss;
import pandastic.studio.models.api.boss.BossProfile;
import pandastic.studio.models.internal.view.ViewerIndex;

import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The one door, the registry, and the teardown.
 *
 * <p>What the bind path has to get right is an <em>ordering</em>: everything that needs no creature throws
 * on the calling thread, everything that touches the creature happens on its own, and the registry entry
 * goes in before the step is dispatched so a hit landing on the same tick as the bind is already
 * attributable.
 */
class BossRuntimeTest {

    private final @NotNull RecordingBossHost host = new RecordingBossHost();
    private final @NotNull ViewerIndex viewers = new ViewerIndex();

    private @NotNull BossRuntime runtime() {
        return new BossRuntime(creature -> this.host, new ArenaRoster(this.viewers),
                BossSettingsSource.fixed(BossFixtures.settings()), BossFixtures.faults(),
                BossPause.Factory.NONE, null, null, null);
    }

    private @NotNull Mob creature() {
        return this.host.mob();
    }

    @Test
    void aBoundBossIsPreparedSteppedAndRegistered() {
        final BossRuntime runtime = runtime();

        final Boss boss = runtime.bind(new BossFixtures.FakeVisual(), BossFixtures.profile(),
                creature(), 3).join();

        assertAll(
                () -> assertEquals(1, this.host.prepares),
                () -> assertEquals(0.75D, this.host.preparedKnockbackResistance,
                        "the profile's own resistance, not the operator's"),
                () -> assertTrue(this.host.hasStep()),
                () -> assertEquals(1L, this.host.periodTicks, "the configured step period"),
                () -> assertEquals(1, runtime.count()),
                () -> assertSame(boss, runtime.byCreature(this.host.creatureId()).orElseThrow()),
                () -> assertSame(boss, runtime.bossOn(this.host.creatureId())),
                () -> assertEquals(3, boss.getState().level()),
                () -> assertTrue(boss.isSpawned())
        );
    }

    @Test
    void aProfileOutsideTheLiveBoundsIsRefusedOnTheCallingThreadBeforeAnythingIsTouched() {
        // A profile is built once and may be bound much later, after a reload that tightened something — so
        // the bounds are asked again here, on the calling thread, where a refusal naming a key is worth
        // having, and before a single write reaches the creature.
        final BossRuntime runtime = runtime();
        final BossProfile builtAgainstAWiderServer = BossProfile.builder()
                .basePool(1.0E8D)
                .arena(BossFixtures.everywhere())
                .build(new pandastic.studio.models.api.boss.BossBounds(
                        1.0E9D, 100, 1.0D, 2.0D, 0.0D, 2.0D, 128.0D,
                        1L, 100L, 10L, 1000.0D, 4.0D,
                        8, 16, 5L, 6000L, 200L, 200L, 0.25D,
                        8, 64, 600L, 16, 16.0D));

        final IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> runtime.bind(new BossFixtures.FakeVisual(), builtAgainstAWiderServer,
                        creature(), 1));

        assertAll(
                () -> assertTrue(refused.getMessage().contains("maxBasePool"), refused.getMessage()),
                () -> assertEquals(0, this.host.prepares),
                () -> assertFalse(this.host.hasStep()),
                () -> assertEquals(0, runtime.count())
        );
    }

    @Test
    void aLevelOutsideTheConfiguredRangeIsRefusedByName() {
        final BossRuntime runtime = runtime();

        assertAll(
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> runtime.bind(new BossFixtures.FakeVisual(), BossFixtures.profile(),
                                creature(), 0)).getMessage().contains("maxLevel")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> runtime.bind(new BossFixtures.FakeVisual(), BossFixtures.profile(),
                                creature(), 51)).getMessage().contains("maxLevel")),
                () -> assertEquals(0, this.host.prepares)
        );
    }

    @Test
    void aBindFromAnotherThreadIsDispatchedToTheCreaturesOwn() {
        // The three bind writes are only legal on the thread that owns the creature, and the platform has no
        // thread checking for any of them — so this layer will not trust a caller to have arranged it.
        this.host.owned = false;
        this.host.runSubmittedImmediately = false;
        final BossRuntime runtime = runtime();

        final CompletableFuture<Boss> binding = runtime.bind(new BossFixtures.FakeVisual(),
                BossFixtures.profile(), creature(), 1);

        assertAll(
                () -> assertFalse(binding.isDone(), "nothing has been prepared yet"),
                () -> assertEquals(1, this.host.submits),
                () -> assertEquals(0, this.host.prepares)
        );

        this.host.drainQueued();

        assertAll(
                () -> assertTrue(binding.isDone()),
                () -> assertEquals(1, this.host.prepares),
                () -> assertTrue(binding.join().isSpawned())
        );
    }

    @Test
    void aCreatureThatVanishedBeforeTheDispatchComesBackAlreadyDespawned() {
        // The one race a caller cannot avoid and cannot act on, which is why it is a value rather than a
        // failure.
        this.host.alive = false;
        final BossRuntime runtime = runtime();
        final BossFixtures.FakeVisual visual = new BossFixtures.FakeVisual();

        final Boss boss = runtime.bind(visual, BossFixtures.profile(), creature(), 1).join();

        assertAll(
                () -> assertFalse(boss.isSpawned()),
                () -> assertEquals(0, runtime.count()),
                () -> assertEquals(1, visual.despawns,
                        "a boss owns its visual's lifetime from the moment the binder returns")
        );
    }

    @Test
    void aCreatureThatVanishedBetweenThePrepareAndTheDispatchIsUnwound() {
        this.host.refuseRepeat = true;
        final BossRuntime runtime = runtime();
        final BossFixtures.FakeVisual visual = new BossFixtures.FakeVisual();

        final Boss boss = runtime.bind(visual, BossFixtures.profile(), creature(), 1).join();

        assertAll(
                () -> assertFalse(boss.isSpawned()),
                () -> assertEquals(0, runtime.count()),
                () -> assertEquals(1, visual.despawns)
        );
    }

    @Test
    void aCreatureWithNoThreadLeftRefusesTheBindWithoutFailingIt() {
        this.host.owned = false;
        this.host.refuseSubmit = true;
        final BossRuntime runtime = runtime();

        final Boss boss = runtime.bind(new BossFixtures.FakeVisual(), BossFixtures.profile(),
                creature(), 1).join();

        assertAll(
                () -> assertFalse(boss.isSpawned()),
                () -> assertEquals(0, this.host.prepares),
                () -> assertEquals(0, runtime.count())
        );
    }

    @Test
    void aBossRemovesItselfFromTheRegistryAsTheLastStepOfItsOwnTeardown() {
        // So membership is exactly "handed out and not yet despawned", with no cooperation from the
        // consumer that bound it.
        final BossRuntime runtime = runtime();
        final Boss boss = runtime.bind(new BossFixtures.FakeVisual(), BossFixtures.profile(),
                creature(), 1).join();
        assertEquals(1, runtime.count());

        boss.despawn();

        assertAll(
                () -> assertEquals(0, runtime.count()),
                () -> assertTrue(runtime.byCreature(this.host.creatureId()).isEmpty()),
                () -> assertEquals(0, runtime.live().size())
        );
    }

    @Test
    void shutdownEndsEveryBossAndIsIdempotent() {
        final BossRuntime runtime = runtime();
        final BossFixtures.FakeVisual visual = new BossFixtures.FakeVisual();
        final Boss boss = runtime.bind(visual, BossFixtures.profile(), creature(), 1).join();

        assertAll(
                () -> assertEquals(1, runtime.shutdown()),
                () -> assertEquals(0, runtime.shutdown()),
                () -> assertFalse(boss.isSpawned()),
                () -> assertEquals(1, visual.despawns),
                () -> assertTrue(this.host.isStepCancelled()),
                () -> assertEquals(0, runtime.count())
        );
    }

    @Test
    void aBindAfterShutdownIsRefusedRatherThanLeakingATask() {
        // A repeating task on an entity scheduler is never cancelled for a plugin on disable, so a boss
        // bound during shutdown would hold this plugin's classes across the classloader close.
        final BossRuntime runtime = runtime();
        runtime.shutdown();

        assertAll(
                () -> assertThrows(IllegalStateException.class,
                        () -> runtime.bind(new BossFixtures.FakeVisual(), BossFixtures.profile(),
                                creature(), 1)),
                () -> assertEquals(0, this.host.prepares)
        );
    }

    @Test
    void theLiveCollectionIsACopy() {
        final BossRuntime runtime = runtime();
        final Boss boss = runtime.bind(new BossFixtures.FakeVisual(), BossFixtures.profile(),
                creature(), 1).join();
        final var snapshot = runtime.live();

        boss.despawn();

        assertAll(
                () -> assertEquals(1, snapshot.size()),
                () -> assertEquals(0, runtime.live().size())
        );
    }

    @Test
    void theBoundsAreReadLiveRatherThanCaptured() {
        // A reload replaces them, and a profile built against a stale set has to be refused at bind with a
        // message naming a key the operator has already changed.
        final BossRuntime runtime = runtime();

        assertEquals(BossFixtures.bounds(), runtime.getBounds());
    }

    @Test
    void theCapabilityLineStatesTheWorstCaseTaskCountAcrossTwoFiles() {
        // The figure that matters is a product across two files plus two per-boss ceilings, which no single
        // key an operator opens says: five summons times four sensors from ai.yml, plus one retained task per
        // summon for the watcher that is the only notification the platform gives that one has died, plus one
        // per modelled projectile. 5*4 + 5 + 3 = 28 at this fixture's own bounds.
        //
        // This test used to assert the sentence "nothing fields any of that in this build", which the attack,
        // phase, projectile and summon layers made false. A claim about the build has to be deleted by
        // whatever makes it false, which is this commit.
        final String line = runtime().sayWhatABossMayField(4);

        assertAll(
                () -> assertTrue(line.contains("28 retained scheduled tasks"), () -> line),
                () -> assertTrue(line.contains("4 phase(s) of 6 attack(s)"), () -> line),
                () -> assertTrue(line.contains("30 platform projectile(s)"), () -> line),
                () -> assertTrue(line.contains("3 modelled one(s)"), () -> line),
                () -> assertTrue(line.contains("5 summon(s)"), () -> line),
                () -> assertTrue(line.contains("up to 4 sensors apiece from ai.yml"), () -> line),
                () -> assertTrue(line.contains("12.0 blocks from the boss, 2 per step"), () -> line),
                () -> assertTrue(line.contains("correctness ceiling"), () -> line),
                () -> assertTrue(line.contains("sealed 7 tick(s)"), () -> line)
        );
    }

    @Test
    void theListenerIsHandedOutRatherThanRegisteredSoATestNeedsNoServer() {
        final BossRuntime runtime = runtime();

        assertAll(
                () -> org.junit.jupiter.api.Assertions.assertNotNull(runtime.listener()),
                () -> assertSame(null, runtime.bossOn(this.host.creatureId()),
                        "a creature with no boss on it costs one map lookup that misses")
        );
    }
}
