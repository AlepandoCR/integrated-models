package pandastic.studio.models.api.vehicle;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.rig.RigSeat;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * The bounds and profiles the vehicle tests in this package share.
 *
 * <h2>Why the numbers are deliberately not the shipped defaults</h2>
 * Because a test that uses the production defaults cannot tell a layer that reads its configuration from
 * one that ignores it and happens to agree. Every figure here is round, unusual, and chosen so that the
 * expected answers are exact in binary floating point — which is what lets the solver's assertions be
 * equalities rather than tolerances.
 */
final class VehicleFixtures {

    /**
     * Terrain ceilings wide enough for every response below, and narrow enough that an out-of-range one
     * is a round number: thirty degrees of roll, twenty-five of slope, twenty of acceleration pitch, a
     * one-block step over at most eight ticks, and a blend no slower than a twentieth a tick.
     */
    static final @NotNull TerrainBounds TERRAIN_BOUNDS =
            new TerrainBounds(30F, 25F, 20F, 1F, 8, 0.05F);

    /**
     * Wide enough to admit every profile below, and nothing here tests the bounds themselves.
     *
     * <p>The drift ceiling is three rather than the shipped two, for the reason every other figure in
     * this class is unusual: a test that happened to agree with the production default could not tell a
     * layer that reads its bounds from one that hardcodes them.
     */
    static final @NotNull VehicleBounds BOUNDS =
            new VehicleBounds(2F, 1F, 45F, 4F, 3F, TERRAIN_BOUNDS);

    /**
     * The two heat ratio ceilings, wide enough for every motor below.
     *
     * <p>Note that {@link #BOUNDS} is the six-argument compatibility form, so it carries
     * {@link VehicleBounds#NO_MOTOR} — which admits no motor at all. That is deliberate rather than an
     * oversight in the fixtures: it is what every profile built against the old bounds gets, and a test
     * that needs a furnace has to say so through {@link #HOT_BOUNDS}.
     */
    static final @NotNull MotorBounds MOTOR_BOUNDS = new MotorBounds(2F, 4F);

    /**
     * {@link #BOUNDS} again, admitting a motor and a profile that keeps an eighth of its turn rate at top
     * speed.
     *
     * <p>An eighth rather than the shipped quarter for the reason every other figure in this class is
     * unusual, and it is below every authority tested so that the floor is reachable in a test of its own
     * rather than tripping over every other one.
     */
    static final @NotNull VehicleBounds HOT_BOUNDS =
            new VehicleBounds(2F, 1F, 45F, 4F, 3F, 0.125F, TERRAIN_BOUNDS, MOTOR_BOUNDS);

    private VehicleFixtures() {
    }

    /**
     * A furnace with the shipped sled's <em>ratios</em> and binary-exact multipliers.
     *
     * <p>The four rates are the derivations the specification argued for, kept so that a change to any of
     * them has to be deliberate: a throttle rate of {@code 1/250} per tick is 12.5 seconds of flat-out
     * throttle from cold to redline, the coast rate is half of it, the brake rate is six times the coast
     * rate, and the drift rate is one and a half times the throttle rate — and the drift rate <em>adds</em>
     * to it, so a drift held on the throttle is 0.010 a tick.
     *
     * <p>The two multipliers are 1.5 and 2 rather than the shipped 1.15 and 2 because they have to be
     * exact in binary: a test asserting {@code speedFactor(0.5) == 1.25} to the last bit is the only way
     * to pin a lerp.
     */
    static @NotNull MotorResponse furnace() {
        return MotorResponse.builder()
                .throttleHeat(0.004F)
                .coastCool(0.002F)
                .brakeCool(0.012F)
                .driftHeat(0.006F)
                .boostHeatImpulse(0.25F)
                .boostDuration(30F)
                .boostCooldown(100F)
                .speedMultiplier(1.5F)
                .torqueMultiplier(2F)
                .build();
    }

    /** The car again, with the furnace above. */
    static @NotNull VehicleProfile furnaceCar() {
        return VehicleProfile.builder(HOT_BOUNDS)
                .forwardSpeed(1F)
                .reverseSpeed(0.5F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .motor(furnace())
                .build();
    }

    /**
     * The drifter again, with the furnace, so that the one drift term of the motor law is reachable.
     *
     * <p>Built on {@link #HOT_BOUNDS}, whose drift ceiling is the same three {@link #BOUNDS} carries.
     */
    static @NotNull VehicleProfile furnaceDrifter() {
        return VehicleProfile.builder(HOT_BOUNDS)
                .forwardSpeed(1F)
                .reverseSpeed(0.5F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .driftTurn(2F)
                .driftMinSpeed(0.1F)
                .motor(furnace())
                .build();
    }

    /**
     * The car again, keeping only a quarter of its turn rate at its top speed of one.
     *
     * <p>A quarter so the arithmetic is exact in binary and so the authority at half speed is a round
     * {@code 1 - 0.5 x 0.75 = 0.625}.
     */
    static @NotNull VehicleProfile heavySteering() {
        return VehicleProfile.builder(HOT_BOUNDS)
                .forwardSpeed(1F)
                .reverseSpeed(0.5F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .driftTurn(2F)
                .driftMinSpeed(0.1F)
                .turnAuthority(0.25F)
                .build();
    }

    /**
     * A vehicle that accelerates at a quarter of a block per tick squared to a top speed of one, brakes
     * twice as hard, turns ten degrees a tick and halves its speed every tick while coasting.
     *
     * <p>The friction of a half is the important choice: it makes the geometric decay exact in binary, so
     * a test can assert that two steps of one tick agree with one step of two to the last bit.
     */
    static @NotNull VehicleProfile car() {
        return VehicleProfile.builder(BOUNDS)
                .forwardSpeed(1F)
                .reverseSpeed(0.5F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .build();
    }

    /** The same vehicle, with the rider's left and right keys sliding it instead of turning it. */
    static @NotNull VehicleProfile hovercraft() {
        return VehicleProfile.builder(BOUNDS)
                .forwardSpeed(1F)
                .reverseSpeed(0.5F)
                .strafeSpeed(0.5F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .controls(ControlScheme.STRAFING)
                .build();
    }

    /** A vehicle with a boost, for the one behaviour the multiplier changes. */
    static @NotNull VehicleProfile boosted() {
        return VehicleProfile.builder(BOUNDS)
                .forwardSpeed(1F)
                .acceleration(1F)
                .braking(1F)
                .friction(0.5F)
                .turnRate(10F)
                .boost(2F)
                .build();
    }

    /**
     * The car again, able to drift: twice the turn rate, and no drift below a tenth of a block a tick.
     *
     * <p>Two is the multiplier because it makes the drift yaw exact in binary — twenty degrees a tick
     * against the car's ten — so a test can assert the tighter angle as an equality. The gate is a tenth
     * rather than zero so that the gate itself is reachable: the car accelerates at a quarter of a block
     * a tick squared, so one tick of throttle is already above it and a standing start is below it.
     */
    static @NotNull VehicleProfile drifter() {
        return VehicleProfile.builder(BOUNDS)
                .forwardSpeed(1F)
                .reverseSpeed(0.5F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .driftTurn(2F)
                .driftMinSpeed(0.1F)
                .build();
    }

    /** The intent for exactly the keys named. */
    static @NotNull RiderIntent holding(int bits) {
        return RiderIntent.ofBits(bits);
    }

    /** The driver's seat, index zero, on a locator called {@code saddle}. */
    static @NotNull VehicleSeat driverSeat() {
        return new VehicleSeat(0, RigSeat.of("driver", "saddle", true));
    }

    /** A passenger's seat, index one, on a locator called {@code pillion}. */
    static @NotNull VehicleSeat passengerSeat() {
        return new VehicleSeat(1, RigSeat.of("pillion", "pillion", false));
    }

    /**
     * One rider's view, built from a state and a measured speed.
     *
     * @param driver      whether to put them in the driver's seat
     * @param state       how the vehicle is moving
     * @param groundSpeed the measured speed, in blocks per tick
     * @return the view
     */
    static @NotNull VehicleRiderView view(
            boolean driver,
            @NotNull VehicleState state,
            float groundSpeed
    ) {
        return new VehicleRiderView(stubVehicle(), stubPlayer("Pilot"),
                driver ? driverSeat() : passengerSeat(), driver, state, VehicleSteering.NEUTRAL,
                groundSpeed, 1F);
    }

    /**
     * A {@link Vehicle} that exists only to be a non-null reference in a view.
     *
     * <p>A proxy whose handler throws for anything a line assembler should not be asking, for the reason
     * {@code PilotSteeringTest}'s own stub does: the point of handing an element a
     * {@link VehicleRiderView} rather than the vehicle is that the facts it needs are already in the
     * view. If some future change starts reading the vehicle while building a line, this fails naming the
     * method instead of passing against a stub that answered zero.
     */
    static @NotNull Vehicle stubVehicle() {
        return (Vehicle) Proxy.newProxyInstance(
                VehicleFixtures.class.getClassLoader(),
                new Class<?>[]{Vehicle.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "StubVehicle";
                    default -> throw new AssertionError("A HUD line read " + method.getName()
                            + " off the vehicle. Everything a line needs is on the VehicleRiderView,"
                            + " which is resolved once per step so that its facts cannot disagree.");
                });
    }

    /**
     * A {@link Player} reference with a name and an identity, and nothing else.
     *
     * <p>Reference identity is restated because a proxy routes {@code equals} to the handler, and a
     * value-equal substitute would make two riders the same person.
     *
     * @param name the name a line or a diagnostic would print
     * @return the player
     */
    static @NotNull Player stubPlayer(@NotNull String name) {
        return (Player) Proxy.newProxyInstance(
                VehicleFixtures.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "isOnline" -> true;
                    case "getUniqueId" -> UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "StubPlayer[" + name + ']';
                    default -> null;
                });
    }
}
