package pandastic.studio.models.internal.boss;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Vector;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.ai.AiPoint;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * The real {@link BossHost}: the only class in this package that names a platform type.
 *
 * <h2>Every scheduled thing here is the creature's own scheduler</h2>
 * Not the global one and not the region one. An entity scheduler follows its entity across region and
 * world changes and its task dies with the entity, which is both halves of what a boss step needs. A
 * region-scheduled task is pinned to the region it was posted from and would run on the wrong thread the
 * moment the creature crossed a boundary — silently, because on plain Paper the platform's own thread
 * checks do not resolve region ownership at all.
 */
public final class EntityBossHost implements BossHost {

    /**
     * The invulnerability window written at bind.
     *
     * <h2>Why zero is not a tunable</h2>
     * Because it is not a window this layer uses — it is the window this layer <em>replaces</em>. Vanilla's
     * own i-frame test runs <strong>before the damage event is built</strong>: the server compares the
     * incoming amount against the last one it took and returns {@code false} with no event fired at all, so
     * at the default twenty ticks a ten-player fight hands this engine one hit in ten and the only symptom
     * is a boss that seems to have far more health than its pool says. No value of it could fix that,
     * because the window is shared by the whole arena by construction.
     *
     * <p>What replaces it is the per-attacker cooldown, which <em>is</em> configuration — the operator's
     * {@code defaultHitCooldownTicks} and the profile's own figure. So this constant is structure in the
     * sense an identity value is: it is the value at which the platform's own gate stops existing, and any
     * other value would reintroduce exactly what the configurable half is there to express.
     */
    private static final int NO_VANILLA_IFRAMES = 0;

    private final @NotNull Plugin plugin;
    private final @NotNull Mob mob;
    private final @NotNull UUID creatureId;

    /** What the window was before {@link #prepare}, so {@link #restore} can put it back. */
    private int previousNoDamageTicks;

    /** What the resistance was before {@link #prepare}. */
    private double previousKnockbackResistance;

    /** Whether the creature was going to be written to disk before {@link #prepare}. */
    private boolean previousPersistent;

    private boolean prepared;

    /**
     * @param plugin the plugin whose scheduler the step is dispatched through
     * @param mob    the creature
     */
    public EntityBossHost(@NotNull Plugin plugin, @NotNull Mob mob) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.mob = Objects.requireNonNull(mob, "mob");
        // Captured once rather than read through the entity: the damage listener looks a boss up by it from
        // whichever region fired the event, and the teardown path runs from anywhere. An identity never
        // changes, so there is nothing to keep in step.
        this.creatureId = mob.getUniqueId();
    }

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
        return Bukkit.isOwnedByCurrentRegion(this.mob);
    }

    @Override
    public boolean isAlive() {
        return this.mob.isValid();
    }

    @Override
    public long gameTime() {
        // The world's own tick counter rather than a wall clock: a creature in an unloaded chunk stops
        // ticking, and a wall clock would expire a per-attacker cooldown while the boss was not there to
        // notice. The AI layer measures a behaviour's run against the same thing for the same reason.
        //
        // getGameTime() and NOT getFullTime(), which is the obvious-looking one and is settable: an
        // operator typing /time set day moves the full time, which would move every live cooldown and
        // every open grace window with it. The game time is the count of ticks the world has actually
        // been running for and nothing can write it.
        return this.mob.getWorld().getGameTime();
    }

    @Override
    public boolean submit(@NotNull Runnable work) {
        Objects.requireNonNull(work, "work");
        return this.mob.getScheduler().run(this.plugin, ignored -> work.run(), null) != null;
    }

    @Override
    public @Nullable BossTask repeat(
            @NotNull Runnable body,
            @NotNull Runnable retired,
            long periodTicks
    ) {
        Objects.requireNonNull(body, "body");
        Objects.requireNonNull(retired, "retired");
        final ScheduledTask scheduled = this.mob.getScheduler().runAtFixedRate(
                this.plugin, ignored -> body.run(), retired, periodTicks, periodTicks);
        return scheduled == null ? null : new ScheduledBossTask(scheduled);
    }

    @Override
    public boolean prepare(double knockbackResistance) {
        if (!this.mob.isValid()) {
            return false;
        }
        this.previousNoDamageTicks = this.mob.getMaximumNoDamageTicks();
        this.previousPersistent = this.mob.isPersistent();
        final AttributeInstance resistance = this.mob.getAttribute(Attribute.KNOCKBACK_RESISTANCE);
        if (resistance != null) {
            this.previousKnockbackResistance = resistance.getBaseValue();
            resistance.setBaseValue(knockbackResistance);
        }
        this.mob.setMaximumNoDamageTicks(NO_VANILLA_IFRAMES);
        // Non-persistent, so a server that stops mid-fight does not come back with a boss standing in an
        // empty arena with no fight attached to it — the same flag every engine-created entity in this
        // plugin carries, and the single thing that makes the restart case correct with no bookkeeping.
        this.mob.setPersistent(false);
        this.prepared = true;
        return true;
    }

    @Override
    public void restore() {
        if (!this.prepared || !this.mob.isValid()) {
            // Best effort, and the common case is a creature that has already died: everything written
            // here dies with it.
            return;
        }
        this.mob.setMaximumNoDamageTicks(this.previousNoDamageTicks);
        this.mob.setPersistent(this.previousPersistent);
        final AttributeInstance resistance = this.mob.getAttribute(Attribute.KNOCKBACK_RESISTANCE);
        if (resistance != null) {
            resistance.setBaseValue(this.previousKnockbackResistance);
        }
        this.prepared = false;
    }

    @Override
    public @Nullable Player onlinePlayer(@NotNull UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        return Bukkit.getPlayer(playerId);
    }

    @Override
    public boolean kill(@Nullable Player credit) {
        if (!this.mob.isValid()) {
            return false;
        }
        // kill(DamageSource) and NOT damage(Double.MAX_VALUE). The platform's kill path sets the health and
        // calls the death routine directly, so it fires no damage event and this engine's own listener is
        // not re-entered. Damaging instead would go through the damage pipeline, where our listener zeroes
        // it: a boss that can never die, with nothing in a log to point at.
        final DamageSource.Builder source = DamageSource.builder(DamageType.GENERIC_KILL);
        if (credit != null) {
            source.withCausingEntity(credit);
        }
        this.mob.kill(source.build());
        return true;
    }

    // =================================================================================================
    // The world around it
    // =================================================================================================

    @Override
    public @NotNull AiPoint position() {
        final Location at = this.mob.getLocation();
        return new AiPoint(at.getX(), at.getY(), at.getZ());
    }

    @Override
    public boolean ownsLocation(@NotNull AiPoint location) {
        Objects.requireNonNull(location, "location");
        // The documented way to ask, and the only one: the owning region is a property of the chunk the
        // position falls in, which is why this takes a point rather than answering for the creature. See
        // BossHost.ownsLocation for why a true from this is not a safety net on the running fork.
        return Bukkit.isOwnedByCurrentRegion(locationOf(location));
    }

    @Override
    public boolean runAt(@NotNull AiPoint location, @NotNull Runnable work) {
        Objects.requireNonNull(location, "location");
        Objects.requireNonNull(work, "work");
        final UUID worldId = this.mob.getWorld().getUID();
        if (Bukkit.getWorld(worldId) == null) {
            // The world has been unloaded, so nothing will ever tick that region again and the work would
            // never run. For the one caller - spawning a summon - declining costs a creature that was never
            // created, which is the cheapest possible failure.
            return false;
        }
        Bukkit.getRegionScheduler().execute(this.plugin, locationOf(location), work);
        return true;
    }

    @Override
    public @Nullable UUID launchProjectile(@NotNull EntityType type, @NotNull AiPoint velocity) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(velocity, "velocity");
        if (!this.mob.isValid() || !type.isSpawnable()) {
            return null;
        }
        final Entity spawned = this.mob.getWorld().spawnEntity(
                this.mob.getLocation(), type, CreatureSpawnEvent.SpawnReason.CUSTOM,
                fresh -> fresh.setPersistent(false));
        spawned.setVelocity(new Vector(velocity.x(), velocity.y(), velocity.z()));
        return spawned.getUniqueId();
    }

    @Override
    public @Nullable BossMinion spawnCarrier(@NotNull EntityType type, @NotNull AiPoint location) {
        return spawn(type, location, EntityBossHost::furnish);
    }

    @Override
    public @Nullable BossMinion spawnCreature(@NotNull EntityType type, @NotNull AiPoint location) {
        // No furnishing: a summon keeps its AI, its gravity and its collision, because it is meant to be a
        // monster. Non-persistent is the one write, and it is the whole of why a server stopping mid-fight
        // does not come back with a herd of orphans.
        return spawn(type, location, fresh -> fresh.setPersistent(false));
    }

    @Override
    public boolean strike(@NotNull UUID target, double amount) {
        Objects.requireNonNull(target, "target");
        final Player player = Bukkit.getPlayer(target);
        if (player == null || !this.mob.isValid()) {
            return false;
        }
        if (!Bukkit.isOwnedByCurrentRegion(player)) {
            // Refused rather than written to. The platform's damage routine reads the damager's own position
            // for the knockback, so a cross-region hit is a read of another thread's entity - silent here
            // and an exception on Folia. A mob genuinely cannot reach across a boundary.
            return false;
        }
        player.damage(amount, this.mob);
        return true;
    }

    @Override
    public @NotNull String describe() {
        return this.mob.getType() + " " + this.creatureId;
    }

    @Override
    public @NotNull String toString() {
        return "EntityBossHost[" + describe() + ']';
    }

    /**
     * Spawns one entity, applying {@code prepare} before it reaches the world.
     *
     * <p>The consumer form of {@code spawnEntity} runs inside the spawn call, before the entity is added, so
     * a carrier is never visible for a tick and a summon is never persistent for one.
     */
    private @Nullable BossMinion spawn(
            @NotNull EntityType type,
            @NotNull AiPoint location,
            @NotNull Consumer<Entity> prepare
    ) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(location, "location");
        if (!type.isSpawnable() || Bukkit.getWorld(this.mob.getWorld().getUID()) == null) {
            return null;
        }
        final Location at = locationOf(location);
        final Entity spawned = this.mob.getWorld().spawnEntity(
                at, type, CreatureSpawnEvent.SpawnReason.CUSTOM, prepare);
        return new EntityBossMinion(this.plugin, spawned);
    }

    /**
     * Makes a freshly created entity into furniture.
     *
     * <p>Copied in substance from the seat carrier's own preparation, which is the other place in this
     * plugin that needs an entity whose only job is to be somewhere: invisible, weightless, silent,
     * invulnerable, non-persistent, and a marker if it is an armour stand so it has no bounding box for a
     * player to bump into.
     */
    private static void furnish(@NotNull Entity spawned) {
        spawned.setPersistent(false);
        spawned.setSilent(true);
        spawned.setInvulnerable(true);
        spawned.setGravity(false);
        if (spawned instanceof final LivingEntity living) {
            living.setAI(false);
            living.setCollidable(false);
        }
        if (spawned instanceof final ArmorStand stand) {
            stand.setVisible(false);
            stand.setBasePlate(false);
            stand.setCanTick(false);
            stand.setMarker(true);
        }
    }

    private @NotNull Location locationOf(@NotNull AiPoint point) {
        return new Location(this.mob.getWorld(), point.x(), point.y(), point.z());
    }

    /** Two lines over the platform's handle; every decision about it lives in this layer. */
    private record ScheduledBossTask(@NotNull ScheduledTask scheduled) implements BossTask {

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
