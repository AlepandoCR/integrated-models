package pandastic.studio.models.internal.vehicle;

/**
 * One reading of what a vehicle is driving over: the surface under it, the surface one block ahead, and
 * whether either could be read at all.
 *
 * <h2>This is the impure half, and it is the whole of the impure half</h2>
 * Filling it reads blocks, which is platform work with a thread rule; everything that <em>decides</em>
 * what the vehicle does about it is {@link TerrainSolver}, which is arithmetic over the five numbers
 * below. The split is the same one {@link VehicleSample} and
 * {@link pandastic.studio.models.api.vehicle.VehicleSolver} already make, and it exists for the same
 * reason: the half that contains every judgement is the half that touches nothing, so it can be driven
 * from a test with a scripted hillside instead of a server with a real one.
 *
 * <h2>Mutable, and that is the point twice over</h2>
 * The argument {@link VehicleSample} makes, and then a second one on top of it. One of these is filled
 * for every vehicle on the server and read inside the step that filled it, so a record would allocate an
 * object per vehicle per tick for nothing. It is a reusable buffer owned by one vehicle and written only
 * on that vehicle's owning region thread; what leaves the step is the immutable {@link TerrainAttitude}
 * the solver produced from it.
 *
 * <p>The second reason is {@link TerrainSampleGate}: a buffer that survives the step is a buffer whose
 * last reading is <em>still there</em> on a step that chose not to take one, which is what lets a vehicle
 * answer the terrain without reading it. A fresh record per step would have made the cheap path — reuse
 * what was read — the expensive one. The one thing that must not be reused is the decision to climb; see
 * {@link #markReused()}.
 *
 * <h2>One column is the grid unit; it is not the whole run</h2>
 * The world is made of blocks, so the shortest question worth asking is whether the <em>next column</em>
 * is higher — a probe of half a block asks about the column the vehicle is already in. That is what
 * {@link #PROBE_RUN_BLOCKS} is: the width of one column, the shortest run a grade can exist over, and
 * the unit the columns ahead are counted in. It is structure, in the same category as a vector stride.
 *
 * <p>What it is <strong>not</strong> is how far ahead the probe looks. One column was the whole run until
 * 2.0.0 and it was too short by arithmetic: a climb is spread over
 * {@link pandastic.studio.models.api.vehicle.TerrainResponse#stepDurationTicks()} and a reading is taken
 * at most once every {@link TerrainSampling#minIntervalTicks()}, so a vehicle moving at {@code v} blocks
 * a tick covers {@code v · (duration + interval)} blocks between first being able to see a step and
 * having finished rising over it. At the shipped sled that is about two and a half blocks, so a step one
 * column ahead was noticed with no room left to rise and the vehicle drove into the face of it. The run
 * is therefore the caller's — {@code VehicleImpl} derives it from that arithmetic and bounds it by
 * {@link TerrainSampling#maxProbeColumnsAhead()} — and {@link #aheadRunBlocks()} says which column the
 * answer came from, because the grade depends on it.
 *
 * <p>The region rule is unchanged by that and is still per column. A region boundary is a chunk boundary,
 * so the host walks outward only while each column is one this region may legally read and stops at the
 * first one it may not; {@link #isAheadKnown()} is false only when even the nearest column was refused
 * <strong>and the host had no readable reading left to carry</strong>. See
 * {@code EntityVehicleHost#probeTerrain} for the walk and {@link TerrainAheadMemory} for the carry, which
 * exists because "nobody was allowed to look" and "the ground ahead is level" were the same reported
 * value and lead to opposite correct decisions.
 */
public final class TerrainSample {

    /**
     * The width of one column of the world, in blocks.
     *
     * <p><strong>Structure, not a tunable.</strong> See the class note: it is the grid unit the columns
     * ahead are counted in, the shortest run a grade between two adjacent columns can exist over, and the
     * run a one-block rise is a forty-five-degree grade over. It is the probe's <em>minimum</em> run and
     * no longer its only one.
     */
    public static final float PROBE_RUN_BLOCKS = 1F;

    /** No surface was found in the scanned window. Not a coordinate, so no coordinate can collide. */
    public static final double NO_SURFACE = Double.NaN;

    /**
     * No clearance was measured. Not a distance, so no distance can collide.
     *
     * <p>What a host that cannot say how far the obstacle is answers, and what the four-argument
     * {@link #set} leaves behind. A climb armed against it takes its whole configured duration, which is
     * what every climb did before the clearance existed.
     */
    public static final double NO_CLEARANCE = Double.NaN;

    private boolean known;
    private boolean reused;
    private boolean supported;
    private boolean aheadKnown;
    private boolean aheadCarried;
    private boolean baseKnown;
    private double baseY;
    private double surfaceY;
    private double surfaceYAhead;
    private double aheadRunBlocks = PROBE_RUN_BLOCKS;
    private double aheadClearanceBlocks = NO_CLEARANCE;

    /**
     * Records a reading of the nearest column, with no measured clearance.
     *
     * <p>The shape this method had before the probe could look past one column, kept because every
     * caller that scripts a hillside rather than reading one wants exactly it: one column ahead, one
     * block of run, and no statement about how far away the obstacle is.
     *
     * @param baseY         the vehicle's own world y at the moment of the reading
     * @param surfaceY      the top face of the surface under the vehicle, or {@link #NO_SURFACE}
     * @param aheadKnown    whether the column one block ahead could legally be read
     * @param surfaceYAhead the top face of the surface in that column, or {@link #NO_SURFACE}
     */
    public void set(double baseY, double surfaceY, boolean aheadKnown, double surfaceYAhead) {
        set(baseY, surfaceY, aheadKnown, surfaceYAhead, PROBE_RUN_BLOCKS, NO_CLEARANCE);
    }

    /**
     * Records a reading. Called from the owning region thread and nowhere else.
     *
     * @param baseY                the vehicle's own world y at the moment of the reading
     * @param surfaceY             the top face of the surface under the vehicle, or {@link #NO_SURFACE}
     * @param aheadKnown           whether any column ahead could legally be read
     * @param surfaceYAhead        the top face of the surface in the column the answer came from, or
     *                             {@link #NO_SURFACE}
     * @param aheadRunBlocks       how far along the heading that column is, in blocks. The grade's
     *                             denominator, so a non-positive or non-finite value is replaced by one
     *                             column rather than producing an infinite grade
     * @param aheadClearanceBlocks how far the vehicle may still travel before its own box touches that
     *                             column, in blocks, or {@link #NO_CLEARANCE}. The one number a climb's
     *                             duration is raced against; never negative
     */
    public void set(
            double baseY,
            double surfaceY,
            boolean aheadKnown,
            double surfaceYAhead,
            double aheadRunBlocks,
            double aheadClearanceBlocks
    ) {
        set(baseY, surfaceY, aheadKnown, surfaceYAhead, aheadRunBlocks, aheadClearanceBlocks, false);
    }

    /**
     * Records a reading whose column ahead may have come from a memory rather than from this walk.
     *
     * <p>See the six-argument form for the first six, which are unchanged. That form means
     * {@code aheadCarried = false} and says so by passing it: a caller that scripts a hillside is
     * describing a measurement, which is what every test and every host written before
     * {@link TerrainAheadMemory} existed meant.
     *
     * @param baseY                the vehicle's own world y at the moment of the reading
     * @param surfaceY             the top face of the surface under the vehicle, or {@link #NO_SURFACE}
     * @param aheadKnown           whether any column ahead could legally be read, <em>or</em> a carried
     *                             reading answered for one
     * @param surfaceYAhead        the top face of the surface in the column the answer came from
     * @param aheadRunBlocks       how far along the heading that column is, in blocks
     * @param aheadClearanceBlocks how far the vehicle may still travel before its own box touches that
     *                             column, or {@link #NO_CLEARANCE}
     * @param aheadCarried         whether the three numbers above came from {@link TerrainAheadMemory}
     *                             rather than from a column this step was allowed to read. Reported, not
     *                             acted on; see {@link #isAheadCarried()}
     */
    public void set(
            double baseY,
            double surfaceY,
            boolean aheadKnown,
            double surfaceYAhead,
            double aheadRunBlocks,
            double aheadClearanceBlocks,
            boolean aheadCarried
    ) {
        this.known = true;
        // A reading taken now, whatever this buffer held before. Clearing it here rather than at the call
        // site is what makes the flag impossible to leave set by accident.
        this.reused = false;
        this.baseKnown = true;
        this.baseY = baseY;
        this.surfaceY = surfaceY;
        this.supported = !Double.isNaN(surfaceY);
        // A column that was read and held nothing solid is still a column that was read; the distinction
        // the solver needs is "I have no answer" against "the answer is air", because the first must not
        // cancel a climb already in flight and the second must.
        this.aheadKnown = aheadKnown;
        // Folded, not trusted: "carried" is a statement about a column ahead, so it cannot be true of a
        // reading that has none. That keeps the one combination a reader must never see — carried but not
        // known — unrepresentable rather than merely undocumented.
        this.aheadCarried = aheadKnown && aheadCarried;
        this.surfaceYAhead = surfaceYAhead;
        this.aheadRunBlocks = Double.isFinite(aheadRunBlocks) && aheadRunBlocks > 0.0D
                ? aheadRunBlocks
                : PROBE_RUN_BLOCKS;
        this.aheadClearanceBlocks = Double.isNaN(aheadClearanceBlocks)
                ? NO_CLEARANCE
                : Math.max(0.0D, aheadClearanceBlocks);
    }

    /**
     * Records where the vehicle is <em>now</em>, leaving every terrain number alone.
     *
     * <h2>Why this is not part of taking a reading</h2>
     * Because it is not a reading. {@link #baseY()} is the one number here that is about the vehicle
     * rather than about the ground, it costs no block access at all — the control step has already read
     * the root's position for other reasons — and the climb needs it on <strong>every</strong> step,
     * including the steps on which {@link TerrainSampleGate} suppressed the probe. A climb is a servo
     * against the vehicle's real y (see {@link TerrainSolver}), and a servo fed a position from four
     * ticks ago commands the correction twice.
     *
     * <p>So after this call a reused sample describes the ground as of the last reading and the vehicle
     * as of this step, which is exactly the pair the solver needs and is stated on {@link #baseY()}.
     *
     * @param baseY the vehicle's own world y on this step
     */
    public void observe(double baseY) {
        this.baseKnown = true;
        this.baseY = baseY;
    }

    /**
     * Records that nothing could be read.
     *
     * <p>What a host with no world answers, and what the real host answers for a root entity that has
     * gone. Distinct from "read, and there is nothing under me": a vehicle over a chasm has a sample and
     * no support, and the two lead to different decisions.
     */
    public void unavailable() {
        this.known = false;
        this.reused = false;
        this.supported = false;
        this.aheadKnown = false;
        this.aheadCarried = false;
        this.baseKnown = false;
        this.baseY = 0.0D;
        this.surfaceY = NO_SURFACE;
        this.surfaceYAhead = NO_SURFACE;
        this.aheadRunBlocks = PROBE_RUN_BLOCKS;
        this.aheadClearanceBlocks = NO_CLEARANCE;
    }

    /**
     * Records that this step took no reading and is using the previous one.
     *
     * <p>What {@link TerrainSampleGate} suppressing a probe looks like from here: every number is left
     * exactly as the last reading set it, and the only thing that changes is that the sample now says it
     * is second-hand.
     *
     * <h2>Why that distinction has to exist, and what happens without it</h2>
     * Because one of the two decisions taken from a sample is <em>not</em> idempotent. The lean and the
     * pitch are a target the model blends toward, so acting on the same reading twice is acting on the
     * same hillside twice and is harmless. Arming a climb is not: it adds a rise to the vehicle's own
     * position, and a rise applied against a reading that is already in the past is a block of height the
     * vehicle got for free.
     *
     * <p>Concretely, and this was the bug the first draft of the deadband had. A parked vehicle facing a
     * one-block step arms a climb, rises over its duration, and finishes. Nothing about the reading has
     * changed, because it was taken before any of that happened — so the next step arms the same climb
     * again, and the step after that, and the vehicle ascends for ever, one block at a time, with every
     * individual decision correct. The deadband is what makes a reading survive long enough for that to
     * happen; the reuse flag is what stops it, by making an armed climb require a reading taken this step.
     * See {@link TerrainSolver} for the gate itself.
     */
    public void markReused() {
        // Deliberately not conditional on known: a sample that never held a reading and is now "reused"
        // is still an unknown sample, which is exactly what it should look like to the solver.
        this.reused = true;
    }

    /** Whether this sample holds a reading at all. */
    public boolean isKnown() {
        return this.known;
    }

    /**
     * Whether this sample's numbers were read on an earlier step rather than this one.
     *
     * <p>The one thing a terrain decision may not treat as equivalent to a fresh reading; see
     * {@link #markReused()} for which decision and why.
     */
    public boolean isReused() {
        return this.reused;
    }

    /** Whether a surface was found under the vehicle, within the scanned window. */
    public boolean isSupported() {
        return this.supported;
    }

    /**
     * Whether this sample has an answer about the column ahead at all.
     *
     * <p>True when at least the nearest column could legally be read on this step, <em>and</em> when it
     * could not but {@link TerrainAheadMemory} still held a reading that describes ground ahead. The two
     * are told apart by {@link #isAheadCarried()} and by nothing else, deliberately.
     */
    public boolean isAheadKnown() {
        return this.aheadKnown;
    }

    /**
     * Whether the column ahead is a memory rather than a column this step was allowed to read.
     *
     * <h2>It is reported and nothing in the engine branches on it, which is a decision</h2>
     * All <strong>four</strong> readers of {@link #isAheadSupported()} were asked what a carried reading
     * should answer there, and every one of them wants the answer a measured reading gets:
     *
     * <ul>
     *   <li>{@code TerrainSolver.climb}'s arming gate takes a climb from it, which is the whole point — a
     *       remembered block is still a block, and the alternative is the reported defect: a vehicle
     *       beside a region boundary that accelerates and steers perfectly and silently stops stepping
     *       up. It cannot arm twice from one memory, and that is bounded where the memory is rather than
     *       by a condition here: {@link TerrainAheadMemory} spends a remembered step the moment the
     *       vehicle's own y reaches the surface it described.</li>
     *   <li>{@code VehicleStepper.isAirborne} reads it as the third term of
     *       {@code isClimbing() && isAheadSupported()}, which is what stops the climb servo's own lift
     *       being mistaken for flight. A carried reading must count there too, and that is the stronger
     *       reading of {@code TerrainSolver}'s own rule that <em>an unknown column arms nothing and
     *       cancels nothing</em>: before the carry, a boundary moving under a climb in flight cancelled
     *       it, which is the stall-and-snap the predicate's third term was added to delete.</li>
     *   <li>{@code TerrainSolver.gradeAhead}, and through it the model's slope pitch, noses the vehicle
     *       along the remembered hillside instead of blending level while nobody can see the ground. It
     *       is a target the model approaches rather than a displacement it receives, so acting on the
     *       same belief twice is approaching the same target twice.</li>
     *   <li>{@code TerrainSolver.climb}'s launch-grade blend, which <em>holds</em> the carried grade when
     *       this is false. A carried reading sends it down the blending branch instead — toward the grade
     *       its own last measurement implies, which is the value the hold was holding, so the lip
     *       behaviour the grade hold exists for is untouched. It has to be: a lip is a column that
     *       <em>was</em> read and held nothing, which deletes the memory outright rather than carrying
     *       it.</li>
     * </ul>
     *
     * <p>So the distinction exists for the reader rather than for the solver: it is in
     * {@link #toString()}, it is what a test asserts a carry by, and it is the question any future
     * decision that cares has to be able to ask rather than re-derive. What it would be <em>for</em> is a
     * decision that must not be taken twice from one reading — the shape {@link #isReused()} already has
     * — and there is none today, because the one such decision, arming a climb, is bounded by
     * {@link TerrainAheadMemory}'s own rule that a remembered step is spent by being taken.
     *
     * @return whether the column ahead came from a memory
     */
    public boolean isAheadCarried() {
        return this.aheadCarried;
    }

    /**
     * Whether a surface was found in the column ahead the answer came from.
     *
     * <p>True for a carried reading as well as a measured one, which is the decision
     * {@link #isAheadCarried()} documents and the two readers of this predicate both asked for.
     */
    public boolean isAheadSupported() {
        return this.aheadKnown && !Double.isNaN(this.surfaceYAhead);
    }

    /**
     * The vehicle's own world y, as of the last {@link #observe} or {@link #set}.
     *
     * <p>Refreshed every step, including a step that reused the terrain numbers; see {@link #observe}.
     * So this is where the vehicle <em>is</em> and not where it was when the ground was read, and the two
     * differ by whatever the root's own physics did in between — which is the entire reason a climb has
     * to be a servo rather than an open-loop increment.
     */
    public double baseY() {
        return this.baseY;
    }

    /** Whether {@link #baseY()} means anything yet. False only before the first observation. */
    public boolean isBaseYKnown() {
        return this.baseKnown;
    }

    /** The top face of the surface under the vehicle, or {@link #NO_SURFACE}. */
    public double surfaceY() {
        return this.surfaceY;
    }

    /** The top face of the surface in the column ahead, or {@link #NO_SURFACE}. */
    public double surfaceYAhead() {
        return this.surfaceYAhead;
    }

    /**
     * How far along the heading the column ahead is, in blocks. Never zero and never negative.
     *
     * <p>The run the {@link #rise()} is a grade over, so a step a column away is a steeper grade than
     * the same step three columns away — which is what makes the model's nose come up gradually as it
     * approaches rather than all at once.
     */
    public double aheadRunBlocks() {
        return this.aheadRunBlocks;
    }

    /**
     * How far the vehicle may still travel before its own box touches that column, or
     * {@link #NO_CLEARANCE}.
     *
     * <p>Measured along the heading, with the root's own half-width already taken off, so zero means
     * "already touching". Read by exactly one decision — how many ticks a climb may be spread over, which
     * is at most the number of ticks of travel this leaves; see {@link TerrainSolver}.
     */
    public double aheadClearanceBlocks() {
        return this.aheadClearanceBlocks;
    }

    /**
     * How much higher the column ahead is than the one under the vehicle, in blocks.
     *
     * <p>Zero when either column is unknown or holds no surface, which is the answer that makes the
     * solver do nothing rather than the answer that makes it do something arbitrary.
     *
     * @return the rise, positive uphill and negative downhill
     */
    public double rise() {
        if (!this.supported || !isAheadSupported()) {
            return 0.0D;
        }
        return this.surfaceYAhead - this.surfaceY;
    }

    @Override
    public String toString() {
        return "TerrainSample[known=" + this.known + ", reused=" + this.reused
                + ", baseY=" + this.baseY
                + ", surfaceY=" + this.surfaceY + ", aheadKnown=" + this.aheadKnown
                + ", aheadCarried=" + this.aheadCarried
                + ", surfaceYAhead=" + this.surfaceYAhead
                + ", aheadRun=" + this.aheadRunBlocks
                + ", aheadClearance=" + this.aheadClearanceBlocks + "]";
    }
}
