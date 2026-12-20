package pandastic.studio.models.api.vehicle;

/**
 * Where a vehicle's heat delta comes from on any given step.
 *
 * <h2>This is the only axis, and nothing downstream differs</h2>
 * Both transmissions produce the same {@link VehicleState#heat()} on the same state, which reaches the
 * same two multipliers on the same two lines of {@link VehicleSolver}. So a HUD, a sound and a consumer
 * reading the gauge cannot tell them apart and do not have to: the choice is about <em>who decides how
 * hot the furnace is</em>, not about what being hot does.
 *
 * <p>Which is why it is an enum on {@link MotorResponse} rather than two response types or a second
 * solver. A vehicle has one furnace, and the question "is it stoked by driving or by a fireman" has
 * exactly two answers today with no third in sight.
 */
public enum MotorTransmission {

    /**
     * The engine derives the delta from the driving actions, out of values it already has.
     *
     * <p>Throttle and drift heat it, braking and coasting cool it, and a boost injects an impulse. There
     * is no lever for anybody to operate: {@code Vehicle.stokeMotor(float)} is a documented no-op on such
     * a vehicle, and {@link MotorResponse#manualHeatBlendPerTick()} is carried but not read.
     *
     * <p>What a racing vehicle wants, because the reward structure is the point — sustaining the throttle
     * through a corner is what earns the speed.
     */
    AUTOMATIC,

    /**
     * The engine derives nothing and blends toward a fraction something else commanded.
     *
     * <p>The four driving-action rates are carried but not read; the delta is
     * {@link MotorResponse#manualHeatBlendPerTick()} of the way toward the last value passed to
     * {@code Vehicle.stokeMotor(float)}. A locomotive with a fireman shovelling coal is the shape: the
     * consumer holds its own boiler figure, decays it by its own law — which may read the world, where
     * the solver never can — and pushes it once per step.
     *
     * <p>The engine deliberately keeps the blend rate and the one step of lag, so that a manual
     * transmission cannot become a second integrator with a stability question of its own.
     */
    MANUAL
}
