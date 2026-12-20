package pandastic.studio.models.internal.boss;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.ai.AiPoint;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The real {@link BossMinion}: one entity this plugin created, behind its own scheduler.
 *
 * <h2>Every scheduled thing here is this entity's own scheduler and never the boss's</h2>
 * Which is the whole reason this type exists separately from {@link EntityBossHost}. A summon walks away and
 * a projectile crosses boundaries, so the thread allowed to touch one is not the thread that created it, and
 * the platform checks that thread on the removal path as well as on the add path — silently on the fork in
 * front of us and with an exception on Folia.
 */
final class EntityBossMinion implements BossMinion {

    private final @NotNull Plugin plugin;
    private final @NotNull Entity entity;
    private final @NotNull UUID entityId;

    /**
     * @param plugin the plugin whose scheduler this entity's own task is dispatched through
     * @param entity the entity
     */
    EntityBossMinion(@NotNull Plugin plugin, @NotNull Entity entity) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.entity = Objects.requireNonNull(entity, "entity");
        // Captured once rather than read through the entity: the registry is keyed by it and is consulted
        // from whichever thread a projectile hit event fired on. An identity never changes.
        this.entityId = entity.getUniqueId();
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
        return this.entity instanceof final Mob creature ? Optional.of(creature) : Optional.empty();
    }

    @Override
    public boolean isAlive() {
        return this.entity.isValid();
    }

    @Override
    public @NotNull AiPoint position() {
        final Location at = this.entity.getLocation();
        return new AiPoint(at.getX(), at.getY(), at.getZ());
    }

    @Override
    public boolean moveTo(@NotNull AiPoint target) {
        Objects.requireNonNull(target, "target");
        if (!this.entity.isValid()) {
            return false;
        }
        final Location at = this.entity.getLocation();
        at.setX(target.x());
        at.setY(target.y());
        at.setZ(target.z());
        // The one move that is defined across a region boundary, which a projectile crossing one needs. The
        // returned future is deliberately dropped: a move that could not be completed leaves the carrier
        // where it was, which the next step's own lifetime check handles, and waiting on it from the
        // entity's own thread is the deadlock CreatureAi.install warns about.
        this.entity.teleportAsync(at, PlayerTeleportEvent.TeleportCause.PLUGIN);
        return true;
    }

    @Override
    public boolean submit(@NotNull Runnable work) {
        Objects.requireNonNull(work, "work");
        return this.entity.getScheduler().run(this.plugin, ignored -> work.run(), null) != null;
    }

    @Override
    public @Nullable BossTask repeat(
            @NotNull Runnable body,
            @NotNull Runnable retired,
            long periodTicks
    ) {
        Objects.requireNonNull(body, "body");
        Objects.requireNonNull(retired, "retired");
        final ScheduledTask scheduled = this.entity.getScheduler().runAtFixedRate(
                this.plugin, ignored -> body.run(), retired, periodTicks, periodTicks);
        return scheduled == null ? null : new ScheduledMinionTask(scheduled);
    }

    @Override
    public void despawn() {
        if (this.entity.isValid()) {
            this.entity.remove();
        }
    }

    @Override
    public void kill() {
        if (!this.entity.isValid()) {
            return;
        }
        if (this.entity instanceof final LivingEntity living) {
            // The platform's own kill path: health to zero and the death routine, so the loot table, the
            // experience and the death event all run. Nothing of this plugin's listens to a summon's death,
            // so unlike the boss's own kill there is nothing here that could re-enter.
            living.setHealth(0.0D);
            return;
        }
        // Not a living entity, so there is no death to perform and the honest reading of "kill" is "remove".
        this.entity.remove();
    }

    @Override
    public @NotNull String describe() {
        return this.entity.getType() + " " + this.entityId;
    }

    @Override
    public @NotNull String toString() {
        return "EntityBossMinion[" + describe() + ']';
    }

    /** Two lines over the platform's handle; every decision about it lives in this layer. */
    private record ScheduledMinionTask(@NotNull ScheduledTask scheduled) implements BossTask {

        @Override
        public void cancel() {
            this.scheduled.cancel();
        }

        @Override
        public boolean isCancelled() {
            return this.scheduled.isCancelled();
        }
    }
}
