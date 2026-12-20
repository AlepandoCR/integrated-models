package pandastic.studio.models.internal.vehicle;

import org.jetbrains.annotations.NotNull;

/**
 * The last column ahead that a vehicle's own region was actually allowed to read, kept so that a
 * <em>refused</em> reading reports the ground it last saw rather than reporting nothing at all.
 *
 * <h2>The defect this exists for, which produced no log line and read as two unrelated bugs</h2>
 * {@code EntityVehicleHost#probeTerrain} walks the columns ahead of the vehicle and stops at the first
 * one {@link org.bukkit.Bukkit#isOwnedByCurrentRegion(org.bukkit.World, int, int)} or
 * {@link org.bukkit.World#isChunkLoaded(int, int)} refuses. That refusal is <strong>correct</strong> and
 * is not what this class changes: reading a column another region owns is undefined on a regionised
 * server, and reading an unloaded chunk is a chunk <em>load</em> performed inline on a ticking region.
 * What was wrong is the <em>answer</em> the refusal produced. A walk that found nothing reported
 * {@link TerrainSample#isAheadKnown()} false, which makes {@link TerrainSample#rise()} exactly zero,
 * which arms no climb — so a vehicle beside a region boundary silently stopped stepping onto blocks and
 * started riding up them on the platform's own step-up instead, while accelerating and steering
 * perfectly.
 *
 * <p>On Folia the region boundaries follow the players, so the symptom follows them too: three sleds
 * racing climb correctly while their riders are near each other, and the moment one rider leaves, the
 * regions split, the boundary falls near another sled, its look-ahead is refused on the first column, and
 * that sled alone stops climbing. It recovers when the rider comes back. Nothing in the engine is wrong
 * and nothing is logged, which is why this is written down at length.
 *
 * <p>The second manifestation is the one nobody would have guessed. {@code VehicleStepper#isAirborne}
 * reads {@link TerrainSample#isAheadSupported()} as its third term — {@code isClimbing() &&
 * isAheadSupported()} is what stops the servo's own lift being mistaken for flight — so a boundary that
 * moved under a climb <em>in flight</em> cancelled that climb, which is exactly the stall-and-snap defect
 * {@code VehicleClimbAirborneTest} was written for. One cause, two symptoms.
 *
 * <p>What a carried reading answers to each of the four readers of that predicate, and why it is the same
 * answer a measured one gets, is on {@link TerrainSample#isAheadCarried()}.
 *
 * <h2>An unreadable column is not a flat column</h2>
 * The same argument {@code TerrainSolver#climb} already makes one layer up, applied to the sample rather
 * than to the attitude. There, {@code gradeAhead} answers {@code 0F} for four different situations and
 * only one of them is a measurement, so blending toward an absence as though it were a reading threw away
 * most of a ramp — measured, 3.15 blocks of apex against 1.95. Here, "nobody was allowed to look" and
 * "I looked and the ground is level" are the same reported value and lead to opposite correct decisions.
 * So a reading survives the steps on which nobody was allowed to look.
 *
 * <p>What this deliberately does <strong>not</strong> cover is a column that <em>was</em> read and held
 * no surface. That is a measurement — a ledge — and it supersedes the memory outright; see
 * {@link #remember}. The carry answers the question "nobody could see", never "we looked and there was
 * nothing".
 *
 * <h2>Why the memory is per host and not per sample</h2>
 * Because the {@link TerrainSample} is the <em>report</em>, and a report is overwritten by the next one.
 * It is a reusable buffer the host fills per step and the pure solver half reads inside that step; its
 * one piece of history, {@link TerrainSample#isReused()}, is cleared by every {@code set} precisely so
 * that it cannot be left set by accident. Hanging a second, longer-lived history off it would put two
 * lifetimes in one object and make the shorter one responsible for not clearing the longer.
 *
 * <p>The host is also the only thing that knows <em>why</em> the walk found nothing, which is the whole
 * question here: it is the object that asked the two guards. And one host is one vehicle, so a memory
 * living here is region-confined for the same reason the sample and
 * {@link TerrainSampleGate} are — written and read only by the control step, on the thread that owns the
 * root entity. Nothing in it is volatile and nothing needs to be.
 *
 * <h2>What is remembered is a fact about the world; everything vehicle-relative is recomputed</h2>
 * One number is carried: <em>there is a surface at this height in the column the probe was aiming at</em>.
 * That is the fact the region refusal denied us and the one least likely to have changed. The two numbers
 * that are <em>about the vehicle</em> — how far ahead that column is, and how much travel is left before
 * the vehicle's own box touches it — are reduced by the distance the vehicle has covered toward it since,
 * so a carried reading closes on the vehicle exactly as a measured one would.
 *
 * <p>That reduction is load-bearing rather than tidy, and reporting the measured numbers unchanged would
 * have made the whole class useless for the thing it was written for. {@code TerrainSolver}'s
 * {@code arrivesWithinTheClimb} arms a climb only once the clearance is down to the travel the rise takes
 * — at the shipped sled, {@code 0.84 × 4 = 3.36} blocks. A reading taken four columns out carries a
 * clearance of about four blocks, and a stale four would never fall to 3.36 while the memory lived, so
 * the climb would never be armed and the memory would expire having bought nothing.
 *
 * <h2>Three bounds, and not one of them is a latch</h2>
 * <ol>
 *   <li><strong>Spent by being taken.</strong> A reading that described a step <em>up</em> is forgotten
 *       the moment the vehicle's own y has reached the surface it described. One remembered step is one
 *       climb, which is the self-clearing property the airborne branch already has one layer up — it
 *       "clears the grade as it spends it, so one lip is one launch". Without it a vehicle pressed against
 *       a kerb it cannot advance past would re-arm the same remembered step every time the previous climb
 *       completed, and climb on a memory until a distance bound stopped it. A level or downhill reading
 *       has no step to take, so it is not spendable this way and cannot arm a climb either
 *       ({@link TerrainSample#rise()} is zero or negative), which is why the test is on the reading rather
 *       than on the vehicle.</li>
 *   <li><strong>Dropped once the vehicle has covered the run it described.</strong>
 *       {@link TerrainSampleGate}'s own non-configurable override, restated: the probe looked
 *       {@code runBlocks} ahead, so a vehicle that has travelled that far is standing where the reading
 *       said "ahead" was — the reading is not stale, it is about somewhere else. Measured in three
 *       dimensions, like the gate's, and for the same reason the gate gives: a climb moves the vehicle
 *       vertically and almost not at all horizontally, so a horizontal-only budget would let a vehicle
 *       levitate inside it.</li>
 *   <li><strong>Dropped once the heading has aimed the probe at a different column.</strong> The reading
 *       is about the column the probe was pointing at; a turn moves that aim by
 *       {@code 2 · run · sin(Δ/2)}, and a whole column of aim shift is a different column. Without it a
 *       vehicle that spun on the spot beside a boundary would climb a remembered step that is now behind
 *       it — one visible hop, bounded by the first rule, but a hop with nothing to point at.</li>
 * </ol>
 *
 * <p><strong>Every bound is derived and there is no new configuration key.</strong> The run is the
 * probe's own argument, which {@link TerrainSampling#probeRunBlocks} already derives from the speed, the
 * climb duration and the sample interval and which {@link TerrainSampling#maxProbeColumnsAhead()} already
 * caps — so the operator's existing cost ceiling is also the carry's length ceiling. The column width is
 * {@link TerrainSample#PROBE_RUN_BLOCKS}, which is structure. A tunable number here would be a second,
 * independent statement of how far ahead a probe looks, and the two could then disagree.
 *
 * <p>There is deliberately <strong>no age bound</strong>, and that is an argument rather than an
 * omission. The host has no clock and giving it one — or a key — would buy nothing the rules above do not
 * already cover: a vehicle that is not moving is not driving into anything, and the only motion a memory
 * can produce on its own is a climb, which the first rule spends. The case an age bound exists for in
 * {@link TerrainSampling#maxAgeTicks()} — somebody builds a ramp under a parked cart — still forces a
 * fresh <em>probe</em> through the gate; what this class decides is only what to report when that probe
 * is refused.
 *
 * <h2>What proves it is working, because this area's failures are invisible</h2>
 * {@link TerrainSample#isAheadCarried()} is the observable: a step on which the walk was refused and a
 * memory answered reports {@code isAheadKnown()} true, {@code isAheadSupported()} true and
 * {@code isAheadCarried()} true at once, which is a combination no measured reading can produce. Past
 * every bound the report is bit-identical to what it was before this class existed.
 */
public final class TerrainAheadMemory {

    private boolean held;

    /** Where the vehicle was when the reading was taken, in three dimensions. */
    private double atX;

    /** @see #atX */
    private double atY;

    /** @see #atX */
    private double atZ;

    /**
     * The heading the probe was aiming along, as a unit vector in the world's x/z plane.
     *
     * <p>The vector rather than the yaw, and handed in by the caller rather than derived from degrees
     * here. Two things fall out of that. The convention — Minecraft yaw grows clockwise from {@code +Z},
     * so the facing is {@code (-sin, cos)} — stays written down in exactly one place, the probe that
     * already computed it, instead of being restated by a class that would then be able to disagree with
     * it. And the aim-shift test becomes the chord between two unit vectors, which <em>is</em>
     * {@code 2 · sin(Δ/2)}, so there is no trigonometry here at all.
     */
    private double aimX;

    /** @see #aimX */
    private double aimZ;

    /** The surface the remembered column held. Never a NaN while {@link #held}; see {@link #remember}. */
    private double surfaceYAhead;

    /** How far ahead that column was when it was read, in blocks. Always positive while held. */
    private double runBlocks;

    /**
     * How much travel the vehicle had left before its own box touched that column, or
     * {@link TerrainSample#NO_CLEARANCE}.
     *
     * <p>Carried as it was measured and reduced on recall rather than being recomputed, because
     * recomputing it would need the column's own coordinates and a ray/box intersection this class has no
     * other use for. A NaN is carried as a NaN: "no clearance was measured" is a statement a reduction
     * must not turn into a number.
     */
    private double clearanceBlocks;

    /**
     * Records a reading of a column the region was allowed to read.
     *
     * <p>Called on <strong>every</strong> readable step, including one whose column held no surface,
     * because a measurement supersedes a memory in both directions: a surface replaces what was
     * remembered, and an absence deletes it. A ledge must keep reading as a ledge — the launch and the
     * climb cancel both hang off that — so the forgetting is not an afterthought, it is half the contract.
     * Doing it here rather than at the call site is what makes the two cases impossible to split up.
     *
     * @param x               the vehicle's world x at the moment of the reading
     * @param y               its world y, which is what the step-taken rule above is measured against
     * @param z               its world z
     * @param aimX            the x component of the heading the probe aimed along, as a unit vector
     * @param aimZ            its z component
     * @param surfaceYAhead   the top face of the surface in the column the answer came from, or
     *                        {@link TerrainSample#NO_SURFACE} — which forgets rather than records
     * @param runBlocks       how far along the heading that column is, in blocks. A non-positive or
     *                        non-finite run forgets as well: it is the denominator of every bound below,
     *                        and a reading whose own distance is unknown cannot be bounded by it
     * @param clearanceBlocks how far the vehicle may still travel before its box touches that column, or
     *                        {@link TerrainSample#NO_CLEARANCE}
     */
    public void remember(
            double x,
            double y,
            double z,
            double aimX,
            double aimZ,
            double surfaceYAhead,
            double runBlocks,
            double clearanceBlocks
    ) {
        if (Double.isNaN(surfaceYAhead) || !(runBlocks > 0.0D) || !Double.isFinite(runBlocks)) {
            forget();
            return;
        }
        this.held = true;
        this.atX = x;
        this.atY = y;
        this.atZ = z;
        this.aimX = aimX;
        this.aimZ = aimZ;
        this.surfaceYAhead = surfaceYAhead;
        this.runBlocks = runBlocks;
        this.clearanceBlocks = clearanceBlocks;
    }

    /**
     * Drops whatever was remembered.
     *
     * <p>Called by the host on a step whose walk found nothing and whose memory did not answer, so that
     * a reading which has failed one of the three bounds is gone rather than being re-tested — and for a
     * root entity that has been removed, whose next reading will be about a different world.
     */
    public void forget() {
        this.held = false;
        this.atX = 0.0D;
        this.atY = 0.0D;
        this.atZ = 0.0D;
        this.aimX = 0.0D;
        this.aimZ = 0.0D;
        this.surfaceYAhead = TerrainSample.NO_SURFACE;
        this.runBlocks = 0.0D;
        this.clearanceBlocks = TerrainSample.NO_CLEARANCE;
    }

    /** Whether a reading is held at all, whatever the bounds say about using it. */
    public boolean isHeld() {
        return this.held;
    }

    /**
     * Whether the reading held still describes ground ahead of a vehicle in this pose.
     *
     * <p>The three bounds of the class note, in the order their cost rises: the step-taken test is two
     * comparisons, the distance test is three multiplications, the aim test is four. All three have to
     * pass, and failing any of them is the honest fallback — no ahead support, no climb, exactly what
     * this layer reported before the memory existed.
     *
     * @param x    the vehicle's world x on this step
     * @param y    its world y
     * @param z    its world z
     * @param aimX the x component of the heading the probe is aiming along now, as a unit vector
     * @param aimZ its z component
     * @return whether {@link #surfaceYAhead()} may be reported as the column ahead
     */
    public boolean describesGroundAhead(double x, double y, double z, double aimX, double aimZ) {
        if (!this.held) {
            return false;
        }
        if (isStepTaken(y)) {
            return false;
        }
        if (squaredDistanceFrom(x, y, z) >= this.runBlocks * this.runBlocks) {
            return false;
        }
        // The chord between the two aims, scaled to the distance the reading was about. Squared on both
        // sides, because a comparison's answer does not change and a square root per refused step does
        // not have to be paid.
        final double shiftX = (aimX - this.aimX) * this.runBlocks;
        final double shiftZ = (aimZ - this.aimZ) * this.runBlocks;
        final double column = (double) TerrainSample.PROBE_RUN_BLOCKS;
        return shiftX * shiftX + shiftZ * shiftZ < column * column;
    }

    /** The top face of the surface the remembered column held. */
    public double surfaceYAhead() {
        return this.surfaceYAhead;
    }

    /**
     * How far ahead that column is from a vehicle at this position, in blocks.
     *
     * <p>The run as read, less the distance the vehicle has covered <em>toward</em> it — the component of
     * its travel along the heading the reading was taken on, and not the whole distance, because a
     * vehicle that moved sideways is no nearer. The run is the grade's denominator, so this is also what
     * makes a remembered step steepen the model's nose as the vehicle closes on it, exactly as the walk's
     * own answer does.
     *
     * <p>Floored at one column, which is the shortest run a measured reading can ever report, so a
     * carried value stays inside the range the rest of this layer was written against rather than relying
     * on {@code TerrainSolver}'s grade clamp two classes away to catch it.
     *
     * @param x the vehicle's world x on this step
     * @param z its world z
     * @return the run, never below {@link TerrainSample#PROBE_RUN_BLOCKS}
     */
    public double runBlocksFrom(double x, double z) {
        return Math.max((double) TerrainSample.PROBE_RUN_BLOCKS,
                this.runBlocks - approachedBlocks(x, z));
    }

    /**
     * How much travel the vehicle has left before its own box touches that column, in blocks.
     *
     * <p>The clearance as read, less the same approach. Zero means "already touching", which is the
     * answer that gets a wedged vehicle its one-tick rise; a reading that carried no clearance carries
     * none out, because {@link TerrainSample#NO_CLEARANCE} is the statement "this was not measured" and
     * subtracting from it would invent a measurement.
     *
     * @param x the vehicle's world x on this step
     * @param z its world z
     * @return the clearance, never negative, or {@link TerrainSample#NO_CLEARANCE}
     */
    public double clearanceBlocksFrom(double x, double z) {
        if (Double.isNaN(this.clearanceBlocks)) {
            return TerrainSample.NO_CLEARANCE;
        }
        return Math.max(0.0D, this.clearanceBlocks - approachedBlocks(x, z));
    }

    /**
     * Whether the step this reading described has been climbed.
     *
     * <p>Two conditions, and the first is what keeps this from firing on level ground. A reading is only
     * <em>spendable</em> if it described a surface above the vehicle when it was taken; it is then
     * <em>spent</em> once the vehicle's own y has reached that surface, which is precisely where the
     * climb's servo was aiming ({@code TerrainSolver} fixes {@code climbTargetY = baseY + rise}). A level
     * or downhill reading is never spendable, which costs nothing: such a reading cannot arm a climb,
     * because {@link TerrainSample#rise()} is zero or negative for it.
     */
    private boolean isStepTaken(double y) {
        return this.surfaceYAhead > this.atY && y >= this.surfaceYAhead;
    }

    /** How far the vehicle is from where the reading was taken, squared, in three dimensions. */
    private double squaredDistanceFrom(double x, double y, double z) {
        final double deltaX = x - this.atX;
        final double deltaY = y - this.atY;
        final double deltaZ = z - this.atZ;
        return deltaX * deltaX + deltaY * deltaY + deltaZ * deltaZ;
    }

    /**
     * How much closer to the remembered column the vehicle has moved, in blocks.
     *
     * <p>The projection of its travel onto the heading the reading was taken on, floored at zero: a
     * vehicle that has backed away from the column has not negatively approached it, and a run or a
     * clearance that <em>grew</em> would be a number no reading ever reported.
     */
    private double approachedBlocks(double x, double z) {
        return Math.max(0.0D, (x - this.atX) * this.aimX + (z - this.atZ) * this.aimZ);
    }

    @Override
    public @NotNull String toString() {
        return this.held
                ? "TerrainAheadMemory[surfaceYAhead=" + this.surfaceYAhead
                        + ", run=" + this.runBlocks + ", clearance=" + this.clearanceBlocks
                        + ", at=" + this.atX + "," + this.atY + "," + this.atZ
                        + ", aim=" + this.aimX + "," + this.aimZ + "]"
                : "TerrainAheadMemory[nothing remembered]";
    }
}
