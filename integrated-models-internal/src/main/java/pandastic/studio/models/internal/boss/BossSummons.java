package pandastic.studio.models.internal.boss;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.ai.AiController;
import pandastic.studio.models.api.ai.AiPlan;
import pandastic.studio.models.api.ai.AiPoint;
import pandastic.studio.models.api.ai.CreatureAi;
import pandastic.studio.models.api.binding.ModelBinder;
import pandastic.studio.models.api.binding.RiggedModel;
import pandastic.studio.models.api.boss.BossBounds;
import pandastic.studio.models.api.boss.BossSummon;
import pandastic.studio.models.api.boss.SummonPolicy;
import pandastic.studio.models.api.rig.Rig;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Every creature one boss has out, where the next one goes, and what becomes of them when the boss ends.
 *
 * <h2>The region hop is load-bearing and nothing will tell you if it is missing</h2>
 * A summon placed outside the boss's own chunk is created on the thread that owns <em>its</em> chunk, through
 * {@link BossHost#runAt}, and never inline. That is correct because this class says so rather than because
 * the platform complains: on plain Paper the entity-add thread check is literally "am I a tick thread" and
 * <strong>ignores the chunk coordinates entirely</strong>, while on Folia it resolves real region ownership.
 * So the wrong answer here passes silently on the server in front of us and throws on the one an operator
 * migrates to — the mistake ships, and the first person to meet it is somebody else. {@code boss.yml}'s
 * {@code maxSummonSpreadBlocks} is the ceiling that keeps the reach to a chunk or two, which is why it is
 * documented as a correctness key and not a balance one.
 *
 * <p>Using the region scheduler here is not a breach of this project's "never the region scheduler for
 * per-entity work" rule: a spawn is per-<em>location</em> work, and the entity does not exist yet so it has
 * no scheduler of its own. Everything done to it afterwards goes through {@link BossMinion}, which is its own.
 *
 * <h2>A summon cannot summon, and there is no depth counter to get wrong</h2>
 * {@link BossSummon} carries a plan and no attacks, so a summoned creature has no path to
 * {@code AttackEffect.summon} at all. The recursion is unrepresentable rather than bounded, which is why
 * {@code maxSummonDepth} is a key that does not exist.
 *
 * <h2>Why every summon gets a scheduled task whose body does nothing</h2>
 * Because the retired callback installed with it is <strong>the only notification the platform gives that an
 * entity is gone</strong>. Without one, a summon that died would hold its slot against
 * {@code maxLiveSummonsPerBoss} for the rest of the fight, and a boss that summons waves would run out
 * permanently — with the live count saying it was at its ceiling and the arena visibly empty. Asking the
 * boss's own step instead would mean reading another region's entity, which is the thing this class exists to
 * avoid. The honest consequence, which the design's own bill does not include: a summon's cost is one
 * retained task <em>plus</em> whatever its plan's sensors cost.
 *
 * <h2>Threads</h2>
 * The boss's thread admits and drains; a target region's thread performs one spawn; each summon's own thread
 * runs its watcher and its ending. The maps are concurrent for exactly that reason.
 */
final class BossSummons implements BossStepWorker {

    /** One creature waiting to be spawned, and where on its wave's ring it goes. */
    private record Pending(@NotNull BossSummon summon, int indexInWave, int waveSize) {
    }

    /** One creature that exists. */
    private static final class Summoned {

        private final @NotNull BossMinion minion;
        private final @NotNull SummonPolicy policy;
        private final @Nullable RiggedModel visual;
        private @Nullable BossTask watcher;
        private boolean ended;

        private Summoned(
                @NotNull BossMinion minion,
                @NotNull SummonPolicy policy,
                @Nullable RiggedModel visual
        ) {
            this.minion = minion;
            this.policy = policy;
            this.visual = visual;
        }
    }

    private final @NotNull BossHost host;
    private final @NotNull BossFaults faults;
    private final @Nullable ModelBinder binder;
    private final @Nullable CreatureAi creatureAi;

    /** Guarded by {@code this}: admitted by the boss's thread, drained by the boss's thread. */
    private final @NotNull Deque<Pending> pending = new ArrayDeque<>();

    private final @NotNull Map<UUID, Summoned> live = new ConcurrentHashMap<>();

    /** Set once the boss has ended. Read by a spawn that was dispatched before the release. */
    private volatile boolean released;

    /** Whether the absence of an adapter has already been reported for this boss. */
    private boolean adapterReported;

    /**
     * @param host       the boss's creature, its position and the region hop
     * @param faults     where a failed bind or a missing adapter is reported
     * @param binder     how a model is put on a summon, or {@code null} on a runtime with no renderer, in
     *                   which case a summon is spawned without one rather than refused — unlike a projectile,
     *                   because an unmodelled creature is still a monster while an unmodelled projectile is
     *                   an invisible one
     * @param creatureAi how a plan is installed, or {@code null} on a server with no server-internals
     *                   adapter. A summon carrying a plan then spawns <em>without</em> one and is reported
     *                   once: the AI layer's own documented stance, "do not refuse to enable over a missing
     *                   adapter", applied one layer up
     */
    BossSummons(
            @NotNull BossHost host,
            @NotNull BossFaults faults,
            @Nullable ModelBinder binder,
            @Nullable CreatureAi creatureAi
    ) {
        this.host = Objects.requireNonNull(host, "host");
        this.faults = Objects.requireNonNull(faults, "faults");
        this.binder = binder;
        this.creatureAi = creatureAi;
    }

    /**
     * Accepts as much of {@code summon} as the live-count ceiling admits, and queues it.
     *
     * <p>The answer is how many were <em>admitted</em> rather than how many exist: a wave is spread over steps
     * at {@code summonSpawnBudgetPerStep}, because sixteen entity adds plus sixteen model binds in one tick
     * all land on one region thread. The ceiling counts what exists <strong>and</strong> what is queued, so a
     * boss cannot queue past it and then exceed it on the way out.
     *
     * <p>Owning-thread only.
     *
     * @param summon  what to summon
     * @param current the configuration this step read once, so the ceiling and the bounds a wave is
     *                checked against cannot come from two reload generations
     * @return how many creatures were admitted, between 0 and {@link BossSummon#count()}
     */
    int admit(@NotNull BossSummon summon, @NotNull BossSettings current) {
        Objects.requireNonNull(summon, "summon");
        Objects.requireNonNull(current, "current");
        if (this.released) {
            return 0;
        }
        final BossBounds bounds = current.bounds();
        try {
            // Checked here as well as at build, because a summon is reachable through an AttackEffect a
            // consumer assembled by hand, which BossAttack.requireWithin cannot see into. The spread half of
            // this is the one coefficient in the whole layer whose violation is a region fault.
            summon.requireWithin(bounds, "an engine-owned summon");
        } catch (final IllegalArgumentException refused) {
            this.faults.failed(BossFaults.SUMMON, this.host.describe(), refused);
            return 0;
        }

        synchronized (this) {
            final int room = bounds.maxLiveSummonsPerBoss() - this.live.size() - this.pending.size();
            final int admitted = Math.min(summon.count(), Math.max(0, room));
            for (int index = 0; index < admitted; index++) {
                this.pending.addLast(new Pending(summon, index, summon.count()));
            }
            return admitted;
        }
    }

    /**
     * Spawns up to {@code boss.yml}'s per-step budget of whatever is queued.
     *
     * <p>Owning-thread only, because it reads the boss's own position to place the ring around it. The spawns
     * themselves may land on other threads; see the class documentation.
     *
     * @param current the configuration this step read once; the budget and the watcher period both come
     *                from it
     * @return how many spawns were started
     */
    int drain(@NotNull BossSettings current) {
        Objects.requireNonNull(current, "current");
        if (this.released) {
            return 0;
        }
        final int budget = current.summonSpawnBudgetPerStep();
        int started = 0;
        while (started < budget) {
            final Pending next;
            synchronized (this) {
                next = this.pending.pollFirst();
            }
            if (next == null) {
                return started;
            }
            spawn(next, current.stepPeriodTicks());
            started++;
        }
        return started;
    }

    /**
     * Places one summon and creates it, inline or through the region hop.
     *
     * <p>The decision is the only thing in this method that matters, and it is one {@code if}: the point is
     * either in a chunk this thread owns or it is not. Both branches then run identical work.
     */
    private void spawn(@NotNull Pending unit, long watcherPeriodTicks) {
        final AiPoint where =
                ringPoint(this.host.position(), unit.indexInWave(), unit.waveSize(),
                        unit.summon().spreadBlocks());
        if (this.host.ownsLocation(where)) {
            create(unit.summon(), where, watcherPeriodTicks);
            return;
        }
        if (!this.host.runAt(where, () -> create(unit.summon(), where, watcherPeriodTicks))) {
            // The world has gone, so nothing will ever tick that region again. Nothing was created, so there
            // is nothing to unwind.
            this.faults.failed(BossFaults.SUMMON, this.host.describe(),
                    new IllegalStateException("A summon could not be placed at " + where
                            + ": the world it belongs to is no longer loaded"));
        }
    }

    /**
     * Creates one summon, on a thread that owns the chunk it is going into.
     *
     * <p>Order: the creature, then the model, then the plan, then the watcher. The model goes before the plan
     * because a failed bind should not leave a creature with behaviour installed on it, and the watcher goes
     * last because it is what makes the entry releasable — an entry registered before it would be one the
     * retired callback could not reach.
     */
    private void create(
            @NotNull BossSummon summon,
            @NotNull AiPoint where,
            long watcherPeriodTicks
    ) {
        if (this.released) {
            return;
        }
        final BossMinion minion = this.host.spawnCreature(summon.type(), where);
        if (minion == null) {
            return;
        }
        final Summoned entry = new Summoned(minion, summon.onBossEnd(), bindVisual(summon.rig(), minion));
        this.live.put(minion.entityId(), entry);
        installPlan(summon.plan(), minion);

        final BossTask watcher = minion.repeat(() -> {
        }, () -> retired(entry), watcherPeriodTicks);
        if (watcher == null) {
            // It went between the spawn and the dispatch: neither callback will ever run, so this layer owns
            // the unwind and the policy does not apply - nothing has happened that a consumer would want loot
            // from.
            forget(entry);
            minion.despawn();
            return;
        }
        entry.watcher = watcher;
        if (this.released) {
            // The boss ended while this spawn was in flight on another region's thread. Undone here rather
            // than left: releaseAll has already walked the map and would not see this entry.
            finish(entry);
        }
    }

    /** The model, or {@code null} for a summon that declared none or a runtime with no renderer. */
    private @Nullable RiggedModel bindVisual(@Nullable Rig rig, @NotNull BossMinion minion) {
        if (rig == null || this.binder == null) {
            return null;
        }
        try {
            final RiggedModel visual = this.binder.bind(rig, minion.entity());
            visual.spawn();
            return visual;
        } catch (final RuntimeException failure) {
            // A content error — somebody renamed a group in their modelling tool — and the binding layer
            // raises it with every unresolved name in the message. The creature stays: an add with no model
            // is still a monster, which is the opposite call from a projectile with no model.
            this.faults.failed(BossFaults.SUMMON, this.host.describe(), failure);
            return null;
        }
    }

    /**
     * The plan, when there is one and an adapter to install it with, <em>and</em> the driver that applies it.
     *
     * <h2>Why the engine drives this one and does not merely install it</h2>
     * A behaviour publishes an {@code AiIntent} and something else applies it. Installing a plan and
     * stopping there leaves a summon deciding where to walk and what to watch with nothing to turn either
     * into movement — a pack of adds that stands exactly where it was spawned, with every behaviour running
     * correctly and no diagnostic anywhere.
     *
     * <p>And the two-writer hazard that makes starting a driver an explicit instruction everywhere else
     * <strong>cannot arise here</strong>, which is what makes this the one install in the engine that is
     * allowed to drive what it installed: the controller never leaves this method. It is not returned, not
     * stored, not published on {@code BossSummon} and not reachable through {@code Boss}, so there is no
     * handle a consumer could start a second driver from. A boss's <em>own</em> creature is the opposite
     * case — this layer installs nothing on it, so any driver it has is one a consumer started, and the
     * instruction stays with them; see {@code Boss}'s own javadoc.
     *
     * <h2>Why the continuation and not an inline call</h2>
     * Starting the driver schedules a repeating task against the creature, so it is owning-thread work, and
     * the install itself has already dispatched onto exactly that thread. {@code thenAccept} therefore runs
     * on the thread that completes the future, which is the creature's own — the one dispatcher that follows
     * it across a region or world change. Joining instead would be the deadlock {@code CreatureAi.install}
     * warns about, from a region thread.
     *
     * <p>The resulting future is dropped for the same reason the original one was: a plan that could not be
     * installed leaves an ordinary creature, which is the identical degradation a missing adapter gives, and
     * a driver is not started for a plan that never arrived because {@code thenAccept} is skipped on a
     * failed future.
     */
    private void installPlan(@Nullable AiPlan plan, @NotNull BossMinion minion) {
        if (plan == null) {
            return;
        }
        if (this.creatureAi == null) {
            if (!this.adapterReported) {
                this.adapterReported = true;
                this.faults.failed(BossFaults.SUMMON, this.host.describe(), new IllegalStateException(
                        "This boss summons creatures carrying an AI plan, and no server-internals adapter is"
                                + " loaded, so they will be spawned without one and behave as their species"
                                + " does. Reported once per boss: a missing adapter is a degraded summon"
                                + " rather than a refused boss."));
            }
            return;
        }
        minion.asCreature().ifPresent(creature -> {
            try {
                // install() validates on this thread and dispatches the touching half to the creature's own,
                // so nothing here waits. driveIntent() is then the engine applying what it installed, on the
                // thread the future completes on, which is that same creature's own. See this method's
                // documentation for why driving is correct here and an explicit instruction everywhere else.
                this.creatureAi.install(plan, creature).thenAccept(AiController::driveIntent);
            } catch (final RuntimeException failure) {
                this.faults.failed(BossFaults.SUMMON, this.host.describe(), failure);
            }
        });
    }

    /** The platform's one notification that a summon is gone. Critical code: bookkeeping only. */
    private void retired(@NotNull Summoned entry) {
        forget(entry);
    }

    /**
     * Drops everything this layer holds for one summon, without touching the creature and without applying
     * its policy.
     *
     * <p>Two situations need exactly this: the platform has already retired it, and no thread may touch it
     * any more. In both of them the creature is already gone, so a policy would be applied to nothing — and
     * {@code KILL} in particular would be a death nobody could see and no loot anybody could collect. Both
     * paths used to fall through to a second release of the same model; the latch below is what makes every
     * path idempotent.
     *
     * @return whether this call was the one that ended the summon
     */
    private boolean forget(@NotNull Summoned entry) {
        if (entry.ended) {
            return false;
        }
        entry.ended = true;
        this.live.remove(entry.minion.entityId(), entry);
        final BossTask watcher = entry.watcher;
        if (watcher != null) {
            watcher.cancel();
        }
        releaseVisual(entry);
        return true;
    }

    /**
     * Ends one summon according to its policy, on its own thread.
     *
     * <p>Order: the watcher, then the model, then the policy. The watcher first because its retired callback
     * would otherwise fire inside the removal below and find an entry mid-teardown; the model before the
     * policy because a rigged model is this plugin's and cannot outlive the runtime that renders it — which
     * is why even {@link SummonPolicy#KEEP} keeps the creature and not the thing that looked like a monster.
     */
    private void finish(@NotNull Summoned entry) {
        if (!forget(entry)) {
            return;
        }
        switch (entry.policy) {
            case DESPAWN -> entry.minion.despawn();
            case KILL -> entry.minion.kill();
            case KEEP -> {
                // Nothing. From here it is an ordinary creature and this layer will never touch it again.
            }
        }
    }

    private void releaseVisual(@NotNull Summoned entry) {
        if (entry.visual != null) {
            entry.visual.despawn();
        }
    }

    /**
     * Whether a step has anything to do here.
     *
     * <p>Read by the boss's step so an idle fight stays an early return.
     */
    @Override
    public boolean hasWork() {
        synchronized (this) {
            return !this.pending.isEmpty();
        }
    }

    /**
     * {@inheritDoc}
     *
     * <p>The drain, and nothing the clock says: the per-step budget and the watcher period are both the
     * configuration's, so this worker reads the snapshot and leaves the game time alone.
     */
    @Override
    public void step(long gameTime, @NotNull BossSettings settings) {
        drain(settings);
    }

    /** How many creatures this boss has out. */
    int liveCount() {
        return this.live.size();
    }

    /** How many creatures are admitted and not yet created. */
    int pendingCount() {
        synchronized (this) {
            return this.pending.size();
        }
    }

    /**
     * Ends every summon according to its own policy, from whichever thread ended the boss.
     *
     * <p>Each ending is submitted to <strong>that creature's</strong> scheduler and never to the boss's: the
     * platform checks the thread on the removal path too, and a summon that wandered two regions away is not
     * the boss's to remove.
     *
     * <p>Idempotent, and it also empties the queue, so a wave admitted on the step the boss died does not
     * spawn into an arena with no boss in it.
     *
     * @return how many creatures were ended
     */
    int releaseAll() {
        this.released = true;
        synchronized (this) {
            this.pending.clear();
        }
        final List<Summoned> ending = new ArrayList<>(this.live.values());
        for (final Summoned entry : ending) {
            if (!entry.minion.submit(() -> finish(entry))) {
                // No thread may touch it any more, which means it has gone: the entry is all that is left.
                // forget() and not finish(), because a policy applied to a creature that is already gone is a
                // death nobody can see and loot nobody can collect.
                forget(entry);
            }
        }
        return ending.size();
    }

    /**
     * Where one creature of a wave goes.
     *
     * <p>Evenly spaced on a ring around the boss at its own height, and <strong>not scattered at
     * random</strong>: a wave's shape is then reproducible, a test of the region decision is not flaky, and a
     * summoning boss reads as deliberate rather than as a glitch. A consumer wanting a scatter calls
     * {@code summon} several times with a count of one.
     *
     * <p>A spread of zero puts them all on the boss, which is legal and is what a consumer wanting one add on
     * top of the boss asks for. A wave of one goes straight ahead on the ring's zero angle rather than on the
     * boss, because a single add at the spread the consumer asked for is what they asked for.
     */
    static @NotNull AiPoint ringPoint(
            @NotNull AiPoint origin,
            int indexInWave,
            int waveSize,
            double spreadBlocks
    ) {
        Objects.requireNonNull(origin, "origin");
        if (spreadBlocks <= 0.0D) {
            return origin;
        }
        final double angle = (2.0D * Math.PI * indexInWave) / Math.max(1, waveSize);
        return new AiPoint(
                origin.x() + spreadBlocks * Math.cos(angle),
                origin.y(),
                origin.z() + spreadBlocks * Math.sin(angle));
    }

    @Override
    public @NotNull String toString() {
        return "BossSummons[" + this.live.size() + " live, " + pendingCount() + " pending"
                + (this.released ? ", released" : "") + ']';
    }
}
