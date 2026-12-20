package pandastic.studio.models.api.vehicle;

import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * Where a plugin that did not create a vehicle puts something on its riders' HUD.
 *
 * <h2>Server-wide and mutable, which is the opposite of {@link VehicleControls} — on purpose</h2>
 * {@code VehicleControls} is immutable and lives on a {@link VehicleSetup}, because a vehicle whose
 * controls could be rewired while somebody was driving would change what a held key means mid-hold. None
 * of that transfers to a HUD element: it is additive, it is cosmetic, and nothing a rider is holding
 * depends on it.
 *
 * <p>What does transfer is the reason it cannot be on a setup at all. <strong>A race plugin does not
 * create the sled.</strong> It has no setup to contribute to, it cannot know how many kinds of vehicle
 * exist, and registering per vehicle by walking the model registry would both race the vehicles spawned
 * afterwards and make the race plugin track vehicle lifecycle. One server-wide registry, written once at
 * enable, is the shape that question actually has.
 *
 * <h2>Ordering is {@code (priority ascending, then id lexicographic)} — never registration order</h2>
 * Registration order is plugin load order, which an operator changes by renaming a jar. A HUD whose
 * layout shifted when a jar was renamed would be unexplainable, so it is not an input here at all.
 * {@code priority} is a number the plugin chose and {@code id} is a deterministic tie-break, so two
 * plugins contending for one slot get a stable order <em>and</em> a reason for it.
 *
 * <h2>Two elements in one slot compose; they do not contend</h2>
 * Both render, in that order, joined by the HUD's configured element separator. The reason is the one
 * {@link VehicleControls} gives for the same choice: "the driver also gets the horn" is the normal case,
 * and a precedence rule would silently drop one of the two — which reads, to the plugin that lost, as
 * being broken with nothing to point at.
 *
 * <h2>Two things a registration cannot do</h2>
 * <ul>
 *   <li><strong>Decide where it appears.</strong> A slot is a tag the operator writes into the line, so
 *       an unplaced slot is silent and a slot placed first begins the line. That is deliberate: the
 *       element supplies a value and the operator keeps every layout decision.</li>
 *   <li><strong>Give a vehicle a HUD it does not have.</strong> The template is what places the slots, so
 *       a vehicle whose own plugin shipped no HUD shows nothing however many elements are registered.
 *       Otherwise a race plugin could put an action bar on somebody's decorative hot-air balloon.</li>
 * </ul>
 *
 * <h2>Unregistering on disable is mandatory, not hygiene</h2>
 * An element is an object of the registering plugin's, resolved from that plugin's classloader. Left
 * registered after a disable it fails on the first lazy class load after the loader closes — and it fails
 * inside somebody else's vehicle's control step. Call {@link #unregisterAll(Plugin)} from
 * {@code onDisable}.
 *
 * <h2>Threading</h2>
 * Every method here is safe from any thread. Registration is expected at enable and is rare; the read the
 * control step performs is lock-free against an immutable snapshot, which is the shape the model
 * components already use.
 *
 * @see VehicleHudElement
 */
public interface VehicleHudRegistry {

    /**
     * Registers {@code element} into {@code slot}.
     *
     * @param owner    the registering plugin, used for {@link #unregisterAll(Plugin)} and for naming the
     *                 plugin in a fault report. Only its name is retained
     * @param slot     the bare slot name — {@code "extras"} for a template writing
     *                 {@code <slot_extras>}. Lower-cased and matched case-insensitively, which is how
     *                 every other name in this plugin is matched
     * @param id       this element's id, unique across the server. Re-registering an id replaces the
     *                 entry, which is what lets a plugin reload its own without a leak
     * @param priority what to order this element by within its slot. Lower renders first; equal
     *                 priorities fall back to the id, so the order is never the registration's
     * @param element  what to ask for a contribution
     * @return {@code true} when this is a new id, {@code false} when it replaced an existing one
     * @throws IllegalStateException    if the registry is already at the operator's element ceiling, which
     *                                  is {@code vehicle.yml}'s {@code hud.maxElements}. Named in the
     *                                  message, because a plugin whose element silently never ran would
     *                                  have nothing to look at
     * @throws IllegalArgumentException if {@code slot} or {@code id} is blank, or if {@code slot} carries
     *                                  the {@code slot_} prefix the operator's template adds
     */
    boolean register(
            @NotNull Plugin owner,
            @NotNull String slot,
            @NotNull String id,
            int priority,
            @NotNull VehicleHudElement element
    );

    /**
     * Removes the element registered under {@code id}, whoever owns it.
     *
     * @param id the element's id
     * @return whether there was one to remove
     */
    boolean unregister(@NotNull String id);

    /**
     * Removes every element {@code owner} registered.
     *
     * <p>What {@code onDisable} calls. See the class note for why that is mandatory.
     *
     * @param owner the plugin whose elements to drop
     * @return how many were removed
     */
    int unregisterAll(@NotNull Plugin owner);

    /**
     * Every entry, in the order they render: by slot, then by priority, then by id.
     *
     * <p>A snapshot and never a live view. For a diagnostic — which plugin contributed what, and whether
     * any of it has been disabled for throwing.
     *
     * @return the registrations
     */
    @NotNull List<VehicleHudRegistration> registrations();
}
