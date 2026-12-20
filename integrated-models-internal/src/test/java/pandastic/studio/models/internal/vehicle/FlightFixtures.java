package pandastic.studio.models.internal.vehicle;

import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.vehicle.ControlScheme;
import pandastic.studio.models.api.vehicle.FlightBounds;
import pandastic.studio.models.api.vehicle.FlightResponse;
import pandastic.studio.models.api.vehicle.MotorResponse;
import pandastic.studio.models.api.vehicle.MotorTransmission;
import pandastic.studio.models.api.vehicle.TerrainResponse;
import pandastic.studio.models.api.vehicle.VehicleBounds;
import pandastic.studio.models.api.vehicle.VehicleKind;
import pandastic.studio.models.api.vehicle.VehicleProfile;

/**
 * The aeroplane the flight tests in this package share, and every one of its figures as a named constant.
 *
 * <h2>Why none of the numbers are the shipped defaults</h2>
 * {@link VehicleFixtures}' rule, for its reason: a test built on the production defaults cannot tell a
 * layer that reads its configuration from one that ignores it and happens to agree. The one deliberate
 * exception in this project is {@code ShippedSledFixture}, which exists to answer a question about the
 * tuning an operator will actually drive; there is no shipped aircraft to be the equivalent of that yet.
 *
 * <h2>Every blend snaps, so an assertion about a rate is about that rate alone</h2>
 * The terrain response is {@link TerrainResponse#NONE}, whose {@code angleBlendPerTick} is {@code 1F}; the
 * manual furnace's blend is {@code 1F}; and {@link #LEVEL_RETURN} and {@link #SINK_BLEND} are {@code 1F}.
 * So every angle and every fraction a step publishes <em>is</em> the target the rates and the sticks
 * describe, which is {@code VehicleFixtures.snapping}'s own argument. {@link #settlingNoseAircraft()} is
 * the one fixture that does not snap, and it exists for the one assertion that needs two terms to be
 * distinguishable inside a single published angle.
 */
final class FlightFixtures {

    /** Degrees of nose per tick at full elevator. */
    static final float PITCH_RATE = 4F;

    /** Degrees of roll per tick at full aileron, briskly above the pitch as an airframe's usually is. */
    static final float ROLL_RATE = 6F;

    /** Degrees of yaw per tick at a ninety-degree bank. */
    static final float YAW_FOLLOWS_BANK = 3F;

    /** The auto-level, snapping, so a released stick publishes exactly level. */
    static final float LEVEL_RETURN = 1F;

    /** Blocks per tick squared a vertical dive buys. */
    static final float COUPLING = 0.02F;

    /** Airspeed below which the aeroplane stops flying. */
    static final float STALL_SPEED = 0.1F;

    /** Share of the elevator a stall leaves, chosen as a half so the product is exact in binary. */
    static final float STALL_AUTHORITY = 0.5F;

    /** Where a stalled nose settles, positive being nose down. */
    static final float NOSE_DROP = 30F;

    /** Blocks per tick a fully stalled aeroplane sinks, well above any rest threshold here. */
    static final float STALL_SINK = 0.4F;

    /** The sink's blend, snapping, so a stall's descent is its configured figure on the first step. */
    static final float SINK_BLEND = 1F;

    /** Blocks per tick squared the engine accelerates at. */
    static final float ACCELERATION = 0.25F;

    /** Blocks per tick squared the airspeed decays at with the throttle closed; the whole drag model. */
    static final float BRAKING = 0.5F;

    /** Blocks per tick at full throttle. */
    static final float TOP_SPEED = 1F;

    /** Degrees per tick the nosewheel steers at on the ground. */
    static final float GROUND_TURN_RATE = 10F;

    /**
     * A friction that would halve the airspeed every tick <em>if anything read it</em>.
     *
     * <p>Deliberately large and deliberately unreachable: {@link FlightSolver} never calls a coasting
     * branch, because {@code frictionPerTick} is documented as what a coasting vehicle loses to a
     * <em>surface</em> and in the air there is none. A fixture whose friction was zero could not tell
     * "unreachable" from "reached and neutral", which is the distinction the whole regime rests on.
     */
    static final float UNREACHABLE_FRICTION = 0.5F;

    /** Flight ceilings wide enough for this aeroplane, and none of them a round multiple of its rates. */
    static final @NotNull FlightBounds FLIGHT_BOUNDS = new FlightBounds(5F, 7F, 0.03F, 0.5F);

    /** {@link VehicleFixtures#VEHICLE_BOUNDS} again, admitting this aeroplane. */
    static final @NotNull VehicleBounds FLYING_BOUNDS = new VehicleBounds(2F, 1F, 45F, 4F, 3F, 0F,
            VehicleFixtures.TERRAIN_BOUNDS, VehicleBounds.NO_MOTOR, FLIGHT_BOUNDS);

    private FlightFixtures() {
    }

    /**
     * The one transmission a flying profile may carry, with a snapping blend.
     *
     * <p>Snapping so that the commanded power <em>is</em> this step's heat, which is what makes an
     * assertion about the throttle an assertion about the throttle. The api refuses an automatic furnace
     * on a flying profile by name; see {@link FlightResponse}.
     */
    static @NotNull MotorResponse throttleLever() {
        return MotorResponse.builder().transmission(MotorTransmission.MANUAL).build();
    }

    /** This aeroplane's stick response, every term of it named above. */
    static @NotNull FlightResponse wing() {
        return wing(false);
    }

    /**
     * The same stick response with the elevator convention chosen.
     *
     * @param inverted whether pulling back raises the nose
     */
    static @NotNull FlightResponse wing(boolean inverted) {
        return FlightResponse.builder()
                .pitchRate(PITCH_RATE)
                .rollRate(ROLL_RATE)
                .yawFollowsBank(YAW_FOLLOWS_BANK)
                .levelRollReturn(LEVEL_RETURN)
                .pitchStickInverted(inverted)
                .speedCoupling(COUPLING)
                .stallSpeed(STALL_SPEED)
                .stallPitchAuthority(STALL_AUTHORITY)
                .stallNoseDrop(NOSE_DROP)
                .stallSink(STALL_SINK)
                .stallSinkBlend(SINK_BLEND)
                .build();
    }

    /** The aeroplane, with the forward key pitching the nose down. */
    static @NotNull VehicleProfile aircraft() {
        return aircraft(wing(), TerrainResponse.NONE);
    }

    /** The same aeroplane with the stick inverted, which is the flight-sim convention. */
    static @NotNull VehicleProfile invertedAircraft() {
        return aircraft(wing(true), TerrainResponse.NONE);
    }

    /**
     * The aeroplane with a nose that <em>settles</em> rather than snapping, at exactly a half.
     *
     * <p>The one fixture here that does not snap, and it exists for one question: with a snapping angle
     * blend a stalled step's published pitch is the nose drop and nothing else, so the elevator's own
     * contribution is erased and the stall authority becomes invisible. A blend of a half leaves both
     * terms in the answer and keeps the arithmetic exact in binary.
     *
     * <p>The slope and acceleration pitches are zero and the kind does not honour them anyway, so the
     * only thing the response contributes is its blend.
     */
    static @NotNull VehicleProfile settlingNoseAircraft() {
        return aircraft(wing(), new TerrainResponse(0F, 0F, 0F, 0F, 1, 0.5F));
    }

    /**
     * The aeroplane with its stick response and its terrain response chosen.
     *
     * <p>One builder, so every fixture here flies the same airframe and a test that differs does so in
     * exactly the term it names.
     *
     * @param flight  the stick response
     * @param terrain the terrain response, which an aircraft reaches only for its angle blend
     */
    static @NotNull VehicleProfile aircraft(
            @NotNull FlightResponse flight,
            @NotNull TerrainResponse terrain
    ) {
        return VehicleProfile.builder(FLYING_BOUNDS)
                .forwardSpeed(TOP_SPEED)
                .acceleration(ACCELERATION)
                .braking(BRAKING)
                .friction(UNREACHABLE_FRICTION)
                .turnRate(GROUND_TURN_RATE)
                .controls(ControlScheme.FLIGHT)
                .kind(VehicleKind.FLYER)
                .terrain(terrain)
                .motor(throttleLever())
                .flight(flight)
                .build();
    }

    /** {@link VehicleFixtures#settings()} against the bounds that admit an aeroplane. */
    static @NotNull VehicleSettings settings() {
        return new VehicleSettings(FLYING_BOUNDS, 1L, 6F, 2F, 0.05F, VehicleFixtures.seatSettings());
    }
}
