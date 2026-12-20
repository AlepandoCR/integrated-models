package pandastic.studio.models.internal.vehicle;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.vehicle.ControlScheme;
import pandastic.studio.models.api.vehicle.TerrainResponse;
import pandastic.studio.models.api.vehicle.VehicleKind;
import pandastic.studio.models.api.vehicle.VehicleProfile;
import pandastic.studio.models.api.vehicle.VehicleState;

import java.util.Objects;

/**
 * How a vehicle answers the terrain: one pure function of a sample, a profile, the motion it just decided
 * and the attitude it was in.
 *
 * <h2>The pure half, and the reason the split exists</h2>
 * {@link TerrainSample} is the impure half: taking it reads blocks and has a thread rule. This half reads
 * nothing. Everything a terrain reaction can get wrong lives here — which input each ceiling is scaled
 * by, which kinds honour which term, how a climb is spread over its duration, what happens when there is
 * no sample — and all of it is a function from four values to one record. That is what lets the one piece
 * of behaviour a server cannot be made to report on, <em>the ceilings scaled by input</em>, be asserted
 * by enumeration instead of by driving a cart up a hill and looking at it.
 *
 * <p>It is also closed form, like {@link pandastic.studio.models.api.vehicle.VehicleSolver} and for the
 * same reason: nothing here oscillates, so there is nothing for a substepped integrator to stabilise. The
 * blend is geometric in the tick count and the climb is linear in it, so one step of two ticks gives the
 * same answer as two steps of one — a control loop that missed a tick produces a vehicle that reacted
 * late, not one that ended up at a different angle.
 *
 * <h2>Every angle is a ceiling scaled by the fraction of a full-rate input achieved</h2>
 * Stated on {@link TerrainResponse} and implemented here. Three ceilings, three inputs, and which input
 * drives which is not a choice this class makes freely — {@link VehicleProfile} publishes the rule and
 * refuses a profile whose denominator is zero, so the fractions below cannot be a zero over zero:
 *
 * <ul>
 *   <li><strong>Bank</strong> — under {@link ControlScheme#TURNING} the fraction is the yaw rate actually
 *       achieved over {@code turnRateDegreesPerTick}; under {@link ControlScheme#STRAFING} it is the side
 *       speed over {@code maxStrafeSpeedBlocksPerTick}. Measured from the two states rather than from the
 *       steering, because "how hard it is actually turning" is a statement about the motion and not about
 *       the key. A tight turn therefore leans further than a gentle one with nothing extra configured,
 *       which is the whole reason one number is enough.</li>
 *   <li><strong>Slope pitch</strong> — the fraction is the grade of the terrain, which is the rise over
 *       {@link TerrainSample#aheadRunBlocks()}. Scaled by the terrain and by no term of the profile,
 *       which is what {@link VehicleProfile} says of it. The run comes from the sample rather than from a
 *       constant because the probe reports the nearest column that <em>differs</em>, which may be several
 *       columns away — and a step three blocks off genuinely is a gentler grade than the same step
 *       adjacent, so the nose comes up as the vehicle closes on it.</li>
 *   <li><strong>Acceleration pitch</strong> — the fraction is the speed change per tick over the
 *       profile's own acceleration or braking rate, whichever applies. Both are required positive by the
 *       profile.</li>
 * </ul>
 *
 * <h2>The drift is three selections and two transients, and it is not a second writer</h2>
 * A drifting vehicle leans further, commits faster, kicks past its ceiling on entry and unloads through
 * level when it changes sides — all of it produced by the <em>one</em> bank target the <em>one</em>
 * blend is applied to. Nothing about a drift writes an angle; it selects which ceiling the fraction
 * scales, which rate the fraction is taken against, and which blend closes the gap, and it adds two
 * terms to the target. That is what keeps the vehicle layer's single-writer rule intact: the drift's
 * lean reaches the model through the same {@link Motion#bankDegrees()} the hillside does.
 *
 * <p>The drift <em>side</em> arrives inside {@link VehicleState}, which {@link #respond} already
 * receives twice, so the signature does not change and every caller written before the drift keeps
 * working. The two transients live in the {@link TerrainAttitude} that is already carried between steps.
 * See {@link #driftFlipTicksLeft} and {@link #driftOvershoot} for why each one has to be remembered
 * rather than recomputed, and {@link #bankTarget} for the half of it that is easy to get wrong.
 *
 * <h2>Which kinds honour which term is read from the predicates, never from the enum</h2>
 * {@link VehicleKind#followsSlope()} and {@link VehicleKind#pitchesFromAcceleration()} are consulted and
 * the two contributions are <em>added</em>, rather than a switch picking one. Today they are mutually
 * exclusive — ground is the only kind that follows slope and the only one that does not pitch from
 * acceleration — but a fifth kind that did both would need no change here, and a switch would have to be
 * found and corrected.
 *
 * <h2>A wall is not a slope</h2>
 * The grade is taken from a rise the vehicle could plausibly take. Above that the column ahead is a wall,
 * and the answer is zero rather than a clamped maximum: a vehicle stopped dead by a cliff face sits
 * level, where one scaled to its full slope angle rears up at it. Downhill has no such ceiling, because
 * driving off a ledge genuinely is a slope and the vehicle genuinely should nose into it.
 *
 * <h2>Ground that has vanished is the one case where a climb is cancelled</h2>
 * The rule above — an unknown column ahead arms nothing and <strong>cancels nothing</strong> — is about a
 * column nobody could read. A vehicle that has gone <em>airborne</em> is a different statement: there is
 * no block, the ground went away, so the rise still owed has nothing left to deliver the vehicle onto.
 * Carrying it would be worse than dropping it, because {@link TerrainAttitude#climbTargetY()} is an
 * absolute world y from before the flight and the servo would make up the whole difference on the landing
 * step. So the airborne branch inside {@link #climb} zeroes all three climb numbers, writes no rise, and
 * converts the grade the vehicle was climbing into a <em>velocity</em> instead — which is the honest
 * disposal of a climb whose destination is gone, and the one thing in this class that is not an angle.
 *
 * <h2>Nothing here is tunable</h2>
 * Every ceiling arrives in the {@link TerrainResponse} the profile carries, every denominator in the
 * profile itself, the grade from the sample, and the elapsed time from a measured clock. The literals are
 * {@code 0} and {@code 1} as the additive and multiplicative identities, and the two documented facts
 * below.
 */
public final class TerrainSolver {

    /**
     * Degrees per unit of the wire's rotation byte.
     *
     * <p><strong>A protocol fact.</strong> An entity's yaw and pitch travel as a single byte, so the
     * finest rotation a client can be told about is one two-hundred-and-fifty-sixth of a turn. It is here
     * because {@link #isVisiblyDifferent(float, float)} is what stops this layer paying for a packet that
     * cannot change a pixel, and made configurable it would stop being a guarantee: an operator lowering
     * it would buy packets the protocol discards, and raising it would hide rotations the protocol can
     * carry.
     */
    private static final float DEGREES_PER_ROTATION_BYTE = 360F / 256F;

    /**
     * The shallowest rise that counts as a wall rather than a slope, in blocks.
     *
     * <p><strong>Structure</strong>, in the same sense {@link TerrainSample#PROBE_RUN_BLOCKS} is: a rise
     * of one block over a run of one block is a forty-five-degree grade, which is the steepest thing a
     * block grid can express between two adjacent columns. A vehicle whose own step height is higher may
     * take more than that and the ceiling moves up with it; one whose step height is lower — or zero,
     * because climbing is switched off — still noses up at the block in front of it, because the grade it
     * is looking at is real whether or not it can climb it.
     */
    private static final float MIN_WALL_HEIGHT_BLOCKS = 1F;

    private TerrainSolver() {
    }

    /**
     * What the terrain does to this vehicle over this step.
     *
     * @param attitude       how the model was sitting at the end of the previous step
     * @param sample         what is under and ahead of the vehicle, or an unavailable reading
     * @param profile        how this vehicle drives, which carries both the kind and the ceilings
     * @param previous       the motion the vehicle was in before this step
     * @param current        the motion this step decided, whose yaw and speeds are the inputs the
     *                       ceilings are scaled by
     * @param ticks          elapsed server ticks, already clamped by the caller. Zero leaves everything
     *                       exactly as it was, which is the honest answer to "no time has passed"
     * @param climbPermitted whether this step's write can carry a vertical rise. False when the
     *                       displacement is going through the asynchronous teleport, which applies an
     *                       absolute position with no interpolation at all — see {@link Motion#rise()}.
     *                       Including when it is going through it because the host has no in-place move
     *                       at all, which is every step of every vehicle on a server with no
     *                       Mojang-mapped adapter; {@link VehicleStepper#plan} is given that fact
     *                       expressly rather than inferring it from the displacement, because the
     *                       displacement cannot show it
     * @return the angles to show, the rise to apply, and the attitude to carry forward
     */
    @Contract(value = "_, _, _, _, _, _, _ -> new", pure = true)
    public static @NotNull Motion respond(
            @NotNull TerrainAttitude attitude,
            @NotNull TerrainSample sample,
            @NotNull VehicleProfile profile,
            @NotNull VehicleState previous,
            @NotNull VehicleState current,
            float ticks,
            boolean climbPermitted
    ) {
        // False is the identity: a vehicle the caller says nothing about is a vehicle on its surface,
        // which is what every caller written before 2.1.0 meant. This is the compatible form, and the
        // signature that did not move rather than the signature of the whole function.
        return respond(attitude, sample, profile, previous, current, ticks, climbPermitted, false);
    }

    /**
     * What the terrain does to this vehicle over this step, on the ground or off it.
     *
     * <p>See the seven-argument form for everything about the first seven arguments, which is unchanged.
     *
     * @param attitude       how the model was sitting at the end of the previous step
     * @param sample         what is under and ahead of the vehicle, or an unavailable reading
     * @param profile        how this vehicle drives, which carries both the kind and the ceilings
     * @param previous       the motion the vehicle was in before this step
     * @param current        the motion this step decided
     * @param ticks          elapsed server ticks, already clamped by the caller
     * @param climbPermitted whether this step's write can carry a vertical rise. It gates the
     *                       <em>launch</em> as well, and for the same platform reason: a step going
     *                       through the asynchronous teleport has its velocity replaced with zero by the
     *                       platform, so a launch written across one is discarded
     * @param airborne       whether the vehicle is off the surface it drives on, as
     *                       {@link VehicleStepper#isAirborne} resolved it. Read inside {@link #climb} and
     *                       nowhere else: it cancels the climb, clears the carried grade and produces the
     *                       launch, all three of which are one branch
     * @return the angles to show, the rise to apply, the launch to write, and the attitude to carry
     *         forward
     */
    @Contract(value = "_, _, _, _, _, _, _, _ -> new", pure = true)
    public static @NotNull Motion respond(
            @NotNull TerrainAttitude attitude,
            @NotNull TerrainSample sample,
            @NotNull VehicleProfile profile,
            @NotNull VehicleState previous,
            @NotNull VehicleState current,
            float ticks,
            boolean climbPermitted,
            boolean airborne
    ) {
        Objects.requireNonNull(attitude, "attitude");
        Objects.requireNonNull(sample, "sample");
        Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(previous, "previous");
        Objects.requireNonNull(current, "current");
        if (!Float.isFinite(ticks) || ticks < 0F) {
            throw new IllegalArgumentException(
                    "ticks must be finite and not negative but was " + ticks);
        }
        if (ticks == 0F) {
            // Nothing has happened. Blending over zero time is the identity and a climb advanced over
            // zero time would be a rise the vehicle got for free, which is how a loop that is asked twice
            // in one tick would climb twice as fast as one that is asked once.
            return Motion.unchanged(attitude);
        }

        final TerrainResponse response = profile.terrain();
        final VehicleKind kind = profile.kind();

        float pitchTarget = 0F;
        if (kind.followsSlope()) {
            pitchTarget += slopeTarget(response, sample);
        }
        if (kind.pitchesFromAcceleration()) {
            pitchTarget += accelerationTarget(response, profile, previous, current, ticks);
        }

        // The two drift transients, resolved BEFORE the bank target because the target reads both. See
        // #driftFlipTicksLeft and #driftOvershoot for what each one is for, and #crossesLevel for why
        // this is not just "the published side changed".
        final boolean flipping = current.isDrifting() && crossesLevel(attitude, previous, current);
        final float flipLeft = driftFlipTicksLeft(attitude, response, current, flipping, ticks);
        final float overshoot =
                driftOvershoot(attitude, response, previous, current, flipping, ticks);

        // The BANK only takes the drift blend. A hillside does not get steeper because somebody pressed
        // a key, so the pitch keeps the response's own rate — which is also what lets a test tell the
        // two apart by giving them very different values.
        final boolean drifted = previous.isDrifting() || current.isDrifting();
        final float bankBlend = drifted
                ? response.driftAngleBlendPerTick()
                : response.angleBlendPerTick();
        final float bank = blendToward(attitude.bankDegrees(),
                bankTarget(response, profile, previous, current, flipLeft, overshoot, ticks),
                bankBlend, ticks);
        final float pitch =
                blendToward(attitude.pitchDegrees(), pitchTarget, response.angleBlendPerTick(), ticks);

        return climb(attitude, sample, profile, current, bank, pitch, flipLeft, overshoot, ticks,
                climbPermitted, airborne);
    }

    /**
     * Whether this step's drift is asking the roll to go through level to reach its side.
     *
     * <h2>Why "the published side changed" was not enough, and made the waypoint near-unreachable</h2>
     * The obvious test is {@code previous.isDrifting() && previous.driftSide() != current.driftSide()},
     * and it requires the two sides to be <em>adjacent publications</em>. A human reversing a drift does
     * not produce that: releasing one steering key and pressing the other leaves at least one step in
     * which neither is down, or both are — and both of those cancel to no side at all, because
     * {@code VehicleSteering} reads a cancelled axis as zero and a drift needs a direction key. So the
     * sequence is left, <em>none</em>, right, the two sides are never neighbours, and
     * {@link TerrainResponse#driftFlipTicks()} was a configured animation that fired only if a client
     * happened to report both key changes in the same tick.
     *
     * <p>So a drift that <em>engages</em> is asked the same question geometrically instead: is the model
     * already leaning the other way. That catches the reversal through the gap — the roll is still well
     * over on the old side a step or two later, because a drift lean does not unload in one tick — and it
     * also catches the honest third case, a drift entered straight out of an ordinary turn the other way,
     * which has exactly the same level crossing to do and the same reason to unload first.
     *
     * <p>It cannot re-arm itself, which is the trap a geometric test invites: the branch is only reached
     * when the drift engages, and engaging is true for one step. A step later the previous state is
     * drifting on the new side, so the first branch answers and the countdown runs down. The threshold is
     * the rotation byte rather than an epsilon of its own, which is the one honest reading of "the model
     * is visibly not level": below it the client cannot be told the difference anyway.
     *
     * @param attitude how the model was sitting at the end of the previous step
     * @param previous the motion before this step
     * @param current  the motion this step decided, known to be drifting
     * @return whether to arm the level waypoint
     */
    private static boolean crossesLevel(
            @NotNull TerrainAttitude attitude,
            @NotNull VehicleState previous,
            @NotNull VehicleState current
    ) {
        if (previous.isDrifting()) {
            return previous.driftSide() != current.driftSide();
        }
        // Positive roll is right side down and a right-hand drift leans right, so the product is negative
        // exactly when the model is leaning away from the side it is now being asked to drift on.
        return isVisiblyDifferent(attitude.bankDegrees(), 0F)
                && attitude.bankDegrees() * current.driftSide().sign() < 0F;
    }

    /**
     * How much longer the roll is aimed at level because the drift changed sides.
     *
     * <h2>Why a reversal is a waypoint and not a bigger blend</h2>
     * This is the one of the two animations a plain blend genuinely cannot produce. Fifty-six degrees of
     * travel at the drift blend sweeps smoothly through level: the model spends most of the reversal
     * somewhere in the middle, which reads as mush rather than as a weight transfer. So a flip is modelled
     * as <em>re-entering the drift on the other side through a level waypoint</em> — for
     * {@link TerrainResponse#driftFlipTicks()} the target is exactly zero, and when the countdown expires
     * the full drift lean on the new side arrives with the entry overshoot still armed behind it.
     *
     * <p>At three ticks and a blend of 0.38 the model does not actually reach level; it unloads to a few
     * degrees of residual roll and then commits the other way, which looks better than a perfect zero
     * crossing and is why there is no separate flip blend rate to configure.
     *
     * <p>Decremented by the <strong>measured</strong> ticks, like every other countdown in this layer, so
     * a loop that ran twice in one tick does not spend the waypoint in half the time. A flip back while
     * one is already running re-arms it to the full duration rather than accumulating: the model is being
     * asked to cross level again, and the time that takes does not depend on how recently it last did.
     */
    private static float driftFlipTicksLeft(
            @NotNull TerrainAttitude attitude,
            @NotNull TerrainResponse response,
            @NotNull VehicleState current,
            boolean flipping,
            float ticks
    ) {
        if (!current.isDrifting()) {
            // Not drifting at all: there is no side to cross to, and a waypoint left armed would aim a
            // released drift at level for a few ticks, which is where it is going anyway.
            return 0F;
        }
        if (flipping) {
            return (float) response.driftFlipTicks();
        }
        return Math.max(0F, attitude.driftFlipTicksRemaining() - ticks);
    }

    /**
     * The share above the drift lean the roll is currently aimed at.
     *
     * <h2>Why an explicit transient exists at all</h2>
     * {@link #blendToward} is first-order and therefore <strong>physically cannot overshoot</strong> — it
     * closes a share of the remaining gap, so it approaches a target and never passes it. Entering a
     * drift with nothing but a bigger ceiling and a faster blend therefore reads as "the lean got
     * bigger", which is a change of degree where the requirement asks for a change of state. Aiming
     * briefly past the ceiling and letting the aim decay is what makes the entry an <em>event</em>.
     *
     * <h2>It must decay more slowly than the lean closes, and that is not a preference</h2>
     * This is the part that was wrong until it was measured. Decaying the aim at
     * {@link TerrainResponse#driftAngleBlendPerTick()} — the rate the roll is simultaneously chasing it
     * at — makes the target run away at exactly the speed the roll closes, and the arithmetic says the
     * kick then never arrives. With {@code r} the retained share of the drift blend, {@code C} the drift
     * ceiling, {@code k} the overshoot and {@code D} the gap the drift was entered from, the roll after
     * {@code n} ticks is {@code C − D·rⁿ + C·k·(1−r)·n·rⁿ⁻¹}: the transient peaks around
     * {@code n = −1/ln r}, which is while the approach term is still the larger of the two, so the sum
     * crosses {@code C} by almost nothing and then decays. On the shipped sled — 28 degrees of drift
     * lean, a drift blend of 0.38, an overshoot of 0.22, entered from a full-rate ordinary turn — the
     * peak was <strong>28.49</strong> degrees against the 28 a zero overshoot reaches. Half a degree,
     * where the key says 22% and the file's comment said six degrees. The mechanism satisfied every test
     * in this file because every one of them asserted one step, or the transient alone.
     *
     * <p>So it decays at {@link TerrainResponse#angleBlendPerTick()}, the <em>ordinary</em> rate: the
     * kick is loaded at the drift's commitment rate and unloaded at the vehicle's own settling rate,
     * which is the same asymmetry {@link #respond} already applies to the lean itself when a drift is
     * released. Still one configured number and not two, because both rates were already here. The peak
     * becomes {@code C + C·k·(1−r)·(sⁿ − rⁿ)/(s − r) − D·rⁿ} for {@code s} the ordinary retained share,
     * which for the sled is about 30 degrees — a two-degree kick that grows with the key, where before
     * the key barely moved it. A profile that configures its ordinary blend <em>faster</em> than its
     * drift blend gets the degenerate behaviour back, which is the honest answer: it has described a
     * vehicle that settles faster than it commits.
     *
     * <p>The achieved peak is strictly below {@code C·(1 + k)} either way, because every target in the
     * sequence is at most that and a first-order blend starting below a bound stays below it. That is
     * what makes {@link TerrainResponse#requireWithin}'s product a safe ceiling rather than an exact one.
     *
     * <p><strong>Held, not decayed, while a flip waypoint runs.</strong> During a flip the target is
     * level, so decaying the overshoot there would spend the kick on a crossing nobody is looking at and
     * arrive on the new side with nothing left. Held, it is spent where it was armed for.
     *
     * <p>The hold is tested against the waypoint this step was <em>handed</em> rather than the one it
     * leaves behind, and that one word is the difference between the feature working and almost working.
     * The step a waypoint expires on is precisely the step the new side's lean is first aimed at, so
     * reading the outgoing countdown would decay the kick exactly once before it was ever used — a
     * measured step of one tick against half a tick of waypoint left would land on the new side with half
     * the kick, and the figure would depend on how the remainder happened to fall.
     */
    private static float driftOvershoot(
            @NotNull TerrainAttitude attitude,
            @NotNull TerrainResponse response,
            @NotNull VehicleState previous,
            @NotNull VehicleState current,
            boolean flipping,
            float ticks
    ) {
        if (!current.isDrifting()) {
            return 0F;
        }
        final boolean engaging = !previous.isDrifting();
        if (engaging || flipping) {
            return response.driftEntryOvershoot();
        }
        if (attitude.driftFlipTicksRemaining() > 0F) {
            return attitude.driftOvershoot();
        }
        // Geometric in the tick count, exactly as #blendToward is and for the same reason: the decay has
        // to agree across step sizes or the entry would read differently on a loaded server. At the
        // ORDINARY blend, not the drift one; see the note above for the arithmetic that makes that the
        // difference between a visible kick and half a degree.
        final float retained =
                (float) Math.pow(1.0D - (double) response.angleBlendPerTick(), (double) ticks);
        final float decayed = attitude.driftOvershoot() * retained;
        return decayed == 0F ? 0F : decayed;
    }

    /**
     * The rise this step applies, and the climb state to carry forward.
     *
     * <p>Armed from the column ahead and never re-armed while one is in flight, so a staircase is climbed
     * one step per {@link TerrainResponse#stepDurationTicks()} rather than having its remaining distance
     * replaced every step — see {@link TerrainAttitude#climbPerTickBlocks()} for why the second never
     * finishes.
     *
     * <p>An unknown column ahead arms nothing and <strong>cancels nothing</strong>. A climb already in
     * flight was decided against terrain that was read, and abandoning it half-way would leave the
     * vehicle sunk into the block it was climbing onto — which is a worse answer than finishing a climb
     * whose last tick nobody re-checked.
     *
     * <h2>A climb is armed only from a reading taken this step</h2>
     * The one place {@link TerrainSample#isReused()} is consulted, and the reason that flag exists. Every
     * other term here is idempotent — an angle blended twice toward the same target is an angle that got
     * closer to it — but a rise is <em>added to the vehicle's position</em>, so arming one twice from one
     * reading is a block of height nobody measured. A reading that survives several steps, which is the
     * whole point of {@link TerrainSampleGate}, would otherwise re-arm the same step up after the climb
     * it described had already finished: the vehicle would ascend for ever while every individual
     * decision stayed correct. See {@link TerrainSample#markReused()}.
     *
     * <p>Note what this does <em>not</em> gate. A climb in flight keeps advancing on a reused reading,
     * because it was armed from one that was taken and the rise it is applying is already decided; and
     * the slope pitch is computed from a reused reading like any other, because it is a target the model
     * blends toward rather than a displacement.
     *
     * <h2>The rise is a servo against the vehicle's real y, not an increment</h2>
     * The plan — {@code remaining} and {@code perTick} — advances on its own clock, exactly as it always
     * did. What a step <em>writes</em> is the gap between where that plan says the vehicle should be and
     * where {@link TerrainSample#baseY()} says it is, so anything that moved the root in between is made
     * up on the next step instead of being lost. A vehicle that tracks the plan perfectly gets the same
     * figure either way, which is why this is a correction rather than a redesign.
     *
     * <p>It is load-bearing because <strong>the root entity has its own physics and ours is not the only
     * writer of its y</strong>. A displacement handed to the platform's in-place move is a translation,
     * not a velocity: the entity's own tick then applies gravity from a velocity that keeps growing, so
     * an open-loop climb of a quarter of a block a tick is met by a fall of 0.078, 0.155, 0.231 and 0.305
     * over the four ticks it is spread across. It nets about a quarter of a block, the vehicle never
     * clears the step, and the <em>same</em> arithmetic in water — where the fall is a fortieth of the
     * size — climbs it. That is precisely the symptom this was reported as.
     *
     * <h2>And the duration races the clearance, so the rise finishes before the face arrives</h2>
     * A climb is spread over {@link TerrainResponse#stepDurationTicks()} because a display interpolates
     * across the window it was given. But a vehicle moving at {@code v} covers {@code v · duration}
     * blocks while it rises, and if the obstacle is nearer than that the horizontal sweep hits the face
     * of it with the rise unfinished — the vehicle stops dead, loses all its speed, and only climbs on
     * whichever later step the rise happens to clear the top. So the duration is bounded by the number of
     * ticks of travel {@link TerrainSample#aheadClearanceBlocks()} leaves: a far step gets the whole
     * smooth window, a near one gets what time there is, and a step already touching gets one tick, which
     * is the unstick. The platform resolves the <em>y</em> axis of a move before the horizontal ones, so a
     * rise that is large enough in the step that reaches the face clears it within that same write.
     *
     * <h2>And a climb whose ground went away is cancelled here, which deletes a live defect</h2>
     * The airborne branch is first, before anything is armed, and it zeroes all three climb numbers. That
     * is not a feature layered on the climb — it is the repair of one. Until 2.1.0 a climb in flight was
     * deliberately not cancelled, {@link TerrainSample#baseY()} is refreshed every step, and so as the
     * vehicle fell the gap {@code plannedY − baseY} <strong>grew</strong>: {@link #commandedRise} then
     * wrote {@code min(gap, stepHeightBlocks)} for the rest of the plan, which is up to a block and a half
     * of upward shove per step, by an amount that depended on where in the climb the ground happened to
     * vanish, with nothing anywhere describing it. {@code VehicleStepper.mayCarryRise} permitted it, so it
     * reached the world.
     *
     * <p>Nothing is double-counted by converting what is left into a launch, and that is structural rather
     * than careful: this branch returns, so a step either writes a rise or writes a launch and never both.
     *
     * <h2>The grade is carried and blended here too, and that is one expression with three readers</h2>
     * The grade comes from {@link #gradeAhead}, which is the same number {@link #slopeTarget} scales the
     * model's pitch by — so the launch and the nose can never disagree about the hillside. It is
     * <em>predicted</em> rather than measured, because the only measurement available is this layer's own
     * commanded rise handed back (the control step's two position samples are both taken before the root's
     * own physics tick), which over-reads a slab grade by three quarters at cruise.
     *
     * <p>It is blended on a <strong>reused</strong> reading as well as a fresh one, which is the opposite
     * of what arming a climb does and is the right answer for the same reason the slope pitch is: a grade
     * is a target the vehicle approaches, not a displacement it receives, so approaching the same target
     * twice is approaching it twice. Moot in the regime that matters — a vehicle above a block a step
     * takes a reading on every step.
     *
     * <p>And it is cleared while airborne, which makes <strong>the grade itself the edge detector</strong>:
     * it is positive on exactly the first airborne step, because that step clears it. There is no
     * "was grounded" field to get stuck, no latch and no timeout, and a launch cannot fire twice. A launch
     * that is <em>refused</em> loses the grade too, because a later launch would be a shove mid-fall.
     */
    private static @NotNull Motion climb(
            @NotNull TerrainAttitude attitude,
            @NotNull TerrainSample sample,
            @NotNull VehicleProfile profile,
            @NotNull VehicleState current,
            float bank,
            float pitch,
            float flipLeft,
            float overshoot,
            float ticks,
            boolean climbPermitted,
            boolean airborne
    ) {
        final TerrainResponse response = profile.terrain();
        float remaining = attitude.climbRemainingBlocks();
        float perTick = attitude.climbPerTickBlocks();
        double targetY = attitude.climbTargetY();

        if (airborne) {
            // The grade coming IN, never this step's own reading: at the lip the column ahead holds no
            // surface, so TerrainSample.rise() is exactly zero and a launch read from here would be
            // nothing. The carried value is the ramp.
            //
            // Gated on the same permission the rise takes, because the platform's asynchronous teleport
            // passes a zero velocity: a launch written across a relocation is discarded, so asking for
            // one would publish a figure nobody applies.
            final double launch = climbPermitted
                    ? (double) response.launchSpeedBlocksPerTick(
                            current.forwardSpeedBlocksPerTick(), attitude.ascendingGrade())
                    : 0.0D;
            return new Motion(bank, pitch, 0.0D, launch, new TerrainAttitude(
                    bank, pitch, 0F, 0F, TerrainAttitude.NO_TARGET, flipLeft, overshoot, 0F));
        }

        // A column that holds no surface is an ABSENCE OF READING, not a reading of zero, and blending
        // toward it cost the launch most of its height.
        //
        // gradeAhead answers 0F for four different situations and only one of them is a measurement:
        // level ground genuinely ahead. The other three are "my own column is unknown", "there is a wall
        // ahead, do not nose up", and "nothing ahead holds a surface" — and that last one IS THE LIP.
        // The step that crosses it is a GROUNDED control step, so without this the carry blends the ramp
        // toward zero exactly once and the airborne step after it spends g · (1 − launchGradeBlendPerTick):
        // measured on a twenty-column 45° ramp at the shipped sled's peak speed, 0.650 of the grade at
        // the recommended blend of 0.35 and 0.805 at the 0.18 default, so an apex of 1.95 blocks where
        // the derivation says 3.15. Worse than short, it INVERTED THE DIAL — a faster blend reached the
        // lip having thrown more of the ramp away, so 0.35 jumped lower than 0.18 and an operator
        // turning the key up got less height.
        //
        // So the belief is HELD while nothing ahead can be read, and the hold cannot go stale in either
        // of the two ways that would matter: the airborne branch above clears the grade to zero as it
        // spends it, so one lip is one launch; and a launch is scaled by the speed, so a vehicle parked
        // at the edge of a cliff with a steep grade still in hand launches exactly nothing.
        //
        // Deliberately NOT a change to gradeAhead itself, which slopeTarget also reads: the nose angle
        // asks "what am I driving onto" and zero is the right answer there when the answer is nothing.
        // This asks "what was I just driving along", which is a different question about the same number.
        //
        // Clamped on top of gradeAhead's own clamp, which is belt to its braces: the blend cannot leave
        // the interval its two endpoints are in, so this only ever catches a carried value from a
        // response that has since been narrowed. The floor is what keeps a descending reading DECAYING
        // the belief rather than inverting it — a vehicle nosing over a ledge has not started climbing
        // downward.
        // KIND-AGNOSTIC ON PURPOSE, and the one thing to know before adding a second consumer. A flyer
        // over rising supported ground learns a grade here, because "what was I just driving along" has
        // an answer for anything that moves. What stops it launching is that the grade is only ever
        // SPENT inside the airborne branch above, and {@link VehicleStepper#isAirborne} is the single
        // home of the {@code followsSlope()} conjunction — stated in its own javadoc, because a
        // predicate evaluated at two sites is a predicate two sites can disagree about. So the belt here
        // is deliberately absent rather than missing: anything new that reads this value owes the same
        // gate, and putting the kind in both places would be the second site that comment refuses.
        final float grade = sample.isAheadSupported()
                ? Math.clamp(
                        blendToward(attitude.ascendingGrade(), Math.max(0F, gradeAhead(sample, response)),
                                response.launchGradeBlendPerTick(), ticks),
                        0F, TerrainResponse.MAX_GRADE)
                : attitude.ascendingGrade();

        if (remaining <= 0F && !sample.isReused() && profile.climbs()
                && sample.isSupported() && sample.isAheadSupported()
                && arrivesWithinTheClimb(sample, current, response)) {
            final double rise = sample.rise();
            if (rise > 0.0D && rise <= (double) response.stepHeightBlocks()) {
                remaining = (float) rise;
                // Both fixed once, here, for the life of this climb. See TerrainAttitude.
                perTick = remaining / climbDurationTicks(response, sample, current);
                targetY = sample.isBaseYKnown()
                        ? sample.baseY() + rise
                        : TerrainAttitude.NO_TARGET;
            }
        }

        if (remaining <= 0F || !climbPermitted) {
            return new Motion(bank, pitch, 0.0D, 0.0D, new TerrainAttitude(
                    bank, pitch, remaining, perTick, targetY, flipLeft, overshoot, grade));
        }

        final float planned = Math.min(remaining, perTick * ticks);
        final float left = remaining - planned;
        final double applied = commandedRise(planned, left, targetY, sample, response);
        return new Motion(bank, pitch, applied, 0.0D,
                left <= 0F
                        ? new TerrainAttitude(bank, pitch, 0F, 0F, TerrainAttitude.NO_TARGET,
                                flipLeft, overshoot, grade)
                        : new TerrainAttitude(bank, pitch, left, perTick, targetY,
                                flipLeft, overshoot, grade));
    }

    /**
     * Whether the vehicle will reach that step within the ticks the climb takes.
     *
     * <h2>Why a climb can be armed too early, and what it costs</h2>
     * The probe deliberately looks several columns ahead so that a step is <em>seen</em> with room to
     * spare. Starting the rise the moment it is seen is a different thing and a worse one: the climb
     * finishes while the vehicle is still over its own column, so it is left hanging a block above the
     * ground with nothing under it, and the root's own gravity — which by then has four ticks of velocity
     * behind it, about 0.3 blocks a tick — pulls it straight back down into the face it was about to
     * clear. Seeing early and rising early are not the same requirement.
     *
     * <p>So the rise starts when the travel left is the travel the rise takes. Two cases are admitted
     * regardless:
     *
     * <ul>
     *   <li><strong>No clearance was measured.</strong> There is no arrival to time against, so this is
     *       not a decision that can be made — arm, which is what every climb did before the clearance
     *       existed.</li>
     *   <li><strong>The step is in the column the vehicle is entering.</strong> There is no later moment
     *       to wait for, and a vehicle standing still against a kerb — whose travel per tick is zero, so
     *       no amount of waiting would ever satisfy the test — has to be able to get off it.</li>
     * </ul>
     *
     * <p>What remains unsolved is a vehicle that <em>slows down</em> mid-climb: it arms against the speed
     * it had, covers less ground than that, and finishes a little early. The hover is then a fraction of
     * a tick rather than several, which is the difference between a vehicle that noses into the step and
     * one that clears it.
     */
    private static boolean arrivesWithinTheClimb(
            @NotNull TerrainSample sample,
            @NotNull VehicleState current,
            @NotNull TerrainResponse response
    ) {
        final double clearance = sample.aheadClearanceBlocks();
        if (Double.isNaN(clearance) || clearance <= (double) TerrainSample.PROBE_RUN_BLOCKS) {
            return true;
        }
        final double travel = (double) Math.abs(current.forwardSpeedBlocksPerTick())
                * (double) response.stepDurationTicks();
        return clearance <= travel;
    }

    /**
     * How many ticks this climb may be spread over, which is at most how many it has.
     *
     * <p>The configured duration when there is nothing to race — no clearance was measured, or the
     * vehicle is not moving, in which case no face is approaching. Otherwise the ticks of travel the
     * clearance leaves, floored at one: a single step is the fastest a rise can be delivered anyway, and
     * it is what a vehicle already touching the step needs in order to get off it.
     *
     * <p>The speed is the one this step decided rather than the one it had, for the reason the ceilings
     * above are scaled by the achieved input: the clearance is about to be spent at the new speed. It is
     * read once, and a vehicle that accelerates during the climb may therefore arrive marginally early —
     * which costs a touch of the face on the last tick and not a stall, because the rise by then is all
     * but complete.
     */
    private static float climbDurationTicks(
            @NotNull TerrainResponse response,
            @NotNull TerrainSample sample,
            @NotNull VehicleState current
    ) {
        final float configured = (float) response.stepDurationTicks();
        final double clearance = sample.aheadClearanceBlocks();
        final float speed = Math.abs(current.forwardSpeedBlocksPerTick());
        if (Double.isNaN(clearance) || speed <= 0F) {
            return configured;
        }
        return (float) Math.clamp(clearance / (double) speed, 1.0D, (double) configured);
    }

    /**
     * The rise to write this step: the gap to where the plan says the vehicle should be.
     *
     * <p>Open loop — the planned share, exactly as before — when there is no absolute target or no
     * observation of the vehicle to compare one against. Otherwise the plan's own position after this
     * step is the target less whatever is still owed after it, and the answer is the distance from there
     * to the vehicle. Negative means something lifted the vehicle past the plan, and the answer is then
     * no rise at all while the plan still advances, so a climb helped along by buoyancy finishes early
     * rather than overshooting.
     *
     * <p>Clamped to the profile's whole step height, which keeps the permission
     * {@link VehicleStepper} computed before the terrain was consulted true: its ceiling is that same
     * step height, so a make-up term cannot push a step's displacement past the threshold that decided
     * the move could carry a rise at all.
     */
    private static double commandedRise(
            float planned,
            float left,
            double targetY,
            @NotNull TerrainSample sample,
            @NotNull TerrainResponse response
    ) {
        if (Double.isNaN(targetY) || !sample.isBaseYKnown()) {
            return planned;
        }
        final double plannedY = targetY - (double) left;
        final double gap = plannedY - sample.baseY();
        if (gap <= 0.0D) {
            return 0.0D;
        }
        return Math.min(gap, (double) response.stepHeightBlocks());
    }

    /**
     * How far the model should be rolled, given how hard it is actually turning.
     *
     * <p>Positive is the model's right side down, and the sign follows the direction it is going round:
     * a right-hand turn — which is an increasing yaw, because Minecraft measures yaw clockwise — rolls
     * the right side down, as an aircraft banks into its turn rather than away from it. Under
     * {@link ControlScheme#STRAFING} there is no turn to read, so the same reading is taken from the
     * slide: sliding to its left is going left, so it leans left.
     *
     * <h2>A drift replaces the ceiling AND the denominator, and the second half is the subtle one</h2>
     * Raising the turn rate alone produces <strong>no extra lean at all</strong>. The fraction is the yaw
     * rate achieved over the rate a full-input turn would achieve, so a vehicle turning at 1.7 times its
     * ordinary rate hands this a fraction of 1.7 — which {@link Math#clamp} eats, and the model corners
     * harder while leaning exactly as far as before. Dividing by the <em>drift</em> rate puts the fraction
     * back in {@code [-1, 1]}, which is also what keeps {@link TerrainResponse}'s own doctrine — every
     * angle is a ceiling scaled by the fraction of a full-rate input achieved — literally true rather
     * than true only outside a drift.
     *
     * <p>The lean goes <em>into</em> the turn, the same way as the ordinary bank and only further. A real
     * sliding kart loads its outside edge, which would be the other way; the requirement asks for
     * "leaning the sled even more", the genre agrees, and swinging the model the opposite way from the
     * lean it was in reads as a crash rather than as a drift.
     *
     * <p>Under {@link ControlScheme#STRAFING} only the ceiling changes and not the denominator, because
     * there is no drift strafe speed and a strafing vehicle does not yaw: such a profile's drift is
     * lean-only, which {@link VehicleProfile} documents.
     *
     * <h2>And the denominator is the SPEED-REDUCED rate, through the profile's own method</h2>
     * Both halves of the selection — the drift rate and the authority a profile keeps at speed — come
     * from {@link VehicleProfile#turnRateDegreesPerTick(float, boolean)}, which is the same call
     * {@code VehicleSolver.advance} integrates the heading with. That is deliberate and it is the whole
     * answer to this hazard: a product computed at two call sites is a product that can be computed one
     * way for the motion and another for the lean, and the symptom is a vehicle that saturates or
     * under-reads its roll with nothing in either file to point at.
     *
     * @param response  the ceilings and the drift terms
     * @param profile   the denominators
     * @param previous  the motion before this step
     * @param current   the motion this step decided, which carries the drift side
     * @param flipLeft  ticks still owed to a level waypoint, from {@link #driftFlipTicksLeft}
     * @param overshoot share above the ceiling to aim at, from {@link #driftOvershoot}
     * @param ticks     elapsed ticks, positive
     * @return the roll to blend toward, in degrees
     */
    private static float bankTarget(
            @NotNull TerrainResponse response,
            @NotNull VehicleProfile profile,
            @NotNull VehicleState previous,
            @NotNull VehicleState current,
            float flipLeft,
            float overshoot,
            float ticks
    ) {
        // A flip spends its first ticks aimed at level, so the model unloads and crosses upright instead
        // of sweeping smoothly through. Before the ceiling guard, because the answer is the same zero
        // either way and this is the cheaper question.
        if (flipLeft > 0F) {
            return 0F;
        }
        final boolean drifting = current.isDrifting();
        final float ceiling = response.bankCeilingDegrees(drifting);
        // The existing zero guard, asked of whichever ceiling is in force rather than of bankDegrees.
        // NOT widened to an ||: a profile that leans only while drifting has a zero ordinary bank, and
        // short-circuiting on that would make its drift lean unreachable. Both forms avoid the 0 / 0 that
        // VehicleProfile#requireBankIsDrivable refuses, and this one also avoids computing a fraction
        // nothing will scale.
        if (ceiling <= 0F) {
            return 0F;
        }
        final float fraction;
        // "Not strafing" rather than "is turning", which is identical over the two schemes that existed
        // before ControlScheme.FLIGHT and is the right reading for the third: a flight stick puts left and
        // right on the TURN axis, so a profile declaring that scheme without actually flying — a GROUND
        // kind, or one whose FlightResponse is NONE — leans because it is yawing. Asking the strafe speed
        // there would divide by a figure such a profile has no reason to declare, which is the 0 / 0
        // VehicleProfile#requireBankIsDrivable exists to refuse; that method asks the same condition, in
        // those words, so the check and the arithmetic cannot disagree. A profile that DOES fly never
        // reaches this method at all: VehicleStepper.plan diverts before the terrain is consulted.
        if (profile.controlScheme() != ControlScheme.STRAFING) {
            // The rate IN FORCE this step, which is the drift rate where a drift is on and the
            // speed-reduced rate at whatever speed the vehicle came into the step at. Read off
            // `previous`, because that is the same incoming speed VehicleSolver chose its own turn rate
            // from — taking it off `current` would divide by a rate this step's acceleration had already
            // changed, so a vehicle opening the throttle would under-read its lean by the difference.
            //
            // Omit the authority here and a flat-out cornering vehicle achieves the reduced rate against
            // an unreduced denominator, the fraction falls below one, and a FAST sled leans LESS than a
            // slow one — backwards, and it would break TerrainResponse's doctrine that every angle is a
            // ceiling scaled by the fraction of a full-rate input achieved. Measured on the shipped
            // sled, the unfixed form leans 6.300 degrees flat out where a parked one takes the full
            // 14.000, so this half is load-bearing and must not be reverted.
            //
            // What it does NOT buy, stated here because the first version of this comment claimed it and
            // it is measurably false: the lean carries no speed information. VehicleSteering#turn() is
            // only -1, 0 or +1 — opposing keys cancel — and both sides of this fraction are then the same
            // product of the same incoming speed, so the achieved rate equals the rate in force to the
            // bit for every input a rider can hold. The fraction is therefore always exactly ±1 or 0 and
            // the roll is the ceiling or nothing, at every speed, exactly as it was before the authority
            // existed. Measured: the worst difference between a redlined sled's bank and a motorless
            // one's over a sixty-tick corner including a drift entry and exit is 0.0 degrees. The
            // fraction can only fall below one if a future analogue steering axis, or a rate in force
            // this layer computed differently from the solver's, makes the two disagree — which is
            // precisely the hazard the one shared method exists to prevent.
            final float rate = profile.turnRateDegreesPerTick(
                    previous.forwardSpeedBlocksPerTick(), drifting);
            // Normalised, because a vehicle that crossed the ±180 seam between the two states has turned
            // a few degrees and not three hundred and sixty of them.
            final float yawRate = VehicleState.normaliseDegrees(
                    current.yawDegrees() - previous.yawDegrees()) / ticks;
            fraction = yawRate / rate;
        } else {
            fraction = -current.strafeSpeedBlocksPerTick() / profile.maxStrafeSpeedBlocksPerTick();
        }
        return Math.clamp(fraction, -1F, 1F) * ceiling * (1F + overshoot);
    }

    /**
     * The grade of the surface ahead of the vehicle, as rise over run, signed.
     *
     * <h2>One number, two readers, and that is the whole reason it exists</h2>
     * {@link #slopeTarget} multiplies it by the model's pitch ceiling and {@link #climb} blends it into
     * the grade a launch is computed from. Written out twice those two could drift apart, and the symptom
     * would be a vehicle whose nose and whose jump disagreed about the same hillside with nothing in
     * either file to point at — the hazard {@code VehicleProfile.turnRateDegreesPerTick} was extracted
     * for, and the same remedy.
     *
     * <h2>It is a prediction, and the one place that matters is stated here</h2>
     * This is the grade the vehicle is <em>about</em> to take rather than the one it achieved, so a climb
     * that was refused for being too tall, or blocked by the face of what it was climbing, over-promises.
     * That is bounded twice — by the clamp below, and by a launch being at most the speed the vehicle
     * already had — and it is deliberately preferred to a measurement, because the only measurement
     * available is this layer's own commanded rise handed back: the control step's two position samples
     * are both taken before the root entity's own physics tick, so a measured vertical is the servo's
     * output and includes the previous tick's gravity as make-up. On a slab ramp at cruise that reads 0.44
     * where the truth is 0.25.
     *
     * <p>The clamp is forty-five degrees either way, which is <strong>structure</strong>: a rise of one
     * block over a run of one block is the steepest thing a block grid expresses between two adjacent
     * columns, and anything steeper is the wall the rise test above has already refused. It is the same
     * value {@link TerrainResponse#MAX_GRADE} states for the launch, and the two are the same fact.
     *
     * @param sample   the reading, fresh or reused
     * @param response the step height, which is what decides where a slope stops being one
     * @return the grade, positive uphill and negative downhill; exactly {@code 0F} for an unknown or
     *         unsupported column pair and for a rise above the wall height
     */
    private static float gradeAhead(
            @NotNull TerrainSample sample,
            @NotNull TerrainResponse response
    ) {
        if (!sample.isSupported() || !sample.isAheadSupported()) {
            return 0F;
        }
        final double rise = sample.rise();
        final double wall = Math.max(response.stepHeightBlocks(), MIN_WALL_HEIGHT_BLOCKS);
        if (rise > wall) {
            return 0F;
        }
        final float grade = (float) (rise / sample.aheadRunBlocks());
        return Math.clamp(grade, -TerrainResponse.MAX_GRADE, TerrainResponse.MAX_GRADE);
    }

    /**
     * How far the model should be pitched to lie along the ground, given the grade ahead of it.
     *
     * <p>Negative is nose up, which is the sign the server measures pitch in, so climbing a grade gives a
     * negative pitch. A grade steeper than a wall gives zero; see the class note.
     *
     * <p>The grade itself comes from {@link #gradeAhead}, which is also what the launch reads. The
     * ceiling check stays here rather than moving into it, because a zero pitch ceiling is a statement
     * about the <em>model</em> and says nothing about the hillside: a vehicle that does not nose up may
     * still be on a ramp, and until 2.1.0 nothing else needed to know that.
     */
    private static float slopeTarget(
            @NotNull TerrainResponse response,
            @NotNull TerrainSample sample
    ) {
        if (response.slopePitchDegrees() <= 0F) {
            return 0F;
        }
        return -gradeAhead(sample, response) * response.slopePitchDegrees();
    }

    /**
     * How far the model should be pitched by its own acceleration.
     *
     * <p>Negative is nose up, so opening the throttle squats the stern and closing it noses down — which
     * is the one terrain-reactive term a vessel with no ground under it actually has. The denominator is
     * the profile's acceleration rate when the speed's magnitude is growing and its braking rate when it
     * is shrinking, matching the regimes
     * {@link pandastic.studio.models.api.vehicle.VehicleSolver} integrates in; both are required positive
     * by {@link VehicleProfile}, so neither can make this a zero over zero.
     */
    private static float accelerationTarget(
            @NotNull TerrainResponse response,
            @NotNull VehicleProfile profile,
            @NotNull VehicleState previous,
            @NotNull VehicleState current,
            float ticks
    ) {
        if (response.accelerationPitchDegrees() <= 0F) {
            return 0F;
        }
        final float change =
                (current.forwardSpeedBlocksPerTick() - previous.forwardSpeedBlocksPerTick()) / ticks;
        final boolean gaining = Math.abs(current.forwardSpeedBlocksPerTick())
                >= Math.abs(previous.forwardSpeedBlocksPerTick());
        // The accelerating denominator carries the furnace, matching the one the solver actually
        // integrated with. Without it `change / rate` exceeds one at any heat, Math.clamp eats the
        // excess, and the pitch saturates — so a hot boat stops reading its own throttle at exactly the
        // point the throttle is doing the most. Moot for a GROUND vehicle, whose kind does not pitch from
        // acceleration at all, and live for FLYER, SUBMARINE and BOAT. The braking branch is unscaled
        // because the solver's is: braking stays cold.
        final float rate = gaining
                ? profile.accelerationBlocksPerTickSquared()
                        * profile.motor().torqueFactor(current.heat())
                : profile.brakingBlocksPerTickSquared();
        return -Math.clamp(change / rate, -1F, 1F) * response.accelerationPitchDegrees();
    }

    /**
     * {@code current} moved a {@code blendPerTick} share of the way to {@code target} per tick.
     *
     * <p>Geometric in the tick count rather than linear, for the reason
     * {@link pandastic.studio.models.api.vehicle.VehicleSolver}'s friction is: closing a fraction of the
     * <em>remaining</em> difference compounds, so the exponent is the tick count and one step of two
     * ticks agrees with two steps of one. A blend of exactly {@code 1} snaps, which
     * {@link Math#pow(double, double)} gives for free as zero for any positive exponent.
     *
     * @param current      where the angle is
     * @param target       where it is being asked to go
     * @param blendPerTick the share of the remaining difference closed each tick, in {@code (0, 1]}
     * @param ticks        elapsed ticks, positive
     * @return the new angle
     */
    static float blendToward(float current, float target, float blendPerTick, float ticks) {
        final float retained = (float) Math.pow(1.0D - (double) blendPerTick, (double) ticks);
        final float blended = target + (current - target) * retained;
        // Folded for the reason TerrainAttitude folds it: an angle that blended to -0.0 is equal to
        // nothing, including to the level attitude it is indistinguishable from.
        return blended == 0F ? 0F : blended;
    }

    /**
     * Whether two angles differ by enough for a client to be able to draw the difference.
     *
     * <p>The gate on the emission, and the reason a vehicle whose lean is settling does not spend a
     * packet a tick on it. See {@link #DEGREES_PER_ROTATION_BYTE}: the wire carries a rotation as one
     * byte, so two angles that pack to the same byte are the same rotation as far as anything downstream
     * is concerned. The stored angle keeps its full precision and keeps blending, so a change below this
     * is deferred rather than discarded — it is sent on whichever later step it finally crosses a byte.
     *
     * @param degrees      one angle
     * @param otherDegrees the other
     * @return whether sending the first would show anything the second does not
     */
    @Contract(pure = true)
    public static boolean isVisiblyDifferent(float degrees, float otherDegrees) {
        return packDegrees(degrees) != packDegrees(otherDegrees);
    }

    /** {@code degrees} in the units the wire carries a rotation in. */
    private static byte packDegrees(float degrees) {
        return (byte) Math.round(degrees / DEGREES_PER_ROTATION_BYTE);
    }

    /**
     * What one step's terrain reaction decided.
     *
     * <h2>Why the rise is separate from the angles</h2>
     * Because they reach the world through different operations, and one of them has a protocol
     * constraint the other does not. The angles are a rotation written to the model; the rise is a
     * vertical displacement written to the root entity, and it is only smooth while it is small enough
     * for the client to interpolate across. That is why it is spread over
     * {@link TerrainResponse#stepDurationTicks()} and why a step going through the asynchronous teleport
     * carries none of it: a teleport applies an absolute position with no interpolation, so a block of
     * rise inside one would snap however carefully the rest was spread.
     *
     * <h2>And the launch is separate from the rise for a harder reason than that</h2>
     * They reach the world through different <em>kinds</em> of operation, not merely different calls. A
     * rise is a displacement handed to the platform's in-place move and therefore squared against the
     * local-step threshold with the horizontal; a launch is a <em>velocity</em> written into the root's
     * own pending movement, which the platform integrates itself. A step produces at most one of the two
     * — the airborne branch in {@link #climb} returns before anything can arm a rise — so they are never
     * added together, and keeping them apart is what stops a flight ever being judged a teleport.
     *
     * @param bankDegrees             how far the model should be rolled now, right side down positive
     * @param pitchDegrees            how far it should be pitched now, nose up negative
     * @param rise                    world y displacement to apply this step, in blocks; never negative,
     *                                because a vehicle going downhill falls under the server's own
     *                                gravity
     * @param launchSpeedBlocksPerTick upward speed to write into the root entity's own movement this
     *                                step, in blocks per tick; never negative, for the reason the rise is
     *                                not — a downward launch is the platform's gravity's job — and
     *                                exactly zero on all but the one step a vehicle leaves a ramp
     * @param next                    the attitude to carry into the next step
     */
    public record Motion(
            float bankDegrees,
            float pitchDegrees,
            double rise,
            double launchSpeedBlocksPerTick,
            @NotNull TerrainAttitude next
    ) {

        /**
         * A motion in the shape this record had before the launch: the same four arguments, in order.
         *
         * <p>Kept for the reason {@link #unchanged} is: every caller that scripts a motion rather than
         * receiving one means exactly this, and zero is the additive identity — the vehicle layer's own
         * write is gated on {@link #hasLaunch()}, so a motion built this way touches the root's movement
         * on no step at all.
         *
         * @param bankDegrees  see {@link #bankDegrees()}
         * @param pitchDegrees see {@link #pitchDegrees()}
         * @param rise         see {@link #rise()}
         * @param next         see {@link #next()}
         */
        public Motion(
                float bankDegrees,
                float pitchDegrees,
                double rise,
                @NotNull TerrainAttitude next
        ) {
            this(bankDegrees, pitchDegrees, rise, 0.0D, next);
        }

        public Motion {
            Objects.requireNonNull(next, "next");
            if (!Float.isFinite(bankDegrees) || !Float.isFinite(pitchDegrees)
                    || !Double.isFinite(rise) || !Double.isFinite(launchSpeedBlocksPerTick)) {
                throw new IllegalArgumentException("A terrain motion must be finite");
            }
            if (launchSpeedBlocksPerTick < 0.0D) {
                throw new IllegalArgumentException("A launch is an upward speed and cannot be negative,"
                        + " but was " + launchSpeedBlocksPerTick
                        + "; a vehicle going downward is falling under the server's own gravity, which"
                        + " is the same reason the rise cannot be negative either");
            }
        }

        /**
         * A step that changed nothing.
         *
         * @param attitude the attitude to carry forward unchanged
         * @return a motion with the attitude's own angles, no rise and no launch
         */
        @Contract(value = "_ -> new", pure = true)
        public static @NotNull Motion unchanged(@NotNull TerrainAttitude attitude) {
            Objects.requireNonNull(attitude, "attitude");
            return new Motion(attitude.bankDegrees(), attitude.pitchDegrees(), 0.0D, 0.0D, attitude);
        }

        /** Whether this step has a vertical rise to write. */
        @Contract(pure = true)
        public boolean hasRise() {
            return this.rise != 0.0D;
        }

        /**
         * Whether this step has an upward velocity to write into the root entity.
         *
         * <p>The twin of {@link #hasRise()}, and the gate the vehicle layer's one call is behind. That
         * guard is the one line in this feature whose omission is unrecoverable: writing a velocity on
         * every step would reach the root's own pending movement on every grounded tick, and a future
         * shape of this that <em>zeroed</em> the vertical rather than preserving it would stop every
         * vehicle on the server from ever accelerating downward, permanently, with nothing to point at.
         */
        @Contract(pure = true)
        public boolean hasLaunch() {
            return this.launchSpeedBlocksPerTick != 0.0D;
        }
    }
}
