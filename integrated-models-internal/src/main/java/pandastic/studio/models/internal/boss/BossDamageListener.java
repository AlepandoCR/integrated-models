package pandastic.studio.models.internal.boss;

import org.bukkit.damage.DamageSource;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

/**
 * The one listener that makes a boss's health this plugin's.
 *
 * <h2>{@code HIGHEST} and not {@code MONITOR}, and the reason is both halves of the priority system</h2>
 * <ul>
 *   <li>It <strong>must modify the event</strong> — {@code setDamage(0)} — so {@code MONITOR} is forbidden
 *       by contract.</li>
 *   <li>It must run <strong>after every other plugin</strong>, because the number it reads has to be the
 *       number in force: a protection plugin's cancel, a resistance plugin's modifier and a
 *       double-damage-weekend plugin's multiplier are all honoured. Reading at {@code LOWEST} would read a
 *       figure nobody ended up using.</li>
 *   <li>{@code ignoreCancelled = true} because a cancelled hit has to cost the boss nothing. A plugin at
 *       {@code MONITOR} then sees a zero, which is the truth.</li>
 * </ul>
 *
 * <h2>The ordering inside the body is load-bearing</h2>
 * <ol>
 *   <li>One map lookup, and a {@code return} for the overwhelming majority of damage events that are not a
 *       boss. That is the entire cost on a server with no fight running.</li>
 *   <li>Read the platform's figure, <em>before</em> it is zeroed. {@code getFinalDamage()} rather than
 *       {@code getDamage()}, because the final figure is what the server is about to subtract.</li>
 *   <li>Attribute and judge. The causing entity is the shooter; the direct entity is the arrow. A hit whose
 *       causing entity is not a player is unattributed, which is the single question that excludes fall
 *       damage, a cactus, lava, the void and every custom type a data pack can add.</li>
 *   <li><strong>{@code setDamage(0)} unconditionally — whatever the verdict was</strong>, including every
 *       ignored one. This is the line that makes "the creature's own health is never what kills a boss"
 *       true rather than mostly true: a boss standing in lava, falling off its arena or brushing a cactus
 *       loses exactly nothing, and the engine never had to enumerate which damage types those are.</li>
 *   <li>Only then charge the pool, which may end the fight. Zeroing <em>before</em> the charge is not
 *       cosmetic: a charge that spends the pool kills the creature from inside this handler, and the server
 *       would otherwise carry on and subtract a non-zero amount from an entity that has already died.</li>
 * </ol>
 *
 * <h2>Why zeroing and not cancelling</h2>
 * Because everything a player <em>sees</em> is downstream of the damage being applied, not of its amount: a
 * zeroed hit keeps the hurt flash, the hurt sound, the knockback and the "who hurt me" bookkeeping, and
 * moves the vanilla health by exactly nothing. A cancelled hit produces a hit that silently did not happen,
 * which reads as a miss.
 *
 * <p>The mechanism was re-measured against the Paper build this server runs, and one detail of the
 * original reading was wrong in a way worth recording here: with a zeroed, unblocked hit the server does
 * <em>not</em> skip its health write — it performs it, as {@code setHealth(getHealth() - 0.0F)}, and writes
 * the identical float back. The outcome is the same and the mechanism is simpler than it was thought to be,
 * because it does not depend on a Paper global-configuration key.
 *
 * <h2>Why {@code setDamage(0)} rather than zeroing each modifier</h2>
 * {@code setDamage(double)} is documented to recalculate the other modifiers and scale them by the
 * difference, so a zeroed base takes the armour, resistance and absorption modifiers to zero with it and
 * {@code getFinalDamage()} comes out at zero. The per-modifier route is the only way to force that for a
 * modifier another plugin set by hand — and it is unavailable, because the whole modifier vocabulary is
 * deprecated and this project treats a deprecation warning as a defect.
 *
 * <h2>The thread is free</h2>
 * The server's damage routine runs on the region thread that owns the damaged entity, and a Bukkit listener
 * is called synchronously on whichever thread fired the event. So the pool's only writer is the boss's own
 * region thread, which is the single-writer guarantee the rest of this plugin pays for with atomics.
 */
public final class BossDamageListener implements Listener {

    /** How a creature's identity becomes the boss on it, or nothing. */
    private final @NotNull Function<UUID, BossImpl> bosses;

    /**
     * @param bosses the registry lookup; one {@code ConcurrentHashMap#get} per damage event on the server
     */
    public BossDamageListener(@NotNull Function<UUID, BossImpl> bosses) {
        this.bosses = Objects.requireNonNull(bosses, "bosses");
    }

    /**
     * Reads one hit, zeroes it, and charges the boss's own pool.
     *
     * <p>Registered for {@link EntityDamageEvent} and not for the by-entity subclass, deliberately: that
     * subclass declares no handler list of its own, so it is delivered here too, and one handler is what
     * lets the attribution question be asked once for every shape of damage there is.
     *
     * @param event the hit
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDamage(@NotNull EntityDamageEvent event) {
        final BossImpl boss = this.bosses.apply(event.getEntity().getUniqueId());
        if (boss == null) {
            return;
        }

        final double platformDamage = event.getFinalDamage();
        final DamageSource source = event.getDamageSource();
        final Entity causing = source.getCausingEntity();
        final Player causingPlayer = causing instanceof Player player ? player : null;

        final BossImpl.Judgement judgement = boss.judge(
                causingPlayer,
                source.getDirectEntity(),
                source.isIndirect(),
                source.getDamageType(),
                platformDamage);

        // Unconditional, and before the charge. See the class documentation for both halves of why.
        event.setDamage(0.0D);

        boss.applyHit(judgement);
    }
}
