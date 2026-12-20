package pandastic.studio.models.api.vehicle;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * The ranges a {@link VehicleProfile} is accepted within: the operator's half of what a plugin may ask
 * for.
 *
 * <p>Every number here multiplies something the server pays for. A top speed is how far a vehicle can
 * travel in one tick, which is what decides whether it can be moved inside its own region at all; a turn
 * rate is how far the model it carries rotates between two pose emissions; a boost is both of those
 * again. None of them is wrong in the abstract and all of them are wrong at some value, and the person
 * who knows which is which is the operator rather than the plugin that wrote the profile.
 *
 * <p>Refused rather than clamped, like every other programmatic bound in this project: a plugin passing
 * a coefficient out of range has a bug, and a clamp would leave it driving a vehicle it did not describe.
 * A rig <em>file</em> clamps, because a file is written by a human.
 *
 * <h2>The terrain ceilings are nested rather than flattened</h2>
 * This record <em>carries</em> a {@link TerrainBounds} instead of repeating its six components, because
 * {@link TerrainBounds} is already the operator's complete statement about how far a vehicle may lean and
 * how long a climb may take, and a flattened copy of it would be a second place to keep the same six
 * ceilings in step. The nesting mirrors the profile side, where a {@link VehicleProfile} carries a
 * {@link TerrainResponse}: one bounds object is checked against one profile object, component for
 * component, and {@link VehicleProfile#requireWithin(VehicleBounds)} therefore validates a whole profile
 * in one call rather than leaving the terrain half to a second call a caller can forget.
 *
 * <p>{@link MotorBounds} is nested for exactly the same reason, and is the smaller half: two ratio
 * ceilings against a profile's eleven-term {@link MotorResponse}, because only two of those terms can
 * cost the server anything. That asymmetry is argued on {@link MotorBounds} itself, and
 * {@link FlightBounds} makes the same argument a third time with four.
 *
 * @param maxSpeedBlocksPerTick    fastest a profile may travel, in blocks per tick, before its boost.
 *                                 The useful ceiling is well under the local-move threshold, because a
 *                                 vehicle whose ordinary tick exceeds it pays a scheduled teleport per
 *                                 tick
 * @param maxAccelerationBlocksPerTickSquared largest change of speed a profile may ask for per tick,
 *                                 applying to both acceleration and braking. A figure at or above the
 *                                 speed ceiling means instant top speed, which is legal and is what a
 *                                 lift wants
 * @param maxTurnRateDegreesPerTick fastest a profile may rotate, in degrees per tick. Above roughly a
 *                                 quarter turn a tick the model's own interpolation cannot keep up and
 *                                 the visual lags the hitbox
 * @param maxBoostMultiplier       largest multiple of top speed the sprint key may unlock. At {@code 1}
 *                                 the boost key does nothing, which is the neutral value rather than a
 *                                 disabled one
 * @param maxDriftTurnMultiplier   largest multiple of its own turn rate a profile may rotate at while
 *                                 drifting. At {@code 1} no profile may turn faster in a drift than out
 *                                 of one, which is the neutral value and the server-wide kill switch.
 *                                 This bounds the <em>ratio</em>, which is the thing nothing else here
 *                                 bounds; the absolute rate the drift reaches is covered by
 *                                 {@code maxTurnRateDegreesPerTick} through
 *                                 {@link VehicleProfile#driftingTurnRateDegreesPerTick()}
 * @param minTurnAuthorityAtTopSpeed least of its own turn rate a profile must keep at its top speed, as
 *                                 a fraction in {@code [0, 1]}. A <em>floor</em> rather than a ceiling,
 *                                 following {@link TerrainBounds#minAngleBlendPerTick()}: what an
 *                                 operator is protecting against here is a vehicle so unsteerable at
 *                                 speed that it cannot avoid an obstacle in a world they built.
 *                                 {@code 1} forbids speed-sensitive steering outright and is how every
 *                                 vehicle behaved before 2.1.0; {@code 0} is the permissive value and
 *                                 says the operator has no opinion. Note that a profile declaring
 *                                 <em>zero</em> authority is refused however permissive this is, by
 *                                 {@link VehicleProfile} and for a different reason — a zero turn rate
 *                                 makes the model's lean a zero over zero. Two checks, two reasons
 * @param terrain                  how far any vehicle on this server may lean, pitch and climb.
 *                                 {@link #NO_TERRAIN} for a server that permits no terrain reaction at
 *                                 all
 * @param motor                    how much a full furnace may multiply. {@link #NO_MOTOR} for a server
 *                                 that permits no motor at all
 * @param flight                   how briskly anything on this server may fly. {@link #NO_FLIGHT} for a
 *                                 server that permits no flight at all, which is what every
 *                                 configuration written before {@link FlightResponse} existed said
 */
public record VehicleBounds(
        float maxSpeedBlocksPerTick,
        float maxAccelerationBlocksPerTickSquared,
        float maxTurnRateDegreesPerTick,
        float maxBoostMultiplier,
        float maxDriftTurnMultiplier,
        float minTurnAuthorityAtTopSpeed,
        @NotNull TerrainBounds terrain,
        @NotNull MotorBounds motor,
        @NotNull FlightBounds flight
) {

    /**
     * The terrain ceilings that admit exactly {@link TerrainResponse#NONE} and nothing else.
     *
     * <p>Every angle ceiling is zero, the step ceiling is zero, the climb may last the one tick a climb
     * at minimum lasts, and the blend floor is the snap that an inert response already is — so the one
     * response it accepts is the inert one, by construction rather than by coincidence.
     *
     * <p>The identity value of this half of the bounds, in the sense
     * {@link pandastic.studio.models.api.rig.AxisLimits#UNBOUNDED} is one, and the right ceiling for a
     * server whose configuration says nothing about terrain: refusing a lean nobody asked for is loud,
     * where silently permitting any lean would make the first terrain-bearing profile a surprise. It
     * lives here rather than on {@link TerrainBounds} because it exists for this record's
     * {@link #withoutTerrain} factory.
     */
    public static final @NotNull TerrainBounds NO_TERRAIN =
            new TerrainBounds(0F, 0F, 0F, 0F, 1, 1F);

    /**
     * The motor ceilings that admit exactly {@link MotorResponse#NONE}'s multipliers and nothing else.
     *
     * <p>Both ceilings are the neutral multiplier, so the only response they accept is one whose heat
     * buys neither speed nor acceleration — by construction rather than by coincidence, exactly as
     * {@link #NO_TERRAIN} admits only the inert terrain response. Note that it admits every
     * <em>rate</em>: a vehicle may still heat and cool, and a HUD may still show the gauge, because none
     * of that costs the server anything. What it refuses is a furnace that goes faster.
     *
     * <p>The identity value of this half of the bounds, and the right ceiling for a configuration that
     * says nothing about motors: refusing a speed nobody permitted is loud, where silently allowing any
     * multiplier would make the first motor-bearing profile a surprise. It lives here rather than on
     * {@link MotorBounds} because it exists for this record's compatibility constructors.
     */
    public static final @NotNull MotorBounds NO_MOTOR = new MotorBounds(1F, 1F);

    /**
     * The flight ceilings that permit no flight at all.
     *
     * <p>Every ceiling is zero, which admits exactly {@link FlightResponse#NONE}'s four bounded terms and
     * refuses — <strong>by name</strong> — the first profile that asks for an elevator, an aileron, a
     * dive coupling or a sink. That is {@code TerrainBounds}' own seventh-argument argument, applied to a
     * whole nested record: a configuration that has not been taught about flight has not permitted it,
     * and a complaint naming a key is better than an aircraft nobody authorised.
     *
     * <p>Note the direction, which is the opposite of {@link FlightResponse#NONE}'s: the <em>response</em>
     * substitutes identities so an existing vehicle behaves exactly as it did, while the <em>bounds</em>
     * substitute refusals so an existing server permits exactly what it did. Both are what a compatibility
     * constructor in this project supplies, and they point opposite ways for the same reason.
     *
     * <p>It lives here rather than on {@link FlightBounds} because it exists for this record's
     * compatibility constructors.
     */
    public static final @NotNull FlightBounds NO_FLIGHT = new FlightBounds(0F, 0F, 0F, 0F);

    public VehicleBounds {
        Objects.requireNonNull(terrain, "terrain");
        Objects.requireNonNull(motor, "motor");
        Objects.requireNonNull(flight, "flight");
        requirePositive(maxSpeedBlocksPerTick, "maxSpeedBlocksPerTick");
        requirePositive(maxAccelerationBlocksPerTickSquared,
                "maxAccelerationBlocksPerTickSquared");
        requirePositive(maxTurnRateDegreesPerTick, "maxTurnRateDegreesPerTick");
        // One, not zero: a boost multiplier is a multiplier, so the identity is the floor. A ceiling
        // below it would refuse every profile including one that declares no boost at all.
        if (!Float.isFinite(maxBoostMultiplier) || maxBoostMultiplier < 1F) {
            throw new IllegalArgumentException(
                    "maxBoostMultiplier must be finite and at least 1, the neutral multiplier, but was "
                            + maxBoostMultiplier);
        }
        // The same floor argument, for the same reason: a drift turn is a multiplier of a profile's own
        // rate, so the identity is the floor. A ceiling below it would refuse every profile including
        // one that declares no drift at all.
        if (!Float.isFinite(maxDriftTurnMultiplier) || maxDriftTurnMultiplier < 1F) {
            throw new IllegalArgumentException("maxDriftTurnMultiplier must be finite and at least 1,"
                    + " the neutral multiplier, but was " + maxDriftTurnMultiplier);
        }
        // A fraction, and both ends are legal for opposite reasons: zero is the permissive value, and one
        // demands that no profile lose any steering at speed. Above one there is nothing to demand —
        // a profile's authority can only ever LOWER its own rate — so such a ceiling would refuse every
        // profile ever written, which is the shape of a key that cannot be satisfied.
        if (!Float.isFinite(minTurnAuthorityAtTopSpeed) || minTurnAuthorityAtTopSpeed < 0F
                || minTurnAuthorityAtTopSpeed > 1F) {
            throw new IllegalArgumentException("minTurnAuthorityAtTopSpeed must be a finite fraction"
                    + " between 0 and 1 but was " + minTurnAuthorityAtTopSpeed
                    + "; it is a floor on the share of its own turn rate a profile keeps at top speed,"
                    + " and no profile can keep more than all of it");
        }
    }

    /**
     * Bounds in the shape this record had before the flight layer: the same eight arguments, in order.
     *
     * <p>Supplies {@link #NO_FLIGHT}, which permits nothing. See that constant for why a bounds
     * compatibility form refuses where a response compatibility form substitutes an identity.
     *
     * @param maxSpeedBlocksPerTick fastest a profile may travel, in blocks per tick, before its boost
     * @param maxAccelerationBlocksPerTickSquared largest change of speed a profile may ask for per tick
     * @param maxTurnRateDegreesPerTick fastest a profile may rotate, in degrees per tick
     * @param maxBoostMultiplier largest multiple of top speed the sprint key may unlock
     * @param maxDriftTurnMultiplier largest multiple of its own turn rate a drift may reach
     * @param minTurnAuthorityAtTopSpeed least of its own turn rate a profile must keep at top speed
     * @param terrain how far any vehicle on this server may lean, pitch and climb
     * @param motor how much a full furnace may multiply
     */
    public VehicleBounds(
            float maxSpeedBlocksPerTick,
            float maxAccelerationBlocksPerTickSquared,
            float maxTurnRateDegreesPerTick,
            float maxBoostMultiplier,
            float maxDriftTurnMultiplier,
            float minTurnAuthorityAtTopSpeed,
            @NotNull TerrainBounds terrain,
            @NotNull MotorBounds motor
    ) {
        this(maxSpeedBlocksPerTick, maxAccelerationBlocksPerTickSquared, maxTurnRateDegreesPerTick,
                maxBoostMultiplier, maxDriftTurnMultiplier, minTurnAuthorityAtTopSpeed, terrain,
                motor, NO_FLIGHT);
    }

    /**
     * Bounds in the shape this record had before 2.1.0: the same six arguments, in the same order.
     *
     * <p>Supplies the permissive {@code 0F} for {@link #minTurnAuthorityAtTopSpeed()} and
     * {@link #NO_MOTOR} for the motor half. The two substitutions point in opposite directions and both
     * are the identity for what they bound: a configuration that has not been taught about
     * speed-sensitive steering has no opinion about it, and the api refuses a zero authority on its own
     * account whatever this says — while a configuration that has not been taught about motors has not
     * permitted one, and the complaint a motor-bearing profile gets names the key and the ceiling.
     *
     * @param maxSpeedBlocksPerTick fastest a profile may travel, in blocks per tick, before its boost
     * @param maxAccelerationBlocksPerTickSquared largest change of speed a profile may ask for per tick
     * @param maxTurnRateDegreesPerTick fastest a profile may rotate, in degrees per tick
     * @param maxBoostMultiplier largest multiple of top speed the sprint key may unlock
     * @param maxDriftTurnMultiplier largest multiple of its own turn rate a drift may reach
     * @param terrain how far any vehicle on this server may lean, pitch and climb
     */
    public VehicleBounds(
            float maxSpeedBlocksPerTick,
            float maxAccelerationBlocksPerTickSquared,
            float maxTurnRateDegreesPerTick,
            float maxBoostMultiplier,
            float maxDriftTurnMultiplier,
            @NotNull TerrainBounds terrain
    ) {
        this(maxSpeedBlocksPerTick, maxAccelerationBlocksPerTickSquared, maxTurnRateDegreesPerTick,
                maxBoostMultiplier, maxDriftTurnMultiplier, 0F, terrain, NO_MOTOR, NO_FLIGHT);
    }

    /**
     * Bounds in the shape this record had before 2.0.0: the same five arguments, in the same order.
     *
     * <p>Supplies {@code 1} for {@link #maxDriftTurnMultiplier()}, which is the neutral multiplier and
     * therefore refuses every profile that asks to turn faster in a drift. A delegating constructor in
     * this project substitutes <em>identities</em> and never chosen tunings: an operator whose
     * configuration has not been taught about drifting has not permitted one, and the complaint they get
     * names the key and the ceiling.
     *
     * @param maxSpeedBlocksPerTick fastest a profile may travel, in blocks per tick, before its boost
     * @param maxAccelerationBlocksPerTickSquared largest change of speed a profile may ask for per tick
     * @param maxTurnRateDegreesPerTick fastest a profile may rotate, in degrees per tick
     * @param maxBoostMultiplier largest multiple of top speed the sprint key may unlock
     * @param terrain how far any vehicle on this server may lean, pitch and climb
     */
    public VehicleBounds(
            float maxSpeedBlocksPerTick,
            float maxAccelerationBlocksPerTickSquared,
            float maxTurnRateDegreesPerTick,
            float maxBoostMultiplier,
            @NotNull TerrainBounds terrain
    ) {
        this(maxSpeedBlocksPerTick, maxAccelerationBlocksPerTickSquared, maxTurnRateDegreesPerTick,
                maxBoostMultiplier, 1F, 0F, terrain, NO_MOTOR, NO_FLIGHT);
    }

    /**
     * Bounds in the shape this record had before 1.1.0: the same four arguments, in the same order,
     * with {@link #NO_TERRAIN} for the terrain half.
     *
     * <p>For an operator's configuration that declares no terrain ceilings yet. The result admits every
     * profile that was legal before the terrain layer existed — all of them carry
     * {@link TerrainResponse#NONE} — and refuses, by name and with the ceiling it broke, the first
     * profile that asks for a lean the configuration has not permitted.
     *
     * @param maxSpeedBlocksPerTick fastest a profile may travel, in blocks per tick, before its boost
     * @param maxAccelerationBlocksPerTickSquared largest change of speed a profile may ask for per tick
     * @param maxTurnRateDegreesPerTick fastest a profile may rotate, in degrees per tick
     * @param maxBoostMultiplier largest multiple of top speed the sprint key may unlock
     * @return the bounds, permitting no terrain reaction
     * @throws IllegalArgumentException if any ceiling is malformed, exactly as before
     */
    @Contract(value = "_, _, _, _ -> new", pure = true)
    public static @NotNull VehicleBounds withoutTerrain(
            float maxSpeedBlocksPerTick,
            float maxAccelerationBlocksPerTickSquared,
            float maxTurnRateDegreesPerTick,
            float maxBoostMultiplier
    ) {
        return new VehicleBounds(
                maxSpeedBlocksPerTick,
                maxAccelerationBlocksPerTickSquared,
                maxTurnRateDegreesPerTick,
                maxBoostMultiplier,
                1F,
                0F,
                NO_TERRAIN,
                NO_MOTOR,
                NO_FLIGHT);
    }

    private static void requirePositive(float value, String name) {
        if (!Float.isFinite(value) || value <= 0F) {
            throw new IllegalArgumentException(name + " must be finite and positive but was " + value);
        }
    }
}
