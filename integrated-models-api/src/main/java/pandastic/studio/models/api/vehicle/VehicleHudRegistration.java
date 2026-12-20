package pandastic.studio.models.api.vehicle;

import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * One entry of {@link VehicleHudRegistry}, as a diagnostic: who registered what, where it goes, and
 * whether it is still being called.
 *
 * <h2>Why {@code disabled} is a field and not a removal</h2>
 * Because an element that kept throwing has to stay <em>visible</em>. Removing it would make a live
 * element and a dead one indistinguishable from here, so the one question an operator has — "is the race
 * plugin's position indicator actually running?" — would have the same answer whether it was never
 * registered, registered and working, or registered and broken. It is the same reason
 * {@link VehicleControls#unmatched} keeps a binding that matched nothing rather than refusing it.
 *
 * <h2>The owner is a name, not a plugin</h2>
 * Deliberately. A registry that held {@link org.bukkit.plugin.Plugin} references would pin a classloader
 * for as long as the entry lived, which is exactly the hazard {@link VehicleHudRegistry#unregisterAll}
 * exists to let a plugin avoid. A name is enough to answer every question this record is for, and two
 * plugins cannot share one.
 *
 * @param id       the element's own id, unique across the server. Whatever the registering plugin chose;
 *                 the convention is {@code plugin:what-it-is}
 * @param slot     the bare slot name, with no {@code slot_} prefix — the operator writes the prefix in
 *                 their template
 * @param priority the number this element asked to be ordered by. Lower renders first
 * @param owner    the registering plugin's name
 * @param disabled whether this element has failed often enough in a row that it is no longer called
 */
public record VehicleHudRegistration(
        @NotNull String id,
        @NotNull String slot,
        int priority,
        @NotNull String owner,
        boolean disabled
) {

    public VehicleHudRegistration {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(slot, "slot");
        Objects.requireNonNull(owner, "owner");
    }

    @Override
    public @NotNull String toString() {
        return "VehicleHudRegistration[" + this.id + " -> slot '" + this.slot + "' @" + this.priority
                + " (" + this.owner + ')' + (this.disabled ? ", disabled" : "") + ']';
    }
}
