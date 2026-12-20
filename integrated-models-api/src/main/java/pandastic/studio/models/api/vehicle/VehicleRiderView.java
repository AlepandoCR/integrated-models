package pandastic.studio.models.api.vehicle;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.render.EmissionCadence;

import java.util.Objects;

/**
 * Everything one rider's HUD is drawn from, at one instant: who is looking, where they are sitting, and
 * what the vehicle is doing.
 *
 * <h2>Why a value and not the vehicle</h2>
 * A {@link VehicleHudElement} is handed this rather than the {@link Vehicle} so that the facts it reads
 * are <em>coherent</em>. The state, the steering and the measured speed are three separate volatile
 * fields on the vehicle, so an element that read all three would be reading across steps: a heading from
 * this one against a speed from the last. Resolved once by the control step and published whole, they
 * cannot disagree — which is the argument {@link VehicleState} makes for being a record and the same one
 * {@link pandastic.studio.models.api.physics.PhysicsDriver} makes for the pose pipeline.
 *
 * <p>The vehicle is still here, because an element legitimately wants its identity, its rig name, its
 * profile or its seating. What an element must not do is ask it for the three values above, which it
 * already has.
 *
 * <h2>Which thread this is handed over on</h2>
 * The thread that owns the vehicle's root entity, inside the control step, a few times a second. So an
 * element may read {@link #viewer()}'s identity and may build a component, and must not read another
 * player's position, touch another entity, or block. It is the rule
 * {@link VehicleController#onStep} already states, for the same reason.
 *
 * @param vehicle                  the vehicle being ridden
 * @param viewer                   the rider this line is for, and the only player who will see it
 * @param seat                     the seat they are in, with its index and its name
 * @param driver                   whether that seat is the one that steers. The same answer as
 *                                 {@code seat.isDriver()}, carried because it is the question an element
 *                                 asks most and the one the two line templates differ on
 * @param state                    how the vehicle is moving, as this step decided it
 * @param steering                 what the driver is asking for, as this step resolved it. The driver's
 *                                 keys even on a passenger's view: a passenger watching the throttle is a
 *                                 legitimate gauge, and {@link VehicleSteering#NEUTRAL} is what an
 *                                 undriven vehicle carries
 * @param groundSpeedBlocksPerTick how fast the vehicle actually travelled, measured rather than
 *                                 commanded. See {@link Vehicle#getGroundSpeedBlocksPerTick()}
 * @param ticks                    the measured ticks this step integrated. Never the configured period:
 *                                 the platform drops missed iterations rather than replaying them
 */
public record VehicleRiderView(
        @NotNull Vehicle vehicle,
        @NotNull Player viewer,
        @NotNull VehicleSeat seat,
        boolean driver,
        @NotNull VehicleState state,
        @NotNull VehicleSteering steering,
        float groundSpeedBlocksPerTick,
        float ticks
) {

    public VehicleRiderView {
        Objects.requireNonNull(vehicle, "vehicle");
        Objects.requireNonNull(viewer, "viewer");
        Objects.requireNonNull(seat, "seat");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(steering, "steering");
        if (!Float.isFinite(groundSpeedBlocksPerTick) || groundSpeedBlocksPerTick < 0F) {
            throw new IllegalArgumentException("groundSpeedBlocksPerTick must be finite and not negative"
                    + " but was " + groundSpeedBlocksPerTick + "; it is a magnitude, so a direction"
                    + " belongs on the state rather than in it");
        }
        if (!Float.isFinite(ticks) || ticks < 0F) {
            throw new IllegalArgumentException("ticks must be finite and not negative but was " + ticks);
        }
    }

    /**
     * {@link #groundSpeedBlocksPerTick()} in the unit a player reads.
     *
     * <p>Here rather than at every call site so that the conversion is written down once. The factor is
     * {@link EmissionCadence#CLIENT_TICK_HZ}, which is twenty ticks a second — a protocol fact rather
     * than a tunable, and the same constant {@code VehicleStepper} measures its elapsed time against.
     *
     * @return blocks per second
     */
    @Contract(pure = true)
    public float groundSpeedBlocksPerSecond() {
        return this.groundSpeedBlocksPerTick * (float) EmissionCadence.CLIENT_TICK_HZ;
    }
}
