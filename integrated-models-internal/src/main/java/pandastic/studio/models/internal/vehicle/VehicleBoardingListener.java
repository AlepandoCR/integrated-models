package pandastic.studio.models.internal.vehicle;

import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * Right-clicking a vehicle gets you on it.
 *
 * <h2>Why the engine owns this and not the consumer</h2>
 * A consumer cannot write it. {@code Vehicle#getEntity()} is <strong>always empty</strong> by design —
 * a caller holding the root could seat a rider on it directly, which is the one thing this layer's
 * authority model refuses — so a plugin that receives a {@link PlayerInteractEntityEvent} has an
 * {@link Entity} and no way at all to ask which {@code Vehicle} it belongs to. The only party that
 * knows is the binder that spawned it. navicraft's answer was
 * {@code /navicraft sled board}, which finds the nearest sled by scanning for its own handles — every
 * consumer would have to rebuild that, and none of them could do it for a vehicle another plugin made.
 *
 * <h2>The resolution is a scan, and that is the right shape here</h2>
 * The clicked entity's uuid is compared against {@link VehicleImpl#rootId()} across the live vehicles.
 * A map keyed on the root would be O(1), and was rejected: it is a second index over the same set,
 * free to drift from it on either of the two threads that maintain membership, in exchange for
 * nothing a human can perceive. A right-click happens at human frequency over a handful of vehicles;
 * the scan is some tens of comparisons on a region thread, once, when somebody presses a button.
 *
 * <h2>Threading: already correct, and not by luck</h2>
 * {@code Vehicle#mount} must run on the thread that owns the root entity and throws otherwise. An
 * interact event is dispatched on the region thread that owns the <em>clicked</em> entity, and the
 * clicked entity <em>is</em> the root — so this handler is already on the one legal thread and mounts
 * inline, with no hop and no window in which the vehicle could move between resolving it and seating
 * the rider. Nothing here may be made asynchronous without reintroducing that hop.
 *
 * <h2>Two events, because an armour stand is special</h2>
 * {@link PlayerInteractEntityEvent} is the right-click, and
 * {@code PlayerInteractAtEntityEvent} extends it so one handler catches both. But a vehicle's root may
 * be an armour stand — navicraft's sled uses an invisible one, which is the documented choice for a
 * root that must not have AI — and right-clicking an armour stand <em>also</em> raises
 * {@link PlayerArmorStandManipulateEvent}, which would try to put the rider's held item on the
 * vehicle. So that is cancelled for a root, and only for a root: an ordinary armour stand standing
 * next to a sled is none of this class's business.
 *
 * <h2>What it deliberately does not do</h2>
 * It does not say anything. Boarding already speaks through the vehicle's own
 * {@code VehicleMessages} — which seat you took, that it is full, that no seat resolved — and those
 * messages are the consumer's to configure per vehicle. A line of our own would be a second voice
 * saying the same thing in a different language.
 *
 * <p>It does not cancel the interact event on success either. Cancelling would suppress the
 * right-click for everything downstream, and a plugin that wants to know a player got on a vehicle has
 * a legitimate interest in hearing the click. Mounting is not an exclusive use of a right-click.
 */
public final class VehicleBoardingListener implements Listener {

    private final @NotNull VehicleBinderImpl binder;

    /**
     * Whether right-clicking boards at all, read fresh on every click.
     *
     * <p>A supplier and not a boolean, because configuration is hot-reloadable: a captured value
     * would pin whatever the file said when the plugin enabled, and the one thing an operator expects
     * of {@code /imreload} is that the next click behaves differently.
     */
    private final @NotNull BooleanSupplier enabled;

    /**
     * @param binder  the live vehicles, which is the only thing that can map an entity to one
     * @param enabled whether the behaviour is on, asked per click so a reload reaches it
     */
    public VehicleBoardingListener(
            @NotNull VehicleBinderImpl binder,
            @NotNull BooleanSupplier enabled
    ) {
        this.binder = Objects.requireNonNull(binder, "binder");
        this.enabled = Objects.requireNonNull(enabled, "enabled");
    }

    /**
     * Seats the player who right-clicked a vehicle's root.
     *
     * <p>{@code ignoreCancelled} because a cancelled interact is a decision another plugin already
     * made about this click — a region protecting its contents, say — and boarding anyway would make
     * this layer the one that ignores it.
     *
     * <p>{@code LOW} rather than {@code MONITOR}: the seating is an effect and not an observation, so
     * it belongs before the priorities that watch for effects, and it leaves {@code HIGH} and
     * {@code HIGHEST} free for a consumer that wants to refuse the boarding by cancelling first.
     */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onRightClick(@NotNull PlayerInteractEntityEvent event) {
        if (!this.enabled.getAsBoolean()) {
            return;
        }
        final VehicleImpl vehicle = vehicleOf(event.getRightClicked());
        if (vehicle == null) {
            return;
        }
        final Player rider = event.getPlayer();
        if (vehicle.getSeating().riders().contains(rider.getUniqueId())) {
            // Already aboard. mount() would answer false and send the "full" message, which is a lie
            // to the one player it cannot be true for.
            return;
        }
        // On the clicked entity's own region thread, which is the root's, which is where mount()
        // demands to be. See the class note.
        vehicle.mount(rider);
    }

    /**
     * Stops a vehicle's root being dressed, for the roots that are armour stands.
     *
     * <p>{@code HIGHEST} and not {@code ignoreCancelled}: this is a veto, so it has to be the last
     * word and it has to apply even to a click something else already cancelled.
     */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onManipulate(@NotNull PlayerArmorStandManipulateEvent event) {
        if (vehicleOf(event.getRightClicked()) != null) {
            event.setCancelled(true);
        }
    }

    /**
     * The live vehicle whose root is {@code clicked}, or {@code null}.
     *
     * <p>Compared by uuid rather than by reference. A {@code CraftEntity} is a wrapper the server is
     * free to hand out more than one of for the same entity, so {@code ==} is not a reliable identity
     * test and {@code equals} on an entity is defined in terms of the uuid anyway — asking the
     * question directly is both correct and one fewer thing to get wrong.
     */
    private @Nullable VehicleImpl vehicleOf(@NotNull Entity clicked) {
        final UUID id = clicked.getUniqueId();
        for (final VehicleImpl vehicle : this.binder.vehicles()) {
            if (id.equals(vehicle.rootId())) {
                return vehicle;
            }
        }
        return null;
    }
}
