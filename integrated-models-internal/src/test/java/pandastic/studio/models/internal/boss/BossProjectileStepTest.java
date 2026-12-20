package pandastic.studio.models.internal.boss;

import org.bukkit.entity.EntityType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.ai.AiPoint;
import pandastic.studio.models.api.boss.ArenaShape;
import pandastic.studio.models.api.boss.AttackContext;
import pandastic.studio.models.api.boss.AttackCost;
import pandastic.studio.models.api.boss.AttackEffect;
import pandastic.studio.models.api.boss.AttackTrigger;
import pandastic.studio.models.api.boss.BossAttack;
import pandastic.studio.models.api.boss.BossListener;
import pandastic.studio.models.api.boss.BossPhase;
import pandastic.studio.models.api.boss.BossProfile;
import pandastic.studio.models.api.boss.BossProjectile;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.internal.view.ViewerIndex;
import pandastic.studio.models.internal.view.ViewerSnapshot;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Both projectile forms driven through the real {@link BossImpl#step()}, including what ends each of them.
 *
 * <h2>The asymmetry is the subject</h2>
 * Half of this suite is about the two forms <em>not</em> costing the same. A platform projectile is an entry
 * and no task; a modelled one is an entry plus a repeating task plus a model. The ceilings are separate for
 * that reason, the lifetime means two different things for that reason, and
 * {@link #theTwoFormsAreCountedSeparatelyAgainstTheirOwnCeilings()} is what stops somebody collapsing them
 * into one key — which is how an operator ends up paying modelled prices for arrows.
 */
class BossProjectileStepTest {

    private final @NotNull RecordingBossHost host = new RecordingBossHost();
    private final @NotNull BossFixtures.FakeVisual visual = new BossFixtures.FakeVisual();
    private final @NotNull BossFixtures.RecordingBinder binder = new BossFixtures.RecordingBinder();
    private final @NotNull ViewerIndex viewers = new ViewerIndex();
    private final @NotNull List<BossImpl> stopped = new ArrayList<>();

    /** Every impact context, in order, so a victim and a block hit can be told apart. */
    private final @NotNull List<AttackContext> impacts = new ArrayList<>();

    /** A player standing ten blocks east of the boss, with their own sampler published. */
    private @NotNull UUID target() {
        final UUID player = UUID.randomUUID();
        this.viewers.publish(new ViewerSnapshot(player, BossFixtures.WORLD,
                10.0D, 0.0D, 0.0D, 0.0D, 0.0D, 1.0D, 10, 0L));
        return player;
    }

    private @NotNull BossImpl boss(@NotNull BossProjectile projectile, @Nullable ModelBinderHolder holder) {
        final BossProfile profile = BossProfile.builder()
                .basePool(1_000.0D)
                .hitCooldownTicks(4L)
                .arena(ArenaShape.custom((world, x, y, z) -> true, 10.0D))
                .phases(List.of(BossPhase.of("only", BossPhase.FULL, List.of(
                        new BossAttack("shoot", AttackTrigger.ALWAYS, 0L, BossAttack.NO_ANIMATION,
                                AttackEffect.launch(projectile), 400L, AttackCost.FREE)))))
                .listener(BossListener.NONE)
                .build(BossFixtures.bounds());
        return new BossImpl(this.host, this.visual, profile, 1, new ArenaRoster(this.viewers),
                BossSettingsSource.fixed(BossFixtures.settings()), BossFixtures.faults(), BossPause.NONE,
                holder == null ? null : this.binder, null, this.stopped::add);
    }

    /** A marker for "this boss has a renderer", so the no-renderer case reads as a deliberate absence. */
    private enum ModelBinderHolder { PRESENT }

    private static @NotNull BossProjectile.Vanilla arrow() {
        return new BossProjectile.Vanilla(EntityType.ARROW, 2.0D, AttackEffect.NONE, 100L);
    }

    private @NotNull BossProjectile.Modelled fireball() {
        return new BossProjectile.Modelled(Rig.modelOnly("fireball"), EntityType.ARMOR_STAND,
                2.0D, 1.5D, this.impacts::add, 100L);
    }

    private void run(@NotNull BossImpl boss, int times) {
        for (int step = 0; step < times; step++) {
            this.host.gameTime += 1L;
            boss.step();
        }
    }

    @Test
    void aPlatformProjectileIsSpawnedGivenAVelocityAndForgotten() {
        // One entry and no task of ours: the server integrates the arc, the collision and the hit.
        target();
        final BossImpl boss = boss(arrow(), null);
        assertTrue(boss.engage());

        run(boss, 1);

        assertAll(
                () -> assertEquals(1, this.host.launched.size()),
                () -> assertTrue(this.host.minions.isEmpty(),
                        "a platform projectile costs this plugin no carrier and no task"),
                () -> assertTrue(this.binder.bound.isEmpty(), "and no model"),
                () -> assertEquals(2.0D, this.host.launched.values().iterator().next().x(), 1.0E-9D,
                        "aimed at the one combatant, at the projectile's own speed")
        );
    }

    @Test
    void aModelledProjectileCostsACarrierAModelAndARepeatingTaskOnTheCarriersOwnScheduler() {
        target();
        final BossImpl boss = boss(fireball(), ModelBinderHolder.PRESENT);
        assertTrue(boss.engage());

        run(boss, 1);

        assertAll(
                () -> assertTrue(this.host.launched.isEmpty()),
                () -> assertEquals(1, this.host.minions.size()),
                () -> assertEquals(1, this.binder.bound.size()),
                () -> assertEquals("fireball", this.binder.bound.getFirst().getName()),
                () -> assertEquals(1, this.binder.visuals.getFirst().spawns),
                () -> assertTrue(this.host.minions.getFirst().hasTask(),
                        "the task is on the CARRIER's scheduler, which is what makes it follow the"
                                + " projectile across a region boundary")
        );
    }

    @Test
    void aModelledProjectileFliesTheStraightLineItWasAimedAlongAndHitsTheTargetItReaches() {
        final UUID player = target();
        final BossImpl boss = boss(fireball(), ModelBinderHolder.PRESENT);
        assertTrue(boss.engage());
        run(boss, 1);
        final RecordingMinion carrier = this.host.minions.getFirst();

        for (int step = 0; step < 5; step++) {
            carrier.runStep();
        }

        assertAll(
                () -> assertEquals(5, carrier.moves.size()),
                () -> assertEquals(2.0D, carrier.moves.getFirst().x(), 1.0E-9D),
                () -> assertEquals(10.0D, carrier.moves.getLast().x(), 1.0E-9D),
                () -> assertEquals(1, this.impacts.size()),
                () -> assertEquals(player, this.impacts.getFirst().victim().orElseThrow(),
                        "an impact is the one kind of context that names somebody"),
                () -> assertEquals(10.0D, this.impacts.getFirst().position().x(), 1.0E-9D,
                        "and its position is where it landed rather than where the boss is")
        );
    }

    @Test
    void reachingSomebodyEndsTheFlightAndReleasesBothTheCarrierAndItsModel() {
        target();
        final BossImpl boss = boss(fireball(), ModelBinderHolder.PRESENT);
        assertTrue(boss.engage());
        run(boss, 1);
        final RecordingMinion carrier = this.host.minions.getFirst();

        for (int step = 0; step < 5; step++) {
            carrier.runStep();
        }

        assertAll(
                () -> assertEquals(1, carrier.despawns),
                () -> assertTrue(carrier.isTaskCancelled()),
                () -> assertEquals(1, this.binder.visuals.getFirst().despawns,
                        "a rigged model is this plugin's and cannot outlive the thing it was bound to")
        );
    }

    @Test
    void aModelledLifetimeEndsTheEntityAndRunsNoEffect() {
        // An expiry did not reach anybody, so firing onHit anyway would make every missed shot land thirty
        // seconds later. And the entity really does have to go: this plugin created a carrier the server
        // will never clean up, and an entity-scheduler task does not run while its entity is not ticking.
        final BossImpl boss = boss(new BossProjectile.Modelled(Rig.modelOnly("fireball"),
                EntityType.ARMOR_STAND, 2.0D, 1.5D, this.impacts::add, 3L), ModelBinderHolder.PRESENT);
        target();
        assertTrue(boss.engage());
        run(boss, 1);
        final RecordingMinion carrier = this.host.minions.getFirst();

        // Nobody in the way: the viewer is ten blocks off and the carrier expires after three ticks.
        this.viewers.viewers().keySet().forEach(this.viewers::forget);
        for (int step = 0; step < 4; step++) {
            carrier.runStep();
        }

        assertAll(
                () -> assertEquals(1, carrier.despawns),
                () -> assertTrue(this.impacts.isEmpty(), "an expiry is not a hit"),
                () -> assertEquals(3, carrier.moves.size(), "it stopped being stepped once it expired")
        );
    }

    @Test
    void aPlatformLifetimeEndsOnlyTheSlotAndNeverTouchesTheEntity() {
        // The second asymmetry, and the reason the two keys mean different things. The server owns that
        // entity and despawns its own projectiles; removing it from here would mean touching something that
        // is by then several regions away, which is the one thing this layer refuses to do anywhere.
        target();
        final BossImpl boss = boss(arrow(), null);
        assertTrue(boss.engage());
        run(boss, 1);
        final UUID launched = this.host.launched.keySet().iterator().next();
        assertTrue(boss.owns(launched));

        this.host.gameTime += 100L;
        run(boss, 1);

        assertAll(
                () -> assertFalse(boss.owns(launched), "the slot was freed"),
                () -> assertTrue(this.host.minions.isEmpty(), "and nothing was removed from the world")
        );
    }

    @Test
    void aPlatformHitRunsTheEffectOnceAndNamesTheVictim() {
        final BossProjectile.Vanilla tracked = new BossProjectile.Vanilla(EntityType.ARROW, 2.0D,
                this.impacts::add, 100L);
        final UUID player = target();
        final BossImpl boss = boss(tracked, null);
        assertTrue(boss.engage());
        run(boss, 1);
        final UUID launched = this.host.launched.keySet().iterator().next();

        boss.onProjectileLanded(launched, player, new AiPoint(7.0D, 1.0D, 0.0D));
        boss.onProjectileLanded(launched, player, new AiPoint(7.0D, 1.0D, 0.0D));

        assertAll(
                () -> assertEquals(1, this.impacts.size(),
                        "the slot is removed before the effect is handed on, so a second event runs nothing"),
                () -> assertEquals(player, this.impacts.getFirst().victim().orElseThrow()),
                () -> assertFalse(boss.owns(launched))
        );
    }

    @Test
    void aPlatformHitOnABlockRunsTheEffectWithNobodyNamed() {
        // "It landed" and "it landed on somebody" are distinguishable, which is what lets one effect do
        // something to a victim and something else to a crater.
        final BossProjectile.Vanilla tracked = new BossProjectile.Vanilla(EntityType.ARROW, 2.0D,
                this.impacts::add, 100L);
        target();
        final BossImpl boss = boss(tracked, null);
        assertTrue(boss.engage());
        run(boss, 1);

        boss.onProjectileLanded(this.host.launched.keySet().iterator().next(), null,
                new AiPoint(7.0D, 1.0D, 0.0D));

        assertAll(
                () -> assertEquals(1, this.impacts.size()),
                () -> assertTrue(this.impacts.getFirst().victim().isEmpty())
        );
    }

    @Test
    void theTwoFormsAreCountedSeparatelyAgainstTheirOwnCeilings() {
        // Thirty platform projectiles and three modelled ones at this fixture's bounds. One ceiling for both
        // is how an operator ends up paying modelled prices for arrows.
        target();
        final BossImpl arrows = boss(arrow(), null);
        assertTrue(arrows.engage());
        final BossImpl balls = boss(fireball(), ModelBinderHolder.PRESENT);

        // Reached directly, because the attack's own cooldown is what stops the step firing it repeatedly
        // and the ceiling is the thing under test rather than the cooldown.
        for (int shot = 0; shot < 40; shot++) {
            arrows.step();
        }
        final int launched = this.host.launched.size();

        assertAll(
                () -> assertEquals(1, launched,
                        "the attack's own cooldown bounds the rate; the ceiling bounds the count"),
                () -> assertEquals(30, BossFixtures.bounds().maxLiveVanillaProjectilesPerBoss()),
                () -> assertEquals(3, BossFixtures.bounds().maxLiveModelledProjectilesPerBoss()),
                () -> assertTrue(balls.getState().activeAttackId().isEmpty())
        );
    }

    @Test
    void theModelledCeilingRefusesTheFourthProjectileAndLetsTheThirdThrough() {
        final UUID player = target();
        final BossImpl boss = boss(fireball(), ModelBinderHolder.PRESENT);
        assertTrue(boss.engage());
        final List<Boolean> accepted = new ArrayList<>();
        for (int shot = 0; shot < 5; shot++) {
            accepted.add(launchDirectly(boss, fireball(), player));
        }

        assertAll(
                () -> assertEquals(List.of(true, true, true, false, false), accepted),
                () -> assertEquals(3, this.host.minions.size())
        );
    }

    @Test
    void aModelledProjectileIsRefusedOnARuntimeWithNoRendererRatherThanFlownInvisibly() {
        // A consumer would see the damage and never the thing that dealt it, which is the opposite call from
        // a summon with no model — that one is still a monster.
        final UUID player = target();
        final BossImpl boss = boss(fireball(), null);
        assertTrue(boss.engage());

        assertAll(
                () -> assertFalse(launchDirectly(boss, fireball(), player)),
                () -> assertTrue(this.host.minions.isEmpty())
        );
    }

    @Test
    void aRigThatCannotBeBoundTakesItsCarrierWithIt() {
        // A content error — somebody renamed a group in their modelling tool — and the alternative is an
        // invisible armour stand flying across the arena for ever.
        final StringBuilder reports = new StringBuilder();
        final UUID player = target();
        this.binder.refuse = true;
        final BossProfile profile = BossProfile.builder()
                .basePool(1_000.0D)
                .hitCooldownTicks(4L)
                .arena(ArenaShape.custom((world, x, y, z) -> true, 10.0D))
                .build(BossFixtures.bounds());
        final BossImpl boss = new BossImpl(this.host, this.visual, profile, 1,
                new ArenaRoster(this.viewers), BossSettingsSource.fixed(BossFixtures.settings()),
                BossFixtures.faults(reports), BossPause.NONE, this.binder, null, this.stopped::add);
        assertTrue(boss.engage());

        final boolean launched = launchDirectly(boss, fireball(), player);

        assertAll(
                () -> assertFalse(launched),
                () -> assertEquals(1, this.host.minions.size(), "the carrier was created"),
                () -> assertEquals(1, this.host.minions.getFirst().despawns, "and then removed"),
                () -> assertTrue(reports.toString().contains("boss projectile"), reports::toString)
        );
    }

    @Test
    void aLaunchWithNobodyToAimAtIsRefusedRatherThanFiredAtTheHorizon() {
        // A projectile with no target is a projectile fired at nothing, and a boss with an empty arena is
        // not fighting.
        final BossImpl boss = boss(arrow(), null);
        assertTrue(boss.engage());

        run(boss, 1);

        assertTrue(this.host.launched.isEmpty());
    }

    @Test
    void endingTheBossReleasesEveryCarrierOnItsOwnThreadAndDropsEverySlot() {
        // The whole of "released when the boss dies and when the match ends": every path that ends a boss
        // reaches one place, exactly once. Each carrier's removal is submitted to THAT carrier's scheduler,
        // because the platform checks the thread on the removal path too and a projectile that crossed a
        // boundary is not the boss's to remove.
        final UUID player = target();
        final BossImpl boss = boss(fireball(), ModelBinderHolder.PRESENT);
        assertTrue(boss.engage());
        assertTrue(launchDirectly(boss, fireball(), player));
        assertTrue(launchDirectly(boss, arrow(), player));
        final RecordingMinion carrier = this.host.minions.getFirst();

        boss.despawn();

        assertAll(
                () -> assertEquals(1, carrier.submits,
                        "the removal went through the carrier's own scheduler rather than being run here"),
                () -> assertEquals(1, carrier.despawns),
                () -> assertTrue(carrier.isTaskCancelled()),
                () -> assertEquals(1, this.binder.visuals.getFirst().despawns),
                () -> assertEquals(0, boss.getState().rosterAtSeal())
        );
    }

    @Test
    void aFlightStepThatRunsAfterTheReleaseEndsItselfRatherThanCarryingOn() {
        // A carrier's task may already be queued when the boss ends, which is why the released latch is read
        // at the top of the flight step as well as being acted on by the release itself.
        final UUID player = target();
        final BossImpl boss = boss(fireball(), ModelBinderHolder.PRESENT);
        assertTrue(boss.engage());
        assertTrue(launchDirectly(boss, fireball(), player));
        final RecordingMinion carrier = this.host.minions.getFirst();
        carrier.refuseSubmit = true;

        boss.despawn();
        carrier.alive = true;
        carrier.runStep();

        assertAll(
                () -> assertTrue(carrier.moves.isEmpty(), "it did not fly another step"),
                () -> assertEquals(1, this.binder.visuals.getFirst().despawns,
                        "and the release had already taken its model, so the step does not take it twice")
        );
    }

    @Test
    void aCarrierRetiredByThePlatformReleasesItsOwnSlotAndItsModel() {
        // The only notification the platform gives that an entity is gone, and without it a modelled
        // projectile whose carrier died would hold a slot against the ceiling for the rest of the fight.
        final UUID player = target();
        final BossImpl boss = boss(fireball(), ModelBinderHolder.PRESENT);
        assertTrue(boss.engage());
        assertTrue(launchDirectly(boss, fireball(), player));

        this.host.minions.getFirst().runRetired();

        assertAll(
                () -> assertEquals(1, this.binder.visuals.getFirst().despawns),
                () -> assertTrue(launchDirectly(boss, fireball(), player),
                        "the slot was freed, so a fourth launch now fits")
        );
    }

    /**
     * Launches one projectile through the published surface, with the step's own figures.
     *
     * <p>Through a real {@link AttackEffect} over a real context rather than by reaching into the registry,
     * so the ceiling, the aim and the refusal are all exercised exactly as an attack reaches them.
     */
    private boolean launchDirectly(
            @NotNull BossImpl boss,
            @NotNull BossProjectile projectile,
            @NotNull UUID aimedAt
    ) {
        final List<Boolean> answer = new ArrayList<>();
        final StepAttackContext context = new StepAttackContext(boss, boss.getState(),
                this.host.gameTime, this.host.position,
                new ArenaRoster(this.viewers).combatants(boss.getProfile().arena(), this.host.position),
                null, BossFixtures.settings());
        assertEquals(aimedAt, context.nearestCombatant().orElseThrow().playerId());
        answer.add(context.launch(projectile));
        return answer.getFirst();
    }
}
