package pandastic.studio.models.internal.boss;

import org.bukkit.entity.EntityType;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.ai.AiPoint;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A {@link BossHost} with no server under it that counts everything it is asked.
 *
 * <h2>Why the counters matter as much as the answers</h2>
 * Two of this layer's guarantees are about reads that <em>do not happen</em> rather than about values. "A
 * paused step reads nothing" is false the moment the pause check moves below the clock, and the symptom —
 * a cooldown that advances during a dialog — is invisible from any assertion about a published value. So
 * {@link #gameTimeReads} is an assertion, not a convenience.
 *
 * <p>And "the kill is not a hit" needs the opposite: a record that the platform's kill path was taken and
 * that nothing went through the damage pipeline. {@link #kills} is that record, and
 * {@link #damageCalls} exists so a future change that reaches for {@code damage(Double.MAX_VALUE)} —
 * which this engine's own listener would zero, producing a boss that can never die — fails by name.
 */
final class RecordingBossHost implements BossHost {

    private final @NotNull Mob mob = FakeBossMob.create();
    private final @NotNull UUID creatureId = UUID.randomUUID();
    private final @NotNull Map<UUID, Player> online = new HashMap<>();

    /** Whether the calling thread is pretending to own the creature. */
    boolean owned = true;

    /** Whether the creature still exists. */
    boolean alive = true;

    /** The world's tick counter, as the test sets it. */
    long gameTime = 1_000L;

    /** How many times the clock was read. An assertion about a paused step, not a convenience. */
    int gameTimeReads;

    /** How many times work was dispatched to the creature's own thread. */
    int submits;

    /** Whether submitted work runs immediately; {@code false} queues it into {@link #queued}. */
    boolean runSubmittedImmediately = true;

    /** Submitted work, when it is not being run immediately. */
    final @NotNull List<Runnable> queued = new ArrayList<>();

    /** How many times the three bind writes were made, and with what resistance. */
    int prepares;

    /** The resistance the last {@link #prepare} was given. */
    double preparedKnockbackResistance;

    /** How many times the bind writes were put back. */
    int restores;

    /** How many times the platform's kill path was taken, and who was credited. */
    int kills;

    /** Who the last kill credited. */
    @Nullable Player lastCredit;

    /**
     * How many times anything went through the damage pipeline.
     *
     * <p>Always zero, and that is the point: nothing in this layer may reach for {@code damage(...)} to
     * end a fight, because this engine's own listener zeroes it.
     */
    int damageCalls;

    /** The step body, so a test can drive it. */
    private @Nullable Runnable stepBody;

    /** The retired callback, so a test can drive the platform's one notification. */
    private @Nullable Runnable retiredBody;

    /** The period the step was dispatched at. */
    long periodTicks;

    /** Whether {@link #repeat} refuses, for a creature that went between the prepare and the dispatch. */
    boolean refuseRepeat;

    /** Whether {@link #submit} refuses, for a creature with no thread left. */
    boolean refuseSubmit;

    private final @NotNull RecordingTask task = new RecordingTask();

    @Override
    public @NotNull Mob mob() {
        return this.mob;
    }

    @Override
    public @NotNull UUID creatureId() {
        return this.creatureId;
    }

    @Override
    public boolean isOwnedByCurrentThread() {
        return this.owned;
    }

    @Override
    public boolean isAlive() {
        return this.alive;
    }

    @Override
    public long gameTime() {
        this.gameTimeReads++;
        return this.gameTime;
    }

    @Override
    public boolean submit(@NotNull Runnable work) {
        this.submits++;
        if (this.refuseSubmit) {
            return false;
        }
        if (this.runSubmittedImmediately) {
            work.run();
        } else {
            this.queued.add(work);
        }
        return true;
    }

    @Override
    public @Nullable BossTask repeat(
            @NotNull Runnable body,
            @NotNull Runnable retired,
            long periodTicks
    ) {
        if (this.refuseRepeat) {
            return null;
        }
        this.stepBody = body;
        this.retiredBody = retired;
        this.periodTicks = periodTicks;
        return this.task;
    }

    @Override
    public boolean prepare(double knockbackResistance) {
        if (!this.alive) {
            return false;
        }
        this.prepares++;
        this.preparedKnockbackResistance = knockbackResistance;
        return true;
    }

    @Override
    public void restore() {
        this.restores++;
    }

    @Override
    public @Nullable Player onlinePlayer(@NotNull UUID playerId) {
        return this.online.get(playerId);
    }

    @Override
    public boolean kill(@Nullable Player credit) {
        this.kills++;
        this.lastCredit = credit;
        this.alive = false;
        return true;
    }

    // =================================================================================================
    // The world around it
    // =================================================================================================

    /** Where the boss is, as the test sets it. */
    @NotNull AiPoint position = AiPoint.ORIGIN;

    /**
     * How far from {@link #position} this thread is pretending to own.
     *
     * <p>The whole of the region fixture, and it is a <em>radius</em> rather than a boolean because that is
     * what the real question is: a boss owns its own chunk and not the one next to it, so a summon placed on
     * a ring either falls inside or it does not. Sixteen blocks by default, which is one chunk — the unit a
     * region owns — so a spread inside that is inline and one outside it has to hop.
     */
    double ownedRadiusBlocks = 16.0D;

    /** Every point {@link #ownsLocation} was asked about, in order. */
    final @NotNull List<AiPoint> ownershipQuestions = new ArrayList<>();

    /** Every point {@link #runAt} was asked to hop to, in order. The region discipline, as a record. */
    final @NotNull List<AiPoint> hops = new ArrayList<>();

    /** Every point something was created at inline — that is, with no hop. */
    final @NotNull List<AiPoint> inlineSpawns = new ArrayList<>();

    /** Whether {@link #runAt} refuses, for a world that has been unloaded. */
    boolean refuseRunAt;

    /** Whether dispatched region work runs immediately; {@code false} queues it into {@link #hopped}. */
    boolean runHopsImmediately = true;

    /** Region work, when it is not being run immediately. */
    final @NotNull List<Runnable> hopped = new ArrayList<>();

    /** Every platform projectile launched, in order, with the velocity it was given. */
    final @NotNull Map<UUID, AiPoint> launched = new LinkedHashMap<>();

    /** Whether {@link #launchProjectile} refuses, for a type that cannot be spawned. */
    boolean refuseLaunch;

    /** Whether {@link #spawnCarrier} and {@link #spawnCreature} refuse. */
    boolean refuseSpawn;

    /** Whether a minion this host creates refuses its own repeating task. */
    boolean refuseMinionRepeat;

    /** Every carrier and creature this host created, in order. */
    final @NotNull List<RecordingMinion> minions = new ArrayList<>();

    /** Every strike, in order, as {@code target -> amount}. */
    final @NotNull List<String> strikes = new ArrayList<>();

    /** Who may be struck. A target not in here is in another region and is refused. */
    final @NotNull List<UUID> reachable = new ArrayList<>();

    @Override
    public @NotNull AiPoint position() {
        return this.position;
    }

    @Override
    public boolean ownsLocation(@NotNull AiPoint location) {
        this.ownershipQuestions.add(location);
        return Math.sqrt(this.position.distanceSquaredTo(location)) <= this.ownedRadiusBlocks;
    }

    @Override
    public boolean runAt(@NotNull AiPoint location, @NotNull Runnable work) {
        this.hops.add(location);
        if (this.refuseRunAt) {
            return false;
        }
        if (this.runHopsImmediately) {
            work.run();
        } else {
            this.hopped.add(work);
        }
        return true;
    }

    @Override
    public @Nullable UUID launchProjectile(@NotNull EntityType type, @NotNull AiPoint velocity) {
        if (this.refuseLaunch || !this.alive) {
            return null;
        }
        final UUID identity = UUID.randomUUID();
        this.launched.put(identity, velocity);
        return identity;
    }

    @Override
    public @Nullable BossMinion spawnCarrier(@NotNull EntityType type, @NotNull AiPoint location) {
        return create(type, location, false);
    }

    @Override
    public @Nullable BossMinion spawnCreature(@NotNull EntityType type, @NotNull AiPoint location) {
        return create(type, location, true);
    }

    private @Nullable BossMinion create(
            @NotNull EntityType type,
            @NotNull AiPoint location,
            boolean creature
    ) {
        if (this.refuseSpawn) {
            return null;
        }
        if (Math.sqrt(this.position.distanceSquaredTo(location)) <= this.ownedRadiusBlocks) {
            this.inlineSpawns.add(location);
        }
        final RecordingMinion minion = new RecordingMinion(type, location, creature);
        minion.refuseRepeat = this.refuseMinionRepeat;
        this.minions.add(minion);
        return minion;
    }

    @Override
    public boolean strike(@NotNull UUID target, double amount) {
        if (!this.reachable.contains(target)) {
            // The honest refusal: a mob cannot reach across a region boundary, so a target this thread does
            // not own is not hit rather than hit from the wrong thread.
            return false;
        }
        this.strikes.add(target + " -> " + amount);
        return true;
    }

    /** Runs whatever region work was dispatched while it was not running immediately. */
    void drainHops() {
        final List<Runnable> draining = new ArrayList<>(this.hopped);
        this.hopped.clear();
        draining.forEach(Runnable::run);
    }

    /** Every minion this host created that is still alive. */
    @NotNull List<RecordingMinion> liveMinions() {
        return this.minions.stream().filter(minion -> minion.alive).toList();
    }

    @Override
    public @NotNull String describe() {
        return "RecordingBoss " + this.creatureId;
    }

    /** Says that {@code player} is online, so a credit can be resolved. */
    void setOnline(@NotNull Player player) {
        this.online.put(player.getUniqueId(), player);
    }

    /** Runs the dispatched step once, as the creature's scheduler would. */
    void runStep() {
        if (this.stepBody == null) {
            throw new IllegalStateException("No step has been dispatched");
        }
        this.stepBody.run();
    }

    /** Runs the retired callback once, as the platform's only notification that the creature is gone. */
    void runRetired() {
        if (this.retiredBody == null) {
            throw new IllegalStateException("No step has been dispatched");
        }
        this.retiredBody.run();
    }

    /** Whether a step has been dispatched at all. */
    boolean hasStep() {
        return this.stepBody != null;
    }

    /** Whether the dispatched step has been cancelled. */
    boolean isStepCancelled() {
        return this.task.cancelled;
    }

    /** Drains whatever was queued by {@link #submit} while it was not running immediately. */
    void drainQueued() {
        final List<Runnable> draining = new ArrayList<>(this.queued);
        this.queued.clear();
        draining.forEach(Runnable::run);
    }

    private static final class RecordingTask implements BossTask {

        private boolean cancelled;

        @Override
        public void cancel() {
            this.cancelled = true;
        }

        @Override
        public boolean isCancelled() {
            return this.cancelled;
        }
    }
}
