package pandastic.studio.models.internal.vehicle;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.vehicle.FlightResponse;
import pandastic.studio.models.api.vehicle.MotorResponse;
import pandastic.studio.models.api.vehicle.MotorTransmission;
import pandastic.studio.models.api.vehicle.TerrainResponse;
import pandastic.studio.models.api.vehicle.TurnSide;
import pandastic.studio.models.api.vehicle.VehicleMove;
import pandastic.studio.models.api.vehicle.VehicleProfile;
import pandastic.studio.models.api.vehicle.VehicleSolver;
import pandastic.studio.models.api.vehicle.VehicleState;
import pandastic.studio.models.api.vehicle.VehicleSteering;

import java.util.Objects;

/**
 * How an aircraft answers its stick: one pure function of the state, the steering, the profile and the
 * attitude it was in.
 *
 * <h2>Why this is a second solver and not a branch inside the first</h2>
 * Because a flying vehicle's motion is a <strong>projection</strong> and a driving vehicle's is a
 * translation, and almost nothing of the ground law survives the change. There is no friction, because
 * friction is a statement about a surface; no drift, because a drift is a cornering line; no boost,
 * because the sprint key reaches no term; no climb, no step height and no terrain sample at all. A branch
 * inside {@link VehicleSolver#advance} would be the same code reading a flag on nearly every line, which
 * is exactly the shape that lets a term meant for one regime become reachable from the other — the
 * failure the airborne carry and the drift both answer with <em>"enforced by where the value is read"</em>.
 * Here the enforcement is the file boundary: no line of this class reads
 * {@link VehicleState#driftSide()} or {@link VehicleProfile#boostMultiplier()}, and no line of
 * {@link VehicleSolver} reads a {@link FlightResponse}.
 *
 * <p>It is closed form, like {@link VehicleSolver} and {@link TerrainSolver} and for their reason:
 * nothing here oscillates, so there is nothing for a substepped integrator to stabilise. Every rate is
 * multiplied by the measured tick count and every blend is geometric in it, so one step of two ticks
 * gives the same answer as two steps of one — a control loop that missed a tick produces an aircraft that
 * responded late and not one that ended up somewhere else.
 *
 * <h2>The order inside one step, and the two places it had to break a cycle</h2>
 * <ol>
 *   <li><strong>The engine first</strong>, because everything below reads this step's own power setting.
 *       {@link MotorTransmission#MANUAL} is the only transmission a flying profile may carry — the api
 *       refuses the others by name — so the heat is the blend toward the commanded fraction, taken
 *       verbatim from {@link VehicleSolver}'s own manual branch, and <strong>the heat is the
 *       throttle</strong>: the forward target is {@code heat × maxForwardSpeedBlocksPerTick}.</li>
 *   <li><strong>Then the airspeed</strong>, approached at the profile's own rates and coupled to the
 *       pitch the aircraft <em>came into the step with</em>. That incoming reading is the cycle break: the
 *       pitch below is integrated from the stick, so coupling to this step's own pitch would make the two
 *       mutually recursive, and the honest reading is the attitude the aircraft actually held while it
 *       accelerated.</li>
 *   <li><strong>Then the stall verdict</strong>, from the airspeed this step decided rather than the one
 *       it had — which is {@code TerrainSolver}'s own doctrine that every ceiling is scaled by the input
 *       actually achieved.</li>
 *   <li><strong>Then the two attitudes</strong>, elevator and aileron, each integrated from its stick at
 *       its own rate and wrapped.</li>
 *   <li><strong>Then the heading</strong>, from the roll this step produced, because a coordinated turn
 *       follows the bank the aircraft now has rather than the one it is leaving.</li>
 *   <li><strong>Then the sink</strong>, and last the projection.</li>
 * </ol>
 *
 * <h2>The motion is a projection, which is what keeps the existing thresholds true</h2>
 * The airspeed is resolved along the aircraft's own axis and then split: {@code f · cos(pitch)} across the
 * ground and {@code −f · sin(pitch)} upward, the sign following the server's own convention that a
 * negative pitch is nose up. So the step's magnitude is still {@code f} and every product this project
 * already checks against it still bounds a flying vehicle — nothing was widened and no cross-file figure
 * moved. The alternative, adding a vertical term to a full horizontal one, would make a diving aircraft's
 * step {@code f · √2} and would have needed every one of those products revisited.
 *
 * <p>The one exception is the stall sink, which genuinely is additive — a stalled aircraft falls as well
 * as travelling — and it is therefore the one flight term an operator's local-step threshold is checked
 * against, in {@code ConfigMapper} and against {@code flight.maxStallSinkBlocksPerTick}.
 *
 * <h2>The vertical is a displacement, so the root's own gravity is the consumer's problem</h2>
 * This writes {@link VehicleMove#deltaY()} and nothing else: no velocity, no {@code setVelocity}, nothing
 * the platform integrates. That keeps {@link pandastic.studio.models.api.vehicle.MoveKind#forDelta}
 * seeing exactly what it has always seen and keeps the vertical inside the same in-place write as the
 * horizontal, which is what makes it interpolate. The cost is that the platform's own
 * {@code deltaMovement.y} still accumulates on the root and converges on 3.92 blocks a tick of descent, so
 * <strong>a flying profile's root must have gravity switched off by whoever spawned it</strong>. That is
 * the consumer's by {@code VehicleBinder}'s own contract — the root's type, lifetime and gravity are the
 * caller's and this layer never creates one — and it is stated on {@link FlightResponse} where a consumer
 * will read it.
 *
 * <h2>THE GROUND IS A REGIME OF THIS SOLVER, not a hand-over to the ground one</h2>
 * An aircraft standing on something is decided <strong>here</strong>, by the four {@code offGround}
 * branches below, and never by {@link VehicleSolver#advance}. That is a decision and it was re-taken
 * deliberately when an owner asked that a grounded aeroplane "be basically like a sled, only the controls
 * differ":
 *
 * <ul>
 *   <li><strong>Two solvers alternating would read the pilot's own column as a throttle.</strong> Under
 *       {@link pandastic.studio.models.api.vehicle.ControlScheme#FLIGHT} the throttle axis <em>is</em> the
 *       elevator, so {@link VehicleSolver#advance} would accelerate a grounded aeroplane by how far its
 *       nose was pushed down. That is the exact confusion {@code VehicleProfile}'s constructor refuses a
 *       non-{@code FLIGHT} scheme by name to prevent, and alternating across a touchdown would reintroduce
 *       it one step at a time.</li>
 *   <li><strong>The boundary flickers, so it must be cheap to cross.</strong> Support is judged against a
 *       tolerance of a twentieth of a block, so a landing aeroplane crosses it several times in a second.
 *       Crossing a branch of one law costs nothing; crossing between two laws would hand the speed, the
 *       heat and the heading to a different integrator — with a friction, a drift and a boost on one side
 *       and none on the other — on consecutive steps.</li>
 *   <li><strong>What "like a sled" actually asks for is already here or is one term.</strong> The
 *       displacement reaches the world through the same collision-aware in-place write a sled's does, so a
 *       taxiing aeroplane stops at a wall and rests on the surface it is standing on; the vertical is
 *       floored at zero while supported, so it cannot be driven into the floor; and an aeroplane that has
 *       stopped flying comes down because it <em>stalls</em> and
 *       {@link FlightResponse#stallSinkBlocksPerTick()} is the vertical its own file declares. Gravity is
 *       off by this layer's requirement, so the sink is the only thing that can land it, and that is why
 *       the stall verdict must be asked with an honest support flag rather than a substituted one.</li>
 *   <li><strong>What it does NOT get is the ground path's climb</strong>, and that is stated rather than
 *       left to be discovered: a step, a slope pitch and a launch all belong to
 *       {@code TerrainSolver}, which {@code VehicleStepper.plan} diverts around for a flying profile. An
 *       aeroplane meeting a one-block kerb therefore stops at it instead of climbing it, which is what an
 *       aeroplane does.</li>
 * </ul>
 *
 * <p>So the boundary is exactly {@code offGround}, it is read in four places inside one function, and the
 * whole of the hand-over is that the nose stops being floored and the sink stops being blocked. Nothing
 * latches it and nothing times it out.
 *
 * <h2>What there is no coefficient for</h2>
 * No air drag, no induced drag, no lift, no mass, no angle of attack, no rudder, no flaps, no ground
 * effect and no autopilot. A closed throttle decays the airspeed at
 * {@link VehicleProfile#brakingBlocksPerTickSquared()}, which is the profile's own "speed falls" rate and
 * the whole of it; {@link VehicleProfile#frictionPerTick()} is deliberately <strong>unreachable</strong>
 * here rather than multiplied by something neutral, because it is documented as what a <em>coasting</em>
 * vehicle loses to a surface and in the air there is none. A reader looking for a drag coefficient finds
 * nothing instead of finding a one somebody might change.
 *
 * <h2>Nothing here is tunable</h2>
 * Every rate arrives in the {@link FlightResponse} the profile carries, every envelope in the profile
 * itself, the one threshold from configuration the caller read once, and the elapsed time from a measured
 * clock. The literals are {@code 0} and {@code 1} as the additive and multiplicative identities, and
 * {@link #HALF_TURN_DEGREES}, which is a protocol fact with its derivation beside it.
 */
public final class FlightSolver {

    /**
     * Half a turn, in degrees: the interval both attitudes are wrapped into.
     *
     * <p><strong>A protocol fact</strong>, in the category {@code VehicleState.normaliseDegrees} already
     * relies on and {@code EmissionCadence.CLIENT_TICK_HZ} is the model for. An entity's pitch and yaw
     * travel as a single byte each, so {@code 120°} and {@code −240°} are the same wire value and the
     * client's own interpolation takes the shortest path between two bytes. An aircraft that has looped
     * therefore needs no "flip the yaw and invert the roll" dance at the vertical: the renderer cannot
     * represent an unwrapped angle in the first place, so wrapping into {@code [-180, 180)} is lossless
     * rather than a simplification.
     *
     * <p>The one thing it rests on is that no single emission may carry more than half a turn, or the
     * shortest path is the wrong way round. That is already guaranteed twice over: the operator's
     * {@code flight.maxPitchRateDegreesPerTick} and {@code flight.maxRollRateDegreesPerTick} bound the
     * per-tick rotation, and a pose emission is at most one every two ticks at the shipped cadence. At the
     * recommended ceilings — six and eight degrees a tick — a full emission interval carries sixteen
     * degrees, which is under a tenth of the bound.
     *
     * <p>Made configurable it would stop being a guarantee, exactly as the client tick rate would: an
     * operator who widened it would be describing an interval the wire cannot carry.
     */
    static final float HALF_TURN_DEGREES = 180F;

    private FlightSolver() {
    }

    /**
     * What this aircraft does over {@code ticks} of elapsed time.
     *
     * @param state       where the aircraft is in its own motion: the airspeed, the heading and the engine
     * @param steering    what the pilot is holding, already resolved under
     *                    {@link pandastic.studio.models.api.vehicle.ControlScheme#FLIGHT} — so the
     *                    throttle axis is the elevator and the turn axis is the aileron
     * @param profile     how this aircraft flies, which carries the {@link FlightResponse}, the envelope
     *                    the airspeed is railed against and the angle blend the nose settles at
     * @param attitude    how the aircraft was sitting at the end of the previous step, which is where both
     *                    angles and the sink are carried. Not in the brief's own input list and
     *                    structurally required: an integrated angle has to have something to integrate
     *                    from, and nothing else in the pipeline holds one
     * @param ticks       elapsed server ticks, already clamped by the caller. Zero leaves everything
     *                    exactly as it was, which is the honest answer to "no time has passed"
     * @param stokeDemand the power setting, from {@code Vehicle.stokeMotor(float)} as the caller read it
     *                    once. Clamped into {@code [0, 1]} before use, for
     *                    {@link VehicleSolver#advance}'s reason
     * @param offGround   whether the platform says the root is <em>not</em> standing on anything, from
     *                    {@code VehicleSample.onGround()} as read at the top of the step. The raw
     *                    observation and deliberately not {@code VehicleStepper.isAirborne}'s verdict,
     *                    which is {@code false} for every flying kind by its own
     *                    {@code followsSlope()} term — an aircraft has no surface to leave, which is
     *                    exactly why that predicate answers about something else
     * @param restSpeedBlocksPerTick the configured speed below which this layer stops writing positions.
     *                    The one value from a file this solver reads, and it reads it for the fixed-point
     *                    reason {@code VehicleStepper.settle} exists: a geometric blend approaches zero
     *                    and never arrives, so a sink that has decayed below what a client could be shown
     *                    would otherwise cost a position write every tick for ever
     * @return the displacement with its signed vertical, and the attitude and angles to carry forward
     * @throws IllegalArgumentException if {@code ticks} is negative or not finite, or if
     *                                  {@code stokeDemand} is not finite
     */
    @Contract(value = "_, _, _, _, _, _, _, _ -> new", pure = true)
    public static @NotNull Flight fly(
            @NotNull VehicleState state,
            @NotNull VehicleSteering steering,
            @NotNull VehicleProfile profile,
            @NotNull TerrainAttitude attitude,
            float ticks,
            float stokeDemand,
            boolean offGround,
            float restSpeedBlocksPerTick
    ) {
        // Zero is the additive identity of the one term it feeds, so this form is bit-for-bit what it
        // always was.
        return fly(state, steering, profile, attitude, ticks, stokeDemand, offGround,
                restSpeedBlocksPerTick, 0F);
    }

    /**
     * What this aircraft does over {@code ticks} of elapsed time, with an outside impulse to its engine.
     *
     * <p>See the eight-argument form for everything about the first eight arguments, which is unchanged.
     *
     * @param state       where the aircraft is in its own motion
     * @param steering    what the pilot is holding, resolved under {@code ControlScheme.FLIGHT}
     * @param profile     how this aircraft flies
     * @param attitude    how it was sitting at the end of the previous step
     * @param ticks       elapsed server ticks, already clamped by the caller
     * @param stokeDemand the power setting, which under this scheme is the throttle
     * @param offGround   whether the platform says the root is not standing on anything
     * @param restSpeedBlocksPerTick the configured speed below which this layer stops writing positions
     * @param heatImpulse a signed fraction of full scale something outside this layer has delivered this
     *                    step, from {@code Vehicle.addHeat(float)} as the caller drained it once. Read on
     *                    <strong>exactly two lines</strong> below, exactly as {@link VehicleSolver#advance}
     *                    reads it, so it reaches the power setting and nothing else — not the elevator, not
     *                    the aileron, not the stall verdict, not the rail. Under this scheme the heat
     *                    <em>is</em> the throttle, so an impulse is a shove of thrust that the blend
     *                    reclaims toward the commanded fraction at
     *                    {@code MotorResponse.manualHeatBlendPerTick()}. Must be finite
     * @return the displacement with its signed vertical, and the attitude and angles to carry forward
     * @throws IllegalArgumentException if {@code ticks} is negative or not finite, or if
     *                                  {@code stokeDemand} or {@code heatImpulse} is not finite
     */
    @Contract(value = "_, _, _, _, _, _, _, _, _ -> new", pure = true)
    public static @NotNull Flight fly(
            @NotNull VehicleState state,
            @NotNull VehicleSteering steering,
            @NotNull VehicleProfile profile,
            @NotNull TerrainAttitude attitude,
            float ticks,
            float stokeDemand,
            boolean offGround,
            float restSpeedBlocksPerTick,
            float heatImpulse
    ) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(steering, "steering");
        Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(attitude, "attitude");
        if (!Float.isFinite(ticks) || ticks < 0F) {
            throw new IllegalArgumentException(
                    "ticks must be finite and not negative but was " + ticks);
        }
        if (!Float.isFinite(stokeDemand)) {
            // Refused rather than folded to zero, for VehicleSolver's reason: a commanded power of "not a
            // number" is a caller's bug, and a silent zero would read as the engine having quit.
            throw new IllegalArgumentException("stokeDemand must be finite but was " + stokeDemand);
        }
        if (!Float.isFinite(heatImpulse)) {
            // And the same refusal again: a non-finite impulse would reach the heat, which VehicleState
            // refuses by name, so the aircraft would throw out of the step rather than at the deliverer.
            throw new IllegalArgumentException("heatImpulse must be finite but was " + heatImpulse);
        }
        if (ticks == 0F) {
            // Nothing has happened. Integrating an angle over zero time is the identity and inventing a
            // displacement for a held stick would make the aircraft's motion depend on how often it was
            // asked rather than on how long it flew.
            return new Flight(VehicleMove.still(state), TerrainSolver.Motion.unchanged(attitude));
        }

        final FlightResponse flight = profile.flight();
        final MotorResponse motor = profile.motor();
        final TerrainResponse terrain = profile.terrain();

        // 1. THE ENGINE. Verbatim the manual branch of VehicleSolver.advance, because under this scheme
        // the heat IS the throttle: the forward and back keys are the elevator, so there is no key left
        // for power and Vehicle.stokeMotor is the only lever. VehicleProfile refuses an automatic furnace
        // on a flying profile by name rather than letting this read a gain derived from the elevator.
        final float heatBefore = state.heat();
        final float blendedHeat = blendToward(heatBefore, clampUnit(stokeDemand),
                motor.manualHeatBlendPerTick(), ticks);
        // THE FIRST OF THE TWO LINES THE OUTSIDE IMPULSE IS READ ON: after the blend and before the
        // airspeed, which is VehicleSolver's own ordering — a shove of thrust has to help the step it was
        // delivered on. With a zero impulse this is the identity, since a blend between two values in
        // [0, 1] is already in [0, 1].
        final float heat = clampUnit(blendedHeat + heatImpulse);
        // The rate the law produced, divided by the step, which is the formulation VehicleState documents
        // and a rider HUD reads. The blend cannot overshoot its own clamp — the target is already clamped
        // and a first-order blend never passes it — so the blend's half of this figure and the heat it
        // produced agree exactly; the impulse's half is published BEFORE the unit clamp, which is that
        // field's documented contract and the reason it is added here rather than differenced out of the
        // heat. THE SECOND OF THE TWO LINES.
        final float heatRate = ((blendedHeat - heatBefore) + heatImpulse) / ticks;

        // 2. THE AIRSPEED, against the incoming pitch. See the class note for why that reading and not
        // this step's: coupling to an angle this step is about to integrate is a cycle, and the pitch the
        // aircraft held through the step is the honest input anyway.
        final float pitchBefore = attitude.pitchDegrees();
        final float speed = airspeed(state, profile, flight, heat, pitchBefore, ticks);

        // 3. THE STALL VERDICT, from the speed this step decided. A stall on the runway is a stationary
        // aeroplane rather than an emergency, which is why the airborne term is inside the response's own
        // predicate rather than written out here.
        final boolean stalled = flight.isStalled(speed, offGround);

        // 4. THE TWO ATTITUDES, and they answer the runway differently on purpose. The aileron is the
        // nosewheel while the gear is down, so the roll settles at the model's own rate — an aeroplane
        // sitting on the tarmac at forty degrees of bank is the thing that branch exists to prevent. The
        // ELEVATOR is not the same question and must not share the answer: rotating is how an aeroplane
        // leaves the ground, so a nose pinned to level on every supported step is an aeroplane that can
        // only ever taxi. See #groundedPitch.
        final float pitch = offGround
                ? stalledPitch(flight, terrain, pitchBefore, steering, speed, ticks)
                : groundedPitch(flight, terrain, pitchBefore, steering, speed, ticks);
        final float roll = offGround
                ? bank(flight, attitude.bankDegrees(), steering, ticks)
                : TerrainSolver.blendToward(
                        attitude.bankDegrees(), 0F, terrain.angleBlendPerTick(), ticks);

        // 5. THE HEADING. A coordinated turn off the roll this step produced while flying, and the ground
        // turn rate while not: a taxiing aeroplane steers with its nosewheel at the rate the profile
        // already declares, which is the same method VehicleSolver.advance integrates a car's heading with
        // and therefore cannot disagree with it.
        final float yaw = VehicleState.normaliseDegrees(offGround
                ? state.yawDegrees() + flight.yawFollowsBankDegreesPerTick()
                        * (float) Math.sin(Math.toRadians((double) roll)) * ticks
                : state.yawDegrees() + steering.turn()
                        * profile.turnRateDegreesPerTick(speed, false) * ticks);

        // 6. THE SINK, toward the response's figure while stalled and toward nothing otherwise — the same
        // rate either way, so recovery is a thing with a duration rather than a switch. Snapped to exactly
        // zero below the rest threshold, which is the fixed point: a geometric blend never arrives.
        final float sinkTarget = stalled ? flight.stallSinkBlocksPerTick() : 0F;
        final float blended = TerrainSolver.blendToward(
                attitude.stallSinkBlocksPerTick(), sinkTarget, flight.stallSinkBlendPerTick(), ticks);
        final float sink = blended < restSpeedBlocksPerTick ? 0F : blended;

        // 7. THE PROJECTION. The airspeed resolved along the aircraft's own axis, so the step's magnitude
        // is the airspeed and every existing threshold still bounds it; see the class note. The sink is
        // the one additive term and the one with a cross-file product of its own.
        final double pitchRadians = Math.toRadians((double) pitch);
        final float horizontal = speed * (float) Math.cos(pitchRadians);
        // Negative pitch is nose up in the server's own convention, so the minus is what makes a nose-up
        // attitude a climb. Grounded, the vertical is floored at zero: an aeroplane on the ground must not
        // be driven into the floor, and what holds it down is the platform's own collision rather than a
        // term of ours.
        final double climb = -(double) speed * Math.sin(pitchRadians) - (double) sink;
        final double vertical = offGround ? climb : Math.max(0.0D, climb);

        final double heading = Math.toRadians((double) yaw);
        final double distance = (double) horizontal * ticks;
        // No side, no strafe and no boost timer, and all three are facts rather than omissions: a drift
        // needs a cornering line, no scheme gives a flying profile a strafe axis, and the boost key reaches
        // no term here at all — so a timer of exactly zero is the honest "ready", which is what an unused
        // key is. A consumer's HUD therefore reads a flying vehicle's boost as available and correctly so.
        final VehicleState next = new VehicleState(speed, 0F, yaw, TurnSide.NONE, heat, heatRate, 0F);
        final VehicleMove move = new VehicleMove(
                // Minecraft yaw grows clockwise from +Z, so the facing is (-sin, cos) — the same
                // convention VehicleSolver projects into, which is what makes an aircraft and a car agree
                // about which way forward is. There is no strafe component, because no scheme gives a
                // flying profile one: ControlScheme.FLIGHT zeroes that axis.
                -distance * Math.sin(heading),
                vertical * ticks,
                distance * Math.cos(heading),
                yaw,
                next);
        return new Flight(move, new TerrainSolver.Motion(roll, pitch, 0.0D, 0.0D,
                new TerrainAttitude(roll, pitch, 0F, 0F, TerrainAttitude.NO_TARGET, 0F, 0F, 0F, sink)));
    }

    /**
     * The airspeed this step, approached at the profile's rates and coupled to the pitch it was held at.
     *
     * <h2>Three things that are deliberately absent</h2>
     * There is no friction branch, no boost and no drift. {@link VehicleProfile#frictionPerTick()} is a
     * statement about a surface; the sprint key reaches nothing; and a drift is a cornering line a
     * projection has no concept of. All three are <em>unreachable</em> rather than multiplied by a neutral
     * value, which is the discipline the airborne carry states and the only thing that stops a future
     * air-drag term being added unnoticed.
     *
     * <p>What <em>is</em> reached is the furnace, both ways: the gaining branch carries
     * {@link MotorResponse#torqueFactor(float)} and both rails carry
     * {@link VehicleProfile#hottestForwardSpeedBlocksPerTick()} — the same two expressions
     * {@link VehicleSolver} uses, called rather than restated, so no cross-file product computed anywhere
     * in this project moves because an aircraft exists.
     *
     * <p>The regime predicate is {@code speed × (target − speed) >= 0}, which is
     * {@link VehicleSolver}'s own and answers the one case that matters here: with the throttle closed the
     * target is zero, the product is {@code −speed²}, and the airspeed therefore decays at the braking
     * rate rather than at an acceleration. That is the whole of the drag model and the class note says so.
     *
     * @param state    the motion coming into this step
     * @param profile  the rates, the rails and the furnace
     * @param flight   the coupling coefficient
     * @param heat     this step's own power setting, which is the throttle
     * @param pitchDegrees the attitude the aircraft held through the step
     * @param ticks    elapsed ticks, positive
     * @return blocks per tick, railed to the profile's own envelope
     */
    @Contract(pure = true)
    private static float airspeed(
            @NotNull VehicleState state,
            @NotNull VehicleProfile profile,
            @NotNull FlightResponse flight,
            float heat,
            float pitchDegrees,
            float ticks
    ) {
        final MotorResponse motor = profile.motor();
        final float speed = state.forwardSpeedBlocksPerTick();
        // The heat IS the throttle: a full furnace asks for the top speed and an idle one asks for a stop.
        // Linear in it and nothing else — deliberately NOT also scaled by MotorResponse#speedFactor, which
        // would be the throttle multiplying itself and would make the target quadratic in the one figure a
        // pilot is holding. So heatSpeedMultiplier reaches an aircraft's rail and not its target, which is
        // MotorResponse's own "a term the transmission does not honour is carried and ignored" rather than
        // a key nothing reads: the rail is where the cross-file product against the server's own step
        // thresholds is taken, so the figure is read and bounded exactly as it is for a car.
        final float target = heat * profile.maxForwardSpeedBlocksPerTick();
        final boolean gaining = speed * (target - speed) >= 0F;
        final float rate = gaining
                ? profile.accelerationBlocksPerTickSquared() * motor.torqueFactor(heat)
                : profile.brakingBlocksPerTickSquared();
        final float step = rate * ticks;
        final float approached = target > speed
                ? Math.min(target, speed + step)
                : Math.max(target, speed - step);
        // The coupling: a dive buys speed and a climb costs it, scaled by the sine of the attitude so a
        // level aircraft gains nothing by arithmetic rather than by a threshold. Positive pitch is nose
        // down, so the sign needs no flip.
        final float coupled = approached + flight.speedCouplingBlocksPerTickSquared()
                * (float) Math.sin(Math.toRadians((double) pitchDegrees)) * ticks;
        // The profile's own two rails, exactly as the ground path's are — so the fastest step an aircraft
        // can take is the fastest step this profile could ever take, and every product already checked
        // against that figure still holds.
        return Math.clamp(coupled,
                -profile.maxReverseSpeedBlocksPerTick() * motor.heatSpeedMultiplier(),
                profile.hottestForwardSpeedBlocksPerTick());
    }

    /**
     * The nose this step: integrated from the elevator, then dropped if the aircraft has stopped flying.
     *
     * <p>The rate comes from {@link FlightResponse#pitchRateDegreesPerTick(float, boolean)} rather than
     * from the component, which is the discipline {@link VehicleProfile#turnRateDegreesPerTick(float,
     * boolean)} was extracted for: the stall authority is applied in one place, so a test and the solver
     * cannot compute the rate in force differently.
     *
     * <p>The drop is a blend toward {@link FlightResponse#stallNoseDropPitchDegrees()} at the profile's
     * own {@link TerrainResponse#angleBlendPerTick()}, and that is a deliberate reuse rather than a
     * missing key. That key already means "the share of the remaining difference to an angle this model
     * closes each tick", which is exactly the question; a {@code stallNoseDropBlendPerTick} would be the
     * same sentence in a second place. {@link TerrainResponse#NONE}'s value is {@code 1F}, which snaps —
     * the honest answer for an airframe that has declared no angle dynamics at all.
     *
     * <p>The drop is applied <em>after</em> the stick, so a pilot fighting a stall still moves the nose at
     * the authority they have left rather than having the stick ignored. Both are first-order, so the two
     * compose into "the nose falls unless you hold it up", which is what a stall is.
     */
    @Contract(pure = true)
    private static float stalledPitch(
            @NotNull FlightResponse flight,
            @NotNull TerrainResponse terrain,
            float pitchBefore,
            @NotNull VehicleSteering steering,
            float speed,
            float ticks
    ) {
        // The convention: the forward key pitches the nose DOWN unless the airframe inverts the stick, and
        // positive pitch is nose down in the sign the server measures it in — so an uninverted stick needs
        // no negation at all. One flag rather than a signed rate, because a rate is a magnitude.
        final float stick = flight.pitchStickInverted()
                ? -steering.throttle()
                : steering.throttle();
        final float moved = pitchBefore
                + stick * flight.pitchRateDegreesPerTick(speed, true) * ticks;
        if (!flight.isStalled(speed, true)) {
            return wrapDegrees(moved);
        }
        return wrapDegrees(TerrainSolver.blendToward(
                moved, flight.stallNoseDropPitchDegrees(), terrain.angleBlendPerTick(), ticks));
    }

    /**
     * The nose this step while the aircraft is standing on something: the elevator, and a return to level
     * only while it is centred.
     *
     * <h2>Why the runway does not pin the nose, which is what stopped every aircraft taking off</h2>
     * This branch used to be {@code blendToward(pitchBefore, 0F, angleBlendPerTick, ticks)} with no stick
     * term at all, on the reading that "on the runway neither stick has anything to move". That is true of
     * the <strong>aileron</strong>, which is the nosewheel while the gear is down, and it is false of the
     * elevator: rotating is how an aeroplane leaves the ground. With the nose pinned to level the vertical
     * this solver commands is {@code −f·sin(0) = 0} at every airspeed, so a grounded aircraft accelerates,
     * brakes, taxis and <em>cannot climb</em> — which is the whole of "no podías despegar" and is why it
     * reads as a very fast lawnmower rather than as a broken coefficient.
     *
     * <p>It mattered for the life of every aircraft rather than for its first few seconds because the
     * support flag was being substituted for a weightless root; see {@code EntityVehicleHost.readInto}. The
     * two repairs are independent and both are needed: one makes this branch exitable, the other stops it
     * being the only branch.
     *
     * <h2>Why the return is gated on the stick, exactly as {@link #bank} is</h2>
     * A return that ran while the elevator was held would fight it, and the nose would rotate at less than
     * the rate the airframe's own file states. Gated, the aeroplane holds the attitude the pilot set and
     * eases back to level when they let go, at {@link TerrainResponse#angleBlendPerTick()} — the key that
     * already means "the share of the remaining difference to an angle this model closes each tick", so no
     * second rate describes the same sentence.
     *
     * <p>No stall term, and that is arithmetic rather than an omission: {@link FlightResponse#isStalled}
     * takes the airborne flag, this branch is the one where it is {@code false}, and a stall on the runway
     * is therefore a stationary aeroplane rather than an emergency. The pilot has the full rate here, which
     * is correct — an elevator on the ground is as effective as the airflow over it, and the airflow is
     * what {@code f} already is.
     */
    @Contract(pure = true)
    private static float groundedPitch(
            @NotNull FlightResponse flight,
            @NotNull TerrainResponse terrain,
            float pitchBefore,
            @NotNull VehicleSteering steering,
            float speed,
            float ticks
    ) {
        // The same resolution #stalledPitch makes, and for the same reason: one flag rather than a signed
        // rate, because a rate is a magnitude and which way a stick points is not.
        final float stick = flight.pitchStickInverted()
                ? -steering.throttle()
                : steering.throttle();
        if (stick == 0F) {
            return wrapDegrees(
                    TerrainSolver.blendToward(pitchBefore, 0F, terrain.angleBlendPerTick(), ticks));
        }
        return wrapDegrees(
                pitchBefore + stick * flight.pitchRateDegreesPerTick(speed, false) * ticks);
    }

    /**
     * The roll this step: integrated from the aileron, and returned toward level only while it is centred.
     *
     * <h2>Why the return is gated on the stick rather than applied always</h2>
     * Because a return that ran while the aileron was held would fight it, and the aircraft would roll at
     * less than the rate its own file states — a term quietly subtracting from another term, which is the
     * shape this project refuses. Gated, {@link FlightResponse#levelRollReturnBlendPerTick()} is exactly
     * what its name says: what the airframe does when the pilot lets go. At zero it does nothing, by
     * arithmetic, and the aircraft holds the bank it was given, which is what an aerobatic airframe is.
     *
     * <p>Positive is the model's right side down, the same sign {@code TerrainSolver.bankTarget} uses, and
     * a right-hand aileron rolls right — so the stick passes straight through. That is what makes the
     * coordinated turn's {@code sin(roll)} yaw the same way the pilot is rolling.
     */
    @Contract(pure = true)
    private static float bank(
            @NotNull FlightResponse flight,
            float bankBefore,
            @NotNull VehicleSteering steering,
            float ticks
    ) {
        if (steering.turn() == 0F) {
            return wrapDegrees(TerrainSolver.blendToward(
                    bankBefore, 0F, flight.levelRollReturnBlendPerTick(), ticks));
        }
        return wrapDegrees(bankBefore + steering.turn() * flight.rollRateDegreesPerTick() * ticks);
    }

    /**
     * {@code degrees} folded into {@code [-180, 180)}.
     *
     * <p>{@code VehicleState.normaliseDegrees}' arithmetic, applied to the two attitudes it does not
     * cover: that one is published on the state and normalises the heading, while these two live in the
     * attitude. Repeated rather than shared because the api's is a static on a record this layer must not
     * route an internal angle through, and it is three lines.
     *
     * <p>See {@link #HALF_TURN_DEGREES} for why wrapping is lossless here and why a looping aircraft needs
     * no flip at the vertical.
     */
    @Contract(pure = true)
    static float wrapDegrees(float degrees) {
        return VehicleState.normaliseDegrees(degrees);
    }

    /**
     * {@code current} moved a {@code blendPerTick} share of the way to {@code target} per tick.
     *
     * <p>{@link TerrainSolver#blendToward} with the heat's own semantics rather than an angle's, which is
     * why it is not that method: the furnace's blend comes from {@link MotorResponse} and is in
     * {@code (0, 1]} by its own constructor, so the degenerate zero an angle blend has to tolerate cannot
     * arrive here. Geometric in the tick count for the reason every blend in this project is.
     */
    @Contract(pure = true)
    private static float blendToward(float current, float target, float blendPerTick, float ticks) {
        final float retained = (float) Math.pow(1.0D - (double) blendPerTick, (double) ticks);
        return current + (target - current) * (1F - retained);
    }

    /** {@code value} folded into the unit range a power setting is measured in. */
    @Contract(pure = true)
    private static float clampUnit(float value) {
        return Math.clamp(value, 0F, 1F);
    }

    /**
     * What one flight step decided.
     *
     * <h2>Two values rather than one, because they reach the world through different operations</h2>
     * The move is handed to the platform's in-place write and the motion is handed to the renderer, which
     * is exactly the split {@link TerrainSolver.Motion} already makes between a rise and an angle — so the
     * second component is that record rather than a new one, and {@code VehicleStepper.Plan} needs no new
     * shape to carry a flying step. Its {@code rise} and {@code launchSpeedBlocksPerTick} are both exactly
     * zero on every flying step: the vertical is in the move, where the client can interpolate across it,
     * and an aircraft does not launch off ramps.
     *
     * @param move   the displacement with its signed vertical, the heading, and the state to carry forward
     * @param motion the two angles to show and the attitude to carry forward, with no rise and no launch
     */
    public record Flight(
            @NotNull VehicleMove move,
            @NotNull TerrainSolver.Motion motion
    ) {

        public Flight {
            Objects.requireNonNull(move, "move");
            Objects.requireNonNull(motion, "motion");
        }
    }
}
