package pandastic.studio.models.internal.boss;

import org.bukkit.entity.Mob;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * How a creature becomes something the boss layer may drive.
 *
 * <p>The one platform-bound decision in this package, kept as a seam for the reason
 * {@code VehicleHostFactory} is one: everything with a decision in it — the verdict, the conversion, the
 * ledger, the pool arithmetic, the seal, the hold set, the teardown ordering — is then exercisable against
 * a substitute with no server anywhere, and the real implementation is the only class here that names a
 * platform type.
 */
@FunctionalInterface
public interface BossHostFactory {

    /**
     * The host for one creature.
     *
     * @param creature the creature
     * @return the host
     */
    @NotNull BossHost hostFor(@NotNull Mob creature);

    /**
     * The real one: the creature's own entity scheduler, the creature's own world clock, and plain platform
     * API for the three bind writes.
     *
     * @param plugin the plugin whose scheduler a boss's step is dispatched through
     * @return the factory
     */
    static @NotNull BossHostFactory entities(@NotNull Plugin plugin) {
        Objects.requireNonNull(plugin, "plugin");
        return creature -> new EntityBossHost(plugin, creature);
    }
}
