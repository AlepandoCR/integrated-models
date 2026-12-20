package pandastic.studio.models.api.boss;

import org.bukkit.damage.DamageType;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.Optional;

/**
 * Who landed one hit on a boss and what it was worth, as one immutable value.
 *
 * <h2>Why two entities and not one</h2>
 * A projectile has a shooter and an arrow, and the two answer different questions. The
 * {@linkplain #causingPlayer() causing} entity is who the kill is attributed to; the
 * {@linkplain #directEntity() direct} entity is what actually touched the boss. Collapsing them would
 * either credit the arrow or hide it, and a consumer wanting to know whether a boss is being shot or
 * meleed needs both.
 *
 * <p>The causing side is narrowed to a {@link Player} rather than an {@link Entity}, because that is the
 * only thing this layer ever accepts a hit from: a hit whose causing entity is not a player is
 * {@link DamageVerdict#IGNORED_UNATTRIBUTED}, and narrowing the type is what stops a consumer's listener
 * having to repeat the cast the engine already did.
 *
 * <h2>The two damage figures are in different units, deliberately</h2>
 * {@link #platformDamage()} is the number the server computed, after every other plugin has had its say
 * — a protection plugin's cancel, a resistance plugin's modifier, a double-damage-weekend multiplier.
 * {@link #bossDamage()} is what it cost the boss's own pool, which is that number times the profile's
 * conversion. They are not comparable and the names say so.
 *
 * @param causingPlayer  who the hit is attributed to, or {@code null} when nothing that was a player
 *                       caused it
 * @param directEntity   what actually touched the boss: the arrow for a shot, the player themselves for
 *                       a melee hit, {@code null} for damage with no entity in it at all
 * @param indirect       whether the causing entity and the direct entity are different things — a shot
 *                       rather than a swing. Carried rather than derived so a listener does not have to
 *                       compare two possibly-null references
 * @param damageType     the server's own damage type, including a type a data pack added
 * @param platformDamage what the server would have taken off the creature's vanilla health, after every
 *                       other plugin
 * @param bossDamage     what it took off the boss's own pool. Exactly {@code 0} for every
 *                       {@code IGNORED_*} verdict, so a listener can sum this column without filtering
 */
public record HitAttribution(
        @Nullable Player causingPlayer,
        @Nullable Entity directEntity,
        boolean indirect,
        @NotNull DamageType damageType,
        double platformDamage,
        double bossDamage
) {

    public HitAttribution {
        Objects.requireNonNull(damageType, "damageType");
        if (!Double.isFinite(platformDamage) || !Double.isFinite(bossDamage)) {
            // The platform clamps an infinite amount to Float.MAX_VALUE before the event is built, so a
            // non-finite figure here means something downstream of us produced it and the pool would
            // become NaN for the rest of the fight — unrecoverable, and invisible except as a health bar
            // that stops moving.
            throw new IllegalArgumentException("A hit's damage must be finite, got platform="
                    + platformDamage + " boss=" + bossDamage);
        }
    }

    /** Who the hit is attributed to, when a player caused it. */
    public @NotNull Optional<Player> attacker() {
        return Optional.ofNullable(this.causingPlayer);
    }

    /** Whether a player caused this hit, which is the one question the verdict turns on. */
    public boolean isAttributed() {
        return this.causingPlayer != null;
    }
}
