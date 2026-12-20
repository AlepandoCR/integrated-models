package pandastic.studio.models.internal.boss;

import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.ai.AiIntent;
import pandastic.studio.models.api.ai.AiPoint;
import pandastic.studio.models.api.boss.ArenaShape;
import pandastic.studio.models.api.boss.Boss;
import pandastic.studio.models.api.boss.BossListener;
import pandastic.studio.models.api.boss.BossProfile;
import pandastic.studio.models.api.boss.DamageVerdict;
import pandastic.studio.models.api.boss.HitAttribution;
import pandastic.studio.models.api.boss.PauseReason;
import pandastic.studio.models.internal.ai.AiHost;
import pandastic.studio.models.internal.ai.AiTask;
import pandastic.studio.models.internal.ai.CreatureAiPause;
import pandastic.studio.models.internal.ai.IntentDriver;
import pandastic.studio.models.internal.ai.PlanPause;
import pandastic.studio.models.internal.view.ViewerIndex;
import pandastic.studio.models.internal.view.ViewerSnapshot;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pausing a boss completely: the four things a hold does, each pinned by the removal that would undo it.
 *
 * <h2>Why the hold is tested as four separate things</h2>
 * Because it <em>is</em> four separate things, and each one reaches a different place:
 *
 * <ol>
 *   <li>the creature is made <strong>unaware</strong>, which puts the server's own brain tick, both goal
 *       selectors, the path navigation, the move control and the look control past an early return;</li>
 *   <li>this layer's own <strong>step</strong> returns on its first line, which is outside the creature's
 *       tick entirely and so is reached by none of the above;</li>
 *   <li>the engine's own <strong>intent driver</strong> returns on its first line, which is the half that
 *       stops the boss <em>turning</em> — the platform's look call writes the rotation directly and never
 *       touches the look control, so being unaware does not stop it;</li>
 *   <li>the plan's <strong>sensors</strong> are held and its <strong>running behaviours</strong> are
 *       stopped, the first because a sensor is a scheduled task rather than part of the tick, the second
 *       because a behaviour's run is measured against game time and would otherwise resume believing it had
 *       been running for the whole hold.</li>
 * </ol>
 *
 * <p>Collapsing them into one assertion would leave three of the four removable without a failing test, and
 * every one of those removals produces the same symptom on a server: a boss that does something during the
 * explanation nobody asked it to do.
 *
 * <h2>What this suite cannot prove, and says so instead of implying otherwise</h2>
 * That being unaware really does stop the brain being ticked. That is bytecode on the server this plugin
 * targets and nothing executable here — a brain cannot be constructed in a pure-JVM test — so what is
 * asserted below is that the field is written, once in and once out, and that it is written through the
 * seam rather than guessed at. The chain from that field to an unreachable behaviour is cited where the
 * hold is implemented.
 */
class BossPauseTest {

    private final @NotNull AwareBossHost host = new AwareBossHost();
    private final @NotNull BossFixtures.FakeVisual visual = new BossFixtures.FakeVisual();
    private final @NotNull ViewerIndex viewers = new ViewerIndex();
    private final @NotNull List<BossImpl> stopped = new ArrayList<>();

    /** The plan a hold reaches, substituted so each of its three operations is counted separately. */
    private final @NotNull RecordingPlan plan = new RecordingPlan();

    /** How many times the arena shape has been asked about a point. A paused step must not ask. */
    private final @NotNull AtomicInteger arenaTests = new AtomicInteger();

    private @NotNull BossImpl boss() {
        return boss(BossListener.NONE);
    }

    /**
     * A boss whose arena counts the questions it is asked and whose AI half is the real one.
     *
     * <p>The arena counter is how "a paused step samples nothing" is asserted: the roster is evaluated by
     * asking the shape about every published viewer, so a step that counted the roster leaves a mark here
     * whatever it decided afterwards.
     */
    private @NotNull BossImpl boss(@NotNull BossListener listener) {
        final BossProfile profile = BossProfile.builder()
                .basePool(1_000.0D)
                .playerHealthGrowth(1.0D)
                .playerHealthExponent(1.0D)
                .vanillaToBossDamage(3.0D)
                .hitCooldownTicks(4L)
                .arena(ArenaShape.custom((world, x, y, z) -> {
                    this.arenaTests.incrementAndGet();
                    return true;
                }, 10.0D))
                .listener(listener)
                .build(BossFixtures.bounds());
        return new BossImpl(this.host, this.visual, profile, 1, new ArenaRoster(this.viewers),
                BossSettingsSource.fixed(BossFixtures.settings()), BossFixtures.faults(),
                new CreatureAiPause(this.host, () -> this.plan),
                null, null, this.stopped::add);
    }

    private void join() {
        this.viewers.publish(new ViewerSnapshot(UUID.randomUUID(), BossFixtures.WORLD,
                0.0D, 64.0D, 0.0D, 0.0D, 0.0D, 1.0D, 10, 0L));
    }

    /** A player whose own sampler has published, so they are inside the arena. */
    private @NotNull Player attacker(@NotNull String name) {
        final Player player = BossFixtures.player(name);
        BossFixtures.seen(this.viewers, player);
        return player;
    }

    // =================================================================================================
    // 1. The creature itself
    // =================================================================================================

    @Test
    void aPausedBossIsNotAwake() {
        // The reason set is the subject here as much as the field write is. A boolean would make the first
        // resume undo the first pause, and the symptom is a boss that starts swinging in the middle of the
        // explanation because a phase transition happened to finish — which is precisely the sequence
        // driven below.
        final BossImpl boss = boss();

        assertTrue(boss.pause(PauseReason.DIALOG), "the first hold begins the pause");
        final boolean awakeUnderOneHold = this.host.aware;

        assertFalse(boss.pause(PauseReason.DIALOG), "the same name twice is one hold");
        assertFalse(boss.pause(PauseReason.TRANSITION), "a second reason is not a second pause");
        final boolean awakeUnderTwoHolds = this.host.aware;

        assertFalse(boss.resume(PauseReason.DIALOG), "one hold is still in force");
        final boolean awakeAfterOneRelease = this.host.aware;

        assertTrue(boss.resume(PauseReason.TRANSITION), "the last release ends the pause");

        assertAll(
                () -> assertFalse(awakeUnderOneHold, "a held boss is not awake"),
                () -> assertFalse(awakeUnderTwoHolds, "nor under two holds"),
                () -> assertFalse(awakeAfterOneRelease,
                        "releasing one of two holds must not wake the boss: a boolean instead of a reason"
                                + " set is exactly what this assertion catches"),
                () -> assertTrue(this.host.aware, "the last release re-arms the creature"),
                () -> assertFalse(boss.isPaused()),
                () -> assertEquals(2, this.host.awareWrites,
                        "exactly one write on the way in and one on the way out, whatever the hold count")
        );
    }

    @Test
    void aReleasePutsBackTheAwarenessItFoundRatherThanForcingItOn() {
        // A consumer may have spawned the creature unaware on purpose. Forcing it awake on release would
        // make a hold a one-way change to something this layer does not own.
        this.host.aware = false;
        final BossImpl boss = boss();

        assertTrue(boss.pause(PauseReason.ADMIN));
        assertTrue(boss.resume(PauseReason.ADMIN));

        assertFalse(this.host.aware, "the creature was unaware before the hold and is unaware after it");
    }

    // =================================================================================================
    // 2. This layer's own step
    // =================================================================================================

    @Test
    void aPausedStepReadsNothing() {
        // The clock, the roster and every later trigger evaluation all sit below the pause check. Moving it
        // below either read leaves the hold working and the guarantee "a cooldown does not advance while
        // paused" false, with nothing to point at — which is why the counters are the assertion rather than
        // the published state.
        join();
        final BossImpl boss = boss();
        assertTrue(boss.engage());

        final int clockReadsAfterEngage = this.host.delegate.gameTimeReads;
        final int arenaTestsAfterEngage = this.arenaTests.get();

        assertTrue(boss.pause(PauseReason.DIALOG));
        final int clockReadsAfterTakingTheHold = this.host.delegate.gameTimeReads;
        final int arenaTestsAfterTakingTheHold = this.arenaTests.get();

        for (int step = 0; step < 50; step++) {
            this.host.delegate.gameTime += 1L;
            boss.step();
        }

        assertAll(
                () -> assertEquals(clockReadsAfterEngage, clockReadsAfterTakingTheHold,
                        "taking the hold must not read the clock either"),
                () -> assertEquals(arenaTestsAfterEngage, arenaTestsAfterTakingTheHold,
                        "nor count the roster"),
                () -> assertEquals(clockReadsAfterEngage, this.host.delegate.gameTimeReads,
                        "a paused step read the clock"),
                () -> assertEquals(arenaTestsAfterEngage, this.arenaTests.get(),
                        "a paused step sampled the roster"),
                () -> assertFalse(boss.getState().poolSealed(),
                        "a paused boss's grace window does not close either, by the absence of a term"),
                () -> assertTrue(boss.getState().paused())
        );
    }

    @Test
    void theGraceWindowClosesOnTheFirstStepAfterAReleaseAndNotDuringTheHold() {
        // The other half of the same guarantee: nothing is caught up. The window closes against the clock
        // it is read at, so a hold that spanned it does not seal retroactively and does not skip the seal.
        join();
        final BossImpl boss = boss();
        assertTrue(boss.engage());
        assertTrue(boss.pause(PauseReason.DIALOG));

        this.host.delegate.gameTime += 500L;
        boss.step();
        final boolean sealedWhileHeld = boss.getState().poolSealed();

        assertTrue(boss.resume(PauseReason.DIALOG));
        boss.step();

        assertAll(
                () -> assertFalse(sealedWhileHeld),
                () -> assertTrue(boss.getState().poolSealed(), "the first step after the release seals it")
        );
    }

    // =================================================================================================
    // 3. The engine's own intent driver
    // =================================================================================================

    @Test
    void aPausedBossDoesNotTurn() {
        // The half that cannot exist while the thing that turns the creature belongs to a consumer. The
        // platform's own look call writes the pitch, the yaw and the head yaw directly and never touches
        // the look control, so making the creature unaware does not stop it: a boss driven by a consumer's
        // own intent driver keeps watching the players through the explanation they are reading.
        final BossImpl boss = boss();
        final TurnRecordingHost creature = new TurnRecordingHost();
        final IntentDriver driver = new IntentDriver(
                creature,
                () -> AiIntent.lookAt(new AiPoint(10.0D, 64.0D, 10.0D)),
                this.plan::isIntentPaused,
                () -> true);
        assertTrue(driver.start());

        creature.runOnce();
        final int turnsBeforeTheHold = creature.looks;

        assertTrue(boss.pause(PauseReason.DIALOG));
        for (int pass = 0; pass < 20; pass++) {
            creature.runOnce();
        }
        final int turnsDuringTheHold = creature.looks;

        assertTrue(boss.resume(PauseReason.DIALOG));
        creature.runOnce();

        assertAll(
                () -> assertEquals(1, turnsBeforeTheHold, "an unheld driver turns the creature"),
                () -> assertEquals(1, turnsDuringTheHold,
                        "twenty passes of a held driver wrote not one rotation"),
                () -> assertEquals(2, creature.looks, "and the release puts the driving back"),
                () -> assertEquals(0, creature.moves,
                        "a look-only intent asks for no path, held or not")
        );
    }

    // =================================================================================================
    // 4. The plan
    // =================================================================================================

    @Test
    void aPausedBossHasNoRunningBehaviours() {
        // A behaviour's run is measured against the world's game time rather than against a counter, so one
        // that was running when the hold began resumes believing it has been running for the whole hold and
        // is stopped on the first tick back whatever its own continuation test says. The hold therefore
        // ends them on the way in, through the api's own stop path.
        final BossImpl boss = boss();

        assertEquals(0, this.plan.behaviourStops, "nothing is stopped before a hold is taken");

        assertTrue(boss.pause(PauseReason.DIALOG));
        final int stopsUnderOneHold = this.plan.behaviourStops;
        final boolean sensorsHeld = this.plan.sensorsPaused;
        final boolean intentHeld = this.plan.intentPaused;

        assertFalse(boss.pause(PauseReason.TRANSITION), "a second reason is not a second pause");
        final int stopsUnderTwoHolds = this.plan.behaviourStops;

        assertFalse(boss.resume(PauseReason.DIALOG));
        assertTrue(boss.resume(PauseReason.TRANSITION));

        assertAll(
                () -> assertEquals(1, stopsUnderOneHold, "the hold ended the running behaviours"),
                () -> assertEquals(1, stopsUnderTwoHolds,
                        "and a second reason does not end them a second time"),
                () -> assertTrue(sensorsHeld, "the plan's sensors are held by the same transition"),
                () -> assertTrue(intentHeld, "and so is the intent driver"),
                () -> assertFalse(this.plan.sensorsPaused, "the release puts the sensors back"),
                () -> assertFalse(this.plan.intentPaused, "and the driver"),
                () -> assertEquals(1, this.plan.behaviourStops,
                        "and nothing is restarted here — the brain's own next tick chooses what runs")
        );
    }

    @Test
    void aBossWithNoPlanIsStillHeldByTheStructuralHalf() {
        // A server with no adapter has no plans, so the only half of a hold that can apply is the one that
        // is plain platform API. That is the reason it is first: it must not sit behind anything that can
        // be absent.
        final BossImpl boss = new BossImpl(this.host, this.visual, BossFixtures.profile(), 1,
                new ArenaRoster(this.viewers), BossSettingsSource.fixed(BossFixtures.settings()),
                BossFixtures.faults(),
                new CreatureAiPause(this.host, () -> PlanPause.NONE),
                null, null, this.stopped::add);

        assertTrue(boss.pause(PauseReason.DIALOG));

        assertAll(
                () -> assertFalse(this.host.aware),
                () -> assertEquals(1, this.host.awareWrites)
        );
    }

    // =================================================================================================
    // 5. The damage, which is ignored and zeroed anyway
    // =================================================================================================

    @Test
    void aPausedBossIgnoresDamageAndStillZeroesIt() {
        // Two halves that have to hold together. The verdict is the hold's: accepting damage while the
        // players read an explanation is a boss that loses a quarter of its pool to a dialog nobody closed.
        // The zeroing is unconditional and happens whatever the verdict was, which is what makes "the
        // creature's own health is never what kills a boss" true rather than mostly true — and it is the
        // line a future short-circuit on the verdict would skip.
        final Player attacker = attacker("alep");
        final List<DamageVerdict> verdicts = new ArrayList<>();
        final BossImpl boss = boss(new BossListener() {
            @Override
            public void onHit(@NotNull Boss hit, @NotNull HitAttribution attribution,
                              @NotNull DamageVerdict verdict) {
                verdicts.add(verdict);
            }
        });
        final BossDamageListener listener = new BossDamageListener(
                creature -> creature.equals(this.host.creatureId()) ? boss : null);

        assertTrue(boss.engage());
        assertTrue(boss.pause(PauseReason.DIALOG));

        final EntityDamageEvent held = hit(attacker, 7.0D);
        listener.onDamage(held);

        final double takenWhileHeld = boss.getState().damageTaken();

        assertTrue(boss.resume(PauseReason.DIALOG));
        final EntityDamageEvent released = hit(attacker, 7.0D);
        listener.onDamage(released);

        assertAll(
                () -> assertEquals(0.0D, held.getFinalDamage(),
                        "a held boss's hit is zeroed too — the verdict must not short-circuit the zeroing"),
                () -> assertEquals(0.0D, takenWhileHeld, "and the pool did not move"),
                () -> assertEquals(List.of(DamageVerdict.IGNORED_PAUSED, DamageVerdict.ACCEPTED), verdicts,
                        "the consumer is told about the ignored hit as well, because 'why does hitting it"
                                + " do nothing' is the question the verdict exists to answer"),
                () -> assertEquals(0.0D, released.getFinalDamage(),
                        "an accepted hit is zeroed by exactly the same unconditional line"),
                () -> assertEquals(21.0D, boss.getState().damageTaken(),
                        "and the same hit after the release is converted and charged")
        );
    }

    // =================================================================================================
    // Fixtures
    // =================================================================================================

    /**
     * One damage event, built the only way there is.
     *
     * <p>Every public constructor of {@code EntityDamageEvent} is annotated for removal — the server is
     * meant to be the only caller — so the suppression is not a shortcut around a warning but the
     * acknowledgement that this test is standing where the server stands. It is worth standing there: the
     * unconditional zeroing is one line of this plugin, it is the line that makes the whole health design
     * true, and a previous phase recorded it as unassertable because an event was assumed to need a running
     * server. It does not: the constructor stores its arguments, {@code setDamage(double)} walks the
     * modifier map it was given, and {@code getFinalDamage()} sums it. No registry, no server, no world.
     *
     * <p>{@code "removal"} and not {@code "deprecation"}: the annotation carries {@code forRemoval = true},
     * for which the compiler emits only the removal warning, and a suppression key that suppresses nothing
     * is a claim about a warning that was never there.
     */
    @SuppressWarnings("removal")
    private @NotNull EntityDamageEvent hit(@NotNull Player attacker, double amount) {
        return new EntityDamageEvent(
                damagedCreature(),
                EntityDamageEvent.DamageCause.ENTITY_ATTACK,
                source(attacker),
                amount);
    }

    /** The boss's creature, as the event carries it: an identity and nothing else. */
    private @NotNull Entity damagedCreature() {
        final UUID identity = this.host.creatureId();
        return (Entity) Proxy.newProxyInstance(
                BossPauseTest.class.getClassLoader(),
                new Class<?>[]{Mob.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getUniqueId" -> identity;
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> identity.hashCode();
                    case "toString" -> "DamagedCreature " + identity;
                    default -> throw new AssertionError("The damage listener reads nothing from the"
                            + " damaged entity but its identity: " + method.getName() + " would be a read"
                            + " on whichever thread fired the event.");
                });
    }

    /** A damage source attributed to {@code attacker}, direct and not indirect. */
    private static @NotNull DamageSource source(@NotNull Player attacker) {
        final DamageType type = BossFixtures.damageType("player-attack");
        return (DamageSource) Proxy.newProxyInstance(
                BossPauseTest.class.getClassLoader(),
                new Class<?>[]{DamageSource.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getCausingEntity", "getDirectEntity" -> attacker;
                    case "isIndirect" -> false;
                    case "getDamageType" -> type;
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> 1;
                    case "toString" -> "player-attack by " + attacker;
                    default -> throw new AssertionError("The damage listener asks a source four things and"
                            + " interprets none of them: " + method.getName() + " means a damage-cause list"
                            + " has reappeared, which is the term-list trap this design refuses by asking"
                            + " one question instead — did a player cause this.");
                });
    }

    /**
     * A {@link PlanPause} that counts each of its three operations separately.
     *
     * <p>Separately, because collapsing them would let a hold that did two of the three pass an assertion
     * about "something stopped". And a hold cannot reach anything else: the seam declares three operations
     * and an uninstall is not one of them, which is what makes "a hold is not an uninstall" structural
     * rather than something a test has to watch for.
     */
    private static final class RecordingPlan implements PlanPause {

        volatile boolean sensorsPaused;
        volatile boolean intentPaused;
        int behaviourStops;

        boolean isIntentPaused() {
            return this.intentPaused;
        }

        @Override
        public void setSensorsPaused(boolean paused) {
            this.sensorsPaused = paused;
        }

        @Override
        public void setIntentPaused(boolean paused) {
            this.intentPaused = paused;
        }

        @Override
        public void stopRunningBehaviours() {
            this.behaviourStops++;
        }
    }

    /**
     * A {@link BossHost} whose creature answers the one question a hold asks it.
     *
     * <p>Everything else is delegated to {@link RecordingBossHost}, which already counts the clock reads
     * this suite's second test is about. Only {@link #mob()} differs, and it has to: that fixture's own
     * creature throws on every call, deliberately, so that a layer reading a creature above the seam fails
     * by name — and awareness is the first thing in this plugin that legitimately reads one.
     */
    private static final class AwareBossHost implements BossHost {

        private final @NotNull RecordingBossHost delegate = new RecordingBossHost();
        private final @NotNull Mob creature;

        /** The creature's awareness, as the hold last wrote it. */
        boolean aware = true;

        /** How many times it was written. One in and one out, whatever the hold count. */
        int awareWrites;

        AwareBossHost() {
            this.creature = (Mob) Proxy.newProxyInstance(
                    AwareBossHost.class.getClassLoader(),
                    new Class<?>[]{Mob.class},
                    (proxy, method, arguments) -> switch (method.getName()) {
                        case "isAware" -> this.aware;
                        case "setAware" -> {
                            this.aware = (Boolean) arguments[0];
                            this.awareWrites++;
                            yield null;
                        }
                        case "equals" -> proxy == arguments[0];
                        case "hashCode" -> 0;
                        case "toString" -> "AwareCreature";
                        default -> throw new AssertionError("A hold reads and writes exactly one field on"
                                + " a creature: " + method.getName() + " is something else, and anything"
                                + " else belongs on BossHost so the thread rule around it is expressible.");
                    });
        }

        @Override
        public @NotNull Mob mob() {
            return this.creature;
        }

        @Override
        public @NotNull UUID creatureId() {
            return this.delegate.creatureId();
        }

        @Override
        public boolean isOwnedByCurrentThread() {
            return this.delegate.isOwnedByCurrentThread();
        }

        @Override
        public boolean isAlive() {
            return this.delegate.isAlive();
        }

        @Override
        public long gameTime() {
            return this.delegate.gameTime();
        }

        @Override
        public boolean submit(@NotNull Runnable work) {
            return this.delegate.submit(work);
        }

        @Override
        public @Nullable BossTask repeat(
                @NotNull Runnable body,
                @NotNull Runnable retired,
                long periodTicks
        ) {
            return this.delegate.repeat(body, retired, periodTicks);
        }

        @Override
        public boolean prepare(double knockbackResistance) {
            return this.delegate.prepare(knockbackResistance);
        }

        @Override
        public void restore() {
            this.delegate.restore();
        }

        @Override
        public @Nullable Player onlinePlayer(@NotNull UUID playerId) {
            return this.delegate.onlinePlayer(playerId);
        }

        @Override
        public boolean kill(@Nullable Player credit) {
            return this.delegate.kill(credit);
        }

        @Override
        public @NotNull AiPoint position() {
            return this.delegate.position();
        }

        @Override
        public boolean ownsLocation(@NotNull AiPoint location) {
            return this.delegate.ownsLocation(location);
        }

        @Override
        public boolean runAt(@NotNull AiPoint location, @NotNull Runnable work) {
            return this.delegate.runAt(location, work);
        }

        @Override
        public @Nullable UUID launchProjectile(@NotNull EntityType type, @NotNull AiPoint velocity) {
            return this.delegate.launchProjectile(type, velocity);
        }

        @Override
        public @Nullable BossMinion spawnCarrier(@NotNull EntityType type, @NotNull AiPoint location) {
            return this.delegate.spawnCarrier(type, location);
        }

        @Override
        public @Nullable BossMinion spawnCreature(@NotNull EntityType type, @NotNull AiPoint location) {
            return this.delegate.spawnCreature(type, location);
        }

        @Override
        public boolean strike(@NotNull UUID target, double amount) {
            return this.delegate.strike(target, amount);
        }

        @Override
        public @NotNull String describe() {
            return this.delegate.describe();
        }
    }

    /**
     * An {@link AiHost} that records every rotation write and refuses everything a driver must not touch.
     *
     * <p>The refusals are the second half of the assertion. An intent driver that started reading the
     * creature's position, scanning for entities or asking about region boundaries would be doing work on
     * a thread whose only job is to apply a decision somebody else made, and that would fail here by name
     * rather than by being slow in production.
     *
     * <p>A second fake rather than the AI package's own, because that one is package-private there — the
     * convention this project already states, where a second copy is cheaper than making a test type public
     * across packages.
     */
    private static final class TurnRecordingHost implements AiHost {

        private final @NotNull UUID creatureId = UUID.randomUUID();

        /** Every rotation write. */
        int looks;

        /** Every move command. */
        int moves;

        /** How many times the path was asked to stop. */
        int stops;

        private @Nullable Runnable body;

        /** Runs the scheduled pass once, as the creature's own scheduler would. */
        void runOnce() {
            if (this.body == null) {
                throw new IllegalStateException("No driver has been scheduled");
            }
            this.body.run();
        }

        @Override
        public @NotNull Mob mob() {
            throw refuse("mob");
        }

        @Override
        public @NotNull UUID creatureId() {
            return this.creatureId;
        }

        @Override
        public boolean isOwnedByCurrentThread() {
            return true;
        }

        @Override
        public boolean isAlive() {
            return true;
        }

        @Override
        public @NotNull AiPoint position() {
            throw refuse("position");
        }

        @Override
        public long gameTime() {
            throw refuse("gameTime");
        }

        @Override
        public boolean submit(@NotNull Runnable work) {
            throw refuse("submit");
        }

        @Override
        public @Nullable AiTask repeat(
                @NotNull Runnable body,
                @NotNull Runnable retired,
                long periodTicks
        ) {
            if (periodTicks != IntentDriver.PERIOD_TICKS) {
                throw new AssertionError("A driver is dispatched at the creature tick rate and nothing"
                        + " else, because that is the rate its input is published at; got " + periodTicks);
            }
            this.body = body;
            return new AiTask() {

                @Override
                public void cancel() {
                    TurnRecordingHost.this.body = null;
                }

                @Override
                public boolean isCancelled() {
                    return TurnRecordingHost.this.body == null;
                }
            };
        }

        @Override
        public double ownedRadius(double requestedBlocks) {
            throw refuse("ownedRadius");
        }

        @Override
        public @NotNull List<Entity> entitiesWithin(double radiusBlocks) {
            throw refuse("entitiesWithin");
        }

        @Override
        public @NotNull List<Player> playersWithin(double radiusBlocks) {
            throw refuse("playersWithin");
        }

        @Override
        public boolean moveTo(@NotNull AiPoint destination, double speedMultiplier) {
            this.moves++;
            return true;
        }

        @Override
        public boolean stopMoving() {
            this.stops++;
            return false;
        }

        @Override
        public void lookAt(@NotNull AiPoint target) {
            this.looks++;
        }

        @Override
        public @NotNull String describe() {
            return "TurnRecordingCreature " + this.creatureId;
        }

        private static @NotNull AssertionError refuse(@NotNull String method) {
            return new AssertionError("An intent driver applies a decision and reads nothing else: "
                    + method + " is work on a thread whose only job is to apply what somebody else"
                    + " decided.");
        }
    }
}
