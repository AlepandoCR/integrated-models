package pandastic.studio.models.api.vehicle;

/**
 * The ranges a {@link FlightResponse} is accepted within: four ceilings, and nothing else.
 *
 * <h2>Whose statement this is</h2>
 * The operator's, exactly like {@link TerrainBounds} and {@link MotorBounds}. How briskly a particular
 * airframe rolls is a claim about <em>one vehicle</em> and belongs to the plugin that ships it; how far
 * anything on this server may rotate between two pose emissions, and how far one step may displace a
 * model, are claims about <em>the server</em>.
 *
 * <h2>Why four, when a flight response has eleven terms</h2>
 * Because only four of them can cost the server anything, and the other seven are bounded by arithmetic
 * that is already there:
 *
 * <ul>
 *   <li>{@link FlightResponse#yawFollowsBankDegreesPerTick()} <em>is</em> bounded, and deliberately not
 *       from here: it is a yaw rate, so its ceiling is {@link VehicleBounds#maxTurnRateDegreesPerTick()},
 *       a key the operator already has that already means exactly that. A fifth component here would be
 *       the same sentence in a second place, able to disagree with the first.</li>
 *   <li>The two blends and the stick convention are <em>shapes</em> rather than magnitudes — the drift's
 *       own proof, restated. A blend decides how long an angle takes to arrive and cannot make one
 *       larger; {@link FlightResponse#pitchStickInverted()} decides which way a key points and cannot
 *       make anything larger at all.</li>
 *   <li>{@link FlightResponse#stallPitchAuthority()} can only ever <strong>lower</strong> the elevator
 *       rate, so {@link #maxPitchRateDegreesPerTick()} already bounds the fastest the nose will ever
 *       move. That is the proof {@link VehicleProfile#turnAuthorityAtTopSpeed()} carries, and the reason
 *       it needs no ceiling of its own either.</li>
 *   <li>{@link FlightResponse#stallSpeedBlocksPerTick()} and
 *       {@link FlightResponse#stallNoseDropPitchDegrees()} describe <em>when</em> a stall happens and
 *       <em>where</em> the nose ends up. The second is an attitude the model reaches through the same
 *       elevator the first ceiling bounds, and neither displaces anything.</li>
 * </ul>
 *
 * <h2>The sink is the one term with a product, and the product is in the file rather than here</h2>
 * {@link FlightResponse#stallSinkBlocksPerTick()} is the only flight term that adds to a step's
 * displacement on top of the envelope the profile's own speeds describe, so it is the only one an
 * operator's local-step threshold has to be about: {@code ConfigMapper} checks
 * {@code maxSpeed × maxBoost × heat.maxSpeedMultiplier + flight.maxStallSinkBlocksPerTick} against
 * {@code maxLocalStepBlocks}, because the two keys live in the same file and a sum that exceeds it is a
 * scheduled teleport on every step of a recovery — the path that drops the vertical outright.
 *
 * <h2>All-zero admits exactly {@link FlightResponse#NONE}'s values, which is the identity</h2>
 * {@link VehicleBounds#NO_FLIGHT} is that, and it is what every {@link VehicleBounds} constructor written
 * before this type existed supplies. A configuration that has not been taught about flight has not
 * permitted it, and the complaint the first flying profile gets names the key and the ceiling — the
 * {@code maxLaunchEfficiency} precedent exactly.
 *
 * @param maxPitchRateDegreesPerTick  fastest any aircraft may move its nose, in degrees per tick. The
 *                                    argument {@link VehicleBounds#maxTurnRateDegreesPerTick()} makes,
 *                                    on the other axis: above roughly a quarter turn a tick the model's
 *                                    own interpolation cannot keep up and the visual lags the hitbox
 * @param maxRollRateDegreesPerTick   fastest any aircraft may roll, in degrees per tick. Same argument,
 *                                    and a separate key because a roll is the axis a player notices most
 *                                    and an airframe that rolls four times as fast as it pitches is a
 *                                    perfectly ordinary aerobatic one
 * @param maxSpeedCouplingBlocksPerTickSquared most speed a vertical dive may buy, in blocks per tick
 *                                    squared. It is an acceleration, so what it costs the server is the
 *                                    same thing
 *                                    {@link VehicleBounds#maxAccelerationBlocksPerTickSquared()} costs —
 *                                    and it is a separate key because this one is reached without the
 *                                    rider asking for anything
 * @param maxStallSinkBlocksPerTick   fastest any aircraft may sink in a stall, in blocks per tick. See
 *                                    the class note: the one flight figure with a cross-file product
 */
public record FlightBounds(
        float maxPitchRateDegreesPerTick,
        float maxRollRateDegreesPerTick,
        float maxSpeedCouplingBlocksPerTickSquared,
        float maxStallSinkBlocksPerTick
) {

    public FlightBounds {
        requireCeiling(maxPitchRateDegreesPerTick, "maxPitchRateDegreesPerTick");
        requireCeiling(maxRollRateDegreesPerTick, "maxRollRateDegreesPerTick");
        requireCeiling(maxSpeedCouplingBlocksPerTickSquared,
                "maxSpeedCouplingBlocksPerTickSquared");
        requireCeiling(maxStallSinkBlocksPerTick, "maxStallSinkBlocksPerTick");
    }

    private static void requireCeiling(float value, String name) {
        // Zero is legal on every one of them and together they are NO_FLIGHT, which is a server saying
        // "nothing here flies" — the statement every configuration written before this type existed made.
        // The floor is zero rather than one because these bound rates and displacements rather than
        // multipliers; see MotorBounds for the other half of that distinction.
        if (!Float.isFinite(value) || value < 0F) {
            throw new IllegalArgumentException(
                    name + " must be finite and not negative, but was " + value);
        }
    }
}
