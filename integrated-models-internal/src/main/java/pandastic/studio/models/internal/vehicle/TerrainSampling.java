package pandastic.studio.models.internal.vehicle;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

/**
 * How often a vehicle is allowed to read the blocks under it, as one immutable value.
 *
 * <h2>Why this exists, and why it is not an optimisation</h2>
 * A terrain reading is the only thing in this plugin that reads <strong>blocks</strong>, and a block read
 * cannot be moved off the thread that owns the chunk — not on a regionised server, not ever. So the one
 * cost that cannot be pushed off the tick is the one this record bounds. Every other per-step cost of a
 * vehicle is a position write or arithmetic; this one is a walk down a column of the world, five reads of
 * it at the shipped reach, per vehicle, per control step. At one step a tick that is a hundred block
 * reads a second per vehicle, and the figure that worried the owner is that times the vehicle count.
 *
 * <p>The answer is not asynchrony, because none is available. It is <em>rarity</em>: the terrain under a
 * vehicle does not change while the vehicle has not moved, so a reading taken once is good for as long as
 * neither the vehicle nor the world has moved under it. These five values are where an operator says how
 * long that is.
 *
 * <h2>The four mechanisms, and the one that is already free</h2>
 * <ol>
 *   <li><strong>A movement deadband.</strong> A vehicle that has not moved far enough to be over
 *       different blocks re-reads nothing. This is what makes a parked vehicle — the common state of
 *       every vehicle on a server most of the time — cost nothing at all.</li>
 *   <li><strong>A minimum interval</strong>, which decouples the sample rate from the control rate. The
 *       control loop decides where the vehicle is every tick because a rider's input changes that often;
 *       the ground does not.</li>
 *   <li><strong>A maximum age</strong>, which is the other half of the deadband and the reason it is
 *       safe: a player can build a ramp under a parked vehicle, and nothing about the vehicle's own
 *       motion would ever notice. So a reading expires.</li>
 *   <li><strong>A viewer gate.</strong> The terrain reaction is a lean, a pitch and a step-up on a model;
 *       for a vehicle no viewer holds, the right number of block reads is zero. See
 *       {@link #onlyWhenSeen()} for what that costs, because it does cost something.</li>
 * </ol>
 *
 * <p>There is deliberately <strong>no interpolation mechanism</strong> beside these, and that is not an
 * omission. {@link pandastic.studio.models.api.vehicle.TerrainResponse#angleBlendPerTick()} already moves
 * every angle a fraction of the remaining difference each tick, measured in real elapsed ticks — so
 * between two readings the model keeps travelling toward the target the older one implies, smoothly, at
 * the rate the profile asked for. The blend's own time constant is several ticks at every shipped
 * default, which is longer than the interval below: the step in the <em>target</em> a new reading
 * introduces is already smoothed by the mechanism that was there before this record existed. A second
 * interpolator would be two filters in series and a model that answers the ground late twice.
 *
 * <h2>Not to be confused with its namesakes</h2>
 * This is a consumer-side value, like {@link SeatSettings}: it is carried inside {@link VehicleSettings}
 * so that <em>one</em> snapshot read per control step covers the loop, the seats and the sampling alike.
 * The keys, comments and defaults behind it are the {@code terrain.sample*} group of
 * {@link pandastic.studio.models.internal.config.VehicleSettings}.
 *
 * @param moveDeadbandBlocks  how far the vehicle must have moved since the last reading before another
 *                            is worth taking, in blocks, measured in three dimensions. Zero means every
 *                            step may read. The vertical component is part of the distance on purpose: a
 *                            climb moves the vehicle vertically and almost not at all horizontally, and
 *                            it is exactly the step on which the ground underneath has changed
 * @param turnDeadbandDegrees how far the vehicle must have turned since the last reading before another
 *                            is worth taking. Its own term rather than part of the distance because the
 *                            <em>column ahead</em> is chosen by the heading — a vehicle turning on the
 *                            spot has not moved an inch and is looking somewhere else
 * @param minIntervalTicks    fewest ticks between two readings, whatever the vehicle has done in between.
 *                            Zero imposes no minimum. This is the term that bounds a vehicle at full
 *                            speed, where the deadband is crossed every step and suppresses nothing
 * @param maxAgeTicks         after how many ticks a reading is taken again regardless of the deadband,
 *                            because the world may have changed rather than the vehicle. Must not be
 *                            below {@link #minIntervalTicks()}, or it would force a reading at every
 *                            interval and the deadband would suppress nothing
 * @param maxProbeColumnsAhead most columns ahead of itself one reading may walk, and the only cost bound
 *                            here that is about a <em>single</em> reading rather than about how often one
 *                            is taken. The run a probe needs is arithmetic — a vehicle at {@code v}
 *                            blocks a tick covers {@code v · (stepDuration + minInterval)} blocks between
 *                            first being able to see a step and having finished rising over it — and at
 *                            the speeds this server permits that is more than one column, which is why a
 *                            vehicle used to drive into the face of a step it was already climbing. This
 *                            is where the operator says how much of that arithmetic they will pay for.
 *                            One column is the old behaviour and the cheapest; each column past the
 *                            nearest costs at most {@code ceil(stepHeight)} block reads, because only the
 *                            nearest is scanned downward
 * @param onlyWhenSeen        whether a vehicle no viewer holds <em>and nobody is riding</em> reads any
 *                            blocks at all. What it buys is everything: a server's unseen vehicles are
 *                            most of its vehicles, and their right cost is zero. What it costs is that an
 *                            unseen vehicle does not <em>climb</em> — the terrain reaction carries the
 *                            step-up as well as the lean — so an unobserved vehicle driving at a kerb
 *                            stops at it. That repairs itself on observation: the first step on which any
 *                            viewer holds the model takes a reading and arms the climb, so what a player
 *                            arriving finds is a vehicle that drives on, not one that is stuck.
 *                            <p>A <strong>ridden</strong> vehicle is never gated by this, whatever the
 *                            viewer bookkeeping says: a rider sits on the model and is a viewer by
 *                            construction, while "no viewer holds it" is the far end of a per-player
 *                            sampling pipeline with a silent failure mode — and when that pipeline lied
 *                            about a rider, this gate was a sled that drove perfectly and never climbed,
 *                            per player, with nothing logged. The exception is read off the seats in
 *                            {@code VehicleImpl.sampleTerrain}, which is where the argument lives
 */
public record TerrainSampling(
        float moveDeadbandBlocks,
        float turnDeadbandDegrees,
        int minIntervalTicks,
        int maxAgeTicks,
        int maxProbeColumnsAhead,
        boolean onlyWhenSeen
) {

    /**
     * The nearest column and no further, which is the whole run a probe had before it could walk.
     *
     * <p>Structure rather than a default: one column is the grid unit — see
     * {@link TerrainSample#PROBE_RUN_BLOCKS} — so it is the smallest value that describes a probe at all,
     * and it is what the compatibility constructor below selects so that a caller written against the
     * five-component form keeps the reading it was written against.
     */
    public static final int NEAREST_COLUMN_ONLY = 1;

    /**
     * A reading on every control step, which is what every vehicle did before this record existed.
     *
     * <p><strong>The identity value, not a tuning.</strong> All three thresholds are zero, so each
     * comparison in {@link TerrainSampleGate} passes trivially and nothing is ever suppressed; the viewer
     * gate is off, so nothing is skipped for being unseen; and the probe walks one column, which is the
     * shortest walk there is. It is what the compatibility constructors of {@link VehicleSettings} supply
     * and what every test that is not about sampling gets, so a vehicle built against those settings
     * behaves exactly as it did before — a shared constant, so two bundles built that way carry the same
     * sampling by identity.
     */
    public static final @NotNull TerrainSampling EVERY_STEP =
            new TerrainSampling(0F, 0F, 0, 0, false);

    /**
     * Sampling that walks only the nearest column, which is what every probe did before it could walk.
     *
     * <p>Kept for the reason {@link TerrainAttitude}'s four-argument constructor is kept: a caller that
     * scripts the sampling rules rather than mapping them from a file means the behaviour it was written
     * against, and spelling out a column count it has no opinion about would be noise in every one of
     * them.
     *
     * @param moveDeadbandBlocks  see {@link #moveDeadbandBlocks()}
     * @param turnDeadbandDegrees see {@link #turnDeadbandDegrees()}
     * @param minIntervalTicks    see {@link #minIntervalTicks()}
     * @param maxAgeTicks         see {@link #maxAgeTicks()}
     * @param onlyWhenSeen        see {@link #onlyWhenSeen()}
     */
    public TerrainSampling(
            float moveDeadbandBlocks,
            float turnDeadbandDegrees,
            int minIntervalTicks,
            int maxAgeTicks,
            boolean onlyWhenSeen
    ) {
        this(moveDeadbandBlocks, turnDeadbandDegrees, minIntervalTicks, maxAgeTicks,
                NEAREST_COLUMN_ONLY, onlyWhenSeen);
    }

    public TerrainSampling {
        if (!Float.isFinite(moveDeadbandBlocks) || moveDeadbandBlocks < 0F) {
            // Zero is legal and means "read on every step the interval allows"; negative names no
            // distance at all.
            throw new IllegalArgumentException("moveDeadbandBlocks must be finite and not negative but"
                    + " was " + moveDeadbandBlocks);
        }
        if (moveDeadbandBlocks > TerrainSample.PROBE_RUN_BLOCKS) {
            // Structural rather than a matter of taste. The probe looks one column ahead, so a vehicle
            // that has moved a whole column is standing where the reading said "ahead" was — a deadband
            // above that describes a reading that can never be stale enough to replace, and
            // TerrainSampleGate overrides it anyway. A key that cannot take effect is worse than no key.
            throw new IllegalArgumentException("moveDeadbandBlocks must not exceed the probe's own run of "
                    + TerrainSample.PROBE_RUN_BLOCKS + " block(s) but was " + moveDeadbandBlocks
                    + "; past one column the vehicle has driven into the column the reading described");
        }
        if (!Float.isFinite(turnDeadbandDegrees) || turnDeadbandDegrees < 0F) {
            throw new IllegalArgumentException("turnDeadbandDegrees must be finite and not negative but"
                    + " was " + turnDeadbandDegrees);
        }
        if (minIntervalTicks < 0) {
            throw new IllegalArgumentException(
                    "minIntervalTicks must not be negative but was " + minIntervalTicks);
        }
        if (maxAgeTicks < 0) {
            throw new IllegalArgumentException(
                    "maxAgeTicks must not be negative but was " + maxAgeTicks);
        }
        if (maxProbeColumnsAhead < NEAREST_COLUMN_ONLY) {
            // Zero columns is not a cheaper probe, it is a probe that answers nothing: the column ahead
            // is the whole of what a step up or a grade is read from, so a vehicle with none would never
            // lean and never climb while still paying for the column under it.
            throw new IllegalArgumentException("maxProbeColumnsAhead must be at least "
                    + NEAREST_COLUMN_ONLY + " but was " + maxProbeColumnsAhead
                    + "; a probe that looks at no column ahead reads the ground and learns nothing");
        }
        if (maxAgeTicks < minIntervalTicks) {
            // Not a tidiness check: the age override is read before the interval, so an age below the
            // interval fires on the first step past it and the deadband never suppresses anything. The
            // configuration would then describe a saving it does not make.
            throw new IllegalArgumentException("maxAgeTicks (" + maxAgeTicks + ") must not be below"
                    + " minIntervalTicks (" + minIntervalTicks + "), or a reading expires before the"
                    + " interval it was waiting for and the deadband suppresses nothing");
        }
    }

    /**
     * {@link #moveDeadbandBlocks()} squared, in the precision the comparison is made in.
     *
     * <p>Squared because the alternative is a square root per vehicle per step for a comparison whose
     * answer is unchanged by it, and {@code double} because a vehicle's position is.
     *
     * @return the deadband, squared
     */
    @Contract(pure = true)
    public double moveDeadbandSquared() {
        final double blocks = this.moveDeadbandBlocks;
        return blocks * blocks;
    }

    /**
     * {@link #minIntervalTicks()} in nanoseconds, which is the unit the gate compares in.
     *
     * <p>Converted from ticks rather than configured in nanoseconds because an operator thinks in ticks
     * and a monotonic clock does not, and from {@link VehicleStepper#NANOS_PER_TICK} rather than a figure
     * of its own so that the two cannot disagree about how long a tick is.
     *
     * @return the interval, in nanoseconds
     */
    @Contract(pure = true)
    public long minIntervalNanos() {
        return (long) this.minIntervalTicks * VehicleStepper.NANOS_PER_TICK;
    }

    /**
     * {@link #maxAgeTicks()} in nanoseconds. See {@link #minIntervalNanos()}.
     *
     * @return the age ceiling, in nanoseconds
     */
    @Contract(pure = true)
    public long maxAgeNanos() {
        return (long) this.maxAgeTicks * VehicleStepper.NANOS_PER_TICK;
    }

    /**
     * How far ahead a probe has to look for a vehicle at this speed, in blocks.
     *
     * <h2>The arithmetic, which is the whole of the fix for a vehicle hitting the step it was climbing</h2>
     * A step is of no use to a vehicle unless it is seen while there is still room to rise over it. Two
     * delays stand between the ground changing and the vehicle being above it, and both are measured in
     * ticks of travel:
     *
     * <ul>
     *   <li><strong>{@link #minIntervalTicks()}</strong> — the ground is read at most this often, so a
     *       step can come this many ticks closer between the reading that could not see it and the one
     *       that can;</li>
     *   <li><strong>the climb's duration</strong> — the rise is spread over this many ticks, during all of
     *       which the vehicle is still travelling forward.</li>
     * </ul>
     *
     * So the run is one column — the grid unit, because a grade needs one and a parked vehicle needs
     * nothing more — plus the distance covered over the sum of the two. At the shipped sled, 0.42 blocks a
     * tick over four ticks of climb and two of interval, that is about three and a half blocks; at one
     * column it was short by a factor of three, which is why the vehicle met the face of the step with
     * three quarters of its rise still to come.
     *
     * <p>Bounded by {@link #maxProbeColumnsAhead()}, which is the operator's cost ceiling. Clamping it
     * does not reintroduce the defect: {@link TerrainSolver} shortens the climb to the ticks the
     * clearance actually leaves, so a probe that is too short for the speed buys a quicker rise rather
     * than a collision.
     *
     * <p>A vehicle that does not climb gets one column and pays nothing for any of this. The whole of
     * the extra run exists for the climb: a grade is a target the model blends toward, so reading it a
     * reading late costs a lean that arrives late and nothing else, while a step up has to be seen in
     * time or it is not taken at all. So a boat, a flyer, and a ground vehicle whose step height is zero
     * read exactly the column they are about to enter.
     *
     * @param speedBlocksPerTick how fast the vehicle is travelling, signed or not
     * @param climbDurationTicks how many ticks this vehicle's profile spreads a climb over, or zero for
     *                           a vehicle that does not climb at all
     * @return the run, in blocks, never below one column and never above the configured ceiling
     */
    @Contract(pure = true)
    public float probeRunBlocks(float speedBlocksPerTick, int climbDurationTicks) {
        if (climbDurationTicks <= 0) {
            return TerrainSample.PROBE_RUN_BLOCKS;
        }
        final float lagTicks = (float) this.minIntervalTicks + (float) climbDurationTicks;
        final float travelled = Math.abs(speedBlocksPerTick) * lagTicks;
        if (!Float.isFinite(travelled)) {
            // A speed this layer should never see, and a NaN run would make the column count nonsense.
            return TerrainSample.PROBE_RUN_BLOCKS;
        }
        return Math.clamp(TerrainSample.PROBE_RUN_BLOCKS + travelled,
                TerrainSample.PROBE_RUN_BLOCKS,
                (float) this.maxProbeColumnsAhead * TerrainSample.PROBE_RUN_BLOCKS);
    }
}
