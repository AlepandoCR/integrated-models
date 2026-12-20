package pandastic.studio.models.internal.boss;

import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Mob;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.ai.AiPoint;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * A {@link BossMinion} with no server under it that records what was done to it.
 *
 * <h2>Why the ending is three separate counters</h2>
 * Because {@code SummonPolicy} has three answers and two of them look identical from the outside unless the
 * record distinguishes them. A despawn and a kill both leave an empty arena; only one of them drops loot, and
 * a test that counted "it ended" would pass against either. {@link #keptAlive} is the third, and it is the one
 * that would otherwise be invisible: {@code KEEP} is correct precisely by doing nothing to the creature, so
 * the assertion has to be that nothing was done.
 *
 * <h2>And why the task's retired callback is held rather than fired</h2>
 * It is the only notification the platform gives that an entity is gone, so a layer that forgot to install one
 * would hold a slot against a boss's live-count ceiling for the rest of the fight — with the count saying the
 * boss was at its ceiling and the arena visibly empty. {@link #runRetired()} is how a test asks that question.
 */
final class RecordingMinion implements BossMinion {

    private final @NotNull UUID entityId = UUID.randomUUID();
    private final @NotNull EntityType type;
    private final @NotNull Entity entity;
    private final @Nullable Mob creature;

    /** Where it was created. */
    final @NotNull AiPoint spawnedAt;

    /** Where it has been moved to, in order. One entry per flight step. */
    final @NotNull List<AiPoint> moves = new ArrayList<>();

    /** Whether it still exists. */
    boolean alive = true;

    /** How many times it was removed with no death. */
    int despawns;

    /** How many times it was killed through the platform's own death path. */
    int kills;

    /** Whether it was ended at all. {@code false} after a release is the whole of what KEEP means. */
    boolean keptAlive = true;

    /** How many times work was dispatched to its own thread. */
    int submits;

    /** Whether {@link #submit} refuses, for an entity whose thread has gone. */
    boolean refuseSubmit;

    /** Whether {@link #repeat} refuses, for an entity that went between the spawn and the dispatch. */
    boolean refuseRepeat;

    /** The period its task was dispatched at. */
    long periodTicks;

    private @Nullable Runnable body;
    private @Nullable Runnable retired;
    private final @NotNull RecordingMinionTask task = new RecordingMinionTask();

    RecordingMinion(@NotNull EntityType type, @NotNull AiPoint spawnedAt, boolean creature) {
        this.type = type;
        this.spawnedAt = spawnedAt;
        this.creature = creature ? mobProxy() : null;
        this.entity = creature ? this.creature : entityProxy();
    }

    @Override
    public @NotNull UUID entityId() {
        return this.entityId;
    }

    @Override
    public @NotNull Entity entity() {
        return this.entity;
    }

    @Override
    public @NotNull Optional<Mob> asCreature() {
        return Optional.ofNullable(this.creature);
    }

    @Override
    public boolean isAlive() {
        return this.alive;
    }

    @Override
    public @NotNull AiPoint position() {
        return this.moves.isEmpty() ? this.spawnedAt : this.moves.getLast();
    }

    @Override
    public boolean moveTo(@NotNull AiPoint target) {
        if (!this.alive) {
            return false;
        }
        this.moves.add(target);
        return true;
    }

    @Override
    public boolean submit(@NotNull Runnable work) {
        this.submits++;
        if (this.refuseSubmit) {
            return false;
        }
        work.run();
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
        this.body = body;
        this.retired = retired;
        this.periodTicks = periodTicks;
        return this.task;
    }

    @Override
    public void despawn() {
        this.despawns++;
        this.keptAlive = false;
        this.alive = false;
    }

    @Override
    public void kill() {
        this.kills++;
        this.keptAlive = false;
        this.alive = false;
    }

    @Override
    public @NotNull String describe() {
        return "RecordingMinion " + this.type + ' ' + this.entityId;
    }

    /** Runs its dispatched body once, as its own scheduler would. */
    void runStep() {
        if (this.body == null) {
            throw new IllegalStateException("No task has been dispatched for " + describe());
        }
        this.body.run();
    }

    /** Runs the retired callback once, as the platform's only notification that it is gone. */
    void runRetired() {
        if (this.retired == null) {
            throw new IllegalStateException("No task has been dispatched for " + describe());
        }
        this.alive = false;
        this.retired.run();
    }

    /** Whether a task was dispatched for it at all. */
    boolean hasTask() {
        return this.body != null;
    }

    /** Whether its task has been cancelled. */
    boolean isTaskCancelled() {
        return this.task.cancelled;
    }

    private static @NotNull Mob mobProxy() {
        return (Mob) Proxy.newProxyInstance(
                RecordingMinion.class.getClassLoader(),
                new Class<?>[]{Mob.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> 0;
                    case "toString" -> "RecordingCreature";
                    default -> throw new AssertionError("A summon's creature is handed to the AI layer and"
                            + " to the binding layer and is read by neither of them from here: "
                            + method.getName() + " would be a read on a thread this layer cannot reason"
                            + " about.");
                });
    }

    private static @NotNull Entity entityProxy() {
        return (Entity) Proxy.newProxyInstance(
                RecordingMinion.class.getClassLoader(),
                new Class<?>[]{Entity.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> 0;
                    case "toString" -> "RecordingCarrier";
                    default -> throw new AssertionError("A carrier is handed to the binding layer and is"
                            + " read by nothing here: " + method.getName() + " would be a read on a thread"
                            + " this layer cannot reason about.");
                });
    }

    private static final class RecordingMinionTask implements BossTask {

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
