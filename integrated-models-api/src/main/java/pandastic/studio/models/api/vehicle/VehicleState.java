package pandastic.studio.models.api.vehicle;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * Everything the server remembers about how a vehicle is moving: two speeds, a heading, whether it is
 * drifting, and how hot its motor is.
 *
 * <h2>Why a value and not a field on the vehicle</h2>
 * Because the vehicle's authority argument is that the server decides and the client is told. A state
 * that can be mutated in place has no single moment at which it is true, so a reader on another thread
 * can see a heading from this tick against a speed from the last — and the symptom of that is a vehicle
 * whose model points one way while it travels another, once in a while, for one frame. An immutable
 * record published whole makes the combination impossible, exactly as
 * {@link pandastic.studio.models.api.physics.PhysicsDriver} does for the pose pipeline.
 *
 * <h2>Position is not in here</h2>
 * Deliberately. The authoritative position is the entity's, held by the server and reachable only from
 * the thread that owns it; a copy kept here would be a second truth that drifts the first time a
 * teleport, a push or a block collision moves the entity without going through this layer. So the state
 * carries the things only this layer knows — how fast and which way — and asks the entity for where.
 *
 * <h2>The drift side is re-derived every step, not integrated</h2>
 * Every other component here is carried forward and advanced: a speed is the last speed moved toward a
 * target, a heading is the last heading turned from, the heat is the last heat heated or cooled.
 * {@link #driftSide()} is the one that is not — it is resolved from scratch each step by
 * {@link VehicleSolver#advance} out of the keys, the speed and the profile, and <em>published</em> here
 * rather than kept because the layer that needs it next runs after the motion has been decided.
 *
 * <p>It lives on the state and not beside it for the reason the two speeds do. The terrain layer already
 * receives the previous state and the current one, so a side carried in them reaches it with no new
 * argument, and — more to the point — a side published anywhere else could disagree with the heading it
 * was derived against. One record published whole makes "the yaw this step turned at the drift rate
 * against a side that says it was not drifting" unrepresentable.
 *
 * <p>Being derived rather than integrated also means it needs no latch and cannot get stuck. A drift
 * lasts exactly as long as the conditions for one hold, so a rider who disconnects, stands up or simply
 * lets go of a key is not drifting on the next step, with nothing to time out.
 *
 * <h2>The three motor components, and why the rate is published rather than differenced</h2>
 * {@link #heat()} is a <strong>fraction of full scale</strong> and not a temperature: every multiplier
 * that reads it is a lerp, so a unit fraction keeps the arithmetic unitless, where a temperature would
 * need an ambient that nothing in the physics reads. A furnace's degrees are a presentation question and
 * belong to whoever draws the gauge. See {@link MotorResponse}.
 *
 * <p>{@link #heatRatePerTick()} is the rate the law <em>commanded</em> this step, before the unit clamp,
 * and it is carried here rather than left to a reader to difference for two reasons. A reader runs at its
 * own cadence — a rider HUD a few times a second against a motor that changes twenty times a second — so
 * a difference taken there is coarse and jittery. And a difference is <em>wrong at the rail</em>: at full
 * heat on full throttle the change is zero, so an indicator built on differences would read "steady" at
 * the one moment the furnace is working hardest. Resolved once, published, read once — the same
 * discipline {@link #driftSide()} follows.
 *
 * <p>{@link #boostTimerTicks()} is <strong>one signed float and not two timers</strong>, so that
 * bursting-and-cooling-at-once is unrepresentable rather than merely refused — which is the argument this
 * record's own first note makes for being published whole. The sign is structure, not a tunable, in the
 * sense {@link pandastic.studio.models.api.rig.RigBone#NO_PARENT} is; the four accessors below hide it so
 * nothing outside this type has to know the convention.
 *
 * @param forwardSpeedBlocksPerTick speed along the heading; negative when reversing
 * @param strafeSpeedBlocksPerTick  speed along the vehicle's left; negative to its right
 * @param yawDegrees                heading, in the degrees Minecraft measures yaw in, normalised to
 *                                  {@code -180..180}
 * @param driftSide                 which way the vehicle is drifting, or {@link TurnSide#NONE} when it is
 *                                  not. See the note above: derived each step rather than carried
 * @param heat                      how hot the motor is, as a fraction of full scale in {@code [0, 1]}.
 *                                  Zero is a vehicle with no motor, or one whose furnace is out
 * @param heatRatePerTick           the signed rate the motor law commanded this step, in fractions of
 *                                  full scale per tick, <em>before</em> the unit clamp. Zero means no
 *                                  term applied, which is why an indicator needs no deadband to read it
 * @param boostTimerTicks           positive while a burst is running, negative while its cooldown is,
 *                                  zero when the boost is ready. Always zero on a profile whose
 *                                  {@link MotorResponse#pulsesBoost()} is false, where the boost key is
 *                                  read live
 */
public record VehicleState(
        float forwardSpeedBlocksPerTick,
        float strafeSpeedBlocksPerTick,
        float yawDegrees,
        @NotNull TurnSide driftSide,
        float heat,
        float heatRatePerTick,
        float boostTimerTicks
) {

    /**
     * A vehicle that has not moved, faces due south, which is yaw zero, is not drifting, and has a cold
     * motor with its boost ready.
     *
     * <p>Not a tunable: every component is the additive identity and the heading is the origin of the
     * server's own yaw scale. A vehicle built from this is immediately overwritten with its entity's
     * real heading at mount time.
     */
    public static final @NotNull VehicleState STOPPED =
            new VehicleState(0F, 0F, 0F, TurnSide.NONE, 0F, 0F, 0F);

    /**
     * A state in the shape this record had before 2.0.0: the same three arguments, in the same order.
     *
     * <p>Supplies {@link TurnSide#NONE}, which is what every state written before the drift existed
     * described — a vehicle going round a corner at its ordinary rate — and the three additive identities
     * of the motor, which is genuinely "a vehicle with no motor". So a caller that scripts a state keeps
     * the behaviour it already had, bit for bit, and nothing it wrote has to be revisited.
     *
     * @param forwardSpeedBlocksPerTick speed along the heading; negative when reversing
     * @param strafeSpeedBlocksPerTick  speed along the vehicle's left; negative to its right
     * @param yawDegrees                heading, normalised by the canonical constructor
     */
    public VehicleState(
            float forwardSpeedBlocksPerTick,
            float strafeSpeedBlocksPerTick,
            float yawDegrees
    ) {
        this(forwardSpeedBlocksPerTick, strafeSpeedBlocksPerTick, yawDegrees, TurnSide.NONE);
    }

    /**
     * A state in the shape this record had before 2.1.0: the same four arguments, in the same order.
     *
     * <p>Supplies the three motor identities — a cold furnace, no commanded rate, and a boost that is
     * ready. A delegating constructor in this project substitutes <em>identities</em> and never chosen
     * tunings, and these three are exactly what every state written before the motor existed described.
     *
     * @param forwardSpeedBlocksPerTick speed along the heading; negative when reversing
     * @param strafeSpeedBlocksPerTick  speed along the vehicle's left; negative to its right
     * @param yawDegrees                heading, normalised by the canonical constructor
     * @param driftSide                 which way the vehicle is drifting, or {@link TurnSide#NONE}
     */
    public VehicleState(
            float forwardSpeedBlocksPerTick,
            float strafeSpeedBlocksPerTick,
            float yawDegrees,
            @NotNull TurnSide driftSide
    ) {
        this(forwardSpeedBlocksPerTick, strafeSpeedBlocksPerTick, yawDegrees, driftSide, 0F, 0F, 0F);
    }

    public VehicleState {
        Objects.requireNonNull(driftSide, "driftSide");
        if (!Float.isFinite(forwardSpeedBlocksPerTick) || !Float.isFinite(strafeSpeedBlocksPerTick)
                || !Float.isFinite(yawDegrees) || !Float.isFinite(heat)
                || !Float.isFinite(heatRatePerTick) || !Float.isFinite(boostTimerTicks)) {
            throw new IllegalArgumentException("A vehicle state must be finite");
        }
        // Refused rather than clamped, like every other programmatic bound in this project: the solver
        // clamps the heat it computes before it builds a state, so a value out of range here is a caller
        // that invented one, and a silent clamp would leave it reasoning about a furnace it did not
        // describe. The unit range is what makes every multiplier that reads it a lerp.
        if (heat < 0F || heat > 1F) {
            throw new IllegalArgumentException("heat must be a fraction of full scale between 0 and 1"
                    + " but was " + heat);
        }
        // Negative zero is folded to zero for the reason VehicleSteering does the same: a record's
        // generated equality compares floats bitwise, so a state that decayed to -0.0 would be unequal
        // to one that decayed to 0.0 while being indistinguishable from it arithmetically. The two signed
        // motor components need it most: a cooling rate that reached zero and a cooldown that expired are
        // both approached from below.
        forwardSpeedBlocksPerTick = forwardSpeedBlocksPerTick == 0F ? 0F : forwardSpeedBlocksPerTick;
        strafeSpeedBlocksPerTick = strafeSpeedBlocksPerTick == 0F ? 0F : strafeSpeedBlocksPerTick;
        heat = heat == 0F ? 0F : heat;
        heatRatePerTick = heatRatePerTick == 0F ? 0F : heatRatePerTick;
        boostTimerTicks = boostTimerTicks == 0F ? 0F : boostTimerTicks;
        final float normalised = normaliseDegrees(yawDegrees);
        yawDegrees = normalised == 0F ? 0F : normalised;
    }

    /**
     * This state with a different heading.
     *
     * <p>The drift side is kept. A vehicle whose heading has been corrected — by a teleport, or by the
     * layer resynchronising with the entity it is bound to — has not stopped drifting, and dropping the
     * side here would unload the model's lean for one step and load it again on the next.
     *
     * <p>All six other components are restated, the three motor ones included, for the same reason: a
     * heading correction is not an event in the life of a furnace, and a vehicle whose yaw was
     * resynchronised has not had its fire go out.
     *
     * @param yawDegrees the heading, normalised by the constructor
     * @return a copy facing {@code yawDegrees}
     */
    @Contract(value = "_ -> new", pure = true)
    public @NotNull VehicleState withYaw(float yawDegrees) {
        return new VehicleState(this.forwardSpeedBlocksPerTick, this.strafeSpeedBlocksPerTick,
                yawDegrees, this.driftSide, this.heat, this.heatRatePerTick, this.boostTimerTicks);
    }

    /**
     * This state with both speeds zeroed and the drift dropped: a vehicle snapped to a dead stop.
     *
     * <p>Here rather than at the one call site because of what it has to <em>keep</em>. A vehicle that
     * coasted to a halt has not had its furnace go out, and the three-argument constructor — which is what
     * that call site used before the motor existed — supplies three zeroes, so leaving it alone would
     * empty the furnace of every vehicle that stops, every time, with nothing anywhere to point at. The
     * compiler cannot catch that, which is exactly why the restatement is a named method with this note
     * attached rather than a literal constructor call somebody has to remember to revisit.
     *
     * <p>The heading is kept: a vehicle that has stopped has not forgotten which way it is pointing. The
     * drift side is dropped, which is right on its own terms — a vehicle at a dead stop is not cornering,
     * however its keys are held — and provably cannot matter, because a drift needs a steering key and the
     * only caller snaps a vehicle only while the steering is neutral.
     *
     * @return a copy at rest, with its heading and its motor intact
     */
    @Contract(value = "-> new", pure = true)
    public @NotNull VehicleState atRest() {
        return new VehicleState(0F, 0F, this.yawDegrees, TurnSide.NONE,
                this.heat, this.heatRatePerTick, this.boostTimerTicks);
    }

    /**
     * Whether the vehicle is drifting, either way round.
     *
     * <p>Here rather than at every call site because "is it drifting" and "which way" are two questions
     * about one value, and the first one is asked far more often — by the terrain layer deciding which
     * lean ceiling is in force, and by a consumer deciding whether to show anything at all.
     *
     * @return whether {@link #driftSide()} names a side
     */
    @Contract(pure = true)
    public boolean isDrifting() {
        return this.driftSide.isSide();
    }

    /**
     * Whether a burst may be fired now.
     *
     * <p>One of four accessors that hide {@link #boostTimerTicks()}'s sign convention. Note this is also
     * the honest answer for a profile that does not pulse its boost at all: such a vehicle's timer is
     * always zero, so its boost is always ready, which is exactly what a plain held key is.
     *
     * @return whether the timer is at rest
     */
    @Contract(pure = true)
    public boolean isBoostReady() {
        return this.boostTimerTicks == 0F;
    }

    /** Whether a burst is running this step. */
    @Contract(pure = true)
    public boolean isBoostActive() {
        return this.boostTimerTicks > 0F;
    }

    /**
     * How much of the current burst is left, in ticks, or zero when none is running.
     *
     * @return a figure that is never negative
     */
    @Contract(pure = true)
    public float boostActiveTicksRemaining() {
        return Math.max(0F, this.boostTimerTicks);
    }

    /**
     * How long until the boost is ready again, in ticks, or zero when it already is.
     *
     * @return a figure that is never negative
     */
    @Contract(pure = true)
    public float boostCooldownTicksRemaining() {
        return Math.max(0F, -this.boostTimerTicks);
    }

    /**
     * Whether both speeds are below {@code epsilonBlocksPerTick}.
     *
     * <p>The threshold is a parameter rather than a constant because what counts as stopped is a
     * statement about what the server is willing to pay for: below it, this layer stops writing positions
     * at all, and a figure chosen here would be a tunable hidden in the api.
     *
     * <p>Note what this does <em>not</em> consider: the heading, the drift, or the motor. A vehicle turning
     * in place has both speeds at zero and is still being driven, which is why the step that uses this
     * also asks whether the heading moved. The drift is excluded for the same reason and one more: a drift
     * is a statement about how the vehicle is cornering, and a vehicle that has stopped is not cornering
     * however its keys are held. The motor is excluded because this question is about <em>translation</em>
     * — a parked vehicle with a lit furnace has stopped moving, and {@link #atRest()} is what keeps the
     * fire alight through the snap.
     *
     * @param epsilonBlocksPerTick the speed below which motion is not worth a packet
     * @return whether the vehicle has stopped translating
     */
    @Contract(pure = true)
    public boolean isAtRest(float epsilonBlocksPerTick) {
        return Math.abs(this.forwardSpeedBlocksPerTick) < epsilonBlocksPerTick
                && Math.abs(this.strafeSpeedBlocksPerTick) < epsilonBlocksPerTick;
    }

    /**
     * {@code degrees} folded into {@code -180..180}.
     *
     * <p>Normalised rather than left unbounded, unlike the yaw the pose pipeline samples. There the
     * unwrapped value is the information — it distinguishes a two-degree turn from a 358-degree one —
     * whereas here the yaw is integrated every step for the life of the vehicle, so leaving it to grow
     * would spend its float precision on turns that happened minutes ago.
     *
     * @param degrees any finite angle
     * @return the same bearing within {@code -180..180}
     */
    @Contract(pure = true)
    public static float normaliseDegrees(float degrees) {
        float wrapped = degrees % 360F;
        if (wrapped >= 180F) {
            wrapped -= 360F;
        } else if (wrapped < -180F) {
            wrapped += 360F;
        }
        return wrapped;
    }
}
