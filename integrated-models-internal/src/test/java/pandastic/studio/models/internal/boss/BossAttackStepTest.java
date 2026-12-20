package pandastic.studio.models.internal.boss;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.boss.ArenaShape;
import pandastic.studio.models.api.boss.AttackContext;
import pandastic.studio.models.api.boss.AttackCost;
import pandastic.studio.models.api.boss.AttackEffect;
import pandastic.studio.models.api.boss.AttackTrigger;
import pandastic.studio.models.api.boss.Boss;
import pandastic.studio.models.api.boss.BossAttack;
import pandastic.studio.models.api.boss.BossListener;
import pandastic.studio.models.api.boss.BossPhase;
import pandastic.studio.models.api.boss.BossProfile;
import pandastic.studio.models.api.boss.BossState;
import pandastic.studio.models.api.boss.PauseReason;
import pandastic.studio.models.internal.view.ViewerIndex;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The attack layer driven through the real {@link BossImpl#step()}: the callbacks, the phases, the animation
 * clips, the self-cost and the pause.
 *
 * <h2>Why this exists beside {@link AttackSequenceTest}</h2>
 * Because the sequence is arithmetic and everything that can go wrong around it is <em>ordering</em>. The
 * published state before {@code onTelegraph}, the self-cost before the effect, {@code onAttack} after it, the
 * idle clip stopped before the next one starts, and the whole pass sitting below the pause check — none of
 * those is visible from the sequence's own tests, and every one of them fails silently if got wrong.
 */
class BossAttackStepTest {

    private final @NotNull RecordingBossHost host = new RecordingBossHost();
    private final @NotNull BossFixtures.FakeVisual visual =
            new BossFixtures.FakeVisual().knowing("windup", "idle-one", "idle-two");
    private final @NotNull ViewerIndex viewers = new ViewerIndex();
    private final @NotNull List<BossImpl> stopped = new ArrayList<>();

    /** Everything the consumer was told, in order. */
    private final @NotNull List<String> told = new ArrayList<>();

    /** Every attack context an effect was handed, in order. */
    private final @NotNull List<AttackContext> effects = new ArrayList<>();

    private final @NotNull BossListener recorder = new BossListener() {

        @Override
        public void onTelegraph(@NotNull Boss boss, @NotNull BossAttack attack) {
            this.record(boss, "telegraph " + attack.id());
        }

        @Override
        public void onAttack(@NotNull Boss boss, @NotNull BossAttack attack) {
            this.record(boss, "attack " + attack.id());
        }

        @Override
        public void onPhase(@NotNull Boss boss, @NotNull BossPhase from, @NotNull BossPhase to) {
            this.record(boss, "phase " + from.id() + " -> " + to.id());
        }

        @Override
        public void onDefeat(@NotNull Boss boss, @org.jetbrains.annotations.Nullable
                org.bukkit.entity.Player credit) {
            this.record(boss, "defeat");
        }

        private void record(@NotNull Boss boss, @NotNull String what) {
            // The state is read inside the callback on purpose: "published before onTelegraph" is an
            // ordering, and the only way to assert an ordering is to look at the thing from inside the
            // callback that is supposed to come after it.
            BossAttackStepTest.this.told.add(what + " [" + boss.getState().activeAttackId() + '@'
                    + boss.getState().busyUntilGameTime() + ']');
        }
    };

    private @NotNull BossImpl boss(@NotNull List<BossPhase> phases) {
        final BossProfile profile = BossProfile.builder()
                .basePool(1_000.0D)
                .vanillaToBossDamage(3.0D)
                .hitCooldownTicks(4L)
                .arena(ArenaShape.custom((world, x, y, z) -> true, 10.0D))
                .listener(this.recorder)
                .phases(phases)
                .build(BossFixtures.bounds());
        return new BossImpl(this.host, this.visual, profile, 1, new ArenaRoster(this.viewers),
                BossSettingsSource.fixed(BossFixtures.settings()), BossFixtures.faults(), BossPause.NONE,
                null, null, this.stopped::add);
    }

    private @NotNull BossAttack recording(
            @NotNull String id,
            long telegraph,
            @NotNull AttackCost cost,
            @NotNull String animation
    ) {
        return new BossAttack(id, AttackTrigger.ALWAYS, telegraph, animation,
                this.effects::add, 100L, cost);
    }

    /** Steps the boss {@code times}, advancing the world clock with it. */
    private void run(@NotNull BossImpl boss, int times) {
        for (int step = 0; step < times; step++) {
            this.host.gameTime += 1L;
            boss.step();
        }
    }

    @Test
    void theStateIsPublishedBeforeTheTelegraphIsReportedAndTheEffectRunsBeforeTheAttackIs() {
        // Both halves of the ordering, read from inside the callbacks. A consumer told an attack has started
        // can read which one and how long it has from getState() rather than from the arguments alone, and a
        // consumer told an attack fired is being told about something that has already happened.
        final BossImpl boss = boss(List.of(BossPhase.of("only", BossPhase.FULL,
                List.of(recording("slam", 3L, AttackCost.recovering(2L), "windup")))));
        assertTrue(boss.engage());

        run(boss, 7);

        // The deadline is 1006 because the fixture's world starts at game time 1000, the attack starts on the
        // step that reads 1001, and it is busy for the three ticks of wind-up plus the two of recovery.
        assertAll(
                () -> assertEquals(List.of(
                                "telegraph slam [slam@1006]",
                                "attack slam [slam@1006]"),
                        this.told.stream().filter(line -> !line.startsWith("phase")).toList()),
                () -> assertEquals(1, this.effects.size()),
                () -> assertTrue(this.effects.getFirst().victim().isEmpty(),
                        "a step's own context names nobody; only a projectile's impact does")
        );
    }

    @Test
    void theAttacksOwnAnimationIsPlayedOnceAndTheIdleIsPutBackWhenItFinishes() {
        // A one-shot clip leaves the model standing at its last frame, so the idle has to be put back or a
        // boss that attacked once holds that pose for the rest of the fight.
        final BossImpl boss = boss(List.of(new BossPhase("only", BossPhase.FULL,
                List.of(recording("slam", 2L, AttackCost.recovering(1L), "windup")), "idle-one")));
        assertTrue(boss.engage());

        run(boss, 6);

        assertEquals(List.of("loop(idle-one)", "once(windup)", "loop(idle-one)"), this.visual.animations);
    }

    @Test
    void crossingAPhaseBoundaryStopsTheOutgoingIdleStartsTheIncomingOneAndReportsIt() {
        final BossImpl boss = boss(List.of(
                new BossPhase("opening", BossPhase.FULL, List.of(), "idle-one"),
                new BossPhase("desperate", 0.3F, List.of(), "idle-two")));
        assertTrue(boss.engage());
        run(boss, 10);
        assertTrue(boss.getState().poolSealed());

        boss.applyHit(boss.judge(attacker(), null, false, BossFixtures.damageType("mob_attack"), 300.0D));
        run(boss, 1);

        assertAll(
                () -> assertEquals(List.of("loop(idle-one)", "stop(idle-one)", "loop(idle-two)"),
                        this.visual.animations),
                () -> assertTrue(this.told.contains("phase opening -> desperate [@0]"),
                        () -> String.valueOf(this.told)),
                () -> assertEquals("desperate", boss.getState().phaseId())
        );
    }

    @Test
    void enteringTheFirstPhaseIsNotATransitionAndReportsNothing() {
        // There is no phase to report having left, and onPhase cannot carry a null. What it does do is start
        // the idle clip, which is what makes a boss that has just engaged look like a boss.
        final BossImpl boss = boss(List.of(
                new BossPhase("opening", BossPhase.FULL, List.of(), "idle-one")));
        assertTrue(boss.engage());

        run(boss, 1);

        assertAll(
                () -> assertTrue(this.told.isEmpty(), () -> String.valueOf(this.told)),
                () -> assertEquals(List.of("loop(idle-one)"), this.visual.animations),
                () -> assertEquals("opening", boss.getState().phaseId())
        );
    }

    @Test
    void aPausedStepEvaluatesNoTriggerAndSuspendsARunningTelegraph() {
        // The pause is the first line of the step, so the sequence is never advanced: a telegraph is
        // suspended rather than consumed, and on release it picks up exactly where it was. Measured against
        // game time instead, the clock below would have carried the whole wind-up away with nothing having
        // fired.
        final BossImpl boss = boss(List.of(BossPhase.of("only", BossPhase.FULL,
                List.of(recording("slam", 4L, AttackCost.FREE, BossAttack.NO_ANIMATION)))));
        assertTrue(boss.engage());
        run(boss, 2);
        assertEquals(1, this.told.size(), () -> String.valueOf(this.told));

        assertTrue(boss.pause(PauseReason.DIALOG));
        this.host.gameTime += 600L;
        for (int step = 0; step < 600; step++) {
            boss.step();
        }
        final int toldWhileHeld = this.told.size();

        assertTrue(boss.resume(PauseReason.DIALOG));
        run(boss, 1);
        final String afterOneStepBack = boss.getState().activeAttackId();
        final int firedAfterOneStepBack = this.effects.size();
        run(boss, 2);

        assertAll(
                () -> assertEquals(1, toldWhileHeld, "a paused step told the consumer something"),
                () -> assertEquals("slam", afterOneStepBack,
                        "the wind-up picked up where the hold left it rather than having been consumed"),
                () -> assertEquals(0, firedAfterOneStepBack,
                        "three of the four ticks of wind-up had elapsed, so nothing had fired"),
                () -> assertEquals(1, this.effects.size(),
                        "and two steps later the fourth tick elapsed and it did")
        );
    }

    @Test
    void anAttacksSelfCostIsChargedAsDamageTakenAndCreditsNobody() {
        // The same stored quantity a player's hit moves, so the remaining fraction stays monotonic and a
        // phase boundary stays crossable at most once. And not through the ledger, so a consumer's reward
        // split does not credit anybody for a boss having spent itself.
        final BossImpl boss = boss(List.of(BossPhase.of("only", BossPhase.FULL,
                List.of(recording("burn", 0L, new AttackCost(0L, 0.25F, 1F),
                        BossAttack.NO_ANIMATION)))));
        assertTrue(boss.engage());

        run(boss, 1);

        assertAll(
                () -> assertEquals(250.0D, boss.getState().damageTaken()),
                () -> assertTrue(boss.getCombatants().isEmpty(),
                        "a boss spending itself is not a combatant"),
                () -> assertTrue(boss.topDamager().isEmpty())
        );
    }

    @Test
    void aSelfCostThatSpendsThePoolKillsTheBossBeforeItsOwnEffectRuns() {
        // A desperation move that kills the boss is a desperation move that killed the boss. Running the
        // effect afterwards would be a dead boss attacking.
        // The trigger arms only once the players have landed something, so the boss has not already spent
        // its one firing of this attack on the steps that sealed the pool.
        final BossImpl boss = boss(List.of(BossPhase.of("only", BossPhase.FULL,
                List.of(new BossAttack("burn", context -> context.state().damageTaken() > 0.0D, 0L,
                        BossAttack.NO_ANIMATION, this.effects::add, 100L,
                        new AttackCost(0L, 0.5F, 1F))))));
        assertTrue(boss.engage());
        run(boss, 10);
        assertTrue(boss.getState().poolSealed());
        boss.applyHit(boss.judge(attacker(), null, false, BossFixtures.damageType("mob_attack"), 200.0D));

        run(boss, 1);

        assertAll(
                () -> assertEquals(1, this.host.kills),
                () -> assertEquals(0, this.host.damageCalls),
                () -> assertTrue(this.effects.isEmpty(), "the effect of a fatal self-cost did not run"),
                () -> assertTrue(this.told.stream().anyMatch(line -> line.startsWith("defeat")),
                        () -> String.valueOf(this.told))
        );
    }

    @Test
    void aTriggerThatThrowsIsTreatedAsNotArmedAndIsEventuallyStopped() {
        // The safe direction: the alternative is a broken trigger firing an attack every tick for ever. And
        // the attack below it still gets a turn, because the walk carries on past a refusal.
        final StringBuilder reports = new StringBuilder();
        final BossProfile profile = BossProfile.builder()
                .basePool(1_000.0D)
                .hitCooldownTicks(4L)
                .arena(ArenaShape.custom((world, x, y, z) -> true, 10.0D))
                .phases(List.of(BossPhase.of("only", BossPhase.FULL, List.of(
                        new BossAttack("broken", context -> {
                            throw new IllegalStateException("a consumer's own trigger");
                        }, 0L, BossAttack.NO_ANIMATION, AttackEffect.NONE, 100L, AttackCost.FREE),
                        new BossAttack("sound", AttackTrigger.ALWAYS, 0L, BossAttack.NO_ANIMATION,
                                this.effects::add, 100L, AttackCost.FREE)))))
                .build(BossFixtures.bounds());
        final BossImpl boss = new BossImpl(this.host, this.visual, profile, 1,
                new ArenaRoster(this.viewers), BossSettingsSource.fixed(BossFixtures.settings()),
                BossFixtures.faults(reports), BossPause.NONE, null, null, this.stopped::add);
        assertTrue(boss.engage());

        run(boss, 6);

        assertAll(
                () -> assertEquals(1, this.effects.size(),
                        "the attack below the broken trigger still fired"),
                () -> assertTrue(reports.toString().contains("boss attack trigger"), reports::toString),
                () -> assertTrue(reports.toString().contains("will not be called again"), reports::toString)
        );
    }

    @Test
    void anEffectThatThrowsIsNotReportedAsHavingAttackedButItsRecoveryStillRuns() {
        // An attack that failed did not happen, so onAttack is not fired. The recovery still runs, because
        // the boss has already committed to it and a skipped recovery would make a failing effect the one
        // move with no punishment window.
        final StringBuilder reports = new StringBuilder();
        final BossProfile profile = BossProfile.builder()
                .basePool(1_000.0D)
                .hitCooldownTicks(4L)
                .arena(ArenaShape.custom((world, x, y, z) -> true, 10.0D))
                .phases(List.of(BossPhase.of("only", BossPhase.FULL, List.of(
                        new BossAttack("broken", AttackTrigger.ALWAYS, 0L, BossAttack.NO_ANIMATION,
                                context -> {
                                    throw new IllegalStateException("a consumer's own effect");
                                }, 100L, AttackCost.recovering(3L))))))
                .listener(this.recorder)
                .build(BossFixtures.bounds());
        final BossImpl boss = new BossImpl(this.host, this.visual, profile, 1,
                new ArenaRoster(this.viewers), BossSettingsSource.fixed(BossFixtures.settings()),
                BossFixtures.faults(reports), BossPause.NONE, null, null, this.stopped::add);
        assertTrue(boss.engage());

        run(boss, 1);
        final String busyAfterTheFailure = boss.getState().activeAttackId();
        run(boss, 3);

        assertAll(
                () -> assertEquals("broken", busyAfterTheFailure, "the recovery still runs"),
                () -> assertTrue(this.told.stream().anyMatch(line -> line.startsWith("telegraph"))),
                () -> assertFalse(this.told.stream().anyMatch(line -> line.startsWith("attack")),
                        () -> String.valueOf(this.told)),
                () -> assertTrue(reports.toString().contains("boss attack effect"), reports::toString)
        );
    }

    @Test
    void aBossWithNoPhasesReadsNoClockOnceItsPoolIsSealed() {
        // The build before the attack layer, unchanged: everything the attack layer does is unreachable for
        // a boss that declares no phases rather than switched off, so the per-step cost of an idle fight is
        // still one volatile read and a few emptiness checks.
        final BossImpl boss = boss(List.of());
        assertTrue(boss.engage());
        this.host.gameTime += 10L;
        boss.step();
        assertTrue(boss.getState().poolSealed());
        final int readsAtSeal = this.host.gameTimeReads;

        run(boss, 50);

        assertEquals(readsAtSeal, this.host.gameTimeReads);
    }

    @Test
    void aFightingBossIsStillAFightingBossDuringTheGraceWindow() {
        // Deliberately not gated on the seal: during the window the published remaining fraction is exactly
        // one, so the phase resolved is the first one. A boss that could not attack until its pool was final
        // would stand still for the first five seconds of every fight.
        final BossImpl boss = boss(List.of(BossPhase.of("only", BossPhase.FULL,
                List.of(recording("jab", 0L, AttackCost.FREE, BossAttack.NO_ANIMATION)))));
        assertTrue(boss.engage());

        run(boss, 1);

        assertAll(
                () -> assertFalse(boss.getState().poolSealed()),
                () -> assertEquals(1, this.effects.size())
        );
    }

    @Test
    void theRecoveryWindowIsWhatMakesAHitWorthMoreAndItIsTheOnlySecondFactor() {
        // The conversion is the profile's factor times the recovery vulnerability and nothing else. Here the
        // profile converts at three and the attack opens the boss to two and a half times as much, so a
        // ten-point hit costs 75 during the recovery and 30 outside it.
        final BossImpl boss = boss(List.of(BossPhase.of("only", BossPhase.FULL,
                List.of(recording("slam", 1L, AttackCost.punishable(4L, 2.5F),
                        BossAttack.NO_ANIMATION)))));
        assertTrue(boss.engage());

        // Two steps: the first starts the attack, the second elapses its one tick of wind-up and fires it, so
        // the recovery window is open on exactly this hit.
        run(boss, 2);
        final double duringTheWindow = boss.judge(attacker(), null, false,
                BossFixtures.damageType("mob_attack"), 10.0D).hit().bossDamage();
        run(boss, 4);
        final double outsideTheWindow = boss.judge(attacker(), null, false,
                BossFixtures.damageType("mob_attack"), 10.0D).hit().bossDamage();

        assertAll(
                () -> assertEquals(75.0D, duringTheWindow),
                () -> assertEquals(30.0D, outsideTheWindow)
        );
    }

    @Test
    void aTelegraphIsNotYetThePunishment() {
        // Reading the vulnerability off the wind-up as well would punish a player for a blow that has not
        // landed, which inverts the whole reason a telegraph is worth reading.
        final BossImpl boss = boss(List.of(BossPhase.of("only", BossPhase.FULL,
                List.of(recording("slam", 4L, AttackCost.punishable(4L, 2.5F),
                        BossAttack.NO_ANIMATION)))));
        assertTrue(boss.engage());
        run(boss, 2);
        assertEquals("slam", boss.getState().activeAttackId());

        final double duringTheWindUp = boss.judge(attacker(), null, false,
                BossFixtures.damageType("mob_attack"), 10.0D).hit().bossDamage();

        assertEquals(30.0D, duringTheWindUp,
                "one of the four ticks of wind-up has elapsed, and a blow that has not landed is not yet a"
                        + " punishment");
    }

    @Test
    void theBusyDeadlineIsPublishedAgainstTheClockTheStepRead() {
        final BossImpl boss = boss(List.of(BossPhase.of("only", BossPhase.FULL,
                List.of(recording("slam", 3L, AttackCost.recovering(2L), BossAttack.NO_ANIMATION)))));
        assertTrue(boss.engage());
        this.host.gameTime = 500L;

        run(boss, 1);
        final BossState published = boss.getState();

        assertAll(
                () -> assertEquals("slam", published.activeAttackId()),
                () -> assertTrue(published.isBusy()),
                () -> assertEquals(506L, published.busyUntilGameTime(),
                        "the step read the clock at 501 and the attack is busy for five more ticks")
        );
    }

    /** A player whose own sampler has published, so they are inside the arena. */
    private @NotNull org.bukkit.entity.Player attacker() {
        final org.bukkit.entity.Player player = BossFixtures.player("alep");
        BossFixtures.seen(this.viewers, player);
        return player;
    }
}
