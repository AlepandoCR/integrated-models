package pandastic.studio.models.api.vehicle;

/**
 * What the rider's left and right keys do.
 *
 * <p>The only genuinely ambiguous half of a control scheme, and the one that cannot be inferred from a
 * vehicle's numbers. A horse, a cart and a mech all accelerate and brake the same way; what tells them
 * apart is whether holding left turns the whole vehicle or slides it sideways. Both are correct for some
 * vehicle, neither can be derived from the other, and a vehicle that guesses wrong is a vehicle the
 * rider fights.
 *
 * <p>Part of a {@link VehicleProfile} rather than of the operator's configuration, because it is a
 * statement about <em>this</em> vehicle rather than about the server. A plugin shipping a hovercraft and
 * a horse needs both at once.
 */
public enum ControlScheme {

    /**
     * Left and right turn the vehicle; it only ever moves along its own facing.
     *
     * <p>What a wheeled or legged vehicle does, and what a rider expects by default because it is what
     * every vanilla mount does.
     */
    TURNING,

    /**
     * Left and right move the vehicle sideways; its facing is left alone.
     *
     * <p>For something that has no front — a hovering platform, a lift — or whose facing is driven by
     * something other than the rider's keys.
     */
    STRAFING,

    /**
     * Forward and back are the elevator and left and right are the aileron: a stick, not a steering wheel.
     *
     * <h2>The axes are {@link #TURNING}'s, unchanged, and that is the decision</h2>
     * {@link VehicleSteering#of} resolves this exactly as it resolves {@link #TURNING} — the throttle axis
     * carries forward and back, the turn axis carries left and right with the yaw sign flip, and the
     * strafe axis is zero. Not one new field and not one new arm of arithmetic; what differs is entirely
     * <em>who reads them</em>. {@code FlightSolver} takes the throttle axis as the pitch stick and the turn
     * axis as the roll stick, where the ground solver takes them as throttle and yaw.
     *
     * <p>That reuse is deliberate rather than lazy. A third pair of axis names would mean
     * {@link VehicleSteering} had to know what kind of vehicle it was resolving for, which is precisely
     * what the record exists not to know — and it would mean {@link VehicleSteering#steeredSide()}, which
     * a consumer's seat listener reads, answered from a different field depending on a scheme.
     *
     * <p>The forward key pitches the nose <strong>down</strong> unless the airframe sets
     * {@link FlightResponse#pitchStickInverted()}. Forward is forward; a player who has just been driving
     * something expects W to be "go that way", and the sim convention is one flag away.
     *
     * <h2>Drift and boost are unreachable under this scheme, by construction</h2>
     * Not switched off and not set to a neutral value: the flight branch of the control step never reads
     * {@link VehicleState#driftSide()} and never reads {@link VehicleProfile#boostMultiplier()}, so the
     * jump key and the sprint key reach no term at all. Both stay readable on the published steering, so
     * a consumer may bind them — an airbrake, a gear lever, a gun — and the engine will not have spent
     * them first. That is the drift's own <em>"enforced by where the value is read"</em> discipline: a
     * future contributor cannot make a boost reachable from a flying step without adding a read somebody
     * has to mean to add.
     *
     * <h2>What the lean denominator does with it, for a profile that does not actually fly</h2>
     * A profile is only flown if its {@link VehicleKind#hasFreeVerticalMotion()} and its
     * {@link FlightResponse} is not {@link FlightResponse#NONE}, so a ground vehicle declaring this scheme
     * takes the ordinary path with the stick on the yaw axis. The terrain layer's bank fraction therefore
     * reads this as the <em>turning</em> case — the axis the scheme actually uses — and
     * {@link VehicleProfile}'s own drivability check asks for a turn rate rather than a strafe speed. Both
     * conditions are written as "not strafing" for that reason, which is identical over the two constants
     * that existed before this one.
     */
    FLIGHT
}
