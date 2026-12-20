package pandastic.studio.models.internal.boss;

import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.ai.AiPoint;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

/**
 * The one listener that tells a boss its platform projectile arrived.
 *
 * <h2>{@code MONITOR} and {@code ignoreCancelled}, which is the opposite of the damage listener</h2>
 * And the reason is the same reason, read the other way round. The damage listener has to <em>modify</em> the
 * event, so {@code MONITOR} is forbidden to it by contract; this one modifies nothing — it reads who was hit
 * and hands an effect to the boss's own thread — so {@code MONITOR} is the honest declaration and leaves
 * every other plugin's say about the hit intact.
 *
 * <p>{@code ignoreCancelled = true} because a cancelled projectile hit did not happen: a region plugin
 * stopping an arrow at an arena wall should stop the boss's effect with it, not merely stop the arrow.
 *
 * <h2>The cost on a server with no fight running</h2>
 * One {@code ConcurrentHashMap#get} per projectile hit event, which is the same shape the damage listener's
 * own cost takes and for the same reason: a registry lookup keyed by the thing the event already carries.
 *
 * <h2>Why there is no persistent-data stamp</h2>
 * The design reaches for one — the {@code MODEL_IDENTIFIER} pattern — and it would buy nothing here. A stamp
 * exists to survive something, and the only thing an engine-owned projectile can outlive is this runtime; its
 * {@code onHit} is a lambda in this runtime's heap, so a stamp that survived a restart would name a boss
 * whose callback did not. A registry says the same thing, dies at the same moment, costs no write on the
 * spawn path, and is readable with no server at all.
 *
 * <h2>Threads</h2>
 * Fired on whichever region owns the projectile, which for one that crossed a boundary is <em>not</em> the
 * boss's. Nothing here touches the boss: the lookup is concurrent and the effect is handed on through
 * {@link BossProjectiles}, which submits it to the boss's own thread.
 */
public final class BossProjectileListener implements Listener {

    /** How a projectile's identity becomes the boss that launched it, or nothing. */
    private final @NotNull Function<UUID, BossImpl> owners;

    /**
     * @param owners the registry lookup; one concurrent-map read per projectile hit event on the server
     */
    public BossProjectileListener(@NotNull Function<UUID, BossImpl> owners) {
        this.owners = Objects.requireNonNull(owners, "owners");
    }

    /**
     * Reads one projectile hit and hands its effect to the boss that launched it.
     *
     * @param event the hit
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onProjectileHit(@NotNull ProjectileHitEvent event) {
        final Projectile projectile = event.getEntity();
        final BossImpl boss = this.owners.apply(projectile.getUniqueId());
        if (boss == null) {
            return;
        }
        final Entity struck = event.getHitEntity();
        final UUID victim = struck instanceof final Player player ? player.getUniqueId() : null;
        boss.onProjectileLanded(projectile.getUniqueId(), victim, impactPoint(event, projectile));
    }

    /**
     * Where the projectile landed.
     *
     * <p>The struck entity's own position when there is one, because that is what an effect wanting to put
     * particles on the victim means by "where"; otherwise the projectile's, which for a block hit is the face
     * it stopped against. Read here rather than in the boss's own step, deliberately: this is the thread that
     * owns both entities, and the step is not.
     */
    private static @NotNull AiPoint impactPoint(
            @NotNull ProjectileHitEvent event,
            @NotNull Projectile projectile
    ) {
        final Entity struck = event.getHitEntity();
        final Location at = struck != null ? struck.getLocation() : projectile.getLocation();
        return new AiPoint(at.getX(), at.getY(), at.getZ());
    }
}
