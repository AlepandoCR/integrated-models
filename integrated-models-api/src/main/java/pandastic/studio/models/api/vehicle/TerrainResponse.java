package pandastic.studio.models.api.vehicle;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

/**
 * How much a vehicle's model leans, pitches and rises in answer to what it is driving over.
 *
 * <h2>Rotation only, plus one vertical offset</h2>
 * Everything here except {@link #stepHeightBlocks()} is an <strong>angle</strong>, and that is the same
 * invariant the rig layer holds: the renderer parents a bone to its pivot, so a model that is translated
 * detaches from itself. The step is the single exception and it is applied to the vehicle's
 * <em>position</em>, not to a bone — it moves the whole thing up, which is what climbing a block is.
 *
 * <h2>Why the step has a duration and not just a height</h2>
 * This is the part that decides whether climbing a block looks like a vehicle or like a teleport, and it
 * is a protocol fact rather than a preference. A display entity interpolates toward the transform it was
 * last given, over the window it was given. Raising the vehicle a whole block in one tick gives the
 * client one frame to cover that block, so it snaps however smooth the maths behind it was. Spreading
 * the same block over {@link #stepDurationTicks()} ticks hands the client a window it can draw across,
 * and the climb is then as smooth as the viewer's frame rate rather than as the server's tick rate.
 *
 * <p>So a step height with no duration is not "instant and smooth", it is "instant"; the duration is
 * what buys the smoothness, and it costs latency on the climb in exchange. Three to four ticks reads as
 * a suspension taking the step; one tick reads as the vehicle flickering upward.
 *
 * <h2>Every angle is a ceiling, not a constant</h2>
 * {@link #bankDegrees()} is how far the model may roll at a <em>full-rate</em> turn, and the solver
 * scales it by how hard the vehicle is actually turning. A tight turn therefore leans further than a
 * gentle one with nothing extra to configure, which is what makes one number enough. The same reading
 * applies to {@link #slopePitchDegrees()} and {@link #accelerationPitchDegrees()}: each is the angle at
 * the extreme of its own input.
 *
 * <h2>The blend is separate from the angles</h2>
 * {@link #angleBlendPerTick()} is the fraction of the remaining difference the model closes each tick,
 * and it is what stops a vehicle snapping to a new lean the instant the terrain changes. It belongs here
 * rather than being derived from the angles because it is a property of the vehicle's <em>mass</em>, not
 * of how far it leans: a laden truck and a motorbike can bank to the same angle and have no business
 * getting there at the same rate.
 *
 * <h2>The four drift terms are a second set of the same two numbers, plus two transients</h2>
 * A drifting vehicle leans further and commits to the lean faster, so {@link #driftBankDegrees()} and
 * {@link #driftAngleBlendPerTick()} are {@link #bankDegrees()} and {@link #angleBlendPerTick()} again —
 * and they <strong>replace</strong> their twins rather than adding to them. Replacing is what makes an
 * operator able to reason about the figure: 28 degrees is where the model sits in a drift, full stop,
 * where an additive form would be two numbers to add up and a validator that had to bound a sum.
 *
 * <p>The blend being a separate number is what sells the transition, and it is worth saying why rather
 * than sharing one rate. The lean is entered at the drift blend and left at the ordinary one, so a drift
 * <em>snaps in and settles out</em>: that asymmetry is most of what reads as a weight transfer, and it
 * costs nothing beyond the second key because the solver simply selects between two rates it already had.
 *
 * <p>The two transients exist because {@link #angleBlendPerTick()} is first-order and therefore
 * <strong>cannot overshoot</strong>. Without something explicit, entering a drift reads as "the lean got
 * bigger" rather than as an event, and reversing one sweeps smoothly through level and reads as mush. So
 * {@link #driftEntryOvershoot()} aims the lean briefly past its own ceiling and lets it decay back, and
 * {@link #driftFlipTicks()} aims it at level for a few ticks when the drift changes sides, which makes a
 * reversal a visible unload-and-reload instead of a slow crossing. Neither is a second writer: both are
 * terms of the one bank target the one blend is applied to.
 *
 * <p>Which rate the overshoot decays at is the subtle half of it, and the shipped answer is
 * {@link #angleBlendPerTick()} rather than {@link #driftAngleBlendPerTick()}: a target that runs away at
 * the same rate the roll chases it is cancelled by its own approach, so an aim 22% past the ceiling
 * produced half a degree of actual kick. The entry is therefore loaded at the drift rate and unloaded at
 * the ordinary one, which is the same asymmetry the lean itself has. The arithmetic is on the solver's
 * own {@code driftOvershoot}.
 *
 * <h2>The two launch terms are the one thing here that is not an angle</h2>
 * {@link #launchEfficiency()} is a share of the vehicle's own <em>speed</em>, redirected upward on the
 * step the surface it was climbing ends. It is still not a displacement and still not a rise: what it
 * produces is a <strong>velocity</strong>, handed to the root entity, which the platform then integrates
 * with its own gravity, its own drag and its own collision-aware move. So the class heading above stays
 * true — nothing here moves the model off a pivot, and {@code Motion.rise()}'s "never negative" note is
 * untouched, because a launch is not a rise.
 *
 * <p><strong>{@code sinθ}, not {@code tanθ}, and that choice is what makes the term bounded.</strong> The
 * pure physics of a body leaving a ramp is {@code speed · tanθ} — the climb angle alone — which diverges
 * at a wall. Multiplying by {@code cosθ}, which is literally <em>how horizontal the launch was</em>, gives
 * {@code speed · sinθ}: the speed the vehicle already had, <em>redirected</em>, 24% of it at fourteen
 * degrees, 71% at forty-five, and never more. The owner's two conditions — the climb angle and how
 * horizontal the jump was — are therefore one number read two ways and need one input rather than two.
 * And the inequality {@code v₀ ≤ launchEfficiency · speed} with the efficiency at most one is what makes
 * every speed bound this file is already validated against bound the launch too, so a launch owes no
 * absolute ceiling of its own. Refusing an efficiency above one is therefore load-bearing rather than
 * tidiness: above one the term would be adding energy instead of turning it, which is a launch pad and a
 * different feature.
 *
 * <p>{@link #launchGradeBlendPerTick()} is the <em>run-up</em>, and it is its own rate rather than
 * {@link #angleBlendPerTick()} for one reason: sharing the angle rate would couple appearance to motion,
 * so a rigger retuning how the vehicle <em>looks</em> leaning would silently retune how far it
 * <em>jumps</em>. What it buys is that a probe cannot tell a single slab from the first column of a
 * staircase and only history can — without a blend, a bump in the road sends a vehicle flying.
 *
 * @param bankDegrees             how far the model rolls into a full-rate turn, in degrees. {@code 0}
 *                                disables banking
 * @param slopePitchDegrees       how far the model pitches to follow the steepest slope it will take, in
 *                                degrees. Honoured only when {@link VehicleKind#followsSlope()}
 * @param accelerationPitchDegrees how far the model pitches under full acceleration — stern-down for a
 *                                boat, nose-down for a diving submarine. Honoured only when
 *                                {@link VehicleKind#pitchesFromAcceleration()}
 * @param stepHeightBlocks        how high a step the vehicle may climb, in blocks. Honoured only when
 *                                {@link VehicleKind#climbsSteps()}; {@code 0} disables climbing
 * @param stepDurationTicks       how many ticks a climb is spread over. See the note above: this is
 *                                what makes the climb smooth, and {@code 1} means it is not
 * @param angleBlendPerTick       fraction of the remaining angle difference closed each tick, {@code 0}
 *                                exclusive to {@code 1} inclusive. {@code 1} snaps
 * @param driftBankDegrees        how far the model rolls while drifting, in degrees, <em>instead of</em>
 *                                {@link #bankDegrees()}. {@code 0} means a drift leans no further than an
 *                                ordinary turn, which leaves the tighter line with no animation on it
 * @param driftAngleBlendPerTick  fraction of the remaining <em>roll</em> closed each tick while either
 *                                this step or the last was drifting, in {@code (0, 1]}. The pitch is
 *                                untouched by it: a hillside does not get steeper because somebody
 *                                pressed a key
 * @param driftEntryOvershoot     extra share of the drift lean <em>aimed at</em> when a drift starts or
 *                                changes sides, decaying at {@code angleBlendPerTick} — the ordinary
 *                                rate, deliberately slower than the drift blend that is closing on it,
 *                                because a transient that decays as fast as the roll chases it is
 *                                cancelled by its own approach. {@code 0.22} aims at 122% of the ceiling
 *                                and eases back, and the roll <em>reaches</em> rather less than that:
 *                                the achieved peak is always strictly inside the product, since a
 *                                first-order blend cannot pass a target that is already coming back.
 *                                {@code 0} leaves a pure first-order entry
 * @param driftFlipTicks          how long the roll is aimed at <em>level</em> when the drift changes
 *                                sides, in ticks. {@code 0} sweeps straight across, which is what an
 *                                unaided blend does and what reads as mush. The one drift term with no
 *                                operator ceiling, and it needs none: every other one can raise an
 *                                angle, while this one can only aim the roll at level — which is where a
 *                                vehicle that is not drifting sits, so no bank ceiling can be broken by
 *                                any value of it. A silly value costs a drift that does not look like
 *                                one, which is the consumer's own problem and not the server's
 * @param launchEfficiency        share of its own speed this vehicle redirects <em>upward</em> when the
 *                                surface it was climbing runs out, in {@code [0, 1]}. {@code 0} is the
 *                                identity and is every vehicle written before this term existed: no
 *                                launch, no velocity written, nothing to tune. {@code 1} redirects the
 *                                whole of what the ramp's angle permits, which at the steepest grade a
 *                                block grid expresses is 71% of the speed. Honoured only when
 *                                {@link VehicleKind#followsSlope()} — a kind with no surface beneath it
 *                                has none to leave
 * @param launchGradeBlendPerTick fraction of the difference between the grade this vehicle believes it
 *                                is climbing and the grade the ground reports, closed each tick, in
 *                                {@code (0, 1]}. The same range and the same reason as
 *                                {@link #angleBlendPerTick()}: zero would be a grade that is never
 *                                learned. {@code 1} snaps, which makes a single slab taken at speed
 *                                launch as hard as a staircase
 */
public record TerrainResponse(
        float bankDegrees,
        float slopePitchDegrees,
        float accelerationPitchDegrees,
        float stepHeightBlocks,
        int stepDurationTicks,
        float angleBlendPerTick,
        float driftBankDegrees,
        float driftAngleBlendPerTick,
        float driftEntryOvershoot,
        int driftFlipTicks,
        float launchEfficiency,
        float launchGradeBlendPerTick
) {

    /**
     * The steepest grade a launch is computed from, as rise over run.
     *
     * <p><strong>Structure, not a tunable.</strong> A rise of one block over a run of one block is a
     * forty-five-degree grade, which is the steepest thing a block grid can express between two adjacent
     * columns — and it is the same clamp the slope pitch has always taken, one method away in
     * {@code TerrainSolver.gradeAhead}. Anything steeper is the wall that method already refuses to nose
     * up at, so it is not a steeper ramp but a face. It is also what caps {@code sinθ} at
     * {@code 0.7071}, which is the single factor every bound on this term rests on.
     */
    public static final float MAX_GRADE = 1F;

    /**
     * A vehicle that does not react to terrain at all: no lean, no pitch, no climb, no drift, and a blend
     * that snaps because there is nothing to blend.
     *
     * <p>The identity value, and the right default for a profile written before this type existed —
     * which is exactly what {@link VehicleProfile}'s shorter factory supplies, so an existing consumer
     * keeps the behaviour it already had.
     */
    public static final @NotNull TerrainResponse NONE =
            new TerrainResponse(0F, 0F, 0F, 0F, 1, 1F);

    /**
     * A response in the shape this record had before 2.0.0: the same six arguments, in the same order.
     *
     * <p>The drift half is supplied as a <strong>pass-through identity</strong> rather than a sentinel:
     * no drift lean, no entry overshoot, no flip waypoint, and a drift blend equal to the ordinary one.
     * So a response built this way produces exactly the behaviour it did before the drift existed even
     * if something downstream decides it <em>is</em> drifting — every term the drift would select is the
     * term that was already in force. That is deliberately stronger than "drifting is off": it means no
     * caller written against the six-argument form has an untested combination.
     *
     * @param bankDegrees              see {@link #bankDegrees()}
     * @param slopePitchDegrees        see {@link #slopePitchDegrees()}
     * @param accelerationPitchDegrees see {@link #accelerationPitchDegrees()}
     * @param stepHeightBlocks         see {@link #stepHeightBlocks()}
     * @param stepDurationTicks        see {@link #stepDurationTicks()}
     * @param angleBlendPerTick        see {@link #angleBlendPerTick()}
     */
    public TerrainResponse(
            float bankDegrees,
            float slopePitchDegrees,
            float accelerationPitchDegrees,
            float stepHeightBlocks,
            int stepDurationTicks,
            float angleBlendPerTick
    ) {
        this(bankDegrees, slopePitchDegrees, accelerationPitchDegrees, stepHeightBlocks,
                stepDurationTicks, angleBlendPerTick, 0F, angleBlendPerTick, 0F, 0);
    }

    /**
     * A response in the shape this record had before 2.1.0: the same ten arguments, in the same order.
     *
     * <p>The launch half is supplied the way the drift half is by the six-argument form above, and for the
     * same reason. The efficiency is <strong>zero</strong>, which is the identity: a response built this
     * way produces no launch at all, so a consumer written before the term existed keeps exactly the
     * behaviour it had. The grade blend is a <strong>pass-through</strong> of
     * {@link #angleBlendPerTick()} rather than a sentinel, because zero is not a legal rate and a blend is
     * meaningless with the efficiency off — so if the efficiency is later turned up through this form's
     * own arguments by a caller who has not been taught about the second term, what it gets is the
     * vehicle's own settling rate. That is a documented behaviour rather than an accident, and it is the
     * only value here that cannot trip the validator.
     *
     * @param bankDegrees              see {@link #bankDegrees()}
     * @param slopePitchDegrees        see {@link #slopePitchDegrees()}
     * @param accelerationPitchDegrees see {@link #accelerationPitchDegrees()}
     * @param stepHeightBlocks         see {@link #stepHeightBlocks()}
     * @param stepDurationTicks        see {@link #stepDurationTicks()}
     * @param angleBlendPerTick        see {@link #angleBlendPerTick()}
     * @param driftBankDegrees         see {@link #driftBankDegrees()}
     * @param driftAngleBlendPerTick   see {@link #driftAngleBlendPerTick()}
     * @param driftEntryOvershoot      see {@link #driftEntryOvershoot()}
     * @param driftFlipTicks           see {@link #driftFlipTicks()}
     */
    public TerrainResponse(
            float bankDegrees,
            float slopePitchDegrees,
            float accelerationPitchDegrees,
            float stepHeightBlocks,
            int stepDurationTicks,
            float angleBlendPerTick,
            float driftBankDegrees,
            float driftAngleBlendPerTick,
            float driftEntryOvershoot,
            int driftFlipTicks
    ) {
        this(bankDegrees, slopePitchDegrees, accelerationPitchDegrees, stepHeightBlocks,
                stepDurationTicks, angleBlendPerTick, driftBankDegrees, driftAngleBlendPerTick,
                driftEntryOvershoot, driftFlipTicks, 0F, angleBlendPerTick);
    }

    public TerrainResponse {
        requireAngle(bankDegrees, "bankDegrees");
        requireAngle(slopePitchDegrees, "slopePitchDegrees");
        requireAngle(accelerationPitchDegrees, "accelerationPitchDegrees");
        requireAngle(driftBankDegrees, "driftBankDegrees");

        if (!Float.isFinite(stepHeightBlocks) || stepHeightBlocks < 0F) {
            throw new IllegalArgumentException(
                    "stepHeightBlocks must be finite and not negative, but was " + stepHeightBlocks);
        }
        if (stepDurationTicks < 1) {
            throw new IllegalArgumentException(
                    "stepDurationTicks must be at least 1, but was " + stepDurationTicks
                            + "; a step takes at least the tick it is applied in");
        }
        if (!Float.isFinite(angleBlendPerTick) || angleBlendPerTick <= 0F || angleBlendPerTick > 1F) {
            throw new IllegalArgumentException(
                    "angleBlendPerTick must be in (0, 1] but was " + angleBlendPerTick
                            + "; zero would mean the model never reaches the angle it was asked for");
        }
        // The same range as its twin, and for the same reason: this one is the rate in force while a
        // drift is being entered or left, so zero would mean a lean that is asked for and never arrives.
        if (!Float.isFinite(driftAngleBlendPerTick) || driftAngleBlendPerTick <= 0F
                || driftAngleBlendPerTick > 1F) {
            throw new IllegalArgumentException(
                    "driftAngleBlendPerTick must be in (0, 1] but was " + driftAngleBlendPerTick
                            + "; zero would mean the model never reaches the lean it was asked for");
        }
        if (!Float.isFinite(driftEntryOvershoot) || driftEntryOvershoot < 0F) {
            throw new IllegalArgumentException("driftEntryOvershoot must be finite and not negative,"
                    + " but was " + driftEntryOvershoot
                    + "; it is the share ABOVE the drift lean that entering one aims at, so a negative"
                    + " one would aim short of the lean and read as the drift being weaker than a turn");
        }
        if (driftFlipTicks < 0) {
            throw new IllegalArgumentException("driftFlipTicks must not be negative, but was "
                    + driftFlipTicks + "; zero is the legal 'no waypoint' value");
        }
        // One is refused rather than clamped, and that is the term's whole bound. v0 is the efficiency
        // times the speed times sin(theta), so an efficiency at most one keeps the launch at most the
        // speed — which is what makes every product this file is already checked against bound the launch
        // as well. Above one the term adds energy instead of redirecting it, which is a launch pad: a
        // different feature, owing an absolute ceiling of its own.
        if (!Float.isFinite(launchEfficiency) || launchEfficiency < 0F || launchEfficiency > 1F) {
            throw new IllegalArgumentException(
                    "launchEfficiency must be in [0, 1] but was " + launchEfficiency
                            + "; it is the share of its own speed a vehicle redirects upward when a ramp"
                            + " runs out, so above one it would add energy rather than turn it");
        }
        // The same range as the two angle blends, and for the same reason: this one is the rate the
        // vehicle learns the grade it is climbing at, so zero would be a grade that never arrives and
        // therefore a launch that can never fire.
        if (!Float.isFinite(launchGradeBlendPerTick) || launchGradeBlendPerTick <= 0F
                || launchGradeBlendPerTick > 1F) {
            throw new IllegalArgumentException(
                    "launchGradeBlendPerTick must be in (0, 1] but was " + launchGradeBlendPerTick
                            + "; zero would mean the vehicle never learns the grade it is climbing");
        }
    }

    /** A response that only banks into its turns, which is the whole of it for a flyer. */
    @Contract(value = "_, _ -> new", pure = true)
    public static @NotNull TerrainResponse banking(float bankDegrees, float angleBlendPerTick) {
        return new TerrainResponse(bankDegrees, 0F, 0F, 0F, 1, angleBlendPerTick);
    }

    /**
     * Whether any term of this response can move the model.
     *
     * <h2>The drift lean is in here, and leaving it out was the trap</h2>
     * This answer is computed <em>once</em>, when a vehicle is built, and the vehicle layer uses it to
     * decide whether to push a rotation at all — <strong>and whether to read the ground at all</strong> —
     * for the rest of that vehicle's life. So a profile that leans only while drifting —
     * {@link #bankDegrees()} zero, {@link #driftBankDegrees()} set, which is a perfectly reasonable thing
     * to configure — would be judged inert and would push not one float, with nothing anywhere to point
     * at. The other three drift terms are deliberately absent: a blend, an overshoot and a waypoint are
     * all <em>shapes</em> of a lean, and none of them can produce one.
     *
     * <h2>And the launch efficiency is in here for the same reason, paid before it bit</h2>
     * A vehicle whose profile is inert never reads the ground, so a profile that <em>only</em> launches —
     * every angle zero, no step height, the efficiency set, which is the most natural way to ask for a
     * jump ramp and nothing else — would have a permanently zero grade and would never launch, with
     * nothing anywhere to point at. That is the {@code driftBankDegrees} trap exactly, and it is the
     * second time this one predicate has been able to cause it.
     *
     * <p>{@link #launchGradeBlendPerTick()} is deliberately <strong>absent</strong>, which is the same
     * proof the three drift shape terms carry rather than the same omission: a blend is the shape of a
     * launch and cannot produce one. With the efficiency at zero no value of it writes a single float.
     */
    public boolean isInert() {
        return this.bankDegrees == 0F
                && this.driftBankDegrees == 0F
                && this.slopePitchDegrees == 0F
                && this.accelerationPitchDegrees == 0F
                && this.stepHeightBlocks == 0F
                && this.launchEfficiency == 0F;
    }

    /**
     * How fast this vehicle leaves the ground when the surface it was climbing ends, in blocks per tick.
     *
     * <h2>Here rather than in the solver, because it is the sentence the key means</h2>
     * The same argument {@link #bankCeilingDegrees(boolean)} makes. A reader of
     * {@link #launchEfficiency()} should find the whole expression beside the accessor rather than inside
     * a private method of another module, and the operator's own validator reads it from here too — so
     * {@code sin 45°} is a literal nowhere, and the check that bounds a launch cannot compute the product
     * differently from the layer that performs one.
     *
     * <p>Pure arithmetic over two floats: no platform type, no state, no clock. See the class note for
     * why the factor is {@code sinθ} rather than {@code tanθ} and what that buys.
     *
     * <h2>No gate, no minimum speed and no minimum grade, and that is a proof</h2>
     * The result is proportional to both inputs, so a crawling vehicle gets nothing and a flat ledge gets
     * exactly {@code 0F} <em>by arithmetic</em> rather than by a threshold somebody chose. A vehicle at a
     * tenth of a block a tick up the steepest ramp there is launches 0.07 blocks a tick, which is an apex
     * of about four hundredths of a block and invisible. That is the same argument the drift makes for
     * having no speed key of its own.
     *
     * @param speedBlocksPerTick the speed this step decided, signed; its magnitude is what is redirected,
     *                           so a vehicle reversing off a ramp launches as hard as one going forwards
     * @param ascendingGrade     the grade of the surface being left, as rise over run. Clamped at
     *                           {@link #MAX_GRADE}; zero or negative yields exactly {@code 0F}, because a
     *                           level ledge and a downhill one are both "there was nothing to redirect"
     * @return the upward speed to hand the vehicle, never negative and never above
     *         {@code launchEfficiency × |speedBlocksPerTick|}
     */
    @Contract(pure = true)
    public float launchSpeedBlocksPerTick(float speedBlocksPerTick, float ascendingGrade) {
        if (this.launchEfficiency == 0F || ascendingGrade <= 0F || speedBlocksPerTick == 0F) {
            // Each of the three exactly, and each is a different sentence: no vehicle asked for a launch,
            // no ramp to leave, no speed to redirect. Checked rather than left to the arithmetic so that
            // a non-finite speed from a caller driving this directly cannot become a non-finite launch
            // through a zero efficiency.
            return 0F;
        }
        final float grade = Math.min(ascendingGrade, MAX_GRADE);
        final float sinTheta = grade / (float) Math.sqrt(1.0D + (double) grade * (double) grade);
        return this.launchEfficiency * Math.abs(speedBlocksPerTick) * sinTheta;
    }

    /**
     * The roll ceiling in force, which is the drift one while drifting and only if it is set.
     *
     * <p>Here rather than in the solver because it is the sentence {@link #driftBankDegrees()}'s zero
     * means — "lean as it normally would" — and a reader of either accessor should find it beside them
     * rather than inside a private method of another module.
     *
     * @param drifting whether the vehicle is drifting this step
     * @return the ceiling the bank fraction is scaled by, in degrees
     */
    @Contract(pure = true)
    public float bankCeilingDegrees(boolean drifting) {
        return drifting && this.driftBankDegrees > 0F ? this.driftBankDegrees : this.bankDegrees;
    }

    /** Whether this response can climb, which needs both a height and a kind that climbs. */
    public boolean climbs(@NotNull VehicleKind kind) {
        return kind.climbsSteps() && this.stepHeightBlocks > 0F;
    }

    /**
     * Checks every term against the operator's ranges.
     *
     * <p>Throws rather than clamping, because a programmatic caller passing an out-of-range angle has a
     * bug. A <em>file</em> is written by a human and is clamped with a diagnostic instead — the same
     * split the rig layer makes, and for the same reason.
     *
     * @param bounds the ranges this server accepts
     * @throws IllegalArgumentException naming the term and the bound it broke
     */
    public void requireWithin(@NotNull TerrainBounds bounds) {
        requireAtMost(this.bankDegrees, bounds.maxBankDegrees(), "bankDegrees");
        requireAtMost(this.slopePitchDegrees, bounds.maxSlopePitchDegrees(), "slopePitchDegrees");
        requireAtMost(this.accelerationPitchDegrees, bounds.maxAccelerationPitchDegrees(),
                "accelerationPitchDegrees");
        requireAtMost(this.stepHeightBlocks, bounds.maxStepHeightBlocks(), "stepHeightBlocks");
        requireAtMost(this.driftBankDegrees, bounds.maxBankDegrees(), "driftBankDegrees");
        // The AIM on an entry, not the settled lean. The overshoot raises the roll above the stated drift
        // lean for a few ticks of every entry, which is precisely the moment anybody is looking at it, so
        // the figure an operator's bank ceiling has to be about is the product.
        //
        // Asked of the SELECTED ceiling and not of driftBankDegrees, which was a hole: a zero drift lean
        // means "lean as it normally would", so bankCeilingDegrees falls back to bankDegrees — while the
        // solver still multiplies by the overshoot. A response with bankDegrees at the operator's ceiling,
        // driftBankDegrees zero and an overshoot set therefore passed a check of 0 x 1.22 and then aimed
        // 22% past the ceiling on every drift entry. Same lesson as the zero guard in
        // TerrainSolver#bankTarget: once a value has two sources, every question about it has to be asked
        // of the one that is in force.
        //
        // Conservative rather than exact, deliberately: the roll approaches this product and never
        // reaches it, because a first-order blend cannot pass a target that is itself decaying. A bound
        // that refuses a little more than it has to is the right direction for an angle an operator is
        // protecting a model's appearance with.
        requireAtMost(bankCeilingDegrees(true) * (1F + this.driftEntryOvershoot),
                bounds.maxBankDegrees(), "the drift entry aim (driftBankDegrees, or bankDegrees where"
                        + " that is zero, times 1 + driftEntryOvershoot)");
        // The only launch term an operator bounds, and the only one that can raise a velocity. The grade
        // blend is absent for the reason the three drift shape terms are: it decides how long a run-up
        // takes and cannot make a launch larger than the efficiency already permits.
        requireAtMost(this.launchEfficiency, bounds.maxLaunchEfficiency(), "launchEfficiency");

        if (this.stepDurationTicks > bounds.maxStepDurationTicks()) {
            throw new IllegalArgumentException("stepDurationTicks is " + this.stepDurationTicks
                    + " but this server permits at most " + bounds.maxStepDurationTicks());
        }
        if (this.angleBlendPerTick < bounds.minAngleBlendPerTick()) {
            throw new IllegalArgumentException("angleBlendPerTick is " + this.angleBlendPerTick
                    + " but this server requires at least " + bounds.minAngleBlendPerTick()
                    + "; below that a model takes long enough to reach its angle that it reads as lag");
        }
        if (this.driftAngleBlendPerTick < bounds.minAngleBlendPerTick()) {
            throw new IllegalArgumentException("driftAngleBlendPerTick is "
                    + this.driftAngleBlendPerTick + " but this server requires at least "
                    + bounds.minAngleBlendPerTick()
                    + "; below that a model takes long enough to reach its angle that it reads as lag");
        }
    }

    private static void requireAngle(float degrees, @NotNull String name) {
        if (!Float.isFinite(degrees) || degrees < 0F) {
            throw new IllegalArgumentException(name + " must be finite and not negative, but was "
                    + degrees + "; it is a magnitude, and which way the model leans is the solver's");
        }
    }

    private static void requireAtMost(float value, float limit, @NotNull String name) {
        if (value > limit) {
            throw new IllegalArgumentException(name + " is " + value
                    + " but this server permits at most " + limit);
        }
    }
}
