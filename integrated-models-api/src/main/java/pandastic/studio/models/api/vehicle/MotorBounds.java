package pandastic.studio.models.api.vehicle;

/**
 * The ranges a {@link MotorResponse} is accepted within: two ratio ceilings, and nothing else.
 *
 * <h2>Whose statement this is</h2>
 * The operator's, exactly like {@link TerrainBounds} and {@link VehicleBounds}. How hot a furnace gets
 * and how quickly is a claim about <em>one vehicle</em> and belongs to the plugin that ships it; how much
 * a full furnace may be allowed to multiply is a claim about <em>the server</em>, because what it
 * multiplies is the distance one tick covers and the acceleration one tick applies.
 *
 * <h2>Why only two, when a motor has eleven terms</h2>
 * Because only two of them can cost the server anything, and the other nine are bounded by arithmetic
 * that is already there. The heat itself is clamped into {@code [0, 1]} by {@link VehicleState}, so no
 * rate, however absurd, can teleport a vehicle, produce a NaN or cost one extra packet — an absurd rate
 * only means the gauge saturates in a tick, which is a legal if silly thing for a file to say. A boost
 * impulse is clamped by the same unit range, so every value above one is identical to one. A boost
 * duration and a cooldown are a balance statement about one vehicle, exactly as
 * {@link VehicleProfile#driftMinSpeedBlocksPerTick()} is. So the ceilings that exist are the two that
 * multiply a figure the server is already strict about, and there are deliberately no others.
 *
 * <p>Note the asymmetry between the two, which is the reason they are separate keys rather than one. A
 * speed multiplier is the fastest single step this server will ever see, so it is checked as a
 * <em>product</em> with the top speed and the boost against both of the engine's teleport thresholds, and
 * its useful ceiling is therefore small. A torque multiplier changes only how quickly a vehicle reaches a
 * speed the rails already bound, so it costs nothing and can be generous.
 *
 * @param maxSpeedMultiplier  the most a vehicle's top speed may be multiplied by a full furnace. At
 *                            {@code 1}, the neutral multiplier, heat buys no speed at all — which is the
 *                            floor rather than a disabled feature, by the same argument
 *                            {@link VehicleBounds#maxBoostMultiplier()} makes
 * @param maxTorqueMultiplier the most a vehicle's acceleration may be multiplied by a full furnace. Same
 *                            floor, same reason
 */
public record MotorBounds(
        float maxSpeedMultiplier,
        float maxTorqueMultiplier
) {

    public MotorBounds {
        requireMultiplierCeiling(maxSpeedMultiplier, "maxSpeedMultiplier");
        requireMultiplierCeiling(maxTorqueMultiplier, "maxTorqueMultiplier");
    }

    private static void requireMultiplierCeiling(float value, String name) {
        // One, not zero: these bound multipliers, so the identity is the floor. A ceiling below it would
        // refuse every response including MotorResponse.NONE, which declares no motor at all.
        if (!Float.isFinite(value) || value < 1F) {
            throw new IllegalArgumentException(name + " must be finite and at least 1, the neutral"
                    + " multiplier, but was " + value);
        }
    }
}
