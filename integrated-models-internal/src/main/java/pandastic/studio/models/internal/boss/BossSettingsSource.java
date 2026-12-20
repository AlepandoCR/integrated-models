package pandastic.studio.models.internal.boss;

import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * Where the boss layer gets its current {@link BossSettings} from.
 *
 * <p>The read half of the configuration layer's snapshot publication, narrowed so nothing in this package
 * has to name that layer. A live implementation is a lambda over the live snapshot; a caller with a fixed
 * configuration, and every test, uses {@link #fixed}.
 *
 * <h2>Read once per step, which is also once per hit</h2>
 * A step that reads it twice can straddle a reload and mix generations — the hazard this project has
 * written down three times. The damage listener reads it once per event for the same reason: the
 * conversion factor and the cooldown have to come from one generation, or a hit can be charged at one
 * reload's rate and timed against another's.
 *
 * <h2>Identity does not have to be stable here, and that is worth saying</h2>
 * Nothing in this layer compares a settings value by identity, so a source that allocated per call would
 * be merely wasteful rather than destructive — unlike the simulation's solver, where the comparison
 * <em>is</em> the guard and an allocating source silently rebuilds every state every step. The wiring
 * still memoises, because the figure is read once per boss per step and a boss is the one thing here whose
 * count is multiplied by a party.
 *
 * <p>Implementations must be safe to call from any thread: a bind happens on whichever region owns the
 * creature, a hit arrives on whichever region fired the event, and a reload is published from a pool
 * thread.
 */
@FunctionalInterface
public interface BossSettingsSource {

    /** The settings in force right now. Cheap: expected to be one volatile read. */
    @NotNull BossSettings current();

    /**
     * A source that always answers {@code settings}.
     *
     * <p>Where it earns its keep is in tests: a fixed source built from deliberately unusual bounds is what
     * distinguishes a layer that reads its configuration from one that ignores it and agrees with the
     * default by accident.
     *
     * @param settings what to answer
     * @return the source
     */
    static @NotNull BossSettingsSource fixed(@NotNull BossSettings settings) {
        Objects.requireNonNull(settings, "settings");
        return () -> settings;
    }
}
