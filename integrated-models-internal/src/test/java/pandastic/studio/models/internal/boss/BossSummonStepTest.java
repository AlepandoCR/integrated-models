package pandastic.studio.models.internal.boss;

import org.bukkit.entity.EntityType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.ai.AiActivity;
import pandastic.studio.models.api.ai.AiActivityPlan;
import pandastic.studio.models.api.ai.AiBehaviour;
import pandastic.studio.models.api.ai.AiBounds;
import pandastic.studio.models.api.ai.AiContext;
import pandastic.studio.models.api.ai.AiPlan;
import pandastic.studio.models.api.ai.AiPoint;
import pandastic.studio.models.api.boss.ArenaShape;
import pandastic.studio.models.api.boss.AttackCost;
import pandastic.studio.models.api.boss.AttackEffect;
import pandastic.studio.models.api.boss.AttackTrigger;
import pandastic.studio.models.api.boss.BossAttack;
import pandastic.studio.models.api.boss.BossPhase;
import pandastic.studio.models.api.boss.BossProfile;
import pandastic.studio.models.api.boss.BossSummon;
import pandastic.studio.models.api.boss.SummonPolicy;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.internal.view.ViewerIndex;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Summons driven through the real {@link BossImpl#step()}: where they go, which thread creates them, and what
 * becomes of them.
 *
 * <h2>Half of this suite is about one {@code if}, and that is deliberate</h2>
 * {@link #aSummonOutsideTheBossesOwnChunkIsCreatedThroughTheRegionHopAndNeverInline()} and
 * {@link #aSummonInsideTheBossesOwnChunkIsCreatedInlineWithNoHopAtAll()} are the whole of the region
 * discipline, and they are worth more than they look: <strong>on the Paper fork this server runs, getting
 * that decision wrong is completely invisible.</strong> The platform's own entity-add thread check is
 * literally "am I a tick thread" and ignores the chunk coordinates, so a wrong-region spawn passes silently
 * here and throws on Folia — the mistake ships, and the first person to meet it is an operator who migrated.
 * Review and these two tests are the only check there is.
 */
class BossSummonStepTest {

    private final @NotNull RecordingBossHost host = new RecordingBossHost();
    private final @NotNull BossFixtures.FakeVisual visual = new BossFixtures.FakeVisual();
    private final @NotNull BossFixtures.RecordingBinder binder = new BossFixtures.RecordingBinder();
    private final @NotNull ViewerIndex viewers = new ViewerIndex();
    private final @NotNull List<BossImpl> stopped = new ArrayList<>();

    private @NotNull BossImpl boss(@NotNull BossSummon summon, boolean withRenderer) {
        return boss(summon, withRenderer, null);
    }

    private @NotNull BossImpl boss(
            @NotNull BossSummon summon,
            boolean withRenderer,
            @Nullable StringBuilder reports
    ) {
        final BossProfile profile = BossProfile.builder()
                .basePool(1_000.0D)
                .hitCooldownTicks(4L)
                .arena(ArenaShape.custom((world, x, y, z) -> true, 10.0D))
                .phases(List.of(BossPhase.of("only", BossPhase.FULL, List.of(
                        new BossAttack("call", AttackTrigger.ALWAYS, 0L, BossAttack.NO_ANIMATION,
                                AttackEffect.summon(summon), 400L, AttackCost.FREE)))))
                .build(BossFixtures.bounds());
        return new BossImpl(this.host, this.visual, profile, 1, new ArenaRoster(this.viewers),
                BossSettingsSource.fixed(BossFixtures.settings()),
                reports == null ? BossFixtures.faults() : BossFixtures.faults(reports),
                BossPause.NONE, withRenderer ? this.binder : null, null, this.stopped::add);
    }

    private static @NotNull BossSummon wave(int count, double spread, @NotNull SummonPolicy policy) {
        return new BossSummon(null, EntityType.ZOMBIE, null, count, spread, policy);
    }

    private void run(@NotNull BossImpl boss, int times) {
        for (int step = 0; step < times; step++) {
            this.host.gameTime += 1L;
            boss.step();
        }
    }

    @Test
    void aSummonInsideTheBossesOwnChunkIsCreatedInlineWithNoHopAtAll() {
        // A projectile and a nearby summon are both created at a position this thread already owns, so there
        // is nothing to dispatch and nothing to wait for. The hop list staying empty is the assertion.
        final BossImpl boss = boss(wave(1, 4.0D, SummonPolicy.DESPAWN), false);
        assertTrue(boss.engage());

        run(boss, 1);

        assertAll(
                () -> assertEquals(1, this.host.minions.size()),
                () -> assertTrue(this.host.hops.isEmpty(), () -> String.valueOf(this.host.hops)),
                () -> assertEquals(1, this.host.inlineSpawns.size()),
                () -> assertEquals(1, this.host.ownershipQuestions.size(),
                        "the question is asked once per summon, of the point it is going to")
        );
    }

    @Test
    void aSummonOutsideTheBossesOwnChunkIsCreatedThroughTheRegionHopAndNeverInline() {
        // The load-bearing half. Nothing on this server will complain if this is wrong.
        this.host.ownedRadiusBlocks = 4.0D;
        final BossImpl boss = boss(wave(1, 12.0D, SummonPolicy.DESPAWN), false);
        assertTrue(boss.engage());

        run(boss, 1);

        assertAll(
                () -> assertEquals(1, this.host.hops.size(),
                        "a summon beyond the owned radius went through the region scheduler"),
                () -> assertEquals(12.0D, this.host.hops.getFirst().x(), 1.0E-9D),
                () -> assertTrue(this.host.inlineSpawns.isEmpty(),
                        "and was NOT created on the boss's own thread"),
                () -> assertEquals(1, this.host.minions.size())
        );
    }

    @Test
    void theDecisionIsAskedOfThePointRatherThanOfTheBoss() {
        // Because the owning region is a property of the chunk a position falls in. A wave spread across a
        // boundary therefore splits: the near half inline and the far half dispatched, from one call.
        this.host.ownedRadiusBlocks = 5.0D;
        final BossImpl boss = boss(wave(4, 8.0D, SummonPolicy.DESPAWN), false);
        assertTrue(boss.engage());

        run(boss, 2);

        assertAll(
                () -> assertEquals(4, this.host.minions.size(), "the whole wave was created"),
                () -> assertEquals(4, this.host.hops.size(),
                        "every point on an eight-block ring is outside a five-block owned radius"),
                () -> assertTrue(this.host.inlineSpawns.isEmpty())
        );
    }

    @Test
    void aWaveIsPlacedOnARingAroundTheBossAndNotScatteredAtRandom() {
        // Reproducible on purpose: a wave's shape is then the same every time, a test of the region decision
        // is not flaky, and a summoning boss reads as deliberate rather than as a glitch.
        final AiPoint origin = new AiPoint(100.0D, 64.0D, -50.0D);

        assertAll(
                () -> assertEquals(104.0D, BossSummons.ringPoint(origin, 0, 4, 4.0D).x(), 1.0E-9D),
                () -> assertEquals(-50.0D, BossSummons.ringPoint(origin, 0, 4, 4.0D).z(), 1.0E-9D),
                () -> assertEquals(100.0D, BossSummons.ringPoint(origin, 1, 4, 4.0D).x(), 1.0E-9D),
                () -> assertEquals(-46.0D, BossSummons.ringPoint(origin, 1, 4, 4.0D).z(), 1.0E-9D),
                () -> assertEquals(96.0D, BossSummons.ringPoint(origin, 2, 4, 4.0D).x(), 1.0E-9D),
                () -> assertEquals(64.0D, BossSummons.ringPoint(origin, 3, 4, 4.0D).y(), 1.0E-9D,
                        "at the boss's own height, because a summon is placed beside it and not above it")
        );
    }

    @Test
    void aSpreadOfZeroPutsThemAllOnTheBoss() {
        assertEquals(new AiPoint(1.0D, 2.0D, 3.0D),
                BossSummons.ringPoint(new AiPoint(1.0D, 2.0D, 3.0D), 2, 5, 0.0D));
    }

    @Test
    void aWaveIsSpreadOverStepsAtTheBudgetRatherThanLandingInOneTick() {
        // Sixteen entity adds plus sixteen model binds in one tick all land on one region thread, which is
        // view.yml's spawnBudgetPerViewer precedent. This fixture's budget is two.
        final BossImpl boss = boss(wave(5, 4.0D, SummonPolicy.DESPAWN), false);
        assertTrue(boss.engage());
        final List<Integer> created = new ArrayList<>();

        for (int step = 0; step < 4; step++) {
            run(boss, 1);
            created.add(this.host.minions.size());
        }

        assertEquals(List.of(2, 4, 5, 5), created);
    }

    @Test
    void theLiveCeilingCountsWhatExistsAndWhatIsQueuedSoAWaveCannotOverflowOnTheWayOut() {
        // Admitting past the ceiling and then exceeding it as the queue drains would be a ceiling that
        // bounded nothing. Five is this fixture's maxLiveSummonsPerBoss.
        final BossImpl boss = boss(wave(5, 4.0D, SummonPolicy.DESPAWN), false);
        assertTrue(boss.engage());
        run(boss, 1);

        final int admittedAgain = admitDirectly(boss, wave(5, 4.0D, SummonPolicy.DESPAWN));
        run(boss, 5);

        assertAll(
                () -> assertEquals(0, admittedAgain,
                        "two live and three queued already fill the ceiling of five"),
                () -> assertEquals(5, this.host.minions.size())
        );
    }

    @Test
    void aSummonWhoseSpreadExceedsTheCeilingIsRefusedByNameAndCreatesNothing() {
        // The one coefficient in this whole layer whose violation is a region fault rather than a balance
        // one, so it is refused at the spawn as well as at the build — because a consumer can assemble the
        // effect by hand and BossAttack.requireWithin cannot see into a lambda.
        final StringBuilder reports = new StringBuilder();
        final BossImpl boss = boss(wave(1, 4.0D, SummonPolicy.DESPAWN), false, reports);
        assertTrue(boss.engage());

        final int admitted = admitDirectly(boss, wave(1, 100.0D, SummonPolicy.DESPAWN));

        assertAll(
                () -> assertEquals(0, admitted),
                () -> assertTrue(this.host.minions.isEmpty()),
                () -> assertTrue(reports.toString().contains("maxSummonSpreadBlocks"), reports::toString),
                () -> assertTrue(reports.toString().contains("correctness bound"), reports::toString)
        );
    }

    @Test
    void aSummonCarryingAPlanWithNoAdapterIsSpawnedWithoutOneAndReportedExactlyOnce() {
        // The AI layer's own documented stance — do not refuse to enable over a missing adapter — applied one
        // layer up. Refusing instead would turn a cosmetic degradation into a boss whose attacks silently do
        // nothing. Once per boss, because a wave of five would otherwise be five identical reports.
        final StringBuilder reports = new StringBuilder();
        final BossImpl boss = boss(new BossSummon(null, EntityType.ZOMBIE, packPlan(), 4, 4.0D,
                SummonPolicy.DESPAWN), false, reports);
        assertTrue(boss.engage());

        run(boss, 2);

        assertAll(
                () -> assertEquals(4, this.host.minions.size(), "they were spawned"),
                () -> assertEquals(1, reports.toString().split("no server-internals adapter").length - 1,
                        reports::toString)
        );
    }

    @Test
    void aSummonWithNoRigIsACreatureWithNoModelAndCostsNoBind() {
        final BossImpl boss = boss(wave(2, 4.0D, SummonPolicy.DESPAWN), true);
        assertTrue(boss.engage());

        run(boss, 1);

        assertAll(
                () -> assertEquals(2, this.host.minions.size()),
                () -> assertTrue(this.binder.bound.isEmpty())
        );
    }

    @Test
    void aSummonWithARigGetsAModelAndASummonWithNoRendererStillGetsSpawned() {
        // The opposite call from a projectile: an unmodelled creature is still a monster, while an unmodelled
        // projectile is an invisible one.
        final BossSummon modelled =
                new BossSummon(Rig.modelOnly("add"), EntityType.ZOMBIE, null, 1, 4.0D,
                        SummonPolicy.DESPAWN);
        final BossImpl rendered = boss(modelled, true);
        assertTrue(rendered.engage());
        run(rendered, 1);
        final int boundWithRenderer = this.binder.bound.size();

        final RecordingBossHost second = new RecordingBossHost();
        final BossProfile profile = BossProfile.builder()
                .basePool(1_000.0D)
                .hitCooldownTicks(4L)
                .arena(ArenaShape.custom((world, x, y, z) -> true, 10.0D))
                .phases(List.of(BossPhase.of("only", BossPhase.FULL, List.of(
                        new BossAttack("call", AttackTrigger.ALWAYS, 0L, BossAttack.NO_ANIMATION,
                                AttackEffect.summon(modelled), 400L, AttackCost.FREE)))))
                .build(BossFixtures.bounds());
        final BossImpl bare = new BossImpl(second, this.visual, profile, 1,
                new ArenaRoster(this.viewers), BossSettingsSource.fixed(BossFixtures.settings()),
                BossFixtures.faults(), BossPause.NONE, null, null, this.stopped::add);
        assertTrue(bare.engage());
        second.gameTime += 1L;
        bare.step();

        assertAll(
                () -> assertEquals(1, boundWithRenderer),
                () -> assertEquals(1, this.binder.visuals.getFirst().spawns),
                () -> assertEquals(1, second.minions.size(), "spawned anyway, with no model")
        );
    }

    @Test
    void eachPolicyEndsASummonItsOwnWayAndTheThreeAreDistinguishable() {
        // A despawn and a kill both leave an empty arena; only one of them drops loot, and KEEP is correct
        // precisely by doing nothing to the creature — so the record has to tell all three apart.
        final RecordingMinion despawned = endOneUnder(SummonPolicy.DESPAWN);
        final RecordingMinion killed = endOneUnder(SummonPolicy.KILL);
        final RecordingMinion kept = endOneUnder(SummonPolicy.KEEP);

        assertAll(
                () -> assertEquals(1, despawned.despawns),
                () -> assertEquals(0, despawned.kills),
                () -> assertEquals(0, killed.despawns),
                () -> assertEquals(1, killed.kills),
                () -> assertEquals(0, kept.despawns),
                () -> assertEquals(0, kept.kills),
                () -> assertTrue(kept.keptAlive, "KEEP leaves it exactly where it is")
        );
    }

    @Test
    void aKeptSummonStillGivesUpItsModelBecauseAModelIsThisPluginsAndNotTheCreatures() {
        final BossSummon modelled = new BossSummon(Rig.modelOnly("add"), EntityType.ZOMBIE, null, 1, 4.0D,
                SummonPolicy.KEEP);
        final BossImpl boss = boss(modelled, true);
        assertTrue(boss.engage());
        run(boss, 1);

        boss.despawn();

        assertAll(
                () -> assertTrue(this.host.minions.getFirst().keptAlive),
                () -> assertEquals(1, this.binder.visuals.getFirst().despawns,
                        "what is kept is the creature, not the thing that looked like a monster")
        );
    }

    @Test
    void endingTheBossSubmitsEachEndingToThatCreaturesOwnThreadAndEmptiesTheQueue() {
        // A summon that wandered two regions away is not the boss's to remove, and the platform checks the
        // thread on the removal path as well as on the add path. And a wave admitted on the step the boss
        // died must not spawn into an arena with no boss in it.
        final BossImpl boss = boss(wave(5, 4.0D, SummonPolicy.DESPAWN), false);
        assertTrue(boss.engage());
        run(boss, 1);
        assertEquals(2, this.host.minions.size());
        final RecordingMinion first = this.host.minions.getFirst();

        boss.despawn();
        run(boss, 5);

        assertAll(
                () -> assertEquals(1, first.submits,
                        "the ending went through the creature's own scheduler"),
                () -> assertEquals(1, first.despawns),
                () -> assertTrue(first.isTaskCancelled()),
                () -> assertEquals(2, this.host.minions.size(),
                        "the three still queued were never created")
        );
    }

    @Test
    void aSummonRetiredByThePlatformFreesItsOwnSlot() {
        // The only notification the platform gives that an entity is gone. Without this a boss that summons
        // waves would run out of slots permanently, with the live count saying it was at its ceiling and the
        // arena visibly empty — and asking the boss's own step instead would be reading another region's
        // entity.
        final BossImpl boss = boss(wave(5, 4.0D, SummonPolicy.DESPAWN), false);
        assertTrue(boss.engage());
        run(boss, 3);
        assertEquals(5, this.host.minions.size());
        assertEquals(0, admitDirectly(boss, wave(1, 4.0D, SummonPolicy.DESPAWN)));

        this.host.minions.getFirst().runRetired();
        this.host.minions.get(1).runRetired();

        assertEquals(2, admitDirectly(boss, wave(2, 4.0D, SummonPolicy.DESPAWN)),
                "two slots came back");
    }

    @Test
    void aSummonIsNotABossAndIsRegisteredAsNothing() {
        // "A summon cannot summon", observed rather than argued: a summoned creature gets a plan and a model
        // and is never handed to the boss layer, so there is no second boss and therefore no recursion.
        final BossImpl boss = boss(wave(3, 4.0D, SummonPolicy.DESPAWN), true);
        assertTrue(boss.engage());

        run(boss, 2);

        assertAll(
                () -> assertEquals(3, this.host.minions.size()),
                () -> assertTrue(this.stopped.isEmpty()),
                () -> assertTrue(this.host.minions.stream().allMatch(RecordingMinion::hasTask),
                        "each has a watcher and nothing else")
        );
    }

    @Test
    void aWatcherThatCannotBeDispatchedUnwindsItsOwnCreature() {
        // It went between the spawn and the dispatch: neither callback will ever run, so this layer owns the
        // unwind and the policy does not apply — nothing has happened a consumer would want loot from.
        final BossImpl boss = boss(wave(1, 4.0D, SummonPolicy.KILL), false);
        assertTrue(boss.engage());
        this.host.refuseSpawn = false;
        this.host.refuseMinionRepeat = true;

        run(boss, 1);

        assertAll(
                () -> assertEquals(1, this.host.minions.getFirst().despawns),
                () -> assertEquals(0, this.host.minions.getFirst().kills,
                        "the policy does not apply to something that never really existed"),
                () -> assertEquals(0, admitDirectly(boss, wave(5, 4.0D, SummonPolicy.DESPAWN)) - 5,
                        "and its slot was never held")
        );
    }

    @Test
    void aSpawnStillInFlightOnAnotherRegionWhenTheBossEndsCreatesNothingAtAll() {
        // The region hop means a spawn can genuinely be queued on another thread when the boss dies, and
        // releaseAll has already walked the live map by then. The creation checks the released latch on the
        // way IN, so the common case is that nothing is created — which is better than creating it and
        // undoing it, and is why the policy never applies to a creature the boss never really had.
        //
        // The check on the way OUT is a narrower race than this: the latch being set between the top of the
        // creation and the end of it, by a despawn on another thread. It is kept, and it is deliberately not
        // driven here, because making that interleaving deterministic would mean a fixture that is itself the
        // thing under test.
        this.host.ownedRadiusBlocks = 1.0D;
        this.host.runHopsImmediately = false;
        final BossImpl boss = boss(wave(1, 8.0D, SummonPolicy.KEEP), false);
        assertTrue(boss.engage());
        run(boss, 1);
        assertEquals(1, this.host.hopped.size(), "the spawn is queued on the target region");

        boss.despawn();
        this.host.drainHops();

        assertAll(
                () -> assertTrue(this.host.minions.isEmpty(),
                        "the creature was never created, so there is nothing to apply a policy to"),
                () -> assertTrue(this.host.hops.size() == 1, "and the hop itself still happened")
        );
    }

    /**
     * The smallest plan that builds, for the one test that needs a non-null one.
     *
     * <p>Built here rather than borrowed from the AI package's own fixture, which is package-private there —
     * the convention this project already states, where a second small copy is cheaper than making a test type
     * public across packages. Nothing about the plan's contents matters: what is under test is the branch that
     * notices there is no adapter to install it with.
     */
    private static @NotNull AiPlan packPlan() {
        return AiPlan.builder("adds", new AiBounds(3, 2, 7, 2, 2L, 40L, 11.0D, 500L, 8))
                .activity(AiActivityPlan.builder(AiActivity.IDLE)
                        .behaviour(0, new AiBehaviour() {

                            @Override
                            public @NotNull String name() {
                                return "stand";
                            }

                            @Override
                            public boolean canStart(@NotNull AiContext context) {
                                return true;
                            }

                            @Override
                            public void tick(@NotNull AiContext context, long ticksRunning) {
                                // Intentionally empty: a summon's behaviour is the consumer's.
                            }
                        })
                        .build())
                .defaultActivity(AiActivity.IDLE)
                .build();
    }

    /** Ends one summon under {@code policy} and hands back the creature it ended. */
    private @NotNull RecordingMinion endOneUnder(@NotNull SummonPolicy policy) {
        final RecordingBossHost host = new RecordingBossHost();
        final BossProfile profile = BossProfile.builder()
                .basePool(1_000.0D)
                .hitCooldownTicks(4L)
                .arena(ArenaShape.custom((world, x, y, z) -> true, 10.0D))
                .phases(List.of(BossPhase.of("only", BossPhase.FULL, List.of(
                        new BossAttack("call", AttackTrigger.ALWAYS, 0L, BossAttack.NO_ANIMATION,
                                AttackEffect.summon(wave(1, 4.0D, policy)), 400L, AttackCost.FREE)))))
                .build(BossFixtures.bounds());
        final BossImpl boss = new BossImpl(host, new BossFixtures.FakeVisual(), profile, 1,
                new ArenaRoster(this.viewers), BossSettingsSource.fixed(BossFixtures.settings()),
                BossFixtures.faults(), BossPause.NONE, null, null, this.stopped::add);
        assertTrue(boss.engage());
        host.gameTime += 1L;
        boss.step();
        assertEquals(1, host.minions.size());

        boss.despawn();
        return host.minions.getFirst();
    }

    /** Admits a wave through the published surface, with the step's own figures. */
    private int admitDirectly(@NotNull BossImpl boss, @NotNull BossSummon summon) {
        final StepAttackContext context = new StepAttackContext(boss, boss.getState(),
                this.host.gameTime, this.host.position, List.of(), null, BossFixtures.settings());
        return context.summon(summon);
    }
}
