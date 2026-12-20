package pandastic.studio.models.api.vehicle;

import net.kyori.adventure.text.Component;
import org.jetbrains.annotations.NotNull;

import java.util.Optional;

/**
 * One thing a <strong>third</strong> plugin contributes to a vehicle's rider HUD.
 *
 * <h2>What this is for, and what it deliberately cannot do</h2>
 * It exists for the case the rest of this layer cannot serve: a plugin that did not create the vehicle
 * wants to say something to its riders. A race plugin does not spawn anybody's sled, so it cannot reach a
 * {@link VehicleSetup}, and walking the model registry to attach something per vehicle would miss every
 * vehicle spawned afterwards and would make the race plugin track vehicle lifecycle. So an element is
 * registered <em>server-wide</em>, through {@link VehicleHudRegistry}, into a <em>named slot</em>.
 *
 * <p>What it cannot do is decide layout. The slot is a tag the operator writes into the line —
 * {@code <slot_extras>} — so where a contribution appears, and whether it appears at all, stays the
 * operator's decision in a file this plugin does not own. An element supplies a value; it never places
 * one. An element also never sees the other elements: it is handed a {@link VehicleRiderView} and never
 * the slot map, so two plugins cannot come to depend on each other's output and the composition order
 * stays presentational rather than becoming an observable contract.
 *
 * <h2>Return a component, never a MiniMessage string</h2>
 * Whatever this answers is inserted into the operator's line as a finished component. That is the point:
 * a value this element produced — a racer's display name, a lap count, a team tag — must not be able to
 * re-colour the rest of a line an operator wrote, and a name containing {@code <red>} is exactly how that
 * happens. It is the same rule {@link VehicleMessages} applies to a player's name and the menu layer
 * applies to a model id read off disk.
 *
 * <h2>Empty is the normal answer</h2>
 * One element is asked about every rider of every vehicle on the server, so "nothing to say about this
 * one" is what it answers most of the time. {@link Optional#empty()} composes for free — the slot renders
 * as though the element were not registered — which is what lets a single registration stay silent on
 * forty vehicles it knows nothing about.
 *
 * <h2>Throwing is contained, and counted</h2>
 * An element that throws costs its own contribution and nothing else: the rest of the line still renders,
 * the other elements still run, the rider still gets their HUD, and the vehicle's control step is
 * untouched. The failure is reported at most once per the operator's configured interval, naming the
 * owning plugin, the slot and the id — and after as many <em>consecutive</em> failures as the
 * configuration permits the registration is marked disabled and stops being called. It is <strong>kept
 * rather than removed</strong>, so {@link VehicleHudRegistry#registrations()} can say so: a live element
 * and a dead one must not be indistinguishable. A single success clears the count.
 *
 * <h2>Threading</h2>
 * Called on the thread that owns each vehicle's root entity, a few times a second per rider, from inside
 * that vehicle's control step. So this may read values it already holds and build a component, and must
 * not block, must not touch an entity, and must not read a player other than {@link
 * VehicleRiderView#viewer()}. Any state it reads from its own plugin has to be safe for concurrent reads
 * from several region threads, because several vehicles are stepped at once.
 *
 * @see VehicleHudRegistry
 * @see VehicleRiderView
 */
@FunctionalInterface
public interface VehicleHudElement {

    /**
     * What to show this rider, or nothing.
     *
     * @param view the rider, their seat and what the vehicle is doing, resolved once by the control step
     * @return the contribution, or empty to stay silent for this rider
     */
    @NotNull Optional<Component> render(@NotNull VehicleRiderView view);
}
