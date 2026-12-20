package pandastic.studio.models.internal.boss;

import org.jetbrains.annotations.NotNull;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Who has hit one boss, how much it cost it, and when each of them last landed a hit.
 *
 * <h2>Why the cooldown is per attacker</h2>
 * Vanilla's invulnerability window is shared by the whole arena by construction, which is what makes a
 * ten-player fight read as a solo fight — and no value of it could have fixed that. So the window this
 * layer applies is one per player: ten players hitting a boss on the same tick are ten accepted hits, and
 * one player hitting it twice in a tick is one.
 *
 * <h2>Why game time and not a wall clock</h2>
 * A creature in an unloaded chunk stops ticking, and a wall clock would expire a cooldown while the boss
 * was not there to notice — the AI layer's own documented reason for measuring a behaviour's run in game
 * time. So every instant here is the world's tick counter, and specifically its <em>monotonic</em> one
 * rather than its settable full time; see {@link EntityBossHost#gameTime()}.
 *
 * <h2>Threads</h2>
 * The only writer is the region thread that owns the boss: the server's damage routine runs there and a
 * Bukkit listener is called synchronously on whichever thread fired the event, which for an entity is the
 * thread that owns it. That is the single-writer guarantee the rest of this plugin pays for with atomics.
 * Reads can come from anywhere — {@code getCombatants()} is published api — so the map is concurrent and
 * every read hands back a copy, which is {@code ModelManagerImpl}'s own rule.
 */
public final class DamageLedger {

    /**
     * What one attacker has done to one boss. Immutable, so a reader cannot see it change.
     *
     * <p>There is deliberately no "last seen in the arena" here, although the obvious third column. Whether
     * somebody is in the arena <em>now</em> is answered directly from the position index at the instant it
     * is asked, which is both cheaper and more accurate than a copy maintained per step — and a column
     * nothing reads is exactly the shape of defect this project keeps finding in its own configuration.
     */
    private record Entry(double bossDamage, long lastAcceptedHitGameTime) {
    }

    /**
     * Keyed by player identity.
     *
     * <p>A {@link ConcurrentHashMap} rather than a guarded map because the readers are a consumer's bar, a
     * consumer's reward split and this plugin's own status report, none of which may be made to wait
     * behind a fight.
     */
    private final @NotNull Map<UUID, Entry> entries = new ConcurrentHashMap<>();

    /**
     * Whether {@code attacker}'s hit is far enough from their own previous accepted one.
     *
     * <p>Answers {@code true} for an attacker who has never landed one, which is what makes the first hit of
     * a fight free rather than subject to a window measured from zero.
     *
     * @param attacker         who is hitting
     * @param gameTime         now, in the world's ticks
     * @param cooldownTicks    the profile's per-attacker window
     * @return whether the hit may be accepted on cooldown grounds
     */
    public boolean isOffCooldown(@NotNull UUID attacker, long gameTime, long cooldownTicks) {
        Objects.requireNonNull(attacker, "attacker");
        final Entry entry = this.entries.get(attacker);
        if (entry == null || entry.lastAcceptedHitGameTime() == 0L) {
            return true;
        }
        // Subtraction rather than an absolute deadline, so a world whose game time was moved backwards by
        // a command or a reload does not lock every attacker out until it catches up again. A negative
        // difference reads as "a long time ago", which is the safe direction: the worst case is one extra
        // accepted hit.
        return gameTime - entry.lastAcceptedHitGameTime() >= cooldownTicks
                || gameTime < entry.lastAcceptedHitGameTime();
    }

    /**
     * Records one accepted hit.
     *
     * @param attacker   who landed it
     * @param bossDamage what it cost the boss, in this plugin's units
     * @param gameTime   when, in the world's ticks
     * @return that attacker's accumulated damage including this hit
     */
    public double record(@NotNull UUID attacker, double bossDamage, long gameTime) {
        Objects.requireNonNull(attacker, "attacker");
        final Entry updated = this.entries.compute(attacker, (ignored, previous) -> previous == null
                ? new Entry(bossDamage, gameTime)
                : new Entry(previous.bossDamage() + bossDamage, gameTime));
        // compute never answers null for a mapping function that never answers null.
        return updated.bossDamage();
    }

    /**
     * How much of the boss's pool one player has spent.
     *
     * @param player who to ask about
     * @return their accumulated damage, or {@code 0} for somebody who has not hit it
     */
    public double damageDealtBy(@NotNull UUID player) {
        Objects.requireNonNull(player, "player");
        final Entry entry = this.entries.get(player);
        return entry == null ? 0.0D : entry.bossDamage();
    }

    /**
     * When one player last landed an accepted hit, in game ticks.
     *
     * @param player who to ask about
     * @return the instant, or {@code 0} for somebody with no entry
     */
    public long lastAcceptedHit(@NotNull UUID player) {
        Objects.requireNonNull(player, "player");
        final Entry entry = this.entries.get(player);
        return entry == null ? 0L : entry.lastAcceptedHitGameTime();
    }

    /** Everybody who has landed an accepted hit. A copy. */
    public @NotNull Set<UUID> combatants() {
        return Set.copyOf(this.entries.keySet());
    }

    /**
     * Who has spent the most of the boss's pool.
     *
     * <p>Ties are broken by identity order rather than left undefined, so two hits of exactly the same size
     * do not make the credit for a kill depend on hash iteration order — which would make a reward split
     * non-reproducible for no reason anybody could see.
     *
     * @return the top damager, or empty if nobody has landed an accepted hit
     */
    public @NotNull Optional<UUID> topDamager() {
        UUID best = null;
        double bestDamage = Double.NEGATIVE_INFINITY;
        for (final Map.Entry<UUID, Entry> candidate : this.entries.entrySet()) {
            final double damage = candidate.getValue().bossDamage();
            if (damage > bestDamage
                    || (damage == bestDamage && best != null
                        && candidate.getKey().compareTo(best) < 0)) {
                best = candidate.getKey();
                bestDamage = damage;
            }
        }
        return Optional.ofNullable(best);
    }

    /**
     * Everybody's accumulated damage, highest first.
     *
     * <p>For a consumer's reward split and for a diagnostic. A copy, in a map that keeps its order.
     *
     * @return the shares, highest first
     */
    public @NotNull Map<UUID, Double> shares() {
        final Map<UUID, Double> flat = new HashMap<>(this.entries.size());
        for (final Map.Entry<UUID, Entry> entry : this.entries.entrySet()) {
            flat.put(entry.getKey(), entry.getValue().bossDamage());
        }
        final Map<UUID, Double> ordered = new LinkedHashMap<>(flat.size());
        flat.entrySet().stream()
                .sorted(Map.Entry.<UUID, Double>comparingByValue().reversed()
                        .thenComparing(Map.Entry.comparingByKey()))
                .forEach(entry -> ordered.put(entry.getKey(), entry.getValue()));
        return ordered;
    }

    /** How many attackers are on the ledger. */
    public int size() {
        return this.entries.size();
    }

    /** Forgets everybody, for a boss being torn down. */
    public void clear() {
        this.entries.clear();
    }

    @Override
    public @NotNull String toString() {
        return "DamageLedger[" + this.entries.size() + " attacker(s)]";
    }
}
