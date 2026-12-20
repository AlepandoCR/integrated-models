package pandastic.studio.models.internal.vehicle;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.render.EmissionCadence;
import pandastic.studio.models.api.vehicle.MoveKind;
import pandastic.studio.models.api.vehicle.RiderIntent;
import pandastic.studio.models.api.vehicle.TurnSide;
import pandastic.studio.models.api.vehicle.VehicleMove;
import pandastic.studio.models.api.vehicle.VehicleProfile;
import pandastic.studio.models.api.vehicle.VehicleSolver;
import pandastic.studio.models.api.vehicle.VehicleState;
import pandastic.studio.models.api.vehicle.VehicleSteering;

import java.util.Objects;

/**
 * One control step, decided and not applied: the whole of a vehicle's per-tick thinking as a pure
 * function.
 *
 * <h2>Why deciding and applying are separated</h2>
 * Because applying touches the world and deciding does not, and the half that contains every judgement
 * is the half that does not. Everything a vehicle can get wrong lives here — how much elapsed time to
 * trust, whether the rider's keys mean turn or slide, how fast the result may be, whether the resulting
 * displacement is small enough to write in place, whether the vehicle has stopped — and all of it is a
 * function from four values to one record. {@link VehicleImpl} is then a dispatcher: it reads a clock,
 * calls this, and performs the one operation the answer names.
 *
 * <p>That split is what makes the riskiest feature in the project testable without a server. A test
 * drives this with a scripted elapsed time and a scripted bitfield and asserts on the plan, including
 * the teleport decision, which is the thing most expensive to get wrong and least visible when it is.
 *
 * <h2>Elapsed time is measured, never assumed</h2>
 * A repeating task's period is a request. The scheduler drops missed iterations rather than replaying
 * them, so after any stall one step sees the whole gap — and a step that multiplies its nominal period by
 * one instead of asking the clock makes every vehicle on a loaded server travel a distance that depends
 * on the load. So the elapsed nanoseconds come in from outside and are converted here, with the gap
 * clamped by configuration rather than trusted: integrating a five-second gap faithfully puts a vehicle
 * through whatever was in the way, and losing the distance is the lesser failure.
 *
 * <h2>Resting is a fixed point, deliberately</h2>
 * Friction is geometric, so a coasting vehicle approaches zero speed and never arrives. Left alone it
 * writes a position every tick forever for a displacement no client could resolve. So a coasting vehicle
 * whose speed has fallen below the configured rest threshold is snapped to a stop, which makes
 * {@link Plan#isIdle()} stable rather than almost-true — and only while the rider is asking for nothing,
 * because snapping a vehicle that is being driven would stop it from ever starting if its acceleration
 * were below the threshold.
 */
public final class VehicleStepper {

    /**
     * Nanoseconds in one server tick.
     *
     * <p><strong>A protocol fact, derived rather than restated.</strong> The server and the client run
     * the same tick rate — that is what makes a display entity consume its pending-update flags once per
     * server tick's worth of time — and {@link EmissionCadence#CLIENT_TICK_HZ} is where this project
     * already declares it. Deriving from it means the two cannot drift apart, and an operator cannot be
     * offered a key whose only effect would be to make every speed in {@code vehicle.yml} mean something
     * other than what it says.
     */
    static final long NANOS_PER_TICK = 1_000_000_000L / EmissionCadence.CLIENT_TICK_HZ;

    private VehicleStepper() {
    }

    /**
     * What this step should do, for a vehicle with no terrain reaction.
     *
     * <p>The shape this method had before the terrain layer, kept because most of what a vehicle does is
     * decided without reference to what it is driving over, and a caller with nothing to say about the
     * ground should not have to invent a sample. It plans against {@link TerrainAttitude#LEVEL} and a
     * reading that was never taken, which produces a plan whose terrain motion is inert.
     *
     * @param state        where the vehicle is in its own motion
     * @param intent       the keys the rider is holding; {@link RiderIntent#NONE} when there is no rider
     * @param profile      how this vehicle drives
     * @param settings     the clamps and thresholds in force, read once for the whole step
     * @param elapsedNanos nanoseconds since the previous step, from a monotonic clock. Zero or negative
     *                     yields a plan that does nothing, which is the honest answer to "no time has
     *                     passed" and the right one for the first step after a vehicle is created
     * @return the resolved steering, the decided move, and how it has to be applied, for a host whose
     *         in-place move works — see the eight-argument form for why that has to be said
     */
    @Contract(value = "_, _, _, _, _ -> new", pure = true)
    public static @NotNull Plan plan(
            @NotNull VehicleState state,
            @NotNull RiderIntent intent,
            @NotNull VehicleProfile profile,
            @NotNull VehicleSettings settings,
            long elapsedNanos
    ) {
        // A freshly constructed sample is an unavailable one, which is exactly the right input here: no
        // column was read, so nothing is armed and nothing is cancelled.
        return plan(state, intent, profile, settings, elapsedNanos,
                TerrainAttitude.LEVEL, new TerrainSample());
    }

    /**
     * What this step should do.
     *
     * <h2>The order inside one step, and why the terrain comes after the motion</h2>
     * The ceilings in a {@link pandastic.studio.models.api.vehicle.TerrainResponse} are scaled by the
     * input actually achieved — the yaw rate reached, the speed change made — so the terrain reaction is
     * a function of the motion this step decided and not of the keys that asked for it. Reversed, the
     * lean would be taken from what the rider wanted rather than from what the vehicle did, and a vehicle
     * holding a turn against its own speed limit would lean as though it were turning at full rate.
     *
     * <h2>The vertical rise, and why it decides nothing about the kind of move</h2>
     * A rise is folded into the move's {@code deltaY} <strong>before</strong> the kind is taken, so a
     * vehicle that is only climbing — no horizontal displacement at all — still gets a
     * {@link MoveKind#LOCAL} write rather than being judged idle. But the permission to climb is decided
     * <em>before</em> the terrain is consulted, from the horizontal displacement plus the largest rise
     * this step could possibly produce, so the answer cannot be withdrawn afterwards. A climb that was
     * granted and then taken back would have to be pushed into the attitude again, and a rise applied in
     * part and remembered in full is how a vehicle ends up sunk into the block it climbed.
     *
     * @param state        where the vehicle is in its own motion
     * @param intent       the keys the rider is holding; {@link RiderIntent#NONE} when there is no rider
     * @param profile      how this vehicle drives, including its kind and its terrain ceilings
     * @param settings     the clamps and thresholds in force, read once for the whole step
     * @param elapsedNanos nanoseconds since the previous step, from a monotonic clock
     * @param attitude     how the model was sitting at the end of the previous step
     * @param terrain      what the owning region read of the ground under and ahead of the vehicle, or an
     *                     unavailable reading
     * @return the resolved steering, the decided move, how it has to be applied, and what the terrain
     *         does to the model, for a host whose in-place move works
     */
    @Contract(value = "_, _, _, _, _, _, _ -> new", pure = true)
    public static @NotNull Plan plan(
            @NotNull VehicleState state,
            @NotNull RiderIntent intent,
            @NotNull VehicleProfile profile,
            @NotNull VehicleSettings settings,
            long elapsedNanos,
            @NotNull TerrainAttitude attitude,
            @NotNull TerrainSample terrain
    ) {
        // An available in-place move, which is what a caller with no host to ask is really saying: the
        // threshold in the settings is then the only thing that decides between the two ways of moving,
        // which is the shape this method had before the capability was threaded through it.
        return plan(state, intent, profile, settings, elapsedNanos, attitude, terrain, true);
    }

    /**
     * What this step should do on a host that may or may not be able to write a displacement in place,
     * with nothing stoking the motor.
     *
     * <p>The shape this method had before {@link pandastic.studio.models.api.vehicle.Vehicle#stokeMotor}
     * existed. Zero is the identity rather than a chosen value: it is ignored outright by an
     * {@link pandastic.studio.models.api.vehicle.MotorTransmission#AUTOMATIC} motor, which is every motor
     * in this project's own configuration, and on a manual one it is the honest reading — a furnace
     * nobody stokes goes out.
     *
     * @param state              where the vehicle is in its own motion
     * @param intent             the keys the rider is holding
     * @param profile            how this vehicle drives
     * @param settings           the clamps and thresholds in force, read once for the whole step
     * @param elapsedNanos       nanoseconds since the previous step, from a monotonic clock
     * @param attitude           how the model was sitting at the end of the previous step
     * @param terrain            what the owning region read of the ground under and ahead of the vehicle
     * @param localMoveAvailable whether the host can apply a displacement in place at all
     * @return the resolved steering, the decided move, how it has to be applied, and what the terrain
     *         does to the model
     */
    @Contract(value = "_, _, _, _, _, _, _, _ -> new", pure = true)
    public static @NotNull Plan plan(
            @NotNull VehicleState state,
            @NotNull RiderIntent intent,
            @NotNull VehicleProfile profile,
            @NotNull VehicleSettings settings,
            long elapsedNanos,
            @NotNull TerrainAttitude attitude,
            @NotNull TerrainSample terrain,
            boolean localMoveAvailable
    ) {
        return plan(state, intent, profile, settings, elapsedNanos, attitude, terrain,
                localMoveAvailable, 0F);
    }

    /**
     * What this step should do on a host that may or may not be able to write a displacement in place.
     *
     * <h2>Why the host's capability is an input to the decision and not only to the application</h2>
     * Because the <em>climb</em> depends on it. A rise is a vertical displacement spread over several
     * steps, and the asynchronous teleport this layer falls back to applies an absolute position with no
     * interpolation and <strong>drops the vertical component on purpose</strong> — so a rise that goes
     * through it snaps however carefully it was spread. The permission to climb is therefore refused for
     * a step whose write is going to be a relocation.
     *
     * <p>That refusal used to be computed from the displacement alone, which made it a promise this
     * method could not keep: a host with no Mojang-mapped adapter has <em>no</em> in-place move, so every
     * displacement is a relocation, and a climb granted against the threshold was then teleported and
     * discarded one call later. It was harmless only because the discard happened to be total — the
     * relocation dropped the rise and cancelled the armed climb — which is a defect being masked by
     * another, not a design. With {@code localMoveAvailable} in hand the answer is the one the contract
     * states, and {@link Plan#kind()} is the kind the write will <em>actually</em> be rather than the
     * kind the displacement would deserve on a server that could perform it.
     *
     * <p>See {@link #plan(VehicleState, RiderIntent, VehicleProfile, VehicleSettings, long,
     * TerrainAttitude, TerrainSample)} for the rest of the ordering, which is unchanged.
     *
     * @param state              where the vehicle is in its own motion
     * @param intent             the keys the rider is holding
     * @param profile            how this vehicle drives, including its kind and its terrain ceilings
     * @param settings           the clamps and thresholds in force, read once for the whole step
     * @param elapsedNanos       nanoseconds since the previous step, from a monotonic clock
     * @param attitude           how the model was sitting at the end of the previous step
     * @param terrain            what the owning region read of the ground under and ahead of the vehicle
     * @param localMoveAvailable whether the host can apply a displacement in place at all, which is
     *                           {@link VehicleHost#supportsLocalMove()} and is a property of the server's
     *                           adapter rather than of this step
     * @param stokeDemand        the heat fraction something outside this layer has commanded, read once
     *                           by the caller beside its one configuration read. Honoured only by a
     *                           {@link pandastic.studio.models.api.vehicle.MotorTransmission#MANUAL}
     *                           motor; ignored by every other, which is why the eight-argument form can
     *                           pass zero and mean it
     * @return the resolved steering, the decided move, how it has to be applied, and what the terrain
     *         does to the model
     */
    @Contract(value = "_, _, _, _, _, _, _, _, _ -> new", pure = true)
    public static @NotNull Plan plan(
            @NotNull VehicleState state,
            @NotNull RiderIntent intent,
            @NotNull VehicleProfile profile,
            @NotNull VehicleSettings settings,
            long elapsedNanos,
            @NotNull TerrainAttitude attitude,
            @NotNull TerrainSample terrain,
            boolean localMoveAvailable,
            float stokeDemand
    ) {
        // False is the identity: a vehicle the caller says nothing about is a vehicle on its surface,
        // which is what every caller written before 2.1.0 meant.
        return plan(state, intent, profile, settings, elapsedNanos, attitude, terrain,
                localMoveAvailable, stokeDemand, false);
    }

    /**
     * What this step should do, for a vehicle that may be off the surface it drives on.
     *
     * <h2>The airborne fact is resolved here, once, and handed to whoever needs it</h2>
     * {@link #isAirborne} is the one home for the conjunction. A predicate evaluated at two sites is a
     * predicate that can be evaluated one way for the motion and another way for everything else, which
     * is the discipline {@link VehicleProfile#turnRateDegreesPerTick} exists for.
     *
     * <p>What it changes is two things, each in one place. In the solver both translational speeds are
     * <strong>carried</strong> rather than approached, because friction is a statement about a surface.
     * In the terrain response the climb is <strong>cancelled</strong> — all three of its numbers zeroed,
     * no rise written — and the grade the vehicle was climbing becomes an upward velocity instead. The
     * clamped elapsed time, the rest snap, the three terms of the climb permission and the move kind all
     * read exactly what they read on the ground.
     *
     * <p>Note which way round the permission works, because it is the opposite of what the name suggests:
     * {@code climbPermitted} is computed <em>before</em> the terrain is consulted and is left completely
     * untouched by the airborne fact. Adding a grounded term to it would have been the natural repair for
     * a climb in flight and is a trap — a withheld permission <em>preserves</em> all three climb numbers,
     * so a flight would freeze its absolute climb target and the servo would make up the whole difference
     * on the landing step. The cancel is inside the response, which is where the numbers are.
     *
     * <p>See the nine-argument form for the rest, which is unchanged.
     *
     * @param state              where the vehicle is in its own motion
     * @param intent             the keys the rider is holding
     * @param profile            how this vehicle drives, including its kind and its terrain ceilings
     * @param settings           the clamps and thresholds in force, read once for the whole step
     * @param elapsedNanos       nanoseconds since the previous step, from a monotonic clock
     * @param attitude           how the model was sitting at the end of the previous step
     * @param terrain            what the owning region read of the ground under and ahead of the vehicle
     * @param localMoveAvailable whether the host can apply a displacement in place at all
     * @param stokeDemand        the heat fraction something outside this layer has commanded
     * @param offGround          whether the platform says the root is <em>not</em> standing on anything,
     *                           from {@link VehicleSample#onGround()} as read at the top of the step and
     *                           nowhere else. The raw observation rather than the decision: what a kind
     *                           with no surface to leave does with it is {@link #isAirborne}'s answer
     * @return the resolved steering, the decided move, how it has to be applied, and what the terrain
     *         does to the model
     */
    @Contract(value = "_, _, _, _, _, _, _, _, _, _ -> new", pure = true)
    public static @NotNull Plan plan(
            @NotNull VehicleState state,
            @NotNull RiderIntent intent,
            @NotNull VehicleProfile profile,
            @NotNull VehicleSettings settings,
            long elapsedNanos,
            @NotNull TerrainAttitude attitude,
            @NotNull TerrainSample terrain,
            boolean localMoveAvailable,
            float stokeDemand,
            boolean offGround
    ) {
        // False is the identity, and here it is the identity in the strongest available sense: the
        // eleven-argument form's first act is to return early for a held vehicle, so a caller passing
        // false reaches the same instructions in the same order as one written before holds existed.
        return plan(state, intent, profile, settings, elapsedNanos, attitude, terrain,
                localMoveAvailable, stokeDemand, offGround, false);
    }

    /**
     * What this step should do, for a vehicle that something outside this layer may be holding still.
     *
     * <h2>The hold is read on ONE line, and that is what makes the rider unreachable</h2>
     * A held step replaces the solver's answer with {@link VehicleMove#still} of
     * {@link VehicleState#atRest()} rather than filtering the solver's input, so the throttle, the brake,
     * the turn, the boost, the drift and the heat law are not switched off — they are
     * <strong>not reached</strong>. That is the discipline the airborne carry already states as
     * <em>"the hold is the absence of a term"</em>: nothing here is a coefficient set to a neutral value,
     * so a future term added to {@code VehicleSolver.advance} cannot quietly become reachable from a held
     * step, and the refusal cannot be weakened without deleting a line somebody has to mean to delete.
     *
     * <p>Four properties follow from that one line and from the single {@code false} it hands the terrain
     * layer, each of which would otherwise need its own guard:
     *
     * <ul>
     *   <li><strong>{@link MoveKind#NONE}, by construction rather than by threshold.</strong>
     *       {@code still(…)} is zero in all three components and {@link MoveKind#forDelta} answers
     *       {@code NONE} for exactly that, and {@link #reachable} leaves {@code NONE} alone whatever the
     *       host can do. So a held step cannot produce a {@link MoveKind#TELEPORT} at any configured
     *       threshold, on any host — which also means {@link VehicleImpl}'s own relocation path, the one
     *       that forgets a climb and drops a vertical, is unreachable from a hold.</li>
     *   <li><strong>No rise.</strong> The climb permission is refused, and
     *       {@code TerrainSolver.climb}'s two non-arming exits both write exactly {@code 0.0D}. A rise
     *       folded in afterwards is what would have turned a held vehicle resting against a kerb into one
     *       that climbed it in its own time, because a vehicle standing still is precisely the case
     *       {@code arrivesWithinTheClimb} admits unconditionally.</li>
     *   <li><strong>No launch.</strong> Three times over, and they are independent: the permission gates
     *       it, {@link TerrainAttitude#withoutClimb()} forgets the grade a launch is computed from, and
     *       {@code TerrainResponse.launchSpeedBlocksPerTick} answers exactly zero for a speed of zero,
     *       which is what a held step publishes.</li>
     *   <li><strong>Nothing is owed on release.</strong> The attitude is handed over
     *       {@link TerrainAttitude#withoutClimb()}, which is the half a withheld permission cannot do for
     *       itself: withholding it <em>preserves</em> all three climb numbers, so a vehicle held part way
     *       up a block would freeze an absolute climb target, sink back under the server's own gravity
     *       while it waited, and have the servo make the whole difference up in one step on release. That
     *       is the trap this layer has already paid for once on a climb in flight, and the answer is the
     *       same one: forget the numbers where the numbers are.</li>
     * </ul>
     *
     * <p>What a hold does <em>not</em> touch is the steering, which is resolved and published as always:
     * {@code getSteering()} is a statement about the rider, and a consumer's seat listeners and
     * controller are entitled to every key a held rider presses. It is also not a freeze of the root
     * entity — the server's gravity is the server's, so a vehicle held in the air falls — and it is not a
     * configured anything.
     *
     * <p>See the ten-argument form for the rest, which is unchanged.
     *
     * @param state              where the vehicle is in its own motion
     * @param intent             the keys the rider is holding, which a held step resolves and then does
     *                           not act on
     * @param profile            how this vehicle drives, including its kind and its terrain ceilings
     * @param settings           the clamps and thresholds in force, read once for the whole step
     * @param elapsedNanos       nanoseconds since the previous step, from a monotonic clock
     * @param attitude           how the model was sitting at the end of the previous step
     * @param terrain            what the owning region read of the ground under and ahead of the vehicle
     * @param localMoveAvailable whether the host can apply a displacement in place at all
     * @param stokeDemand        the heat fraction something outside this layer has commanded
     * @param offGround          whether the platform says the root is not standing on anything
     * @param heldStill          whether something outside this layer has asked this vehicle to stand
     *                           still, from {@code Vehicle.holdStill(boolean)} as read once by the caller
     *                           beside its one configuration read
     * @return the resolved steering, the decided move, how it has to be applied, and what the terrain
     *         does to the model
     */
    @Contract(value = "_, _, _, _, _, _, _, _, _, _, _ -> new", pure = true)
    public static @NotNull Plan plan(
            @NotNull VehicleState state,
            @NotNull RiderIntent intent,
            @NotNull VehicleProfile profile,
            @NotNull VehicleSettings settings,
            long elapsedNanos,
            @NotNull TerrainAttitude attitude,
            @NotNull TerrainSample terrain,
            boolean localMoveAvailable,
            float stokeDemand,
            boolean offGround,
            boolean heldStill
    ) {
        // Zero is the additive identity of the one term it feeds, so this form is bit-for-bit what it
        // always was: no vehicle whose furnace nothing outside this layer touches can tell the difference.
        return plan(state, intent, profile, settings, elapsedNanos, attitude, terrain, localMoveAvailable,
                stokeDemand, offGround, heldStill, 0F);
    }

    /**
     * What this step should do, for a vehicle whose furnace something outside this layer may have fed.
     *
     * <h2>A held step discards the impulse, and that is the hold's own doctrine rather than a loss</h2>
     * {@link #held} takes no impulse and is handed none. A hold <em>replaces</em> the motor law with
     * {@link VehicleState#atRest()}, which keeps the heat exactly where it was and is pinned as an exact
     * value — so there is nothing in a held step for an impulse to be applied by, and the alternative is
     * worse than discarding it: carrying one across a hold would make it a latch that fired on whichever
     * step the hold happened to lift, which is the shape this layer refuses everywhere (the drift that
     * cannot get stuck, the boost timer that is its own edge detector). The caller owns the question of
     * whether to deliver one to a vehicle it is holding; {@code Vehicle.isHeldStill()} answers it.
     *
     * <p>A <em>flying</em> step does get it, because under {@code ControlScheme.FLIGHT} the heat is the
     * throttle and an impulse there is thrust. See {@link FlightSolver#fly}.
     *
     * <p>See the eleven-argument form for everything else, which is unchanged.
     *
     * @param state              where the vehicle is in its own motion
     * @param intent             the keys the rider is holding
     * @param profile            how this vehicle drives
     * @param settings           the clamps and thresholds in force, read once for the whole step
     * @param elapsedNanos       nanoseconds since the previous step, from a monotonic clock
     * @param attitude           how the model was sitting at the end of the previous step
     * @param terrain            what the owning region read of the ground under and ahead of the vehicle
     * @param localMoveAvailable whether the host can apply a displacement in place at all
     * @param stokeDemand        the heat fraction something outside this layer has commanded
     * @param offGround          whether the platform says the root is not standing on anything
     * @param heldStill          whether something outside this layer has asked this vehicle to stand still
     * @param heatImpulse        the signed fraction of full scale something outside this layer has
     *                           delivered to the furnace since the previous step, from
     *                           {@code Vehicle.addHeat(float)} as the caller drained it once. Read on
     *                           <strong>one line</strong> of this method — the solver call — and discarded
     *                           by the held branch above it
     * @return the resolved steering, the decided move, how it has to be applied, and what the terrain
     *         does to the model
     */
    @Contract(value = "_, _, _, _, _, _, _, _, _, _, _, _ -> new", pure = true)
    public static @NotNull Plan plan(
            @NotNull VehicleState state,
            @NotNull RiderIntent intent,
            @NotNull VehicleProfile profile,
            @NotNull VehicleSettings settings,
            long elapsedNanos,
            @NotNull TerrainAttitude attitude,
            @NotNull TerrainSample terrain,
            boolean localMoveAvailable,
            float stokeDemand,
            boolean offGround,
            boolean heldStill,
            float heatImpulse
    ) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(intent, "intent");
        Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(settings, "settings");
        Objects.requireNonNull(attitude, "attitude");
        Objects.requireNonNull(terrain, "terrain");

        final VehicleSteering steering = VehicleSteering.of(intent, profile.controlScheme());
        final float ticks = elapsedTicks(elapsedNanos, settings.maxStepTicks());
        final boolean airborne = isAirborne(profile, attitude, terrain, offGround);
        // THE one line that reads the hold, and the steering above it is deliberately already resolved:
        // what a held rider is asking for is still published and still offered to a consumer's
        // listeners, because that is a fact about the rider. Everything below this is what a held step
        // does not do, and it does not do it by not being reached.
        if (heldStill) {
            return held(steering, state, profile, attitude, terrain, ticks, airborne);
        }
        // THE one line that reads the flight gate, and its position is the whole of the feature's
        // containment. Above it: the steering, which a pilot's stick fills exactly as a driver's keys do,
        // and the hold, which freezes an aircraft as readily as a sled. Below it: the ground law, every
        // line of which an aircraft must not reach — the friction, the drift, the boost, the climb
        // permission, the terrain response and the rest snap's own ground reading. A flying step reaches
        // none of them by not being here, which is the drift's and the airborne carry's discipline applied
        // to a whole regime rather than to one term. See FlightSolver.
        if (profile.flies()) {
            return flown(steering, state, profile, settings, attitude, ticks, stokeDemand, offGround,
                    localMoveAvailable, heatImpulse);
        }
        final VehicleMove advanced = VehicleSolver.advance(
                state, steering, profile, ticks, stokeDemand, airborne, heatImpulse);
        final VehicleMove settled = settle(advanced, steering, settings.restSpeedBlocksPerTick());

        final float maxLocal = settings.maxLocalStepBlocks();
        final MoveKind horizontal = reachable(settled.kind(maxLocal), localMoveAvailable);
        // Three terms, and the first is not implied by the second. A host with no in-place move whose
        // step has no horizontal displacement at all has a horizontal kind of NONE, not TELEPORT — so
        // without the capability term a parked vehicle on an adapterless server would be granted a climb
        // that the relocation below it then throws away.
        final boolean climbPermitted = localMoveAvailable
                && horizontal != MoveKind.TELEPORT
                && mayCarryRise(settled, maxLocal, attitude, profile);

        final TerrainSolver.Motion motion = TerrainSolver.respond(
                attitude, terrain, profile, state, settled.next(), ticks, climbPermitted, airborne);

        final VehicleMove move = motion.hasRise()
                ? new VehicleMove(settled.deltaX(), motion.rise(), settled.deltaZ(),
                        settled.yawDegrees(), settled.next())
                : settled;
        return new Plan(
                steering, move, reachable(move.kind(maxLocal), localMoveAvailable), ticks, motion);
    }

    /**
     * The whole of one step for an aircraft.
     *
     * <h2>The same four things a ground step decides, and three of them are decided elsewhere</h2>
     * The displacement, the angles and the state come from {@link FlightSolver#fly}, which is pure and
     * knows nothing about hosts, thresholds or move kinds. What is left here is what belongs to a
     * <em>step</em> rather than to flight: the rest snap, and translating a displacement into the operation
     * that will write it.
     *
     * <p>Both of those are the ground path's own, called rather than restated.
     * {@link #settle} asks the identical question — neutral stick, both speeds below the configured rest
     * threshold — and is correct for an aircraft without a word changed, because the one thing an aircraft
     * has that a car does not is a vertical, and {@link FlightSolver} has already snapped the sink to
     * exactly zero below that same threshold. So a stationary aircraft with its stick centred reaches
     * {@link pandastic.studio.models.api.vehicle.MoveKind#NONE} and stops costing a position write, which
     * is the fixed point {@link #settle} exists for. {@link #reachable} then downgrades an in-place write
     * on a host that has none, exactly as it does for everything else.
     *
     * <h2>What is deliberately not here</h2>
     * No climb permission, because an aircraft has no climb: {@link FlightSolver}'s motion carries a rise
     * of exactly zero and a launch of exactly zero on every step, so {@link #mayCarryRise} would be asking
     * about a figure that cannot be non-zero. No terrain response, because there is nothing under an
     * aircraft it answers to — {@code VehicleImpl.sampleTerrain} already reads no blocks for a profile
     * whose terrain is inert, which is what an aircraft's usually is. And no airborne verdict:
     * {@link #isAirborne} is {@code false} for every flying kind by its own {@code followsSlope()} term,
     * which is correct and is why {@link FlightSolver} is handed the platform's raw support flag instead.
     *
     * @param steering           what the pilot is holding, already resolved under
     *                           {@link pandastic.studio.models.api.vehicle.ControlScheme#FLIGHT}
     * @param state              where the aircraft is in its own motion
     * @param profile            how it flies
     * @param settings           the thresholds in force, read once for the whole step
     * @param attitude           how the model was sitting at the end of the previous step
     * @param ticks              the measured, clamped ticks this step integrates
     * @param stokeDemand        the power setting, which under this scheme is the throttle
     * @param offGround          whether the platform says the root is not standing on anything
     * @param localMoveAvailable whether the host can apply a displacement in place at all
     * @param heatImpulse        the signed fraction of full scale delivered from outside this layer, which
     *                           under this scheme is a shove of thrust because the heat is the throttle
     * @return the resolved stick, the decided motion, how it has to be applied, and the angles to show
     */
    @Contract(value = "_, _, _, _, _, _, _, _, _, _ -> new", pure = true)
    private static @NotNull Plan flown(
            @NotNull VehicleSteering steering,
            @NotNull VehicleState state,
            @NotNull VehicleProfile profile,
            @NotNull VehicleSettings settings,
            @NotNull TerrainAttitude attitude,
            float ticks,
            float stokeDemand,
            boolean offGround,
            boolean localMoveAvailable,
            float heatImpulse
    ) {
        final FlightSolver.Flight flight = FlightSolver.fly(state, steering, profile, attitude, ticks,
                stokeDemand, offGround, settings.restSpeedBlocksPerTick(), heatImpulse);
        final VehicleMove move =
                settle(flight.move(), steering, settings.restSpeedBlocksPerTick());
        return new Plan(steering, move,
                reachable(move.kind(settings.maxLocalStepBlocks()), localMoveAvailable), ticks,
                flight.motion());
    }

    /**
     * The whole of one step for a vehicle something outside this layer is holding still.
     *
     * <h2>Rest is published, not a frozen snapshot</h2>
     * {@link VehicleState#atRest()} and not {@code new VehicleState(0F, 0F, yaw)}, which is the same
     * named method {@code relocate(…, true)} and {@link #settle} both go through and for the same paid-for
     * reason: the three-argument constructor supplies the three motor identities, so reaching for it here
     * would empty the furnace of every vehicle a countdown held, every time, with nothing in the compiler
     * or in a per-component assertion on a motorless fixture to catch it. A hold is not a reason to empty
     * a furnace. Nor does the heat move <em>at all</em> while the hold is in force: the motor law lives in
     * the solver this method replaces, so a hold is not a radiator either, and the published heat trend is
     * the one the last deciding step left.
     *
     * <h2>The terrain still answers, and that is what settles the lean</h2>
     * Both of {@link TerrainSolver#respond}'s states are the <em>rest</em> state, so every fraction it
     * scales a ceiling by is exactly zero: a held vehicle did not turn and did not accelerate — it decided
     * no motion at all, which is not the same as having decided a violent one. So the roll blends toward
     * level at the profile's ordinary settling rate and an acceleration pitch blends out with it, rather
     * than the model freezing mid-lean on the grid or a boat lurching nose-down on the one step the hold
     * took its speed away. The <em>slope</em> pitch is unaffected and should be: the model still has to lie
     * along the hillside it is parked on, and the hillside has not moved.
     *
     * <h2>And a held vehicle has no climb, which takes both halves</h2>
     * The permission is refused, so no rise is written and no launch is asked for. The attitude is handed
     * over {@link TerrainAttitude#withoutClimb()} and the one carried forward is stripped again, because
     * the refusal alone <strong>preserves</strong> the three climb numbers — a vehicle held part way up a
     * block would freeze an absolute climb target, sink back under the server's own gravity while the
     * countdown ran, and then have the servo make the whole difference up in a single step on release.
     * Stripping the outgoing one as well is what also keeps a climb from being <em>armed</em> during a
     * hold: a vehicle standing still against a kerb is exactly the case
     * {@code arrivesWithinTheClimb} admits unconditionally, and a phantom climb in the published attitude
     * would make {@link #isAirborne}'s third term read "a climb of this layer's own" about a vehicle that
     * is being held. On release the next fresh reading arms the kerb like any other.
     *
     * <p>The two zeros below are therefore restatements of what the refused permission already produces
     * rather than a discard of anything: {@code TerrainSolver.climb}'s two non-arming exits both write
     * exactly {@code 0.0D} for both. They are written here so that "a held step writes no displacement and
     * no velocity" is a claim one method makes and one test pins, rather than one a reader has to
     * reconstruct from two exits of another class.
     *
     * @param steering what the rider is asking for, resolved and published but not acted on
     * @param state    where the vehicle was in its own motion when the hold caught it
     * @param profile  how this vehicle drives, for the terrain ceilings and the kind
     * @param attitude how the model was sitting at the end of the previous step
     * @param terrain  what the owning region read of the ground under and ahead of the vehicle
     * @param airborne whether the root is off its surface, which a hold does not change — the server's own
     *                 gravity is the server's, so a vehicle held in the air falls and says so
     * @param ticks    the measured ticks this step integrated, which the angles still settle over
     * @return a plan that goes nowhere: {@link MoveKind#NONE} at every threshold and on every host
     */
    @Contract(value = "_, _, _, _, _, _, _ -> new", pure = true)
    private static @NotNull Plan held(
            @NotNull VehicleSteering steering,
            @NotNull VehicleState state,
            @NotNull VehicleProfile profile,
            @NotNull TerrainAttitude attitude,
            @NotNull TerrainSample terrain,
            float ticks,
            boolean airborne
    ) {
        final VehicleState rest = state.atRest();
        final TerrainSolver.Motion settled = TerrainSolver.respond(
                attitude.withoutClimb(), terrain, profile, rest, rest, ticks, false, airborne);
        final TerrainSolver.Motion motion = new TerrainSolver.Motion(
                settled.bankDegrees(), settled.pitchDegrees(), 0.0D, 0.0D,
                settled.next().withoutClimb());
        // NONE by construction rather than by threshold, which is why it is named instead of asked for:
        // VehicleMove.still is zero in all three components, MoveKind.forDelta answers NONE for exactly
        // that at every maxLocalStepBlocks, and #reachable leaves NONE alone on a host with no in-place
        // move. So no configuration and no server can make a held step reach VehicleImpl's relocation
        // path — the one that drops a vertical, forgets a climb and hands the platform a zero velocity.
        return new Plan(steering, VehicleMove.still(rest), MoveKind.NONE, ticks, motion);
    }

    /**
     * Whether this vehicle counts as being off the surface it drives on.
     *
     * <h2>One home for a conjunction read in two places</h2>
     * {@link #plan} asks it to decide the speeds <em>and</em> hands the answer to
     * {@link TerrainSolver#respond}, which is what cancels the climb and produces the launch;
     * {@link VehicleImpl} asks it to publish
     * {@link pandastic.studio.models.api.vehicle.Vehicle#getAirborneTicks()}, to forget the root's fall
     * distance and to decide whether to carry the root's vertical to the seats. Several <em>calls</em> of
     * one definition, which cannot disagree; the conjunction written out twice is the thing this exists to
     * prevent, and it is the discipline {@link VehicleProfile#turnRateDegreesPerTick} was extracted for.
     *
     * <h2>Why the kind gates it, and why that is not a tightening</h2>
     * {@link pandastic.studio.models.api.vehicle.VehicleKind#followsSlope()} is {@code GROUND} alone —
     * the only kind with a surface beneath it to be on or to leave. A flyer, a submarine and a boat are
     * therefore <strong>never</strong> airborne by this definition however the platform's support flag
     * reads, which is not a conservatism but the correct answer twice over: a flyer holds its altitude by
     * flying, so its support flag is false for its whole life, and judging it airborne would take away
     * its only decelerator — permanently, from the moment it left the ground.
     *
     * <h2>And a climb in flight is the other root this layer lifts itself, which the flag cannot see</h2>
     * This is the third term and it is a <strong>correction</strong> rather than a refinement. The
     * specification's claim is that the support flag is honest at the top of a control step "where the last
     * writer was the platform's own vertical move on the previous tick", and that holds only for a step
     * whose predecessor wrote no rise of its own. {@code TerrainSolver.commandedRise} is a servo to an
     * absolute world y and {@link TerrainSample#baseY()} is the vehicle's own y, so a climb spread over
     * more than one tick leaves the root standing <em>above</em> the surface under it for every tick but
     * the last; {@code Entity.move} then writes
     * {@code onGround = verticalCollision && movement.y < 0} unconditionally, and the platform's own
     * following tick can only give back the {@code (0 − 0.08) × 0.98 = −0.0784} blocks a grounded tick
     * leaves. A climb of more than that per tick therefore reads <em>airborne</em> from its second tick
     * onward, and a climb is spread over more than one tick whenever the clearance to the step exceeds one
     * tick of travel — {@code clamp(clearance / speed, 1, stepDurationTicks)} — which for an adjacent
     * column is any speed below about three quarters of a block a tick. The shipped sled's unboosted 0.42
     * is inside that.
     *
     * <p>Unguarded the consequence is not a cosmetic one: the airborne branch inside
     * {@code TerrainSolver.climb} <em>cancels</em> the climb, so the vehicle abandoned the step it was half
     * way up, fell back, re-armed and did it again for ever. Measured through this method on a one-block
     * step at 0.42 blocks a tick with three quarters of a block of clearance: 2.56 blocks of rise written
     * across twelve steps and the step never climbed, at {@code launchEfficiency == 0F} — which is the
     * shipped {@code vehicle.yml} default, so it was not a launch defect and no key could have reached it.
     *
     * <p>The discriminator is {@link TerrainSample#isAheadSupported()}, and it is the question this
     * layer already asks in those words: {@code TerrainSolver}'s own class note justifies the cancel as
     * <em>"there is no block, the ground went away, so the rise still owed has nothing left to deliver the
     * vehicle onto"</em>. A climb with a readable column ahead still has somewhere to deliver the vehicle,
     * so the root being off the ground is this layer's own doing; a climb whose column ahead has gone has
     * not, which is exactly the case the cancel was written for and which still cancels — the up-to-1.5
     * blocks-a-step servo shove off a ledge taken mid-climb is still deleted. It cannot get stuck, which a
     * latch could: {@link TerrainAttitude#isClimbing()} is cleared by the climb completing, and a climb
     * completes within {@code stepDurationTicks} steps of arming whatever the ground does.
     *
     * @param profile   how this vehicle drives, for its kind
     * @param attitude  how the model was sitting at the end of the previous step, for whether a climb of
     *                  this layer's own is still owed rise
     * @param sample    what the owning region read of the ground under and ahead of the vehicle, for
     *                  whether that climb still has a column to be delivered onto
     * @param offGround what the platform says about the root's support, as read at the top of the step
     * @return whether the step should treat this vehicle as being in the air
     */
    @Contract(pure = true)
    static boolean isAirborne(
            @NotNull VehicleProfile profile,
            @NotNull TerrainAttitude attitude,
            @NotNull TerrainSample sample,
            boolean offGround
    ) {
        if (!profile.kind().followsSlope() || !offGround) {
            return false;
        }
        return !(attitude.isClimbing() && sample.isAheadSupported());
    }

    /**
     * {@code kind}, with an in-place write downgraded to a relocation on a host that cannot make one.
     *
     * <p>The one place the host's capability enters the decision, so that {@link Plan#kind()} names the
     * operation that will actually happen. {@link MoveKind#NONE} is untouched: a step with nothing to
     * write needs no mechanism to write it with, and promoting it to a relocation would make every parked
     * vehicle on an adapterless server pay for a teleport transaction a tick.
     */
    @Contract(pure = true)
    private static @NotNull MoveKind reachable(@NotNull MoveKind kind, boolean localMoveAvailable) {
        return !localMoveAvailable && kind == MoveKind.LOCAL ? MoveKind.TELEPORT : kind;
    }

    /**
     * Whether this step's horizontal displacement has room for the largest rise the terrain could ask
     * for.
     *
     * <p>Asked before the terrain is consulted, so the permission is a precondition rather than a
     * decision that might be reversed; see {@link #plan}. The bound is the greater of a climb already in
     * flight and the profile's whole step height, which is every rise a single step can produce.
     *
     * <p>About the threshold only. Whether the host can perform an in-place write at all is the caller's
     * other term; see the three-term condition this feeds.
     */
    private static boolean mayCarryRise(
            @NotNull VehicleMove settled,
            float maxLocalStepBlocks,
            @NotNull TerrainAttitude attitude,
            @NotNull VehicleProfile profile
    ) {
        final float ceiling = Math.max(
                attitude.climbRemainingBlocks(), profile.terrain().stepHeightBlocks());
        return MoveKind.forDelta(settled.deltaX(), ceiling, settled.deltaZ(), maxLocalStepBlocks)
                != MoveKind.TELEPORT;
    }

    /**
     * {@code elapsedNanos} as a tick count, clamped.
     *
     * @param elapsedNanos nanoseconds since the previous step
     * @param maxStepTicks the configured ceiling
     * @return the elapsed ticks, never negative and never above the ceiling
     */
    static float elapsedTicks(long elapsedNanos, float maxStepTicks) {
        if (elapsedNanos <= 0L) {
            // A monotonic clock should not go backwards, and the first step of a vehicle's life has
            // nothing to difference against. Both answer "no time has passed", which the solver turns
            // into a move that goes nowhere rather than into a guess.
            return 0F;
        }
        // Divided as a double before narrowing: a float nanosecond count above a few million has
        // consecutive values hundreds of nanoseconds apart, which at a 50 ms tick would quantise the
        // jitter this measurement exists to capture.
        final float ticks = (float) ((double) elapsedNanos / (double) NANOS_PER_TICK);
        return Math.min(ticks, maxStepTicks);
    }

    /**
     * {@code advanced}, with a coasting vehicle below the rest threshold snapped to a dead stop.
     *
     * <p>The heading is kept. A vehicle that has stopped has not forgotten which way it is pointing, and
     * zeroing the heading here would spin every parked vehicle on the server to due south.
     *
     * <p>The drift side is <strong>not</strong> kept, and it cannot matter: a drift requires a steering
     * key held, so {@link VehicleSteering#isNeutral()} is false whenever one is, and this method's first
     * condition therefore returns the solver's answer untouched for every drifting vehicle that exists.
     * {@link VehicleState#atRest()}'s {@link TurnSide#NONE} is also the right answer on its own terms — a
     * vehicle snapped to a dead stop is not cornering — so the two readings agree rather than one of them
     * being a lucky accident.
     *
     * <p>The motor is kept, and this line used to be the one place in the project where that was silently
     * untrue. It built {@code new VehicleState(0F, 0F, yaw)} — the three-argument form, which supplies the
     * three motor identities — so every vehicle that coasted to a stop had its furnace emptied, every
     * time, with nothing anywhere to point at and nothing in the compiler to catch it. That is why the
     * restatement is {@link VehicleState#atRest()} rather than a constructor call: a named method with the
     * argument attached cannot be reintroduced by somebody adding a component and not finding this line.
     *
     * @param advanced the solver's answer
     * @param steering what the rider is asking for
     * @param restSpeedBlocksPerTick the threshold below which a coasting vehicle has stopped
     * @return the move to apply
     */
    private static @NotNull VehicleMove settle(
            @NotNull VehicleMove advanced,
            @NotNull VehicleSteering steering,
            float restSpeedBlocksPerTick
    ) {
        if (!steering.isNeutral() || !advanced.next().isAtRest(restSpeedBlocksPerTick)) {
            return advanced;
        }
        return VehicleMove.still(advanced.next().atRest());
    }

    /**
     * What one step decided.
     *
     * @param steering what the rider's keys resolved to, kept so a plugin can read the jump key — which
     *                 this layer acts on only for a profile that
     *                 {@link pandastic.studio.models.api.vehicle.VehicleProfile#drifts()}, where jump
     *                 plus a steering key is the drift control and the answer is on
     *                 {@code move().next().driftSide()}
     * @param move     the displacement, the heading and the state to carry forward
     * @param kind     how the displacement has to reach the world, resolved against the host's own
     *                 ability to write one in place — so a {@link MoveKind#LOCAL} here is a write that
     *                 can really happen and a {@link MoveKind#TELEPORT} covers both a displacement too
     *                 large for the configured threshold and a host with no in-place move at all. The
     *                 caller performs the operation this names and makes no further choice
     * @param ticks    the elapsed time this plan was computed over, after clamping. Exposed because a
     *                 diagnostic about a vehicle that is running slow is a question about this number
     * @param terrain  what the terrain does to the model: the angles to show, the rise already folded
     *                 into {@code move}, and the attitude to carry forward
     */
    public record Plan(
            @NotNull VehicleSteering steering,
            @NotNull VehicleMove move,
            @NotNull MoveKind kind,
            float ticks,
            @NotNull TerrainSolver.Motion terrain
    ) {

        public Plan {
            Objects.requireNonNull(steering, "steering");
            Objects.requireNonNull(move, "move");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(terrain, "terrain");
        }

        /**
         * Whether this step has nothing at all to apply.
         *
         * <p>Both halves have to be settled, which is the same rule the pose pipeline's emission gate
         * follows: a vehicle being steered is not idle however small the displacement, because the next
         * step's displacement will be larger, and a vehicle with a displacement is not idle however
         * neutral the keys. Only the conjunction is a fixed point.
         *
         * <p>The terrain needs no third term here, and that is a property of the order rather than an
         * omission: a rise is folded into the move before its kind is taken, so a vehicle with nothing to
         * do but climb has a {@link MoveKind#LOCAL} displacement and is not idle. The <em>angles</em> are
         * deliberately not considered — a lean that is still settling is a rotation to send and not a
         * position to write, and the two are decided by different gates for different reasons.
         *
         * @return whether the step can be skipped entirely
         */
        public boolean isIdle() {
            return this.steering.isNeutral() && this.kind == MoveKind.NONE;
        }
    }
}
