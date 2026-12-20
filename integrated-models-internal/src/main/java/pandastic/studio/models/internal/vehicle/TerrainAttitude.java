package pandastic.studio.models.internal.vehicle;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

/**
 * Everything the server remembers about how a vehicle is sitting on the terrain: two angles, a climb in
 * progress and the two transients that shape a drift's animation.
 *
 * <h2>Why a value and not fields on the vehicle</h2>
 * The argument {@link pandastic.studio.models.api.vehicle.VehicleState} makes, and it is the same
 * argument. The angles are blended from the previous step's, so they are state rather than output; a
 * state that can be mutated in place has no single moment at which it is true, and a reader on another
 * thread can then see a lean from this step against a pitch from the last. An immutable record published
 * whole makes that combination unrepresentable.
 *
 * <h2>The angles here are the blended ones, not the targets</h2>
 * {@link pandastic.studio.models.api.vehicle.TerrainResponse} states each angle as a <em>ceiling</em>
 * reached at a full-rate input; the target is that ceiling scaled by the input actually achieved, and
 * what is stored here is how far toward the target the model has got. Which is why this is the thing
 * carried between steps: without it, {@code angleBlendPerTick} has nothing to blend from and every
 * terrain change snaps.
 *
 * <h2>Why the climb is three numbers</h2>
 * {@link #climbRemainingBlocks()} is how much of the step is left to apply and
 * {@link #climbPerTickBlocks()} is the rate it is applied at, fixed when the climb was armed. Keeping the
 * rate rather than re-deriving it is what makes a climb finish in the duration it started with: a rate
 * recomputed from the remaining distance each step would spread the same rise over the same duration
 * <em>again</em> every step, so the vehicle would approach the top of the block and never reach it —
 * Zeno's staircase, with no symptom other than a vehicle that never quite climbs.
 *
 * <p>{@link #climbTargetY()} is the third, and it is the one that makes a climb happen at all on a root
 * entity with gravity. The two above describe a <em>plan</em>; this is the absolute world y that plan is
 * aiming at, so the rise a step writes can be the gap between where the plan says the vehicle should be
 * and where it actually is. Without it the rise is an open-loop increment, and the root's own physics
 * subtracts from the position in between: an armour-stand root falls about 0.08 blocks on the first tick
 * of a climb and more on each one after, so a block spread over four ticks of a quarter each nets about a
 * quarter of a block in total and the vehicle never clears the step. That was this layer's longest-lived
 * defect — a vehicle that climbed in water, where the same gravity is a fortieth of the size, and never
 * on land. See {@link TerrainSolver} for the servo.
 *
 * @param bankDegrees           how far the model is currently rolled, positive with its right side down
 * @param pitchDegrees          how far the model is currently pitched, in the sign the server measures
 *                              pitch in: negative is nose up
 * @param climbRemainingBlocks  how much of an armed step is still to be applied, in blocks; zero when no
 *                              climb is in flight
 * @param climbPerTickBlocks    how much of it is applied per tick, fixed when the climb was armed
 * <h2>Why the drift carries two more, and why they are here and not in the api</h2>
 * The drift <em>side</em> is published on {@link pandastic.studio.models.api.vehicle.VehicleState},
 * because a consumer asks which way a vehicle is sliding. These two are the <em>shape of the animation</em>
 * — a countdown and a decaying transient — and nothing outside this layer has any use for either. Both
 * exist for the same reason the climb's three numbers do: {@code blendToward} is first-order, so an event
 * that is meant to read as an event has to be remembered between steps rather than recomputed.
 *
 * <p>{@link #driftFlipTicksRemaining()} is how much longer the roll is aimed at level because the drift
 * just changed sides. Counted down by the <em>measured</em> step like everything else here, never by whole
 * steps: a loop that ran twice in one tick would otherwise spend the waypoint in half the time.
 *
 * <p>{@link #driftOvershoot()} is the share above the drift lean the target is currently aimed at. It is
 * armed on entry and on a flip, decays geometrically, and is <strong>held rather than decayed while a
 * flip waypoint runs</strong> — so the kick is spent on the new side, which is where it is wanted, and
 * not on the level crossing nobody is looking at.
 *
 * @param climbTargetY          the absolute world y the climb is aiming at, or {@link #NO_TARGET} when
 *                              there is no climb in flight or the caller could not say where the vehicle
 *                              was when it armed one — in which case the rise falls back to the
 *                              open-loop increment, which is what every climb did before this existed
 * @param driftFlipTicksRemaining how much longer the roll is aimed at level because the drift changed
 *                              sides, in measured ticks; zero when no flip is in flight
 * @param driftOvershoot        share above the drift lean the roll target is currently aimed at; zero
 *                              when not drifting, and decaying toward zero while a drift is held
 * <h2>And why the grade is carried, which is the one component that is about the world</h2>
 * Everything else here is about the model or about a plan. {@link #ascendingGrade()} is a belief about
 * the <em>terrain</em>, and it has to be remembered for a reason the probe cannot fix: the grade a launch
 * needs is the grade of the ramp the vehicle is <em>leaving</em>, and
 * {@link TerrainSample#rise()} is exactly {@code 0} at the lip, because the column ahead holds no
 * surface. So the reading taken on the step a vehicle goes airborne is useless and the one before it is
 * the answer.
 *
 * <p>It is also blended rather than taken whole, and that blend is the <em>run-up</em>. A probe cannot
 * tell a single slab from the first column of a staircase; only history can. Without it a bump in the
 * road would launch a vehicle as hard as a ramp, and with it a vehicle that levels out before the drop
 * launches weakly — which is the second half of what the requirement asked for, and needs no term of its
 * own.
 *
 * @param ascendingGrade        the grade of the surface this vehicle believes it is climbing, as rise
 *                              over run, in {@code [0, 1]}. Zero on the flat, zero while airborne —
 *                              which is what makes it the launch's edge detector, since the step that
 *                              consumes it is the step that clears it — and never negative, because
 *                              there is nothing to redirect upward off a downhill
 * <h2>And the ninth is an aircraft's, which is the second component here that is not about the model</h2>
 * {@link #stallSinkBlocksPerTick()} is how fast a stalled aircraft is currently sinking. It is carried for
 * the reason the grade is: {@code blendToward} is first-order, so a sink that fades in and out over a
 * second has to be remembered rather than recomputed, and nothing else in the pipeline holds a vertical
 * speed — {@link pandastic.studio.models.api.vehicle.VehicleState} deliberately carries two
 * <em>horizontal</em> speeds and a heading and nothing else.
 *
 * <p>It lives here rather than on the state for the same reason the drift transients do: it is the shape
 * of what the engine is doing to an aircraft, and no consumer has any use for it. A grounded vehicle's is
 * always exactly zero, because a stall is gated on being airborne and nothing but
 * {@code FlightSolver} ever writes a non-zero one.
 *
 * @param stallSinkBlocksPerTick how fast a stalled aircraft is sinking, in blocks per tick as a positive
 *                              figure; zero for anything that is not a stalled aircraft, which is every
 *                              vehicle that does not fly
 */
public record TerrainAttitude(
        float bankDegrees,
        float pitchDegrees,
        float climbRemainingBlocks,
        float climbPerTickBlocks,
        double climbTargetY,
        float driftFlipTicksRemaining,
        float driftOvershoot,
        float ascendingGrade,
        float stallSinkBlocksPerTick
) {

    /**
     * No absolute goal for the climb in flight.
     *
     * <p>Not a coordinate, so no coordinate can collide with it — the same argument
     * {@link TerrainSample#NO_SURFACE} makes. A climb carrying it is applied open-loop, which is both the
     * compatible behaviour and the only honest one: a caller that cannot say where the vehicle is cannot
     * be given a servo.
     */
    public static final double NO_TARGET = Double.NaN;

    /**
     * A vehicle sitting flat with no climb in flight.
     *
     * <p>Not a tunable: every component is the additive identity, and the target is the absence of one.
     * It is what a vehicle starts at and what one whose profile says nothing about terrain stays at for
     * its whole life.
     */
    public static final @NotNull TerrainAttitude LEVEL = new TerrainAttitude(0F, 0F, 0F, 0F);

    /**
     * An attitude with a climb that has no absolute goal, which is an open-loop one.
     *
     * <p>The shape this record had before the servo. Kept because every caller that scripts an attitude
     * rather than carrying one forward means exactly it, and because the fallback it selects is the
     * behaviour those callers were written against.
     *
     * @param bankDegrees          see {@link #bankDegrees()}
     * @param pitchDegrees         see {@link #pitchDegrees()}
     * @param climbRemainingBlocks see {@link #climbRemainingBlocks()}
     * @param climbPerTickBlocks   see {@link #climbPerTickBlocks()}
     */
    public TerrainAttitude(
            float bankDegrees,
            float pitchDegrees,
            float climbRemainingBlocks,
            float climbPerTickBlocks
    ) {
        this(bankDegrees, pitchDegrees, climbRemainingBlocks, climbPerTickBlocks, NO_TARGET);
    }

    /**
     * An attitude with no drift transient in flight, which is every attitude that is not mid-animation.
     *
     * <p>The shape this record had before the drift. Kept for the reason the four-argument form above is
     * kept: a caller that scripts an attitude rather than carrying one forward means exactly this, and
     * both transients are additive identities so the result is the behaviour those callers were written
     * against.
     *
     * @param bankDegrees          see {@link #bankDegrees()}
     * @param pitchDegrees         see {@link #pitchDegrees()}
     * @param climbRemainingBlocks see {@link #climbRemainingBlocks()}
     * @param climbPerTickBlocks   see {@link #climbPerTickBlocks()}
     * @param climbTargetY         see {@link #climbTargetY()}
     */
    public TerrainAttitude(
            float bankDegrees,
            float pitchDegrees,
            float climbRemainingBlocks,
            float climbPerTickBlocks,
            double climbTargetY
    ) {
        this(bankDegrees, pitchDegrees, climbRemainingBlocks, climbPerTickBlocks, climbTargetY,
                0F, 0F);
    }

    /**
     * An attitude that remembers no grade, which is a vehicle that has not been up a ramp.
     *
     * <p>The shape this record had before the launch, kept for the reason the two forms above are kept: a
     * caller that scripts an attitude rather than carrying one forward means exactly this, and zero is
     * the additive identity — a response asked for a launch off a zero grade produces exactly {@code 0F}
     * by arithmetic, so every caller written against this form behaves as it did.
     *
     * @param bankDegrees             see {@link #bankDegrees()}
     * @param pitchDegrees            see {@link #pitchDegrees()}
     * @param climbRemainingBlocks    see {@link #climbRemainingBlocks()}
     * @param climbPerTickBlocks      see {@link #climbPerTickBlocks()}
     * @param climbTargetY            see {@link #climbTargetY()}
     * @param driftFlipTicksRemaining see {@link #driftFlipTicksRemaining()}
     * @param driftOvershoot          see {@link #driftOvershoot()}
     */
    public TerrainAttitude(
            float bankDegrees,
            float pitchDegrees,
            float climbRemainingBlocks,
            float climbPerTickBlocks,
            double climbTargetY,
            float driftFlipTicksRemaining,
            float driftOvershoot
    ) {
        this(bankDegrees, pitchDegrees, climbRemainingBlocks, climbPerTickBlocks, climbTargetY,
                driftFlipTicksRemaining, driftOvershoot, 0F);
    }

    /**
     * An attitude with no stall sink, which is every attitude of every vehicle that does not fly.
     *
     * <p>The shape this record had before the flight layer, kept for the reason the three forms above are
     * kept — and here the identity is the strongest of the four: a sink of zero is not merely the additive
     * identity, it is the only value anything but {@code FlightSolver} can ever produce, since a stall is
     * gated on being airborne and the ground path never writes this component at all. Every existing call
     * site in this package therefore means exactly this.
     *
     * @param bankDegrees             see {@link #bankDegrees()}
     * @param pitchDegrees            see {@link #pitchDegrees()}
     * @param climbRemainingBlocks    see {@link #climbRemainingBlocks()}
     * @param climbPerTickBlocks      see {@link #climbPerTickBlocks()}
     * @param climbTargetY            see {@link #climbTargetY()}
     * @param driftFlipTicksRemaining see {@link #driftFlipTicksRemaining()}
     * @param driftOvershoot          see {@link #driftOvershoot()}
     * @param ascendingGrade          see {@link #ascendingGrade()}
     */
    public TerrainAttitude(
            float bankDegrees,
            float pitchDegrees,
            float climbRemainingBlocks,
            float climbPerTickBlocks,
            double climbTargetY,
            float driftFlipTicksRemaining,
            float driftOvershoot,
            float ascendingGrade
    ) {
        this(bankDegrees, pitchDegrees, climbRemainingBlocks, climbPerTickBlocks, climbTargetY,
                driftFlipTicksRemaining, driftOvershoot, ascendingGrade, 0F);
    }

    public TerrainAttitude {
        if (!Float.isFinite(bankDegrees) || !Float.isFinite(pitchDegrees)
                || !Float.isFinite(climbRemainingBlocks) || !Float.isFinite(climbPerTickBlocks)
                || !Float.isFinite(driftFlipTicksRemaining) || !Float.isFinite(driftOvershoot)
                || !Float.isFinite(ascendingGrade) || !Float.isFinite(stallSinkBlocksPerTick)) {
            throw new IllegalArgumentException("A terrain attitude must be finite");
        }
        if (stallSinkBlocksPerTick < 0F) {
            throw new IllegalArgumentException("A stall sink is a downward speed stored as a magnitude"
                    + " and cannot be negative, but was " + stallSinkBlocksPerTick
                    + "; which way it points is the solver's, exactly as the grade's and the climb's are");
        }
        if (ascendingGrade < 0F) {
            throw new IllegalArgumentException("A grade this vehicle believes it is climbing is a rise"
                    + " over a run and cannot be negative, but was " + ascendingGrade
                    + "; a downhill is where the server's own gravity takes over, which is the same"
                    + " reason a climb's two numbers cannot be negative either");
        }
        if (driftFlipTicksRemaining < 0F || driftOvershoot < 0F) {
            throw new IllegalArgumentException("A drift transient is a countdown and a share above the"
                    + " lean, so neither can be negative, but they were " + driftFlipTicksRemaining
                    + " and " + driftOvershoot
                    + "; an expired waypoint is zero and an overshoot that aimed short is not one");
        }
        if (Double.isInfinite(climbTargetY)) {
            // NaN is the documented absence of a target and is therefore legal; an infinity is neither a
            // coordinate nor an absence, and a servo aiming at one would command an infinite rise.
            throw new IllegalArgumentException(
                    "A climb's target must be a world y or NO_TARGET but was " + climbTargetY);
        }
        if (climbRemainingBlocks < 0F || climbPerTickBlocks < 0F) {
            throw new IllegalArgumentException("A climb is a distance still to be covered and a rate to"
                    + " cover it at, so neither can be negative, but they were "
                    + climbRemainingBlocks + " and " + climbPerTickBlocks
                    + "; a vehicle going downhill falls under its own gravity rather than being lowered");
        }
        // Negative zero folded for the reason VehicleState folds it: a record's generated equality
        // compares floats bitwise, so an angle that blended to -0.0 would be unequal to LEVEL while
        // being indistinguishable from it arithmetically.
        bankDegrees = bankDegrees == 0F ? 0F : bankDegrees;
        pitchDegrees = pitchDegrees == 0F ? 0F : pitchDegrees;
        climbRemainingBlocks = climbRemainingBlocks == 0F ? 0F : climbRemainingBlocks;
        climbPerTickBlocks = climbPerTickBlocks == 0F ? 0F : climbPerTickBlocks;
        driftFlipTicksRemaining = driftFlipTicksRemaining == 0F ? 0F : driftFlipTicksRemaining;
        driftOvershoot = driftOvershoot == 0F ? 0F : driftOvershoot;
        ascendingGrade = ascendingGrade == 0F ? 0F : ascendingGrade;
        stallSinkBlocksPerTick = stallSinkBlocksPerTick == 0F ? 0F : stallSinkBlocksPerTick;
    }

    /** Whether a step is part-way applied, during which no new one is armed. */
    @Contract(pure = true)
    public boolean isClimbing() {
        return this.climbRemainingBlocks > 0F;
    }

    /**
     * Whether the model is flat and still, which is what a vehicle on level ground settles to.
     *
     * <p>About the two <em>angles</em> and the climb, deliberately not about the drift transients. They
     * are the shape of an animation rather than a position, and an overshoot still decaying on a model
     * that has already blended flat describes a model that is level.
     *
     * <p>Nor about {@link #ascendingGrade()}, and that is the same reading rather than a second
     * exception: a vehicle on a ramp is not level because of its <em>pitch</em>, which is in the answer
     * already. A vehicle that remembers a grade and has blended flat is one whose model is flat.
     * {@link #stallSinkBlocksPerTick()} is excluded for the same reason a third time — a sink is a motion,
     * and a stalled aircraft whose nose has blended level has a level model.
     */
    @Contract(pure = true)
    public boolean isLevel() {
        return this.bankDegrees == 0F && this.pitchDegrees == 0F && !isClimbing();
    }

    /**
     * This attitude with both angles kept and any climb forgotten.
     *
     * <p>For a vehicle whose root has just been relocated: a cross-region teleport puts the entity
     * somewhere this layer has not probed, so a climb armed against the terrain it left is a rise applied
     * against terrain nobody has looked at. The angles survive because they are about how the model is
     * sitting rather than about where it is, and blending them from where they were is what stops the
     * model snapping flat across the relocation.
     *
     * <p>The drift transients survive too, for the reason the angles do: they are about how the model is
     * being animated and not about where it is, so a vehicle relocated mid-drift keeps easing into the
     * lean it was easing into rather than restarting the entry it is already half-way through.
     *
     * <p>The <strong>grade is cleared</strong>, with the climb and for the same reason rather than for
     * the angles'. A grade describes terrain the vehicle has <em>left</em>: a ramp remembered across a
     * relocation would launch the vehicle off whatever it arrived on. It is exactly right at the one call
     * site too — the platform's asynchronous teleport hands the entity a zero velocity, so there is no
     * arc on the far side of one for a remembered ramp to feed.
     *
     * <p>The <strong>sink is cleared</strong> too, with the grade and by the same argument rather than by
     * the angles': it is a motion this layer is in the middle of, and the platform's asynchronous teleport
     * hands the entity a zero velocity — so a sink carried across one would describe a descent the vehicle
     * is no longer making. {@code VehicleImpl.relocate} already zeroes the airborne counter beside this
     * call for exactly that reason.
     *
     * @return the same angles and drift transients with no climb in flight, no grade remembered and no
     *         sink in progress
     */
    @Contract(value = "-> new", pure = true)
    public @NotNull TerrainAttitude withoutClimb() {
        return new TerrainAttitude(this.bankDegrees, this.pitchDegrees, 0F, 0F, NO_TARGET,
                this.driftFlipTicksRemaining, this.driftOvershoot, 0F, 0F);
    }
}
