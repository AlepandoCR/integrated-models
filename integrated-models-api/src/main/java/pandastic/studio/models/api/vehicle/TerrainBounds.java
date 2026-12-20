package pandastic.studio.models.api.vehicle;

/**
 * The ranges a {@link TerrainResponse} is accepted within.
 *
 * <h2>Whose statement this is</h2>
 * The operator's, exactly like {@link VehicleBounds}. A response is a claim about <em>one vehicle</em> —
 * this tank is heavy and leans slowly — and belongs to the plugin that ships the vehicle. These bounds
 * are a claim about <em>the server</em>: how far any vehicle on it may lean before it looks broken, and
 * how long a climb may take before it reads as lag. A plugin cannot know the second, so it does not get
 * to decide it.
 *
 * @param maxBankDegrees             the furthest any vehicle may roll into a turn
 * @param maxSlopePitchDegrees       the furthest any vehicle may pitch to follow terrain
 * @param maxAccelerationPitchDegrees the furthest any vehicle may pitch under its own acceleration
 * @param maxStepHeightBlocks        the highest step any vehicle may climb, in blocks
 * @param maxStepDurationTicks       the longest a climb may be spread over, in ticks
 * @param minAngleBlendPerTick       the slowest any vehicle may approach a new angle
 * @param maxLaunchEfficiency        the most of its own speed any vehicle may redirect upward when a
 *                                   surface it was climbing runs out, in {@code [0, 1]}. {@code 0}
 *                                   forbids jumping on this server and {@code 1} permits the physical
 *                                   maximum of the term, which cannot add energy
 */
public record TerrainBounds(
        float maxBankDegrees,
        float maxSlopePitchDegrees,
        float maxAccelerationPitchDegrees,
        float maxStepHeightBlocks,
        int maxStepDurationTicks,
        float minAngleBlendPerTick,
        float maxLaunchEfficiency
) {

    /**
     * The ranges in the shape this record had before 2.1.0: the same six arguments, in the same order.
     *
     * <p>The seventh is supplied as <strong>{@code 0F}</strong>, and that asymmetry with
     * {@link TerrainResponse}'s own compatibility forms is the point: a configuration that has not been
     * taught about launches has not permitted one. It is {@code maxDriftTurnMultiplier}'s own argument,
     * and it is what keeps {@link VehicleBounds#NO_TERRAIN} admitting exactly
     * {@link TerrainResponse#NONE} through this form — a ceiling of zero accepts only an efficiency of
     * zero, which is the only one those compatibility forms produce.
     *
     * @param maxBankDegrees              see {@link #maxBankDegrees()}
     * @param maxSlopePitchDegrees        see {@link #maxSlopePitchDegrees()}
     * @param maxAccelerationPitchDegrees see {@link #maxAccelerationPitchDegrees()}
     * @param maxStepHeightBlocks         see {@link #maxStepHeightBlocks()}
     * @param maxStepDurationTicks        see {@link #maxStepDurationTicks()}
     * @param minAngleBlendPerTick        see {@link #minAngleBlendPerTick()}
     */
    public TerrainBounds(
            float maxBankDegrees,
            float maxSlopePitchDegrees,
            float maxAccelerationPitchDegrees,
            float maxStepHeightBlocks,
            int maxStepDurationTicks,
            float minAngleBlendPerTick
    ) {
        this(maxBankDegrees, maxSlopePitchDegrees, maxAccelerationPitchDegrees, maxStepHeightBlocks,
                maxStepDurationTicks, minAngleBlendPerTick, 0F);
    }

    public TerrainBounds {
        requirePositive(maxBankDegrees, "maxBankDegrees");
        requirePositive(maxSlopePitchDegrees, "maxSlopePitchDegrees");
        requirePositive(maxAccelerationPitchDegrees, "maxAccelerationPitchDegrees");
        requirePositive(maxStepHeightBlocks, "maxStepHeightBlocks");

        if (maxStepDurationTicks < 1) {
            throw new IllegalArgumentException(
                    "maxStepDurationTicks must be at least 1, but was " + maxStepDurationTicks);
        }
        if (!Float.isFinite(minAngleBlendPerTick)
                || minAngleBlendPerTick <= 0F || minAngleBlendPerTick > 1F) {
            throw new IllegalArgumentException(
                    "minAngleBlendPerTick must be in (0, 1] but was " + minAngleBlendPerTick);
        }
        // The one ceiling here with an upper bound of its own, because the api already refuses an
        // efficiency above one: a ceiling above it would be a permission no profile could ever use, which
        // is the shape minTurnAuthorityAtTopSpeed's own bound exists to refuse.
        if (!Float.isFinite(maxLaunchEfficiency)
                || maxLaunchEfficiency < 0F || maxLaunchEfficiency > 1F) {
            throw new IllegalArgumentException(
                    "maxLaunchEfficiency must be in [0, 1] but was " + maxLaunchEfficiency
                            + "; one is the physical maximum of the term a response may carry, so a"
                            + " ceiling above it could not be reached by any profile");
        }
    }

    private static void requirePositive(float value, String name) {
        if (!Float.isFinite(value) || value < 0F) {
            throw new IllegalArgumentException(
                    name + " must be finite and not negative, but was " + value);
        }
    }
}
