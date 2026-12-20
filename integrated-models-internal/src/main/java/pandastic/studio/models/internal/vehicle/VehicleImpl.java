package pandastic.studio.models.internal.vehicle;

import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.animation.PoseAnimation;
import pandastic.studio.models.api.input.InputSnapshot;
import pandastic.studio.models.api.input.InputState;
import pandastic.studio.models.api.model.Model;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.api.vehicle.BoardingOutcome;
import pandastic.studio.models.api.vehicle.BoardingResult;
import pandastic.studio.models.api.vehicle.MoveKind;
import pandastic.studio.models.api.vehicle.PilotContext;
import pandastic.studio.models.api.vehicle.RiderIntent;
import pandastic.studio.models.api.vehicle.SeatInput;
import pandastic.studio.models.api.vehicle.SeatInputListener;
import pandastic.studio.models.api.vehicle.SeatOccupancy;
import pandastic.studio.models.api.vehicle.SeatPlan;
import pandastic.studio.models.api.vehicle.Vehicle;
import pandastic.studio.models.api.vehicle.VehicleController;
import pandastic.studio.models.api.vehicle.VehicleControls;
import pandastic.studio.models.api.vehicle.VehicleHud;
import pandastic.studio.models.api.vehicle.VehicleMessages;
import pandastic.studio.models.api.vehicle.VehicleMove;
import pandastic.studio.models.api.vehicle.VehicleNotice;
import pandastic.studio.models.api.vehicle.VehicleNoticeContext;
import pandastic.studio.models.api.vehicle.VehiclePilot;
import pandastic.studio.models.api.vehicle.VehicleProfile;
import pandastic.studio.models.api.vehicle.VehicleRiderView;
import pandastic.studio.models.api.vehicle.VehicleSeat;
import pandastic.studio.models.api.vehicle.VehicleSetup;
import pandastic.studio.models.api.vehicle.VehicleState;
import pandastic.studio.models.api.vehicle.VehicleSteering;
import pandastic.studio.models.internal.input.InputFaultSink;
import pandastic.studio.models.internal.sim.SimulationClock;
import pandastic.studio.models.internal.sim.SimulationLogger;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * One server-authoritative vehicle: a root entity, a control loop on that entity's own thread, and the
 * rig riding on top of it.
 *
 * <h2>The authority model, stated once</h2>
 * The server decides where this vehicle is. Each step reads the rider's held keys, resolves them through
 * the profile's control scheme, integrates the measured elapsed time, and writes the result to the root
 * entity. No position the client sends is read, and the client is never permitted to simulate the
 * vehicle — see {@link #mount(Player)} for the check that enforces the second half, which is the one
 * that is easy to lose by accident.
 *
 * <h2>Which thread does what</h2>
 * Two threads touch a vehicle and they touch disjoint things.
 *
 * <p>The <strong>owning region thread</strong> runs the control step. It is the only thread that reads
 * the root entity, reads the rider's input, writes a position or a heading, mounts or dismounts. What
 * leaves a step is two immutable values stored into two volatile fields — the state and the resolved
 * steering — plus the rider reference. Those single stores are what carry the happens-before edge: a
 * reader that sees a new state sees all three of its components, from the same step.
 *
 * <p><strong>Any other thread</strong> may read those three values and may ask this vehicle to stop.
 * Nothing else. In particular a caller that holds the {@link Player} this vehicle reports as its rider
 * must not read that player's position from another region's thread; the reference is published so that
 * a plugin can identify the rider, not so that it can inspect them.
 *
 * <h2>Why the control step does not count ticks</h2>
 * Because the scheduler drops missed iterations rather than replaying them. A step that assumed its own
 * nominal period would make every vehicle on a loaded server cover a distance that depends on the load,
 * and would make the same vehicle behave differently on two servers with the same configuration. So each
 * step differences a monotonic clock and hands the gap to {@link VehicleStepper}, which clamps it.
 *
 * <h2>Start order</h2>
 * <ol>
 *   <li><strong>Spawn the visual.</strong> Every rig bone is resolved against the live model and the
 *       whole list of failures is reported at once. First because it is the step most likely to fail and
 *       the cheapest to unwind — nothing is scheduled yet.</li>
 *   <li><strong>Seed the heading from the entity.</strong> A vehicle starts facing wherever its root
 *       entity faces. Starting at yaw zero would spin every vehicle to due south the moment it was
 *       created, which looks like a bug in the model.</li>
 *   <li><strong>Resolve the seats and log the chart.</strong> After the visual, because a seat is a
 *       locator of a live model, and before the loop, because a seat that did not resolve has to be
 *       reported whether or not the vehicle is ever driven.</li>
 *   <li><strong>Schedule the control loop.</strong> Last, because it is the only thing that can tear the
 *       vehicle down from another direction, and it must not be able to do that to state that does not
 *       exist yet.</li>
 * </ol>
 * A failure at any point unwinds what came before it. A half-started vehicle is worse than a failed one:
 * it leaves a tracker in the world that nothing will ever close.
 *
 * <h2>Teardown order, and stopping exactly once</h2>
 * The rule is <em>stop deciding, then release what was being decided about</em>: cancel the loop, publish
 * a stopped vehicle, tell the consumer's controller, tell the pilot, then put the rider down and release
 * the visual. The controller comes before the release and not after, because
 * {@link VehicleController#onClosed} is where a controller forgets its riders and the api promises they
 * are still aboard for it; the pilot comes after the controller, because what it releases is this
 * plugin's own — an {@link pandastic.studio.models.api.vehicle.AiPilot} uninstalls its plan there, and a
 * controller that reads that plan's last decision must still be able to. Three things can decide a
 * vehicle is
 * finished and they can decide it simultaneously — the platform's retired callback, a step finding its
 * root gone, and a caller, usually the plugin shutting down — so all three go through one monitor and one
 * latch.
 *
 * <p>The retired path is the exception, and it is the platform's rule rather than ours: a retired
 * callback runs in critical code that may not remove entities, and it is unschedulable because the
 * scheduler that would run the deferred work is the one that has just retired. So that path cancels and
 * releases the visual and leaves the root's own dismount alone — the root entity is gone, so there is
 * nobody left aboard it. The <em>carriers</em> are still released, because each of them has its own
 * entity scheduler; see {@link VehicleSeats#release()}.
 *
 * <h2>Where the riders are</h2>
 * Not on the root entity. A rider sits on a <strong>locator</strong> of the model — the marker a rigger
 * placed in Blockbench — through an invisible carrier entity {@link VehicleSeats} keeps on top of it. The
 * root entity carries the hitbox, the collision and the position the server replicates, and nobody rides
 * it: a vehicle whose rig declares no usable seat cannot be ridden at all, which is deliberate rather
 * than a gap. Mounting on the root is the thing a seat on a locator replaces, and there is no fallback
 * to it, because a fallback is how the distinction would quietly be lost again.
 *
 * <p>The authority check survives that change and is applied to the <em>driver's</em> seat only. A
 * passenger whose client believes it is steering a carrier steers nothing anybody can see; a driver whose
 * client believes it is steering is the permanent rubber-banding this whole design exists to avoid.
 *
 * <h2>Boarding, and what happens when the driver leaves</h2>
 * Seats are indexed with the driver's at {@link SeatPlan#DRIVER_INDEX} and boarding takes the lowest
 * free one, so the first player to board drives and the rest fill up behind them. Full is a message, not
 * an exception: see {@link #board(Player)}.
 *
 * <p>When the driver leaves, <strong>nobody is promoted</strong>. The seat empties, the steering goes
 * neutral on the same step, the vehicle coasts to a stop under its own friction while still carrying its
 * passengers, and the next player to board gets the driver's seat because it is now the lowest free
 * index. The reasoning is on {@link pandastic.studio.models.api.vehicle.Vehicle#board(Player)}; the short
 * version is that promotion would put somebody in control without asking, would have to re-ask the
 * authority question about a seat they are already in, and would make a seat index stop meaning what a
 * consumer wired it to mean.
 *
 * <h2>One input read per rider per step</h2>
 * {@link VehicleSeats#readInputs} runs at the top of the step, before anything is decided. The driver's
 * snapshot becomes the {@link RiderIntent} the solver sees; every occupied seat's snapshot is handed to
 * that seat's {@link SeatInputListener} after the move is applied. So the steering and a consumer's
 * listener see the same input from the same instant, and a listener that reacts to the jump key cannot
 * disagree with the step that did or did not act on it.
 *
 * <h2>Where the consumer's two mechanisms run, in order</h2>
 * A consumer may supply {@link VehicleControls} — a map of per-seat listeners — or a
 * {@link VehicleController} — one object per kind of vehicle — or both. Both are driven from the same
 * pass over the same values, in one order, which is the order {@code VehicleController}'s own
 * documentation promises:
 *
 * <ol>
 *   <li>the move is applied, the model's rotation is pushed and the seats are followed, so nothing below
 *       sees a rider whose seat this step has just taken away;</li>
 *   <li>then, per occupied seat in index order, the driver first: that seat's composed
 *       {@link SeatInputListener}, then {@link VehicleController#onPlayerInput} — the same
 *       {@link SeatInput} instance for both, so they cannot disagree;</li>
 *   <li>then {@link VehicleController#onStep} once, with the measured ticks this step integrated.</li>
 * </ol>
 *
 * <p>Specific before general, which is what {@link VehicleControls#listenerFor} already does within one
 * seat — index, then name, then catch-all — with the controller as the most general case of all. The
 * whole pass is skipped when there is nothing wired, which costs one reference comparison and is the
 * common case.
 *
 * <h2>Where the intent comes from when nobody is driving</h2>
 * The solver has always read the <strong>driver's seat</strong>, and it still does. What
 * {@link VehiclePilot} adds is a source for the steps on which that seat is empty: one call, before
 * anything is decided, whose answer is fed to the same {@link VehicleSteering#of} translation a rider's
 * keys go through. So a piloted vehicle is subject to its own control scheme, its own profile and its own
 * terrain response, and the position still has exactly one writer — this step.
 *
 * <p>A rider wins, unconditionally and with no handover logic: the pilot is asked only while
 * {@link VehicleSeats#driver()} is {@code null}, so the moment somebody boards the driver's seat their
 * keys steer and the moment they leave the pilot resumes. There is never a step with two deciders,
 * because the condition is evaluated once per step on the thread that also seats people.
 *
 * <p>The pilot's own failures are contained and the vehicle coasts; unlike a {@link VehicleController} it
 * is not detached, because detaching it would leave an autonomous vehicle parked for ever with nothing
 * saying why. See {@link #pilotIntent}.
 *
 * <p>The other three hooks hang off what already noticed the thing they are about:
 * {@link VehicleController#onSeated} and {@link VehicleController#onVacated} off {@link SeatEvents},
 * after the rider's own message, and {@link VehicleController#onClosed} off {@link #stop(boolean)},
 * before the riders are put down. None of them is on the step, which is why the controller's own
 * documentation states a different thread rule for the last of them.
 */
public final class VehicleImpl implements Vehicle {

    private final @NotNull UUID uniqueIdentifier = UUID.randomUUID();
    private final @NotNull Rig rig;
    private final @NotNull VehicleProfile profile;
    private final @NotNull VehicleHost host;
    private final @NotNull VehicleVisual visual;

    /**
     * Where this vehicle's appearance and animation calls go, or {@code null} when it carries no model.
     *
     * <h2>Why a vehicle routes these at all</h2>
     * Because the alternative is what it used to do: inherit {@link Model}'s fourteen empty defaults and
     * silently ignore every one of them, with no workaround available — {@link #visual()} is internal, so
     * a consumer holding a {@link Vehicle} had no way to reach the model it carries. A plugin tinting
     * every model it owns would tint everything except its vehicles and have nothing to point at.
     *
     * <h2>Why it is the model and not the visual</h2>
     * {@link VehicleVisual} is a lifecycle seam. The thing underneath it on the shipped path is a real
     * {@link pandastic.studio.models.api.binding.RiggedModel}, which already <em>is</em> a {@link Model}
     * with all fourteen setters and the whole animation vocabulary implemented, each one already routed
     * through that class's own {@code control()} discipline — it declines on a released model and defers
     * to the anchor's own scheduler when the calling thread does not own the entity. Routing to it is
     * therefore reusing the vehicle's existing owning-thread policy rather than adding a second one,
     * which is the only acceptable answer here: an appearance call arrives from wherever a consumer
     * happens to be, and this class's own {@link #requireOwningThread} would throw at them instead.
     *
     * <p>{@code null} for {@link VehicleVisual#NONE} and for any other visual that carries no model — a
     * vehicle whose root entity is itself the thing players see is a legitimate shape, and for it the
     * inherited "ignores it rather than throwing" default is the right behaviour rather than a gap.
     * Resolved once at construction because the visual is final.
     */
    private final @Nullable Model appearance;
    private final @NotNull VehicleSettingsSource settings;
    private final @NotNull SimulationClock clock;
    private final @NotNull SimulationLogger logger;

    /** Where this vehicle's seat chart is written when it binds. */
    private final @NotNull SeatChartSink chartSink;

    /** What this vehicle says to its riders, and what each seat's inputs do. The consumer's. */
    private final @NotNull VehicleSetup setup;

    /** Where a rider's input is read, once per occupied seat per step. */
    private final @NotNull RiderInputSource inputs;

    /**
     * What steers this vehicle while the driver's seat is empty.
     *
     * <p>{@link VehiclePilot#NONE} when the consumer supplied none, which is the common case and is why
     * {@link #piloted} exists rather than a null check — the gate is one reference comparison made once,
     * at construction, against an immutable field.
     */
    private final @NotNull VehiclePilot pilot;

    /**
     * Whether {@link #pilot} is anything at all.
     *
     * <p>Asked once at construction, because the pilot is fixed for this vehicle's life. It gates the
     * whole synthetic-input path, so a vehicle with no pilot pays one boolean read per step for the seam
     * existing.
     */
    private final boolean piloted;

    /**
     * The consumer's {@link VehicleController}, contained.
     *
     * <p>{@link VehicleControllerDispatch#INERT} when the setup supplied none, which is the common case
     * and costs nothing per step. Every call into the consumer goes through this and never through
     * {@code setup.controller()} directly — that is where the exception policy lives.
     */
    private final @NotNull VehicleControllerDispatch controller;

    /**
     * Told when a seat fills or empties, which is where the messages come from.
     *
     * <p>A field holding one instance rather than {@code implements SeatEvents}, so that
     * {@code onSeated} and {@code onVacated} do not become part of this class's own surface. Allocated
     * once at construction, which is the same cost.
     */
    private final @NotNull SeatEvents seatEvents = new SeatEvents() {

        @Override
        public void onSeated(@NotNull VehicleSeat seat, @NotNull Player rider) {
            seated(seat, rider);
        }

        @Override
        public void onVacated(@NotNull VehicleSeat seat, @NotNull Player rider) {
            vacated(seat, rider);
        }
    };

    /**
     * Where each occupied seat's input is handed to the consumer's listener.
     *
     * <p>A field rather than a lambda built per step, because a control step must allocate nothing and a
     * capturing lambda in the step body would allocate once per step per vehicle.
     */
    private final @NotNull VehicleSeats.SeatVisitor inputVisitor = this::dispatchSeatInput;

    /**
     * Where each occupied seat's rider HUD is rendered and sent.
     *
     * <p>A field rather than a lambda built per step, for the reason {@link #inputVisitor} is one.
     */
    private final @NotNull VehicleSeats.SeatVisitor hudVisitor = this::sendHud;

    /**
     * The consumer's rider HUD and every third-party element on it, contained.
     *
     * <p>{@link VehicleHudDispatch#INERT} when the setup supplied {@link VehicleHud#SILENT}, which is the
     * common case and costs one boolean read per step. Every call into consumer code goes through this and
     * never through {@code setup.hud()} directly — that is where the exception policy lives.
     */
    private final @NotNull VehicleHudDispatch hud;

    /**
     * The divider that turns a 20 Hz control step into a few sends a second.
     *
     * <p>Region-confined: created with the vehicle and advanced only from the step. See
     * {@link RiderFeedbackCadence} for why it measures elapsed ticks rather than counting steps, and for
     * why it is a divider on this task rather than a task of its own.
     */
    private final @NotNull RiderFeedbackCadence hudCadence = new RiderFeedbackCadence();

    /** Every seat of this vehicle, the riders in them and the carriers they ride. */
    private final @NotNull VehicleSeats seats;

    /**
     * The consumer's listener per seat index, resolved once when the seats are.
     *
     * <p>Resolved at start rather than per step because {@link VehicleControls#listenerFor} composes,
     * and composing allocates. {@code null} at an index means that seat has nothing wired, which is the
     * common case and the one the dispatch skips without building a {@link SeatInput} at all.
     *
     * <p>Empty until {@link #start()}, and region-confined thereafter: written by the start and read by
     * the step, both on the thread that owns the root entity.
     */
    private @Nullable SeatInputListener @NotNull [] seatListeners = new SeatInputListener[0];

    /** Told once, when this vehicle has finished tearing down. See {@link VehicleBinderImpl}. */
    private final @NotNull Consumer<VehicleImpl> onStopped;

    /**
     * Reused every step, and confined to the owning region thread.
     *
     * <p>Along with {@link #previousNanos}, this is why a step allocates nothing but the immutable
     * values it publishes.
     */
    private final @NotNull VehicleSample sample = new VehicleSample();

    /**
     * Reused every step, and confined to the owning region thread.
     *
     * <p>Filled by {@link VehicleHost#probeTerrain} before anything is decided and read once, by the
     * terrain solver, inside the same step. A buffer for the reason {@link #sample} is one; see
     * {@link TerrainSample}.
     */
    private final @NotNull TerrainSample terrain = new TerrainSample();

    /**
     * Decides whether {@link #terrain} is worth filling again, and is the whole of the block-read saving.
     *
     * <p>Reused every step and confined to the owning region thread, like the sample it gates. It is
     * asked from the position and heading this step has already read, so the decision costs no world
     * access at all — see {@link TerrainSampleGate}.
     */
    private final @NotNull TerrainSampleGate terrainGate = new TerrainSampleGate();

    /**
     * Whether this vehicle's profile asks for any terrain reaction at all.
     *
     * <p>Asked once at construction, because it is a property of an immutable profile. It gates the
     * probe, so a vehicle that says nothing about terrain reads no blocks — and it gates the rotation
     * push, which matters more: taking over the renderer's whole-model rotation to hand it back the
     * heading it already had would trade the renderer's own body smoothing for nothing. See
     * {@link VehicleVisual#setBodyRotation}.
     */
    private final boolean terrainActive;

    /**
     * Whether this vehicle is flown rather than driven.
     *
     * <h2>The {@code isInert()} trap's FOURTH appearance, and the one this field exists to close</h2>
     * {@link #terrainActive} gates {@link #pushRotation} wholesale for the life of a vehicle, and an
     * aircraft's terrain response is usually {@link pandastic.studio.models.api.vehicle.TerrainResponse#NONE}
     * — an aircraft has nothing under it to lean or pitch against, so declaring a terrain response would be
     * the surprising thing. Gated on the terrain alone, such a vehicle would compute a pitch and a roll
     * every step from its pilot's own stick and push <strong>not one float</strong>, with nothing anywhere
     * to point at. That is precisely what {@code driftBankDegrees} did, then {@code launchEfficiency}, and
     * now this: three times a predicate assembled from a list of terms has silently switched a layer off,
     * and each time the symptom was invisible from the file the term is in.
     *
     * <p>So the gate is the <em>disjunction</em> of the two and this half is a reference comparison that
     * cannot rot — see {@link VehicleProfile#flies()}. Asked once at construction, for
     * {@link #terrainActive}'s reason: a profile is immutable.
     */
    private final boolean flies;

    /**
     * How far above and below itself a probe looks for a surface, in blocks.
     *
     * <p>Derived from the profile rather than configured: the step height is how far up the vehicle cares
     * about, and one block is how far it has to see either way for a grade between two adjacent columns
     * to exist at all. A key for it would be a second statement of the step height that could disagree
     * with the first.
     */
    private final float terrainReachBlocks;

    /** Published by the control step, read from anywhere. One store per step, of a complete value. */
    private volatile @NotNull VehicleState state = VehicleState.STOPPED;

    /**
     * Published by the control step, read from anywhere.
     *
     * <p>How the model is sitting on the terrain, and the state the next step's blend starts from. One
     * store of one complete value per step, for the reason {@link #state} is.
     */
    private volatile @NotNull TerrainAttitude attitude = TerrainAttitude.LEVEL;

    /** Published by the control step, read from anywhere. */
    private volatile @NotNull VehicleSteering steering = VehicleSteering.NEUTRAL;

    /**
     * How fast this vehicle actually travelled, as the last step that could measure it worked out.
     *
     * <p>Published by the control step and read from anywhere, like the three values above — but a plain
     * {@code float} rather than a reference, because it is one scalar about one thing and there is no
     * combination of it with anything else that has to be coherent. See {@link RiderFeedback} for what it
     * is measured from and for the three kinds of step that cannot measure, each of which keeps the last
     * figure rather than publishing a zero.
     */
    private volatile float groundSpeedBlocksPerTick;

    /**
     * How long this vehicle has been off the ground, in measured ticks.
     *
     * <p>Published by the control step and read from anywhere, and a plain {@code float} for the reason
     * {@link #groundSpeedBlocksPerTick} is: one scalar about one thing, with no combination of it with
     * anything else that has to be coherent. Accumulated by the step that found the root unsupported and
     * reset to exactly {@code 0F} by the first one that does not — so there is no "was airborne" field to
     * get stuck and nothing to time out.
     *
     * <p>Written by the step, by a relocation — the platform's teleport hands the entity a zero velocity,
     * so there is no flight left to be measuring — and by the teardown, which is where
     * {@link #groundSpeedBlocksPerTick} is zeroed for the same reason: a reader that outlives the vehicle
     * should see one that has stopped rather than one still reporting a flight.
     */
    private volatile float airborneTicks;

    /**
     * How many climb-opportunity lines one vehicle may write to the console, ever.
     *
     * <h2>Why this diagnostic exists</h2>
     * The climb is the one behaviour of a vehicle whose failure is <em>silent and externally gated</em>:
     * it needs a terrain reading taken this step (the sampling gates), a readable column ahead (the
     * region and load guards), a support flag the platform refreshed (the root's own tick), and an
     * airborne verdict that did not misread the servo's own lift. Every one of those gates fails without
     * a log line, and three of them depend on machinery outside this class — which is how a live server
     * produced sleds that accelerated, steered and boosted perfectly and never climbed, stable per
     * player, with five code-reading diagnoses in a row wrong about why. One line per opportunity, with
     * every premise on it, is what lets a single live run say <em>which premise failed</em>.
     *
     * <h2>Why a compiled bound and not a {@code diagnostics.yml} key</h2>
     * Deliberate, and argued rather than assumed because this project's configuration rule is absolute.
     * The bound is not a calibration: nothing about a vehicle moves differently at 24 or at 100, and the
     * line's entire value is to be present in the <em>first</em> minute of a live reproduction — before
     * any operator could have edited a key or run a reload. A key would also outlive the investigation
     * as a permanent invitation to re-tune logging that is already self-silencing. The budget is
     * per-vehicle and never replenished, so the steady-state cost on a quiet server is exactly zero
     * lines; the worst case is this many lines per vehicle per plugin load.
     */
    private static final int CLIMB_DIAGNOSTIC_BUDGET = 24;

    /**
     * How many climb-opportunity lines this vehicle may still write; see
     * {@link #CLIMB_DIAGNOSTIC_BUDGET}.
     *
     * <p>Owning-thread only, like every other per-step field: it is read and written by the control
     * step and by nothing else.
     */
    private int climbDiagnosticBudget = CLIMB_DIAGNOSTIC_BUDGET;

    /**
     * How many flight-step lines every aircraft on this server may write between them, ever.
     *
     * <h2>Why server-wide where the climb's is per vehicle</h2>
     * Because a flying step is unconditional and a climb opportunity is not: the climb line is written only
     * on a step that could have climbed, so a per-vehicle budget is spent on exactly the interesting steps
     * and a quiet server costs nothing. A flight line has no such filter — every step of every aircraft is
     * a candidate — so a per-vehicle budget would be multiplied by however many aircraft an operator had
     * parked. One shared countdown bounds the whole console instead, and the first aircraft to fly spends
     * it, which is the one whose flight somebody is watching.
     *
     * <p>Forty is about two seconds of one aircraft, which is a take-off run and the first part of a climb
     * — long enough for the support flag to change, for both attitudes to move and for the airspeed to pass
     * the stall. A restart re-arms it, for {@link #CLIMB_DIAGNOSTIC_BUDGET}'s reason.
     */
    private static final @NotNull AtomicInteger FLIGHT_DIAGNOSTIC_BUDGET = new AtomicInteger(40);

    /**
     * What something outside this layer has commanded this vehicle's furnace to.
     *
     * <p>Written from any thread by {@link #stokeMotor(float)} and read <strong>once</strong> per step,
     * beside the one configuration read, so a writer cannot land between two readers and make the gauge
     * and the physics disagree within a step. A plain {@code volatile float} where a bone hold needs an
     * {@link java.util.concurrent.atomic.AtomicReference}, and the contrast is worth stating: a bone hold
     * is a read-modify-write of one value <em>about several bones</em>, while this is one scalar about one
     * thing.
     *
     * <p>Read by a {@link pandastic.studio.models.api.vehicle.MotorTransmission#MANUAL} motor and ignored
     * by every other, which is the documented no-op on the published method. Cleared when the driver's
     * seat empties; see {@link #vacated}.
     */
    private volatile float stokeDemand;

    /**
     * How much heat something outside this layer has delivered to this vehicle's furnace since the
     * previous step, as a signed fraction of full scale, held as raw float bits.
     *
     * <h2>An accumulator, which is why it is atomic where the two fields around it are volatile</h2>
     * {@link #stokeDemand} is a <em>level</em>: several writes between two steps collapse to the last one,
     * which is right for a lever and is what a plain {@code volatile} gives. This is a <em>delivery</em>,
     * so two of them between two steps must both arrive — two crews chilling one victim in the same step,
     * or a crew boosting while a rival chills them, is an ordinary outcome in a race and the last-write-wins
     * of a volatile would silently drop one of them. Adding to a value therefore has to be a
     * read-modify-write, which is the same argument {@code BoneHoldHolder} is an
     * {@link java.util.concurrent.atomic.AtomicReference} for.
     *
     * <p>And the drain is the other half of it: the step reads <em>and zeroes</em> this in one operation, so
     * a delivery landing between a read and a separate clear cannot be lost. A {@code volatile float}
     * cannot express that at all.
     *
     * <h2>Raw bits rather than an {@code AtomicReference<Float>}</h2>
     * {@link AtomicInteger#accumulateAndGet} over {@link Float#floatToRawIntBits} is allocation-free in
     * both directions, where a boxed accumulator would allocate one {@code Float} on <em>every</em> drain —
     * twenty a second for every vehicle on the server, almost all of them to wrap a zero. The conversion is
     * exact and reversible for every finite value, which is all that ever reaches here:
     * {@link #addHeat(float)} refuses the rest. {@code raw} rather than {@code floatToIntBits} so that no
     * NaN is ever collapsed, which matters only in that it keeps the round trip a pure bit copy.
     *
     * <p>Zero is the empty state in both representations: {@code floatToRawIntBits(0F) == 0}, so a fresh
     * vehicle and a drained one are the same bit pattern and the quiet path is one atomic read of an int.
     *
     * <p>Drained once per step, beside {@link #stokeDemand}, {@link #heldStill} and the one configuration
     * read. Cleared by the teardown and deliberately <strong>not</strong> by the driver's seat emptying —
     * see {@link #vacated} — because a delivery has already happened and cannot go stale.
     */
    private final @NotNull AtomicInteger heatImpulseBits = new AtomicInteger();

    /**
     * Whether something outside this layer has asked this vehicle to stand still.
     *
     * <p>Written from any thread by {@link #holdStill(boolean)} and read <strong>once</strong> per step,
     * beside {@link #stokeDemand} and the one configuration read, so no writer can land between two
     * readers and leave half a step held. A plain {@code volatile boolean} for
     * {@link #stokeDemand}'s reason: one fact about one thing, with no combination of it with anything
     * else that has to be coherent.
     *
     * <p>Cleared by the teardown and by a relocation, and deliberately <strong>not</strong> by the
     * driver's seat emptying — which is the one difference from the field above, and it is the whole
     * point. See {@link #vacated} for the rest of that argument.
     */
    private volatile boolean heldStill;

    /** The control step's own gate. A body that lands after the teardown finds false and does nothing. */
    private volatile boolean alive;

    /**
     * Whether a relocation is in flight.
     *
     * <p>Set on the region thread and cleared on whichever thread finishes the relocation, which is why
     * it is volatile. While it is set the control loop decides nothing and writes nothing <em>to the
     * root</em>: a cross-region teleport removes the entity and its whole passenger tree from the world
     * before re-adding it, so for part of that window there is no entity to move and moving it anyway
     * fails confusingly later rather than immediately.
     *
     * <p>It is deliberately <strong>not</strong> a gate on the two things that are not writes to the
     * root. The model's rotation is a renderer-side value that reaches no entity, and the seat carriers
     * are their own entities with their own schedulers and their own ownership checks — so both continue
     * across the step that starts a relocation. Gating them was this layer's longest-standing visible
     * defect: a moving vehicle showed no lean and left its riders behind.
     */
    private volatile boolean relocating;

    /** Region-confined: the clock reading the previous step took. */
    private long previousNanos;

    /** Region-confined: whether {@link #previousNanos} means anything yet. */
    private boolean clockSeeded;

    /**
     * Region-confined: the rotation last handed to the visual, and whether one ever was.
     *
     * <p>The emission gate. A rotation travels as two bytes, so an angle that has moved by less than one
     * of them is a packet that cannot change a pixel; {@link TerrainSolver#isVisiblyDifferent} is where
     * that fact is written down. Kept here rather than derived from the attitude because the question is
     * "what does the client already have", which is about what was sent and not about what was decided.
     */
    private float sentPitchDegrees;

    /** Region-confined: see {@link #sentPitchDegrees}. */
    private float sentYawDegrees;

    /**
     * Region-confined: the roll last handed to the visual, gated differently from the other two.
     *
     * <p>Exact equality rather than {@link TerrainSolver#isVisiblyDifferent}, and that is not an
     * oversight. The byte granularity is a property of the <em>pitch and yaw</em> channel: those two are
     * the renderer's own whole-model rotation and the protocol packs them into one byte each. A roll
     * cannot travel there at all — {@code ModelRotation} has two components — so it goes through the pose
     * sink's per-bone quaternions, where it is a float and a sub-byte change is drawable. The gate that
     * belongs to that channel is the render layer's configured dirty epsilon, which the sink applies
     * itself; applying a coarser one here would hide bank angles the path it actually takes can carry.
     *
     * <p>What this costs is a {@code setBodyRotation} call on every step a vehicle's bank is still
     * settling even though its pitch and heading have stopped moving. That call is two field assignments
     * — a supplier onto the tracker, which the pipeline's own equality check drops when it says the same
     * thing, and one volatile write into the sink — so the step pays nothing it did not already pay, and
     * the packet decision stays where the epsilon is configured.
     */
    private float sentRollDegrees;

    /** Region-confined: whether a rotation has ever been pushed, so the first one is always sent. */
    private boolean rotationSeeded;

    /**
     * Region-confined: the measured ticks the step currently running integrated.
     *
     * <p>Stashed for the HUD pass alone, because {@link VehicleSeats.SeatVisitor} is a fixed signature and
     * a capturing lambda rebuilt per step would be the one allocation this layer refuses. Written and read
     * in the same step on the same thread, a few lines apart.
     */
    private float hudTicks;

    /**
     * Region-confined: the width ceiling the step currently running decided against.
     *
     * <p>Stashed beside {@link #hudTicks} and for the same reason, out of the one configuration read that
     * decided the rest of the step — so a reload landing mid-pass cannot drop one rider's contribution
     * against one ceiling and the next rider's against another.
     */
    private int hudLineWidth;

    /**
     * Region-confined: whether the operator permitted a HUD as of this step's one configuration read.
     *
     * <p>Held rather than re-read, because {@link #clearHud} is reached from {@link #vacated} — which the
     * follow pass can call from the <em>middle</em> of a step. A second {@code settings.current()} there
     * would be two snapshot reads inside one step, which is the generation-straddling hazard this project
     * avoids everywhere else: the motion would have been decided against one file and the clearing send
     * judged against the next.
     *
     * <p>A dismount from outside a step therefore reads the last step's answer, which is the generation in
     * force the last time this vehicle decided anything. {@code false} until the first step has run, which
     * is correct rather than conservative: nothing has been sent yet, so there is nothing to clear.
     */
    private boolean hudPermitted;

    /**
     * Region-confined: whose boarding refusal has already been reported to the operator.
     *
     * <p>The "once per rider per vehicle" half of {@link #notify}. A player who cannot board will click
     * again — a click is how boarding is attempted — so reporting per attempt would scroll the one line
     * that names the cause off the console, and a log that scrolls is a log nobody reads. Keyed by uuid
     * rather than by {@link Player}, because the entry has to survive the player reconnecting as a
     * different instance; it is the <em>diagnosis</em> that has already been printed, not the object.
     *
     * <p>A plain {@link HashSet} because the one path that reaches it is
     * {@link BoardingOutcome#CARRIER_UNAVAILABLE} out of {@link #boardAt}, which is past
     * {@link #requireOwningThread}, so this is only ever touched by the thread that owns the root entity.
     * Never cleared: a handle is single use, so the set dies with the vehicle, and it is bounded by the
     * number of distinct players who tried to board this one.
     */
    private final @NotNull Set<UUID> reportedBoardingRefusals = new HashSet<>();

    /** The single-use latch. Guarded by {@code this}. */
    private boolean stopped;

    /** Guarded by {@code this}: only the lifecycle methods touch these. */
    private @Nullable VehicleTask controlTask;

    /**
     * The period the live control loop was dispatched at, which is what {@link #reload()} compares
     * against. A repeating task's rate belongs to the platform, so the configured period and the
     * scheduled one can differ — between a reload and the call that acts on it.
     */
    private long scheduledPeriodTicks;

    /**
     * @param rig       the rig this vehicle's visual drives, held for diagnostics and for the api
     * @param profile   how this vehicle drives, already validated against the operator's bounds
     * @param host      the root entity, and the only thing allowed to touch it
     * @param visual    the model riding on it, or {@link VehicleVisual#NONE}
     * @param settings  where the clamps and thresholds come from
     * @param clock     the monotonic clock each step differences
     * @param logger    where a step that threw is reported. The platform swallows anything that escapes
     *                  a scheduled body and keeps the task alive, so a vehicle that throws every step
     *                  would otherwise be silent forever
     * @param chartSink where the seat chart is written when this vehicle starts, or
     *                  {@link SeatChartSink#NONE}. The operator's own switch is read from configuration
     *                  rather than expressed by passing {@code NONE} — a caller that has a logger should
     *                  hand it over and let the file decide
     * @param onStopped told once when this vehicle has torn down, whether it ever started or not
     */
    public VehicleImpl(
            @NotNull Rig rig,
            @NotNull VehicleProfile profile,
            @NotNull VehicleHost host,
            @NotNull VehicleVisual visual,
            @NotNull VehicleSettingsSource settings,
            @NotNull SimulationClock clock,
            @NotNull SimulationLogger logger,
            @NotNull SeatChartSink chartSink,
            @NotNull Consumer<VehicleImpl> onStopped
    ) {
        this(rig, profile, host, visual, settings, clock, logger, chartSink, VehicleSetup.DEFAULT,
                RiderInputSource.fromHost(host), onStopped);
    }

    /**
     * @param rig       the rig this vehicle's visual drives, held for diagnostics and for the api
     * @param profile   how this vehicle drives, already validated against the operator's bounds
     * @param host      the root entity, and the only thing allowed to touch it
     * @param visual    the model riding on it, or {@link VehicleVisual#NONE}
     * @param settings  where the clamps and thresholds come from
     * @param clock     the monotonic clock each step differences
     * @param logger    where a step that threw is reported, and where a consumer's seat listener that
     *                  threw is reported too — the platform swallows anything that escapes a scheduled
     *                  body and keeps the task alive, so neither would otherwise be heard of again
     * @param chartSink where the seat chart is written when this vehicle starts
     * @param setup     what this vehicle says to its riders and what each seat's inputs do. The
     *                  consumer's, per kind of vehicle; {@link VehicleSetup#DEFAULT} is this plugin's
     *                  own messages and no per-seat controls
     * @param inputs    where a rider's input is read. {@link RiderInputSource#of} over the input
     *                  controller is the production source;
     *                  {@link RiderInputSource#fromHost(VehicleHost)} is the movement-only fallback a
     *                  server with no input layer gets
     * @param onStopped told once when this vehicle has torn down, whether it ever started or not
     */
    public VehicleImpl(
            @NotNull Rig rig,
            @NotNull VehicleProfile profile,
            @NotNull VehicleHost host,
            @NotNull VehicleVisual visual,
            @NotNull VehicleSettingsSource settings,
            @NotNull SimulationClock clock,
            @NotNull SimulationLogger logger,
            @NotNull SeatChartSink chartSink,
            @NotNull VehicleSetup setup,
            @NotNull RiderInputSource inputs,
            @NotNull Consumer<VehicleImpl> onStopped
    ) {
        this(rig, profile, host, visual, settings, clock, logger, chartSink, setup, inputs,
                reportingThrough(logger), onStopped);
    }

    /**
     * @param rig       the rig this vehicle's visual drives, held for diagnostics and for the api
     * @param profile   how this vehicle drives, already validated against the operator's bounds
     * @param host      the root entity, and the only thing allowed to touch it
     * @param visual    the model riding on it, or {@link VehicleVisual#NONE}
     * @param settings  where the clamps and thresholds come from
     * @param clock     the monotonic clock each step differences
     * @param logger    where a step that threw is reported, and where a consumer's seat listener that
     *                  threw is reported too
     * @param chartSink where the seat chart is written when this vehicle starts
     * @param setup     what this vehicle says to its riders, what each seat's inputs do, and the one
     *                  controller that owns this kind of vehicle's behaviour
     * @param inputs    where a rider's input is read
     * @param faults    where the consumer's {@link VehicleController} goes when it throws, and what
     *                  decides whether to keep calling it. The production value is the input layer's own
     *                  throttling sink, so a controller and a bound input handler are judged by one
     *                  policy out of one pair of keys; see {@link VehicleControllerDispatch}
     * @param onStopped told once when this vehicle has torn down, whether it ever started or not
     */
    public VehicleImpl(
            @NotNull Rig rig,
            @NotNull VehicleProfile profile,
            @NotNull VehicleHost host,
            @NotNull VehicleVisual visual,
            @NotNull VehicleSettingsSource settings,
            @NotNull SimulationClock clock,
            @NotNull SimulationLogger logger,
            @NotNull SeatChartSink chartSink,
            @NotNull VehicleSetup setup,
            @NotNull RiderInputSource inputs,
            @NotNull InputFaultSink faults,
            @NotNull Consumer<VehicleImpl> onStopped
    ) {
        this(rig, profile, host, visual, settings, clock, logger, chartSink, setup, inputs, faults,
                VehiclePilot.NONE, onStopped);
    }

    /**
     * @param rig       the rig this vehicle's visual drives, held for diagnostics and for the api
     * @param profile   how this vehicle drives, already validated against the operator's bounds
     * @param host      the root entity, and the only thing allowed to touch it
     * @param visual    the model riding on it, or {@link VehicleVisual#NONE}
     * @param settings  where the clamps and thresholds come from
     * @param clock     the monotonic clock each step differences
     * @param logger    where a step that threw is reported, and where a consumer's seat listener or pilot
     *                  that threw is reported too
     * @param chartSink where the seat chart is written when this vehicle starts
     * @param setup     what this vehicle says to its riders, what each seat's inputs do, and the one
     *                  controller that owns this kind of vehicle's behaviour
     * @param inputs    where a rider's input is read
     * @param faults    where the consumer's {@link VehicleController} goes when it throws
     * @param pilot     what steers this vehicle while the driver's seat is empty, or
     *                  {@link VehiclePilot#NONE}. Fixed for the vehicle's life, so there is never a step
     *                  on which the thing deciding has changed under a rider
     * @param onStopped told once when this vehicle has torn down, whether it ever started or not
     */
    public VehicleImpl(
            @NotNull Rig rig,
            @NotNull VehicleProfile profile,
            @NotNull VehicleHost host,
            @NotNull VehicleVisual visual,
            @NotNull VehicleSettingsSource settings,
            @NotNull SimulationClock clock,
            @NotNull SimulationLogger logger,
            @NotNull SeatChartSink chartSink,
            @NotNull VehicleSetup setup,
            @NotNull RiderInputSource inputs,
            @NotNull InputFaultSink faults,
            @NotNull VehiclePilot pilot,
            @NotNull Consumer<VehicleImpl> onStopped
    ) {
        this(rig, profile, host, visual, settings, clock, logger, chartSink, setup, inputs, faults,
                pilot, VehicleHudDispatch.INERT, onStopped);
    }

    /**
     * @param rig       the rig this vehicle's visual drives, held for diagnostics and for the api
     * @param profile   how this vehicle drives, already validated against the operator's bounds
     * @param host      the root entity, and the only thing allowed to touch it
     * @param visual    the model riding on it, or {@link VehicleVisual#NONE}
     * @param settings  where the clamps and thresholds come from
     * @param clock     the monotonic clock each step differences
     * @param logger    where a step that threw is reported, and where a consumer's seat listener or pilot
     *                  that threw is reported too
     * @param chartSink where the seat chart is written when this vehicle starts
     * @param setup     what this vehicle says to its riders, what it shows them, what each seat's inputs
     *                  do, and the one controller that owns this kind of vehicle's behaviour
     * @param inputs    where a rider's input is read
     * @param faults    where the consumer's {@link VehicleController} goes when it throws
     * @param pilot     what steers this vehicle while the driver's seat is empty, or
     *                  {@link VehiclePilot#NONE}
     * @param hud       where this vehicle's rider HUD is rendered, with the consumer's template and the
     *                  server-wide element registry behind it, or {@link VehicleHudDispatch#INERT}. Built
     *                  by the binder rather than here, because the registry is the server's and this class
     *                  must not know how to reach one
     * @param onStopped told once when this vehicle has torn down, whether it ever started or not
     */
    public VehicleImpl(
            @NotNull Rig rig,
            @NotNull VehicleProfile profile,
            @NotNull VehicleHost host,
            @NotNull VehicleVisual visual,
            @NotNull VehicleSettingsSource settings,
            @NotNull SimulationClock clock,
            @NotNull SimulationLogger logger,
            @NotNull SeatChartSink chartSink,
            @NotNull VehicleSetup setup,
            @NotNull RiderInputSource inputs,
            @NotNull InputFaultSink faults,
            @NotNull VehiclePilot pilot,
            @NotNull VehicleHudDispatch hud,
            @NotNull Consumer<VehicleImpl> onStopped
    ) {
        this.rig = Objects.requireNonNull(rig, "rig");
        this.profile = Objects.requireNonNull(profile, "profile");
        this.host = Objects.requireNonNull(host, "host");
        this.visual = Objects.requireNonNull(visual, "visual");
        // See the field: the model behind the visual, when there is one, and null when the visual carries
        // none. Asked once because the visual is final, so the answer cannot change under a caller.
        this.appearance = visual instanceof RiggedVehicleVisual rigged ? rigged.model() : null;
        this.settings = Objects.requireNonNull(settings, "settings");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.chartSink = Objects.requireNonNull(chartSink, "chartSink");
        this.setup = Objects.requireNonNull(setup, "setup");
        this.inputs = Objects.requireNonNull(inputs, "inputs");
        this.pilot = Objects.requireNonNull(pilot, "pilot");
        // One comparison against the identity value, made once: the pilot is final, so the answer cannot
        // change and a step need not re-ask it.
        this.piloted = pilot != VehiclePilot.NONE;
        this.hud = Objects.requireNonNull(hud, "hud");
        this.onStopped = Objects.requireNonNull(onStopped, "onStopped");
        this.seats = new VehicleSeats(rig, host, this.seatEvents);
        this.controller = VehicleControllerDispatch.of(
                setup.controller(), Objects.requireNonNull(faults, "faults"), rig.getName());
        // All three derived from an immutable profile, so all three are constants for this vehicle's life.
        this.terrainActive = !profile.terrain().isInert();
        this.flies = profile.flies();
        this.terrainReachBlocks = Math.max(
                profile.terrain().stepHeightBlocks(), TerrainSample.PROBE_RUN_BLOCKS);
    }

    /**
     * The fault policy a caller that supplied none gets: report every time, never give up.
     *
     * <p>Not a second policy — it is the <em>unconfigured</em> one. The throttling interval and the
     * number of consecutive failures that detaches a controller are both operator configuration, and a
     * caller that handed over no sink has not said what either should be; inventing a figure here is
     * exactly the hardcoded tunable this project refuses. Reporting every occurrence and never detaching
     * is what a consumer's seat input listener has always got on this path, so a vehicle built through
     * the shorter constructor behaves as it did before controllers existed.
     *
     * <p>The production path supplies the real sink; see the twelve-argument constructor.
     *
     * <p>Package-private rather than private so that {@link VehicleBinderImpl} can name it and keep one
     * construction path: a binder with no sink to borrow needs this same fallback, and letting it reach
     * the fallback is better than giving it a second constructor to pick between — two paths through a
     * creation are two places a later argument can be forgotten.
     */
    static @NotNull InputFaultSink reportingThrough(@NotNull SimulationLogger logger) {
        Objects.requireNonNull(logger, "logger");
        return (described, failure) -> {
            logger.error(described + " threw", failure);
            return true;
        };
    }

    /**
     * The uuid of the entity this vehicle is built on.
     *
     * <h2>A uuid and never the entity, which is the whole point</h2>
     * {@code Vehicle#getEntity()} answers empty on purpose: a caller holding the root could seat a
     * rider on it directly and take the vehicle's movement away from this layer, so the handle is
     * withheld rather than documented as off-limits. A uuid gives up none of that — it answers
     * "is this yours" and nothing else, and it cannot be mounted, moved or removed.
     *
     * <p>Internal-only, and deliberately not on the published {@code Vehicle}: the one caller is
     * {@link VehicleBoardingListener}, which needs to turn a clicked entity into a vehicle. A
     * consumer with the same need has the listener's behaviour already.
     *
     * @return the root's uuid, which outlives the root itself
     */
    public @NotNull UUID rootId() {
        return this.host.rootId();
    }

    @Override
    public @NotNull UUID getUniqueIdentifier() {
        return this.uniqueIdentifier;
    }

    @Override
    public @NotNull Rig getRig() {
        return this.rig;
    }

    @Override
    public @NotNull VehicleProfile getProfile() {
        return this.profile;
    }

    @Override
    public @NotNull VehicleState getState() {
        return this.state;
    }

    @Override
    public @NotNull VehicleSteering getSteering() {
        return this.steering;
    }

    @Override
    public float getGroundSpeedBlocksPerTick() {
        return this.groundSpeedBlocksPerTick;
    }

    @Override
    public float getAirborneTicks() {
        return this.airborneTicks;
    }

    /**
     * {@inheritDoc}
     *
     * <p>One volatile write and nothing else — no validation of the range, because the motor law clamps a
     * commanded fraction into the unit interval and a caller integrating its own boiler should not have to
     * clamp twice. A non-finite value is refused here rather than carried into a step, so the bad
     * arithmetic fails at the caller rather than on a region thread one step later.
     */
    @Override
    public void stokeMotor(float fraction) {
        if (!Float.isFinite(fraction)) {
            throw new IllegalArgumentException("A stoke demand must be finite but was " + fraction
                    + "; a value outside 0..1 is clamped by the motor law, but a non-finite one would"
                    + " reach a control step and refuse a whole state there");
        }
        this.stokeDemand = fraction;
    }

    /**
     * {@inheritDoc}
     *
     * <h2>Two refusals, and the order of the three tests is the decision</h2>
     * The finiteness is checked <strong>first</strong> and throws, because a non-finite impulse is a bug in
     * the caller's arithmetic whatever the vehicle is, and a caller whose delivery was going to be refused
     * anyway should still be told that the number it computed is not a number. Then the two conditions that
     * answer {@code false}: the liveness, so a race plugin feeding a wreck is told now rather than when the
     * grid is empty, and the furnace, so a consumer's motorless cart is not heatable by a third plugin's
     * item. Both of those are states of the world rather than caller bugs, which is why neither throws.
     *
     * <p>The profile is immutable and fixed for this vehicle's life, so {@link VehicleProfile#hasMotor()}
     * is asked here rather than in the step and a motorless vehicle costs the accumulator nothing at all —
     * no contention, and nothing for the step to drain.
     *
     * <h2>One atomic accumulation and nothing else</h2>
     * Not a write: {@link #heatImpulseBits} explains why two deliveries between two steps both have to
     * arrive. Nothing about the state, the attitude or the sample is touched, every one of which has
     * exactly one writer — the control step on the owning thread — and this method is documented safe from
     * any thread. What a delivery changes is what the next step decides.
     */
    @Override
    public boolean addHeat(float fraction) {
        if (!Float.isFinite(fraction)) {
            throw new IllegalArgumentException("A heat impulse must be finite but was " + fraction
                    + "; a value outside -1..1 is clamped with the heat it lands in, but a non-finite one"
                    + " would reach a control step and refuse a whole state there");
        }
        if (!this.alive || !this.profile.hasMotor()) {
            return false;
        }
        // Exactly zero is accepted above and is a no-op here by arithmetic: the accumulated sum does not
        // move, so the drain still sees the empty bit pattern and the step still takes the quiet path.
        this.heatImpulseBits.accumulateAndGet(Float.floatToRawIntBits(fraction),
                VehicleImpl::sumAsBits);
        return true;
    }

    /**
     * The sum of two float-bit patterns, as a float-bit pattern.
     *
     * <p>A named static rather than a lambda at the call site so that it is one method object created once
     * per class rather than per call, and so that the one place this encoding is interpreted has a name.
     * See {@link #heatImpulseBits} for why the accumulator holds bits at all.
     *
     * @param accumulated what has been delivered since the last drain
     * @param delivered   what is being delivered now
     * @return the sum
     */
    private static int sumAsBits(int accumulated, int delivered) {
        return Float.floatToRawIntBits(
                Float.intBitsToFloat(accumulated) + Float.intBitsToFloat(delivered));
    }

    /**
     * {@inheritDoc}
     *
     * <p>One volatile read and one volatile write. The liveness is asked first so that a countdown
     * holding a vehicle that has already been torn down is told now rather than discovering it when the
     * grid is empty — a despawned vehicle decides nothing, so there is nothing left for a hold to stop,
     * and the field would never be read again either.
     *
     * <p>Nothing else happens here, and in particular the attitude, the state and the sample are
     * <strong>not</strong> touched: every one of them has exactly one writer, which is the control step on
     * the owning thread, and this method is documented safe from any thread. What a hold changes is what
     * the next step decides; see {@link VehicleStepper#plan}.
     */
    @Override
    public boolean holdStill(boolean held) {
        if (!this.alive) {
            return false;
        }
        this.heldStill = held;
        return true;
    }

    @Override
    public boolean isHeldStill() {
        return this.heldStill;
    }

    /**
     * {@inheritDoc}
     *
     * <h2>The split between here and {@link #performRelocation}</h2>
     * Everything that can be decided without touching the root entity is decided here, on the caller's
     * own thread, so a caller that got the arithmetic wrong or asked for another world finds out at the
     * call rather than a tick later on a region thread. What is left — the liveness of the vehicle, the
     * world the root is actually in, and the relocation itself — needs the owning thread, so it runs
     * there whether that is this thread or one this hands the work to.
     *
     * <p>The world identity is taken off the {@link org.bukkit.Location} here rather than inside the
     * deferred body, because a {@code Location} holds its world through a {@link java.lang.ref.Reference}
     * and {@code getWorld()} throws once that world has been unloaded. Resolving it on the caller's
     * thread means a destination in a world that has since gone answers {@code false} at the call instead
     * of throwing inside a scheduled body, where nothing would see it.
     */
    @Override
    public boolean relocate(@NotNull Location destination, boolean halt) {
        Objects.requireNonNull(destination, "destination");
        final World world = destination.getWorld();
        if (world == null) {
            return false;
        }
        final double x = destination.getX();
        final double y = destination.getY();
        final double z = destination.getZ();
        final float yawDegrees = destination.getYaw();
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || !Float.isFinite(yawDegrees)) {
            return false;
        }
        // Two volatile reads, both of which the owning thread re-checks. Asked here as well so that a
        // caller relocating a vehicle that is already gone, or one already mid-teleport, is told now
        // rather than having a task scheduled onto a thread that will refuse it in silence.
        if (!this.alive || this.relocating) {
            return false;
        }

        final UUID destinationWorld = world.getUID();
        if (this.host.isOwnedByCurrentThread()) {
            return performRelocation(destinationWorld, x, y, z, yawDegrees, halt);
        }
        return this.host.submit(() -> performRelocation(destinationWorld, x, y, z, yawDegrees, halt));
    }

    /**
     * Starts one consumer-requested relocation, on the thread that owns the root entity.
     *
     * <p>The same three writes the step's own {@link #relocate(VehicleMove)} performs, in the same order
     * and for the same reasons — the gate first so the loop stops deciding, the climb forgotten
     * synchronously because its completion callback runs on the destination region's thread, and the
     * sample left describing the destination so the seat follow carries the riders there. What it adds is
     * the world check, which the step's own path does not need because a displacement cannot leave a
     * world, and the optional halt.
     *
     * <p>The state write goes through the same field the control step writes, on the same thread, so
     * there is still exactly one writer: a halted relocation publishes {@link VehicleState#atRest()} with
     * the destination's heading, which keeps the furnace and drops the speeds.
     *
     * @return whether the relocation was started
     */
    private boolean performRelocation(
            @NotNull UUID destinationWorld,
            double x,
            double y,
            double z,
            float yawDegrees,
            boolean halt
    ) {
        if (!this.alive || this.relocating) {
            return false;
        }
        final UUID rootWorld = this.host.worldId();
        if (rootWorld != null && !rootWorld.equals(destinationWorld)) {
            // The platform's teleport is reached through this host, which applies the destination inside
            // the world the root is already in. Carrying on would put the vehicle at these coordinates in
            // the wrong world, which is the one outcome worse than refusing.
            return false;
        }

        this.relocating = true;
        this.attitude = this.attitude.withoutClimb();
        // The same split: what described where the vehicle was is forgotten. The platform's teleport
        // hands the entity a zero velocity, so a vehicle that was falling arrives not falling, and a
        // flight figure that survived the relocation would be describing an arc that no longer exists.
        this.airborneTicks = 0F;
        // And the hold, which is the third thing a relocation forgets and is forgotten for the same
        // reason the other two are: a hold is a statement about where the vehicle is STANDING, and this
        // vehicle is being sent somewhere else. Carried across, it would pin the vehicle at a destination
        // the hold never described — so "hold it on the grid" would silently become "hold it wherever
        // anything sends it next". Published through the same field the setter writes, on a thread that
        // owns the root, which is where every other write in this method already is.
        this.heldStill = false;
        // The unnamed variable, because the outcome is deliberately not read and a named parameter nothing
        // uses reads as an oversight rather than as a decision. A relocation that failed is a root the
        // platform is removing, and the next step reads the real position back and tears the vehicle down
        // if it has gone — so the honest handling of both answers is the same one, which is to stop
        // refusing to decide. The seam declares the outcome because the question is worth asking at the
        // seam; see VehicleHost#teleport.
        this.host.teleport(x, y, z, yawDegrees, _ -> this.relocating = false);
        this.sample.set(x, y, z, yawDegrees);
        if (halt) {
            this.state = this.state.atRest().withYaw(yawDegrees);
        }
        return true;
    }

    /**
     * {@inheritDoc}
     *
     * <p>The rider in the <strong>driver's</strong> seat, which is the one whose input this vehicle is
     * steered by. Empty when the driver's seat is free, when the rig declares no driver's seat, and when
     * the rig's seats did not resolve — a vehicle can be full of passengers and have no rider by this
     * definition, which is the right answer for a method whose subject is who is driving.
     *
     * @see #getRiders()
     */
    @Override
    public @NotNull Optional<Player> getRider() {
        return Optional.ofNullable(this.seats.driver());
    }

    @Override
    public @NotNull SeatPlan getSeatPlan() {
        return this.seats.plan();
    }

    @Override
    public @NotNull SeatOccupancy getSeating() {
        return this.seats.occupancy();
    }

    @Override
    public @NotNull VehicleMessages getMessages() {
        return this.setup.messages();
    }

    @Override
    public @NotNull VehicleControls getControls() {
        return this.setup.controls();
    }

    /**
     * Everybody aboard, in seat index order, driver first.
     *
     * <p>Overridden rather than inherited from {@link Vehicle#getRiders()}'s default only to say where
     * it comes from: one read of one immutable occupancy, published whole by the thread that seats
     * people, and therefore safe from any thread.
     */
    @Override
    public @NotNull List<Player> getRiders() {
        return this.seats.riders();
    }

    /**
     * Every seat this vehicle's rig declared and what each one turned out to be.
     *
     * <p>Empty until {@link #start()} has resolved them. This is what the seat chart is drawn from, and
     * it is kept rather than discarded so that a later question — why can nobody sit on this vehicle —
     * has an answer that does not require re-reading the log.
     */
    public @NotNull SeatChart getSeatChart() {
        return this.seats.chart();
    }

    // ------------------------------------------------------------------ appearance and animation
    //
    // Thirteen of Model's fourteen setters, the four held-bone operations and the whole animation
    // vocabulary, each handed to the model this vehicle carries. See the #appearance field for why they
    // go to the model rather than through the VehicleVisual seam, and for why that reuses this layer's
    // owning-thread policy instead of adding a second one. A vehicle with no model keeps the inherited
    // no-op.
    //
    // The fourteenth is setRotation, which a vehicle ignores on purpose: the whole-model rotation is the
    // terrain layer's, written every step from the attitude this vehicle decided. See Vehicle's own
    // declaration of it, and #pushRotation for the writer. Note that holdBoneRotation is NOT the same
    // situation and is routed: it writes one BONE, which the terrain layer never touches, and once a
    // hold suspends that bone's physics it has no competing writer at all.

    /**
     * {@inheritDoc}
     *
     * <p>Composes with the renderer's own scale rather than replacing it, and survives the pose
     * pipeline's emissions, because the model behind this is a rigged one and that is what its scale
     * control already does.
     */
    @Override
    public void setScale(float scale) {
        if (this.appearance != null) {
            this.appearance.setScale(scale);
        }
    }

    @Override
    public void setTint(int rgb) {
        if (this.appearance != null) {
            this.appearance.setTint(rgb);
        }
    }

    @Override
    public void clearTint() {
        if (this.appearance != null) {
            this.appearance.clearTint();
        }
    }

    @Override
    public void setGlow(boolean glow) {
        if (this.appearance != null) {
            this.appearance.setGlow(glow);
        }
    }

    @Override
    public void setGlowColor(int rgb) {
        if (this.appearance != null) {
            this.appearance.setGlowColor(rgb);
        }
    }

    @Override
    public void setGlint(boolean glint) {
        if (this.appearance != null) {
            this.appearance.setGlint(glint);
        }
    }

    @Override
    public void setBrightness(int blockLight, int skyLight) {
        if (this.appearance != null) {
            this.appearance.setBrightness(blockLight, skyLight);
        }
    }

    @Override
    public void setViewRange(float blocks) {
        if (this.appearance != null) {
            this.appearance.setViewRange(blocks);
        }
    }

    /**
     * {@inheritDoc}
     *
     * <p>Hides the <em>model</em> and nothing else. The root entity keeps its hitbox, its collision and
     * its position, the control loop keeps deciding, and the riders stay in their seats — a seat is a
     * carrier on a locator of the model, and a model that is not drawn still has its locators where the
     * animation put them. So an invisible vehicle still drives and still carries people, which is what
     * this is for.
     */
    @Override
    public void setVisible(boolean visible) {
        if (this.appearance != null) {
            this.appearance.setVisible(visible);
        }
    }

    /**
     * {@inheritDoc}
     *
     * <p>Note that hiding the bone a seat hangs off does not take the seat away: a seat is resolved
     * against a <em>locator</em>, which is a position in the model rather than something drawn, and
     * {@link #getSeating()} goes on reporting whoever is in it. A rigger hiding a vehicle's bodywork
     * therefore gets riders floating in place rather than riders ejected, which is the less surprising
     * of the two.
     */
    @Override
    public void setBoneVisible(@NotNull String boneName, boolean visible) {
        if (this.appearance != null) {
            this.appearance.setBoneVisible(boneName, visible);
        }
    }

    @Override
    public void setBoneTint(@NotNull String boneName, int rgb) {
        if (this.appearance != null) {
            this.appearance.setBoneTint(boneName, rgb);
        }
    }

    @Override
    public void clearBoneTint(@NotNull String boneName) {
        if (this.appearance != null) {
            this.appearance.clearBoneTint(boneName);
        }
    }

    @Override
    public void setBoneGlow(@NotNull String boneName, boolean glow) {
        if (this.appearance != null) {
            this.appearance.setBoneGlow(boneName, glow);
        }
    }

    /**
     * {@inheritDoc}
     *
     * <p>Routed to the visual's model like every other per-bone call, and it is the one a vehicle
     * controller actually needs: a yoke, a throttle and a brake are bones of this model and turning them
     * is what makes a control read as being used. Note this is <em>not</em>
     * {@link #setRotation(float, float)}'s situation — the whole-model attitude has exactly one writer,
     * the control step, while a bone a consumer holds has no other writer at all once the hold suspends
     * its physics.
     *
     * <p>Safe from the control step, which is where it will be called from: it publishes one immutable
     * value for the off-tick simulation and touches nothing region-bound.
     */
    @Override
    public boolean holdBoneRotation(
            @NotNull String boneName,
            float pitchDegrees,
            float yawDegrees,
            float rollDegrees
    ) {
        return this.appearance != null
                && this.appearance.holdBoneRotation(boneName, pitchDegrees, yawDegrees, rollDegrees);
    }

    @Override
    public boolean releaseBoneRotation(@NotNull String boneName) {
        return this.appearance != null && this.appearance.releaseBoneRotation(boneName);
    }

    @Override
    public int releaseAllBoneRotations() {
        return this.appearance != null ? this.appearance.releaseAllBoneRotations() : 0;
    }

    @Override
    public boolean isBoneRotationHeld(@NotNull String boneName) {
        return this.appearance != null && this.appearance.isBoneRotationHeld(boneName);
    }

    /**
     * {@inheritDoc}
     *
     * <p>Routed to the visual exactly as the per-model hold is, and for the same reason it is routed at
     * all: {@code visual()} is internal and stays internal, so inheriting the empty default would leave
     * a consumer with no workaround. Unlike the per-model hold it suspends no physics, which on a
     * vehicle is the difference worth knowing: a bone held for one rider still carries the sled's own
     * secondary motion underneath, for them and for everybody.
     */
    @Override
    public boolean holdBoneRotation(
            @NotNull Player viewer,
            @NotNull String boneName,
            float pitchDegrees,
            float yawDegrees,
            float rollDegrees
    ) {
        return this.appearance != null && this.appearance.holdBoneRotation(
                viewer, boneName, pitchDegrees, yawDegrees, rollDegrees);
    }

    @Override
    public boolean releaseBoneRotation(@NotNull Player viewer, @NotNull String boneName) {
        return this.appearance != null && this.appearance.releaseBoneRotation(viewer, boneName);
    }

    @Override
    public int releaseAllBoneRotations(@NotNull Player viewer) {
        return this.appearance != null ? this.appearance.releaseAllBoneRotations(viewer) : 0;
    }

    @Override
    public boolean isBoneRotationHeld(@NotNull Player viewer, @NotNull String boneName) {
        return this.appearance != null && this.appearance.isBoneRotationHeld(viewer, boneName);
    }

    @Override
    public @NotNull Set<String> getAnimationNames() {
        return this.appearance != null ? this.appearance.getAnimationNames() : Collections.emptySet();
    }

    /**
     * {@inheritDoc}
     *
     * <p>A vehicle's clips are the renderer's and are driven by the renderer, which is the same thing
     * that makes a vehicle's wheels turn and its legs swing: nothing in this class poses a bone. So a
     * consumer starting a horn animation or a door clip is not competing with the control loop, and the
     * pose pipeline composes against whatever the clip is doing rather than overwriting it.
     */
    @Override
    public boolean playAnimation(@NotNull String animationName) {
        return this.appearance != null && this.appearance.playAnimation(animationName);
    }

    @Override
    public boolean playAnimationOnce(@NotNull String animationName) {
        return this.appearance != null && this.appearance.playAnimationOnce(animationName);
    }

    @Override
    public boolean stopAnimation(@NotNull String animationName) {
        return this.appearance != null && this.appearance.stopAnimation(animationName);
    }

    @Override
    public boolean replaceAnimation(@NotNull String targetAnimation, @NotNull String newAnimation) {
        return this.appearance != null
                && this.appearance.replaceAnimation(targetAnimation, newAnimation);
    }

    /**
     * {@inheritDoc}
     *
     * <p>Routed to the visual for the reason the thirteen setters and the four held-bone operations are:
     * {@code visual()} is internal and stays internal, so inheriting the empty default would leave a
     * consumer with a vehicle that silently cannot play an animation and no workaround at all.
     *
     * <p>Unlike {@link #playAnimation(String)} this writes into the visual's own {@code Pose}, which is the
     * same pose the sled's secondary motion is added to — so a pose animation on a vehicle composes with
     * the physics rather than competing with the control loop. It does <strong>not</strong> compose with
     * the whole-model attitude: the roll, the pitch and the yaw this class pushes are a rotation of the
     * model and not of any bone, which is the same split {@link #setRotation(float, float)} is a
     * documented no-op for.
     */
    @Override
    public boolean playPoseAnimation(@NotNull String name) {
        return this.appearance != null && this.appearance.playPoseAnimation(name);
    }

    @Override
    public boolean playPoseAnimation(@NotNull String name, int priority) {
        return this.appearance != null && this.appearance.playPoseAnimation(name, priority);
    }

    @Override
    public boolean stopPoseAnimation(@NotNull String name) {
        return this.appearance != null && this.appearance.stopPoseAnimation(name);
    }

    @Override
    public int stopAllPoseAnimations() {
        return this.appearance != null ? this.appearance.stopAllPoseAnimations() : 0;
    }

    @Override
    public boolean isPoseAnimationPlaying(@NotNull String name) {
        return this.appearance != null && this.appearance.isPoseAnimationPlaying(name);
    }

    @Override
    public @NotNull Set<String> playingPoseAnimations() {
        return this.appearance != null
                ? this.appearance.playingPoseAnimations()
                : Collections.emptySet();
    }

    /**
     * {@inheritDoc}
     *
     * <p>A fact about a loaded file, so it is answered by the visual whether or not the visual has spawned
     * — and a vehicle's visual is spawned by its own binder before a consumer ever sees the vehicle, so in
     * practice it is always a real answer here.
     */
    @Override
    public int poseAnimationLengthTicks(@NotNull String name) {
        return this.appearance != null
                ? this.appearance.poseAnimationLengthTicks(name)
                : PoseAnimation.UNKNOWN_LENGTH_TICKS;
    }

    @Override
    public boolean isPoseAnimationLooping(@NotNull String name) {
        return this.appearance != null && this.appearance.isPoseAnimationLooping(name);
    }

    /**
     * {@inheritDoc}
     *
     * <p>Implements the root's {@code isSpawned()}, which is what {@code isAlive()} delegates to — the
     * two are one state under two names; see {@link pandastic.studio.models.api.model.Model#isAlive()}.
     */
    @Override
    public boolean isSpawned() {
        return this.alive;
    }

    /**
     * Spawns the visual, seeds the heading and starts the control loop.
     *
     * <p>Called by {@link VehicleBinderImpl} and not part of the published api, because a vehicle a
     * consumer can see is one that is already running — the two-phase bind-then-spawn split that
     * {@link pandastic.studio.models.api.binding.RiggedModel} needs buys a vehicle nothing, since there
     * is no offline question to answer about one.
     *
     * <p>See the class documentation for the order and for why each step is where it is.
     *
     * @return {@code true} if the vehicle is now running; {@code false} if it was already running, or if
     *         the root entity vanished between construction and this call, which is a race the caller
     *         cannot avoid
     * @throws IllegalStateException if called off the root entity's owning thread, if this vehicle has
     *                               already stopped, or if the rig cannot be bound to the live model
     */
    public synchronized boolean start() {
        if (this.stopped) {
            throw new IllegalStateException("Vehicle " + this.uniqueIdentifier + " on "
                    + this.host.describe() + " has already been despawned. A handle is single use —"
                    + " create another rather than reviving one, because its visual's cached bone"
                    + " transformers belong to a tracker that no longer exists.");
        }
        if (this.alive) {
            return false;
        }
        requireOwningThread("started");
        if (!this.host.isAlive()) {
            return false;
        }

        // One read for the whole start, so the period the loop is dispatched at and the seat chart's
        // labels come from the same generation of the configuration.
        final VehicleSettings current = this.settings.current();
        final long periodTicks = current.controlPeriodTicks();

        // 1. The visual, because it is the step most likely to fail and nothing is scheduled yet.
        if (!this.visual.spawn()) {
            return false;
        }

        boolean committed = false;
        try {
            // 2. The heading. A vehicle starts facing wherever its root entity faces; see the class
            //    note. The position is read in the same call and deliberately not kept — every step
            //    reads it fresh, so that a vehicle somebody else moved carries on from where it is.
            if (this.host.readInto(this.sample)) {
                this.state = new VehicleState(0F, 0F, this.sample.yawDegrees());
            }
            this.steering = VehicleSteering.NEUTRAL;

            // 3. The seats, which can only be resolved now: a seat is a locator of a live model, so
            //    before the visual spawned there was nothing to resolve against. A seat that resolved to
            //    a bone, or to nothing at all, leaves the vehicle startable with the seats it has — the
            //    chart is where that is reported, and it is reported at every start rather than once,
            //    because it is a statement about this model as it is loaded now.
            reportSeats(this.seats.resolve(this.visual.locators()), current);

            //    The consumer's per-seat listeners, resolved against the plan once. Here rather than per
            //    step because resolving composes several bindings into one and composing allocates; a
            //    control step must not. A binding addressing a seat the rig does not have is reported
            //    rather than refused — a plugin wiring four seats against a rig a rigger is still
            //    editing should not fail to create its vehicle over seat three not existing yet.
            resolveSeatListeners();

            this.clockSeeded = false;
            this.relocating = false;

            // Visible to the step from here on, so it is set before anything is scheduled.
            this.alive = true;

            // 4. The loop.
            final VehicleTask scheduled =
                    this.host.repeat(this::step, this::onRootRetired, periodTicks);
            if (scheduled == null) {
                // The root retired between the check above and this call. Neither callback will ever
                // run, so nothing would ever tear this down; the unwind below is the only exit.
                return false;
            }

            this.controlTask = scheduled;
            this.scheduledPeriodTicks = periodTicks;
            committed = true;
            return true;
        } finally {
            // One unwind for both ways out: a step that threw, and a root that retired mid-start. The
            // flag rather than a catch, so no failure path can be added later without passing here.
            if (!committed) {
                this.alive = false;
                this.visual.despawn();
            }
        }
    }

    @Override
    public boolean mount(@NotNull Player newRider) {
        return board(newRider).isAboard();
    }

    @Override
    public @NotNull BoardingResult board(@NotNull Player newRider) {
        return boardAt(newRider, VehicleSeats.ANY_SEAT);
    }

    @Override
    public @NotNull BoardingResult board(@NotNull Player newRider, int seatIndex) {
        if (seatIndex == VehicleSeats.ANY_SEAT) {
            // The sentinel is "no particular seat", so an api caller passing it through this overload
            // means the same thing as calling the other one. Refusing it would make -1 a different
            // request depending on which method received it.
            return board(newRider);
        }
        return boardAt(newRider, seatIndex);
    }

    /**
     * Seats {@code newRider} in the seat called {@code seatName}.
     *
     * <p>Kept alongside the indexed form because a name survives a rigger reordering the rig file and an
     * index does not, so this is what a menu or a command built from a rig's own seat names would use.
     * Resolved through {@link SeatPlan} so that exactly one place knows how a name maps to an index.
     *
     * <p>Must run on the thread that owns the root entity.
     *
     * @param newRider who to seat
     * @param seatName the seat's own id, matched case-insensitively, or {@code null} for the lowest free
     *                 seat
     * @return what happened
     * @throws IllegalStateException if called off the owning thread, or if the driver's seat would hand
     *                               the vehicle's movement to the rider's client
     */
    public @NotNull BoardingResult boardNamed(@NotNull Player newRider, @Nullable String seatName) {
        Objects.requireNonNull(newRider, "rider");
        if (seatName == null) {
            return board(newRider);
        }
        final Optional<VehicleSeat> named = this.seats.plan().findSeat(seatName);
        if (named.isEmpty()) {
            notify(newRider, BoardingResult.NO_SUCH_SEAT);
            return BoardingResult.NO_SUCH_SEAT;
        }
        return boardAt(newRider, named.get().index());
    }

    /**
     * The one boarding path: the lowest free seat, or the one addressed.
     *
     * <p>Every refusal is told to the player through this vehicle's own messages before it is returned,
     * which is what "full means full, not a silent no-op and not an exception" comes down to. The one
     * refusal that is <em>also</em> an exception is the authority one, and deliberately: a message tells
     * the player why they are not aboard, and the exception tells the plugin that chose the entity type
     * that its choice cannot work. Dropping the throw would leave a vehicle that silently never seats a
     * driver, which is the failure this project has gone furthest out of its way to make loud.
     */
    private @NotNull BoardingResult boardAt(@NotNull Player newRider, int seatIndex) {
        Objects.requireNonNull(newRider, "rider");
        requireOwningThread("mounted");
        if (!this.alive) {
            notify(newRider, BoardingResult.NOT_ALIVE);
            return BoardingResult.NOT_ALIVE;
        }
        if (!this.host.readInto(this.sample)) {
            // The root went between the gate above and this read. A race the caller cannot avoid, and
            // the control step will tear the vehicle down on its own next pass.
            notify(newRider, BoardingResult.NOT_ALIVE);
            return BoardingResult.NOT_ALIVE;
        }

        final VehicleSettings current = this.settings.current();
        // With the attitude, so a rider boarding a vehicle that is already leaning is put on the leaning
        // seat rather than on the level one for a step; see VehicleSeats#follow for the geometry.
        final BoardingResult result = this.seats.mount(newRider, seatIndex, this.sample,
                current.seats(), this.attitude.pitchDegrees(), this.attitude.bankDegrees());
        if (!result.isAboard()) {
            notify(newRider, result);
            return result;
        }

        final VehicleSeat seat = result.seat();
        if (result.outcome() == BoardingOutcome.SEATED && seat != null && seat.isDriver()
                && (this.host.isClientSteered(newRider) || this.seats.isClientSteered(newRider))) {
            // The authority check, kept from the days when a rider sat on the root itself and now asked
            // about the thing they are actually riding as well. It has to be here rather than at creation
            // for the same reason it always did: the server's answer depends on who is aboard, so before
            // the mount there is nothing to ask about. Asked for the driver's seat only — a passenger's
            // client steering a carrier steers nothing anybody can see.
            this.seats.dismount(newRider);
            notify(newRider, BoardingResult.of(BoardingOutcome.CANNOT_BOARD, seat));
            throw new IllegalStateException("Seating " + newRider.getName() + " in the driver's seat '"
                    + seat.name() + "' (index " + seat.index() + ") of " + this.host.describe()
                    + " would hand the vehicle's movement to their client: the server reports them as"
                    + " the controlling passenger of what they are riding, so every position this plugin"
                    + " writes would be a correction the client has already drawn past. Use a root"
                    + " entity and a seat carrier type whose own classes do not make their first"
                    + " passenger the driver.");
        }
        return result;
    }

    /**
     * {@inheritDoc}
     *
     * <p>Puts <strong>everybody</strong> down, not only the driver, which is what the method meant when a
     * vehicle could carry one rider and is what a caller ejecting a vehicle wants. One rider at a time is
     * {@link #dismount(Player)}.
     */
    @Override
    public boolean dismount() {
        requireOwningThread("dismounted");
        final boolean removed = this.seats.dismountAll() > 0;
        if (removed) {
            this.steering = VehicleSteering.NEUTRAL;
        }
        // Belt and braces, and the one remaining use of the root's own eject: nobody should be riding
        // the root, because this layer never puts them there — but a passenger somebody else added is
        // put down too rather than left aboard a vehicle that reports itself empty.
        final boolean ejected = this.host.dismount();
        return removed || ejected;
    }

    @Override
    public boolean dismount(@NotNull Player seated) {
        Objects.requireNonNull(seated, "rider");
        requireOwningThread("dismounted");
        return this.seats.dismount(seated);
    }

    @Override
    public void despawn() {
        stop(false);
    }

    /**
     * The platform telling us the root entity is gone — the authoritative notification, and the only one
     * for an entity that was removed rather than merely killed.
     */
    private void onRootRetired() {
        stop(true);
    }

    /**
     * The one teardown, reached from every direction and run once.
     *
     * @param rootRetired whether this is the platform's retired callback, which may not mutate the world
     *                    and cannot defer; see the class documentation
     */
    private synchronized void stop(boolean rootRetired) {
        if (this.stopped) {
            return;
        }
        this.stopped = true;
        this.alive = false;

        // 1. The decider. Its body only writes this vehicle's own fields, so one already in flight is
        //    harmless — the gate above is what stops it doing anything.
        final VehicleTask scheduled = this.controlTask;
        this.controlTask = null;
        if (scheduled != null) {
            scheduled.cancel();
        }

        // 2. The published values, so a reader that outlives the vehicle sees a stopped one rather than
        //    whatever it was doing when it died. The riders are cleared by the release below, which is
        //    also what removes their carriers — the two cannot be separated without leaving an invisible
        //    entity in the world that nothing reports.
        this.steering = VehicleSteering.NEUTRAL;
        // The heading is kept and the speeds are not. A reader that outlives the vehicle should see one
        // that has stopped where it was, rather than one still travelling or one spun to due south.
        this.state = new VehicleState(0F, 0F, this.state.yawDegrees());
        // The same split the state makes: how the model was sitting is kept, the climb that will never
        // finish is not. A reader that outlives the vehicle sees one that stopped where it was, leaning
        // how it was, rather than one still part-way up a block.
        this.attitude = this.attitude.withoutClimb();
        this.relocating = false;
        // With the speeds, and for the same reason: a reader that outlives the vehicle should see one
        // that has stopped rather than one still reporting the last distance it covered. The commanded
        // heat goes too — there is nothing left to stoke, and a handle that answers a stale demand is a
        // handle a consumer could keep feeding.
        this.groundSpeedBlocksPerTick = 0F;
        // And the flight, for the same reason: a vehicle that is finished is not in the air, and a
        // reader that outlives it would otherwise be told indefinitely that it is.
        this.airborneTicks = 0F;
        this.stokeDemand = 0F;
        // And anything delivered to the furnace and not yet honoured, for the same reason one line up: no
        // step will ever drain it, so leaving it would be a vehicle holding an impulse for ever. It is
        // belt and braces rather than load-bearing — addHeat refuses a vehicle that is not alive, and
        // `alive` was set false at the top of this method — but the ordering is a race either way and
        // zeroing costs one atomic write on a path taken once in a vehicle's life.
        this.heatImpulseBits.set(0);
        // And the hold, so that a handle outliving this vehicle does not report one being enforced by a
        // loop that has stopped. Nothing is holding a wreck still; the entity is simply the caller's
        // again.
        this.heldStill = false;
        // So that a cadence belonging to a vehicle that is gone cannot be the reason a later one is not
        // due. Costs nothing and makes the object's state describe a vehicle that is finished.
        this.hudCadence.prime();

        // 3. The consumer's controller, once, and before anything is released: the api promises its
        //    riders are still aboard for this call, because the call is where a controller forgets them.
        //    On whatever thread got here — a caller's, a step's, or the platform's retired callback,
        //    which cannot defer to anywhere else — which is why that hook alone carries no thread
        //    promise. A detached controller still gets it; see VehicleControllerDispatch.
        this.controller.closed(this);

        // 4. The pilot, after the consumer's own controller and before anything is released. After,
        //    because the controller holds the consumer's invariants and this holds ours — an AiPilot
        //    uninstalls a plan here, and a controller that wanted to read that plan's last decision in
        //    onClosed must still be able to. Before the release, because releasing is what ends the
        //    vehicle's existence and a pilot is told about a vehicle rather than about a wreck.
        closePilot();

        // 5. and 6. Put the rider down, release the visual.
        release(rootRetired);

        this.onStopped.accept(this);
    }

    /**
     * Puts the riders down and releases the carriers and the visual, each on a thread allowed to do it.
     *
     * <h2>The carriers go first, from whatever thread this is</h2>
     * Because a leaked carrier is the worst thing this layer can leave behind: an invisible entity
     * holding a player that nothing will ever remove. {@link VehicleSeats#release()} is callable from
     * anywhere — each carrier schedules its own removal on its own entity scheduler — so it does not
     * depend on the root still existing, on this being the owning thread, or on anything below here
     * succeeding. It is therefore done before the two steps that can fail.
     *
     * <h2>Then the root's own eject and the visual</h2>
     * Three cases, and the awkward one is real. On the owning thread — where a step's own teardown and a
     * well-behaved caller both run — both happen inline. Off it, both are handed to the root's scheduler,
     * because ejecting a passenger is a world mutation. From a retired callback neither can be scheduled
     * at all, since the scheduler that would have run the deferred work is the one that just retired —
     * but there is also nothing to eject, because the root entity is what has gone.
     *
     * <p>The visual releases itself from any thread, so it is the one thing that happens in every case.
     */
    private void release(boolean rootRetired) {
        this.seats.release();
        if (rootRetired) {
            this.visual.despawn();
            return;
        }
        if (this.host.isOwnedByCurrentThread()) {
            this.host.dismount();
            this.visual.despawn();
            return;
        }
        final boolean deferred = this.host.submit(() -> {
            this.host.dismount();
            this.visual.despawn();
        });
        if (!deferred) {
            // No thread left to defer to, which means the root is gone and there is nobody aboard it.
            this.visual.despawn();
        }
    }

    /**
     * Writes the seat chart, if the operator wants it.
     *
     * <p>The switch is read from configuration rather than from whether a sink was supplied, so that an
     * operator turning the chart off silences it without the wiring changing. A rig that declared no
     * seats produces no lines at all — see {@link SeatChartReport#lines} for why announcing "0 seats" for
     * every model on the server would be noise.
     */
    private void reportSeats(@NotNull SeatChart chart, @NotNull VehicleSettings current) {
        if (!current.seats().logSeatChart()) {
            return;
        }
        SeatChartReport.emit(this.chartSink, chart, this.rig.getName(), this.rig.getModelId(),
                current.seats().chart());
    }

    /**
     * One control step: read the root, resolve the rider's keys, decide, apply.
     *
     * <p>Runs on the owning region thread, once per configured period. Everything that can go wrong in
     * here is caught and reported rather than allowed to escape, because the platform swallows anything
     * that escapes a scheduled body and keeps the task alive — so an uncaught failure would be a vehicle
     * that quietly stops responding and never explains itself.
     */
    private void step() {
        try {
            stepOnce();
        } catch (final RuntimeException thrown) {
            this.logger.error("Vehicle " + this.uniqueIdentifier + " on " + this.host.describe()
                    + " failed a control step", thrown);
        }
    }

    private void stepOnce() {
        if (!this.alive) {
            return;
        }

        // The clock advances whether or not this step decides anything, so a step that is skipped
        // discards its own elapsed time rather than handing it to the next one. The alternative lets a
        // vehicle "catch up" across a relocation, which is exactly the jump the clamp exists to prevent.
        final long now = this.clock.nanoTime();
        final long elapsedNanos = this.clockSeeded ? now - this.previousNanos : 0L;
        this.previousNanos = now;
        this.clockSeeded = true;

        if (this.relocating) {
            // A step that lands while one is still in flight. Nothing is decided and nothing is pushed:
            // there is no reading of the root to decide from, so there is also no new rotation and no new
            // seat target — unlike the step that *started* the relocation, which decided a move and
            // therefore still has both to deliver. See #pushRotation.
            return;
        }
        if (!this.host.readInto(this.sample)) {
            // The other side of the exactly-once guarantee: a root that is dead but whose scheduler has
            // not retired yet is noticed here rather than never. Safe to tear down from inside the body
            // — this is an ordinary repeating task, not the platform's critical retired callback.
            stop(false);
            return;
        }

        // One read for the whole step. Reading it per value would let a reload land between the clamp on
        // the elapsed time and the threshold that decides whether the result is a teleport.
        final VehicleSettings current = this.settings.current();

        // Out of that one read, and here rather than at the HUD pass, because the pass is not the only
        // reader: the follow pass below can empty a seat from the middle of this step, and the clearing
        // send that follows has to be judged against the same generation the motion was. See #hudPermitted.
        this.hudPermitted = current.hud().enabled();

        // And one read of the commanded heat, here rather than inside the solver, for the same reason:
        // a writer on another thread must not be able to land between the step that decides the speed and
        // the step that publishes the gauge, because then the two would describe different furnaces. It
        // is ignored outright by an automatic motor, which is why it is read unconditionally — asking the
        // profile first would be a branch to save one volatile read.
        final float stokeDemand = this.stokeDemand;

        // And one read of the hold, beside it and for the same reason: a writer on another thread must
        // not be able to land between the decision and the application and leave half a step held. It is
        // read unconditionally and without asking the profile anything, because a hold is an instruction
        // about this vehicle rather than a property of how it drives — every kind can be told to stand
        // still. What it costs an unheld vehicle is this one volatile read and the one branch below.
        final boolean heldStill = this.heldStill;

        // And one DRAIN of whatever was delivered to the furnace since the previous step, beside the two
        // reads above and for their reason: the decision and the gauge must describe the same furnace.
        // A drain rather than a read, because an impulse is consumed by the step that honours it — a
        // delivery read and left in place would be applied again on every step for ever.
        //
        // Deliberately BELOW the relocating gate above, which returns before reaching this line, so a step
        // that decides nothing at all consumes nothing and the impulse lands on the first step after the
        // relocation. That is consistent with a relocation keeping the heat it found. A HELD step, by
        // contrast, drains it and throws it away: a hold replaces the motor law, so there is nothing to
        // apply the impulse by, and carrying it over would make it a latch firing whenever the hold lifted.
        // See VehicleStepper#plan.
        //
        // The quiet path is one atomic read of an int: getAndSet is only reached when something was
        // delivered, so a vehicle nobody is feeding pays a compare and nothing else.
        final float heatImpulse = this.heatImpulseBits.get() == 0
                ? 0F
                : Float.intBitsToFloat(this.heatImpulseBits.getAndSet(0));

        // And one read of the host's capability, beside it and for the same reason: the decision below
        // and the application that follows it must agree about which of the two ways of moving this step
        // is using, and two reads could straddle them. Read here rather than copied into a field of this
        // class, because the host already caches it — the seam promises it is fixed for the host's life
        // — and a second copy would be the same fact stated twice with nothing keeping the two in step.
        // The read is one virtual call returning a cached boolean.
        final boolean localMove = this.host.supportsLocalMove();

        // One input read per occupied seat, before anything is decided. The driver's becomes the intent
        // the solver sees and every seat's is handed to its listener after the move — so the steering and
        // a consumer's listener cannot disagree about what a rider did within one step. Reading the
        // source twice is the straddling hazard the snapshot read above avoids the same way.
        this.seats.readInputs(this.inputs);

        // Only the driver's input steers. A seat that emptied — a rider who held sneak, disconnected or
        // was removed — is noticed by the follow pass below, which reports it; by the time the next step
        // reads this there is no driver and the vehicle coasts. Nobody is promoted into the empty seat.
        //
        // A rider who merely DIED is not in that list, and deliberately not: the server dismounts a
        // player when they respawn rather than when they die, so they hold the seat through the death
        // screen and this step still reads them. What they read as is IDLE, because the input layer drops
        // their published state at the death — so the vehicle coasts without the seat changing hands,
        // and an AI pilot does not take over until the seat is actually given up at the respawn.
        //
        // Unless something is piloting it, in which case an empty driver's seat is where the pilot's
        // synthesised intent comes in. A rider wins outright: the question is asked once per step, on the
        // thread that also seats people, so there is never a step with two deciders and no handover state
        // to get wrong.
        final RiderIntent intent = this.piloted && this.seats.driver() == null
                ? pilotIntent(current, elapsedNanos)
                : RiderInputSource.intentOf(this.seats.driverInput().state());

        // At most one terrain reading per step, taken before anything is decided and read once — the same
        // rule the snapshot and the rider's input follow, and for the same reason: two reads inside one
        // step can disagree, and then the lean and the climb are answering different hillsides.
        sampleTerrain(current, now);

        // One read of the platform's support flag, from the step's first and only honest reading of it.
        // Our own moveLocal clobbers it — Entity.move writes the entity's ground state from
        // "collided vertically AND moving down", so a horizontal write with no rise sets it false
        // whatever the ground is doing — so the re-read after apply() answers about our own write. See
        // VehicleSample#onGround().
        final boolean offGround = !this.sample.onGround();

        final VehicleState previous = this.state;
        final TerrainAttitude previousAttitude = this.attitude;
        // Resolved through the stepper's own predicate rather than restated here, so the speeds and the
        // published figure cannot disagree about whether this vehicle is in the air. Both of the other
        // arguments are the same objects #plan is handed one line below, which is what makes "one
        // definition, several calls" true rather than merely intended: the flag alone is not the whole
        // question, because a climb of our own lifts the root off its ground too. See
        // VehicleStepper#isAirborne.
        final boolean airborne = VehicleStepper.isAirborne(
                this.profile, previousAttitude, this.terrain, offGround);
        final VehicleStepper.Plan plan = VehicleStepper.plan(previous, intent, this.profile, current,
                elapsedNanos, previousAttitude, this.terrain, localMove, stokeDemand, offGround,
                heldStill, heatImpulse);

        // Before the accumulator below overwrites it: what the PREVIOUS step concluded about being in
        // the air, which is one of the three things that make a step a climb opportunity worth a
        // diagnostic line. Derived from the accumulator rather than kept as its own field because the
        // accumulator is exactly "positive while airborne, exactly zero otherwise" by its own contract.
        final boolean wasAirborne = this.airborneTicks > 0F;

        this.steering = plan.steering();
        this.state = plan.move().next();
        this.attitude = plan.terrain().next();
        // Accumulated, never latched: the flag is re-read from the platform every step, so a landing
        // resets this to exactly zero on the step that notices and there is no state to get stuck. The
        // measured ticks rather than one, because the scheduler drops missed iterations rather than
        // replaying them and a stalled step was still a tick of flight.
        this.airborneTicks = airborne ? this.airborneTicks + plan.ticks() : 0F;

        noteClimbOpportunity(offGround, airborne, wasAirborne, previousAttitude, plan);

        // Where the vehicle was before anything was written, so the step can measure what it achieved
        // rather than republishing what it commanded. Two locals rather than a second VehicleSample:
        // horizontal only, and the sample is deliberately a reused buffer. See RiderFeedback.
        final double fromX = this.sample.x();
        final double fromZ = this.sample.z();
        // And the vertical, which the measured ground speed deliberately ignores and the flight diagnostic
        // deliberately does not: "the aircraft holds its altitude" and "the aircraft passes through the
        // block in front of it" are both questions about the difference between what a step COMMANDED and
        // what the collision pass let it have, and that difference cannot be read from either figure
        // alone. See #noteFlightStep, which is the only reader.
        final double fromY = this.sample.y();

        // One read of the relocation gate for the whole tail of this step, so the two decisions that
        // depend on it cannot disagree about whether a relocation was started — the completion callback
        // runs on the destination region's thread and may clear the flag at any point.
        boolean relocated = false;
        if (!plan.isIdle()) {
            apply(plan, previous);
            relocated = this.relocating;
            if (!relocated && !this.host.readInto(this.sample)) {
                // Re-read, because the write that just happened may have been partly applied: a vehicle
                // stopped by a wall is somewhere other than where it was asked to go, and a seat computed
                // from the commanded position would put its rider inside the wall. Skipped for a
                // relocation, where there is deliberately nothing to read back — see #relocate, which
                // leaves the sample describing the destination it commanded.
                stop(false);
                return;
            }
            if (!relocated) {
                // The measured figure, from the two samples this step already took. Skipped for a
                // relocation because the sample then describes the destination the move *commanded*, so
                // differencing it would hand the commanded speed straight back — which is the one thing
                // this measurement exists to stop doing. An idle step skips it too, by not being in here
                // at all: nothing was written, so nothing was read back to difference against.
                this.groundSpeedBlocksPerTick = RiderFeedback.groundSpeed(
                        this.sample.x() - fromX, this.sample.z() - fromZ, plan.ticks(),
                        current.maxLocalStepBlocks(), this.groundSpeedBlocksPerTick);
            }
        }

        // The launch, and the two things about this line that fail silently if they move.
        //
        // IT IS GUARDED, and that guard is the one line of this feature whose omission is unrecoverable.
        // Calling launchVertical unconditionally would reach into the root's own pending movement on
        // every grounded step of every vehicle on the server; the shipped host preserves the value it
        // finds, so that would be merely wasteful — but a future shape of it that ZEROED the vertical
        // instead would stop every vehicle accelerating downward, for ever, with nothing anywhere to
        // point at. hasLaunch() is exactly zero on every step but the one a vehicle leaves a ramp.
        //
        // AND IT IS AFTER THE MOVE, not before it. Entity.move revises the delta through
        // restituteMovementAfterCollisions whenever the horizontal or the vertical collided, so a launch
        // written before moveLocal is silently zeroed by any horizontal clip on the way off the lip —
        // that is, by the vehicle that most needed it. It is also outside the isIdle() guard above rather
        // than being a third term inside it: that method's own argument is that a rise is folded into the
        // move before its kind is taken, which is a property of the ORDER and does not extend to a
        // velocity, so the honest place for this write is where the property does not have to hold.
        if (!relocated && plan.terrain().hasLaunch()) {
            this.host.launchVertical(plan.terrain().launchSpeedBlocksPerTick());
        }

        // After the move, and only for a vehicle that is actually in the air. The platform's own
        // Entity.move opens an eight-block FALLDAMAGE_RESETTING ray whenever the root has a fall
        // distance and the displacement reaches a block, and the root's own descending move reaches one
        // after fifteen ticks of falling; one field write removes it. Skipped on a relocating
        // step, which is the rule for every write to a root the platform is mid-teleport on.
        if (!relocated && airborne) {
            this.host.clearFallDistance();
        }

        // How far the root's own physics is about to move it vertically, which is what the seats below
        // are placed against. This reading is from before the root's own tick — Folia runs the entity
        // schedulers, which is where this step comes from, and only then ticks the entities — so a seat
        // computed from it alone is one tick of the root's own vertical movement behind the hull, which
        // is a standing 3.92 blocks at terminal velocity and was a defect in this method before the
        // launch made it routine. Asked only while airborne, which is the one regime the root's own
        // physics moves it in: a supported root carries a pending fall velocity its own collision is
        // about to discard, so reading it there would push every rider on the server downward every tick.
        // And never on a relocating step, which is the rule for every read of a root the platform is
        // mid-teleport on.
        //
        // AFTER the launch above, deliberately: on a launch step the figure read here is the launch
        // itself rather than the downward delta the platform had pending, so the riders rise with the
        // hull on the first tick of a jump instead of being left a fifth of a block inside the deck.
        final double verticalCarry = !relocated && airborne
                ? this.host.verticalVelocityBlocksPerTick()
                : 0.0D;

        // Before the follow pass, because the whole-model rotation moves the locators a seat hangs off:
        // a model that has just pitched has its seats somewhere other than where a level one did, and a
        // follow computed first would put every rider a step behind the lean.
        //
        // And on a displaced step as much as a parked one, which is the owner's rule and was the defect
        // here: the early return a relocation used to take meant a terrain-configured vehicle showed its
        // lean and its pitch only while standing still. See #pushRotation for why a relocation in flight
        // is not a reason to withhold it.
        final boolean pushedRotation = pushRotation(plan);

        // One line per step for the first few steps of each aircraft, and nothing at all for anything else.
        // Here rather than earlier because the achieved displacement is only known once the move has been
        // written and the sample re-read, and the rotation push is only known once it has happened.
        noteFlightStep(plan, offGround, stokeDemand, relocated, pushedRotation, fromX, fromY, fromZ);

        // Then, and unconditionally. A parked vehicle still animates, and an animated locator moves the
        // seat hanging off it — gating this on the vehicle having moved would leave a rider behind
        // whenever an idle clip breathed. It is also what carries the riders across a relocation: the
        // carriers are not passengers of the root, so the platform's own teleport does not bring them,
        // and a step that returned before this left every rider of a relocating vehicle standing where
        // the vehicle used to be until some later step happened not to displace it.
        // With the attitude this step just pushed, and the roll is the half the renderer cannot supply:
        // a locator sample already carries the model's pitch and yaw, because those are the renderer's
        // own whole-model rotation, while the roll is folded into our per-bone transforms where its
        // position arithmetic cannot see it. Without this a banking vehicle rolls its hull around riders
        // who stay on the level axis — 0.57 blocks out of the seat at the sled's drift lean.
        // And with the vertical carry computed above, which is the other half the reading cannot supply:
        // the roll is a frame the renderer does not know about, this one is a tick the step is ahead of.
        this.seats.follow(this.sample, current.seats(),
                plan.terrain().pitchDegrees(), plan.terrain().bankDegrees(), verticalCarry);

        if (relocated) {
            // The one thing a relocation still costs, and it is what the published api already says
            // about one rather than this class's convenience: a step whose root is transiently out of
            // the world offers a consumer nothing it could act on, because acting means touching an
            // entity that is mid-teleport — so VehicleController's hooks are not called. The rotation
            // and the seats above are this plugin's own, they touch no root, and they are about where
            // the vehicle is going, which this step knows exactly.
            return;
        }

        // Last, after the follow pass, so neither a listener nor the controller ever sees a rider whose
        // seat this step has just given up. Skipped entirely when the consumer wired neither, which is
        // the common case and costs one reference comparison and one volatile read.
        if (this.controller.isActive() || !this.setup.controls().isEmpty()) {
            this.seats.forEachOccupied(this.inputVisitor);
        }

        // Then the whole-vehicle hook, after every seat's input has been offered — which is what lets a
        // controller resolve two riders asking for opposite things. The measured, clamped ticks rather
        // than the configured period: the platform drops missed iterations instead of replaying them, so
        // the period is not how much time has passed. A controller that detached inside the pass above
        // does not get this call, because isActive() is read again rather than cached.
        this.controller.step(this, plan.ticks());

        // Last of all, and after the controller rather than before it: a consumer's onStep is entitled to
        // change what a rider should be shown — a lap counter, a fuel reading, a bone it just held — and a
        // HUD drawn before it would always be one step behind what the vehicle's own owner decided. It is
        // also why this sits inside the relocation guard above: a step whose root is transiently out of
        // the world has nothing true to show a rider, exactly as it has nothing to offer a controller.
        sendHudIfDue(current.hud(), plan.ticks());
    }

    /**
     * Sends each occupied seat its HUD, if this step is one of the few a second that does.
     *
     * <h2>Three gates, in the cheapest order</h2>
     * The consumer's — a vehicle whose setup supplied {@link VehicleHud#SILENT} has an inert dispatch and
     * costs one boolean read. Then the operator's, because the action bar is a single-slot shared client
     * resource with no ownership in the protocol and {@code hud.enabled} is their only lever over it. Then
     * the cadence, which is the one that needs the measured ticks.
     *
     * <p>The cadence is <strong>primed</strong> rather than advanced whenever nobody is aboard or the
     * operator has switched it off, so the first line lands on the step a rider mounts rather than up to a
     * period later — and so that turning the key back on is visible immediately rather than after a wait
     * nothing explains. See {@link RiderFeedbackCadence}.
     *
     * @param hud   the operator's half of the HUD, from this step's one configuration read
     * @param ticks the measured ticks this step integrated
     */
    private void sendHudIfDue(@NotNull HudSettings hud, float ticks) {
        if (!this.hud.isActive()) {
            return;
        }
        // Occupied rather than "has a rider reference": the follow pass above may have given a seat up
        // this very step, and forEachOccupied only visits a seat whose input was read — so asking the
        // published occupancy is asking exactly the question the pass below will answer.
        final boolean armed = hud.enabled() && this.seats.occupancy().occupied() > 0;
        if (!this.hudCadence.due(ticks, armed, hud.sendsPerSecond(this.hud.requestedSendsPerSecond()))) {
            return;
        }
        // Stashed rather than captured, so the visitor stays a field. See #hudTicks.
        this.hudTicks = ticks;
        this.hudLineWidth = hud.maxLineWidth();
        this.seats.forEachOccupied(this.hudVisitor);
    }

    /**
     * Renders one rider's HUD and sends it to them, and nobody else.
     *
     * <h2>The audience is the occupants, which is the whole of the rule</h2>
     * Driver and passenger, in seat index order, each with the line their own seat's template describes,
     * and no bystander: an action bar is a packet to one connection, so there is nothing to scope and
     * nothing to attenuate.
     *
     * <h2>Why the online check and the try/catch are required rather than defensive</h2>
     * {@code CraftPlayer.sendActionBar} is four instructions and dereferences {@code connection}
     * <strong>with no null check</strong> — where the sound path on the same class does check it. So a
     * rider caught mid-disconnect can take an exception out of this method, and without the containment
     * that would cost the <em>other</em> rider their line, because one pass visits both. The
     * {@link Player#isOnline()} test is the cheap half, a lookup in the platform's own concurrent player
     * map, and is deliberately redundant with the catch for the same reason {@link VehicleSeats#readInputs}
     * does it: the redundancy is on this thread, so no ordering between a disconnect and this step can
     * leave a packet aimed at a closed connection.
     *
     * <p>Reported through the logger rather than the fault sink, and unthrottled, because the failure is
     * bounded by construction: a rider who NPEs here is a rider who is leaving, and the next step does not
     * visit them. The consumer's own template and every third-party element are the other way round —
     * those are throttled, counted and eventually detached, inside {@link VehicleHudDispatch}.
     */
    private void sendHud(
            @NotNull VehicleSeat seat,
            @NotNull Player rider,
            @NotNull InputSnapshot input,
            @NotNull InputState previous
    ) {
        if (!rider.isOnline()) {
            return;
        }
        final VehicleRiderView view = new VehicleRiderView(this, rider, seat, seat.isDriver(),
                this.state, this.steering, this.groundSpeedBlocksPerTick, this.hudTicks);
        final Optional<Component> line = this.hud.line(view, this.hudLineWidth);
        if (line.isEmpty()) {
            return;
        }
        try {
            rider.sendActionBar(line.get());
        } catch (final RuntimeException thrown) {
            this.logger.error("Sending the rider HUD of vehicle " + this.uniqueIdentifier + " on "
                    + this.host.describe() + " to " + rider.getName() + " failed", thrown);
        }
    }

    /**
     * Clears {@code rider}'s action bar, once, as they leave.
     *
     * <p>An action bar carries no duration, so it exists only while it is being re-sent — which means a
     * rider who dismounts keeps the last line this vehicle sent them until the client's own fade expires,
     * reading for a second or two as though they were still driving. One blank send replaces it.
     *
     * <p>Gated on the operator's switch as well as the consumer's, so a server with vehicle HUDs off never
     * writes an action bar at all, and never clears one it did not send.
     */
    private void clearHud(@NotNull Player rider) {
        if (!this.hud.isActive() || !this.hudPermitted || !rider.isOnline()) {
            return;
        }
        try {
            rider.sendActionBar(Component.empty());
        } catch (final RuntimeException thrown) {
            this.logger.error("Clearing the rider HUD of vehicle " + this.uniqueIdentifier + " on "
                    + this.host.describe() + " for " + rider.getName() + " failed", thrown);
        }
    }

    /**
     * Fills {@link #terrain} for this step, or decides that the last reading will do.
     *
     * <h2>This is the only thing in the plugin that reads blocks, so it is the only thing rationed</h2>
     * A reading walks a column of the world under the vehicle and a second column one block ahead of it,
     * which at the shipped reach is five block reads on flat ground and seven at worst. Everything else a
     * control step does is arithmetic or a position write. On a regionised server a block read cannot be
     * moved off the thread that owns the chunk, so there is no "do it asynchronously" available here and
     * never will be — the only lever is doing it <em>less</em>, and that lever is
     * {@link TerrainSampleGate} plus the viewer gate below.
     *
     * <p>Three outcomes, in the order they are decided:
     *
     * <ol>
     *   <li><strong>The profile is inert to terrain.</strong> The sample is cleared and nothing is read,
     *       which is every vehicle that existed before the terrain layer. Decided from a field computed
     *       at construction, so it costs nothing per step.
     *       <p>Note which field, because the rotation gate one line away is now a disjunction and this one
     *       deliberately is <em>not</em>: an aircraft reads no blocks and should not, because there is
     *       nothing under it that its flight law consults — {@code FlightSolver} takes no
     *       {@link TerrainSample} at all. The one fact a flying step needs from the world is the
     *       platform's own support flag, and that arrives through {@link VehicleSample#onGround()}
     *       whatever this method decides. So a flying profile whose terrain is inert keeps the whole
     *       saving, which is the right answer rather than an oversight.</li>
     *   <li><strong>Nobody can see it — and nobody is aboard.</strong> The last reading is kept and
     *       marked second-hand, so the model holds the attitude it had instead of snapping level the
     *       moment it is culled — and when a viewer arrives the vehicle is already sitting the way the
     *       ground said it should. Reading nothing is the right cost for a model nobody holds, and the
     *       honest price is in {@link TerrainSampling#onlyWhenSeen()}: an unseen vehicle does not arm a
     *       climb, because arming one requires a reading taken this step.
     *       <p>The occupancy term is a correction, paid for on a live server. "Nobody can see it" is not
     *       a fact this layer can observe — it is {@link VehicleVisual#hasViewers()}, which on the shipped
     *       backend is the view layer's own per-viewer bookkeeping: a viewer index filled by one repeating
     *       sampler task per player. A rider sits <em>on</em> the model, inside every configured near
     *       radius, so a correct index always holds a ridden vehicle's model — but the index is the one
     *       thing in that chain with a silent failure mode (a player whose sampler task the platform
     *       retired drops out of it until they relog), and when it lied, this gate turned the lie into a
     *       vehicle that accelerated, steered and boosted perfectly and <em>never climbed a block</em>,
     *       stable per player, repaired exactly while any correctly-indexed player stood within view
     *       range, with nothing logged. "Ridden implies seen" is therefore read directly off the seats —
     *       a fact this step already owns — rather than through four layers of view bookkeeping. It is
     *       not a key: a rider being a viewer is not a tuning decision. An <em>unridden</em> unseen
     *       vehicle keeps the whole saving.</li>
     *   <li><strong>The gate says the last reading still describes the ground.</strong> Same handling:
     *       kept, and marked second-hand.</li>
     * </ol>
     *
     * <p>A suppressed reading is deliberately <em>not</em> {@link TerrainSample#unavailable()}. "I have
     * no answer" and "my answer is from four ticks ago" lead to different decisions — the first blends
     * the model flat, the second holds it where the hillside put it — and conflating them would make a
     * saving look like a reading that failed.
     *
     * <h2>Where the vehicle is, though, is recorded on every step</h2>
     * {@link TerrainSample#observe} first and outside all three outcomes, because it is not a reading:
     * the root's y has already been read into {@link #sample} for other reasons, so it costs nothing, and
     * a climb needs it <em>every</em> step. A climb is a servo against the vehicle's real position — see
     * {@link TerrainSolver} — and feeding a servo a position from four ticks ago makes it command the
     * same correction twice. So a suppressed step leaves the ground as of the last reading and the
     * vehicle as of now, which is exactly the pair the solver wants.
     *
     * @param current  the configuration generation this whole step is being decided against
     * @param nowNanos this step's clock reading, which is the one the gate ages a reading against
     */
    private void sampleTerrain(@NotNull VehicleSettings current, long nowNanos) {
        if (!this.terrainActive) {
            this.terrain.unavailable();
            return;
        }
        // Free, and needed on every step whatever the gate decides. See the method note.
        this.terrain.observe(this.sample.y());

        final TerrainSampling sampling = current.terrainSampling();
        // The occupancy term short-circuits the viewer question for a ridden vehicle, deliberately: the
        // seats are this step's own region-confined state, while hasViewers() is the far end of the view
        // layer's bookkeeping. A rider IS a viewer, whatever that bookkeeping says. See the method note.
        if (sampling.onlyWhenSeen() && this.seats.occupied() == 0 && !this.visual.hasViewers()) {
            this.terrain.markReused();
            return;
        }
        // The position this step has already read and the heading of the step that has just finished.
        // The heading rather than the one about to be decided because the reading is an input to that
        // decision and cannot be taken from its output; a vehicle turns at most its DRIFT turn rate in a
        // step — its own rate times the profile's drift multiplier, since 2.0.0 — so the probe is at most
        // that far off the heading it ends up on. Speed-sensitive steering, added in 2.1.0, keeps this
        // sentence true rather than invalidating it, and that is a proof rather than luck: the authority
        // is a fraction of at most one, so the rate in force can only ever be LOWER than the drift rate.
        // A term permitted above one would have broken the bound here, which is why there is none.
        if (!this.terrainGate.readingDue(sampling, this.sample.x(), this.sample.y(), this.sample.z(),
                this.state.yawDegrees(), nowNanos)) {
            this.terrain.markReused();
            return;
        }
        // How far ahead to look, which is a function of how fast the vehicle is going and of how long
        // its climb takes: see TerrainSampling#probeRunBlocks for the arithmetic and for why a constant
        // one column was too short by a factor of three at the speeds this server permits. A parked
        // vehicle still reads exactly one column, so the saving the gate makes is not spent here.
        final float runBlocks = sampling.probeRunBlocks(
                this.state.forwardSpeedBlocksPerTick(),
                this.profile.climbs() ? this.profile.terrain().stepDurationTicks() : 0);
        this.host.probeTerrain(
                this.terrain, this.terrainReachBlocks, this.state.yawDegrees(), runBlocks);
    }

    /**
     * One console line about a step that could have climbed, for the first few such steps this vehicle
     * ever takes.
     *
     * <h2>What counts as an opportunity, and why these three</h2>
     * A step on which the reading says the ground ahead is higher ({@code rise() > 0}), a step inside a
     * climb already armed, and the step on which the airborne verdict flips either way. Between them they
     * cover every premise of the climb pipeline at the moment it matters: a rise that never arms is one
     * of the gates refusing, a climb that cancels mid-rise is the airborne branch, and a verdict that
     * flips without the ground changing is the support flag going stale. A flat cruise matches none of
     * them, so the budget is not spent on steps that could not have climbed anyway.
     *
     * <h2>How to read the line</h2>
     * <ul>
     *   <li>{@code sample=reused} on every line while a rider is aboard → the terrain probe is being
     *       suppressed; {@code viewers=false riders=0} beside it names the viewer gate, which means the
     *       view layer's index does not hold this model.</li>
     *   <li>{@code aheadKnown=false} while driving at a visible block → the probe's region or load guard
     *       refused the column ahead and the carry had nothing; {@code aheadCarried=true} means the
     *       memory answered for it.</li>
     *   <li>{@code offGround=true} on every line while driving on flat ground → the platform's support
     *       flag is stale (the root's own tick is not running) and the host's geometry corroboration did
     *       not recognise the surface; {@code airborne=true} beside it is the climb-cancelling
     *       consequence.</li>
     *   <li>{@code rise>0, airborne=false, sample=fresh} and still no climb over several lines → the
     *       solver itself refused (clearance, speed, step height), which is configuration rather than
     *       machinery.</li>
     * </ul>
     *
     * <p>Bounded by {@link #CLIMB_DIAGNOSTIC_BUDGET} and routed through
     * {@link SimulationLogger#note(String)}, which the production binding writes at INFO and a test
     * fake may discard. The budget's last line says it was the last, so silence afterwards is
     * distinguishable from the symptom never recurring.
     *
     * @param offGround   the support flag as this step read it, after the host's own corroboration
     * @param airborne    what {@link VehicleStepper#isAirborne} concluded from it
     * @param wasAirborne what the previous step concluded, for the flip trigger
     * @param before      the attitude the step started from, for whether a climb was in flight
     * @param plan        the step just decided, for the rise it carried and the state it published
     */
    private void noteClimbOpportunity(
            boolean offGround,
            boolean airborne,
            boolean wasAirborne,
            @NotNull TerrainAttitude before,
            @NotNull VehicleStepper.Plan plan
    ) {
        if (this.climbDiagnosticBudget <= 0) {
            return;
        }
        final boolean opportunity = this.terrain.rise() > 0.0D
                || before.isClimbing()
                || airborne != wasAirborne;
        if (!opportunity) {
            return;
        }
        this.climbDiagnosticBudget--;
        final String sampleState = !this.terrain.isKnown()
                ? "none"
                : this.terrain.isReused() ? "reused" : "fresh";
        this.logger.note("climb? " + this.rig.getName() + " " + this.uniqueIdentifier
                + " offGround=" + offGround
                + " airborne=" + wasAirborne + "->" + airborne
                + " climbing=" + before.isClimbing() + "->" + plan.terrain().next().isClimbing()
                + " rise=" + this.terrain.rise()
                + " sample=" + sampleState
                + " aheadKnown=" + this.terrain.isAheadKnown()
                + " aheadCarried=" + this.terrain.isAheadCarried()
                + " viewers=" + this.visual.hasViewers()
                + " riders=" + this.seats.occupied()
                + " speed=" + this.state.forwardSpeedBlocksPerTick()
                + " kind=" + plan.kind()
                + (this.climbDiagnosticBudget == 0 ? " (last line; budget spent)" : ""));
    }

    /**
     * Hands this step's attitude to the visual, if a client could see the difference.
     *
     * <h2>Why the gate is the wire's resolution and not an epsilon</h2>
     * A rotation travels as one byte per axis, so two angles that round to the same byte are the same
     * rotation to everything downstream — the renderer's own pipeline compares them that way too, and
     * drops the second. Sending both therefore costs the full price of a packet for a difference nobody
     * can be shown. The stored attitude keeps its full precision and keeps blending, so a change below a
     * byte is deferred to whichever later step crosses one rather than being lost.
     *
     * <p>The first push is unconditional. Until one has happened the renderer is still using its own body
     * rotation, so there is no previous value to compare against and "unchanged" would mean "never
     * started".
     *
     * <h2>What is not gated</h2>
     * The yaw is part of the comparison, not exempt from it. A vehicle driving in a straight line on flat
     * ground pushes nothing at all, which is the common case; one that is turning pushes on the steps its
     * heading crosses a byte on, which is what the client could draw anyway.
     *
     * <p>Neither is the <strong>relocation</strong>, which is the one that was gated and should not have
     * been: a vehicle whose every displaced step went through the asynchronous teleport pushed a rotation
     * only on the steps it was standing still, so its lean and its pitch were visible only while parked.
     * That is now unconditional, and the reason it is safe is worth stating because it does not look safe.
     * Three facts, in the order they stop mattering:
     *
     * <ol>
     *   <li><strong>This is not a write to the root entity, and it reaches no entity at all.</strong> It
     *       ends at the renderer's whole-model rotation, which on the shipped backend is a
     *       <em>supplier</em> stored on the tracker. The packets come from the renderer's own tick, on
     *       the renderer's own pool, addressed to the display entities it owns — none of which is the
     *       root, and none of which is region-bound. A rotation pushed while the root is mid-teleport is
     *       therefore a field assignment, and the pipeline's own equality check drops it if it says the
     *       same thing as the last one.</li>
     *   <li><strong>The path it does take is already guarded.</strong> The visual reaches the model
     *       through the binding layer, whose control call declines on a released model and defers to the
     *       entity's own scheduler when the calling thread does not own it — which is exactly the state a
     *       cross-region teleport puts us in. So even on a backend where the push did touch the entity,
     *       it would be staged and flushed on the far side rather than applied from here.</li>
     *   <li><strong>It is rare now.</strong> With the movement adapter present a relocation is what the
     *       seam always documented it as — a displacement too large for the configured threshold — rather
     *       than every step of every vehicle.</li>
     * </ol>
     *
     * <h2>It does not fight the pose pipeline, and that was checked rather than assumed</h2>
     * The pitch and the yaw become the display's <em>own</em> orientation, which is not one of the four
     * values {@code TrackerPoseSink} sends, so there is no field for those two and the sink to take turns
     * overwriting. This is the trap that made a decorated model's scale last exactly until the next
     * emission, and it does not apply to them.
     *
     * <p><strong>And until the backend was repaired the pitch reached nobody at all.</strong>
     * BetterModel's {@code Tracker} defaults its {@code ModelRotator} to the yaw-only one, which maps every
     * rotation it is given through {@code new ModelRotation(0, y)} — so every degree this method has ever
     * pushed on the pitch axis, including every degree of slope pitch the terrain layer decided, was set to
     * zero on the way to the wire. {@code TrackerRenderBinding.setRotation} now installs the renderer's own
     * as-is rotator beside the supplier. Nothing in this class changed and nothing here can verify it: the
     * acceptance test is a sled's nose lying along a hillside on a live client.
     *
     * <p>The roll is the one component that <strong>does</strong> go through the sink, because the
     * renderer's rotation has no field for it. It is not a second writer either: it is folded into the
     * same transform the sink was already sending, as a left factor on the finished absolute rotation and
     * a rotation of the position about the model origin, so it composes with the pose, the physics and a
     * clip rather than replacing any of them. What it does cost is a full re-emission of the rig each
     * time the bank moves past the render layer's dirty epsilon — a roll changes every bone's absolute
     * transform while changing no bone's own angles, so there is nothing cheaper that could be correct.
     *
     * @param plan the step that has just been decided and applied
     * @return whether the visual was handed a rotation on this step. Read by {@link #noteFlightStep} and
     *         by nothing else: "was this layer's attitude refused by the gate, dropped by the byte
     *         comparison, or sent" is three outcomes that look identical from outside, and the first two
     *         are silent by design
     */
    private boolean pushRotation(@NotNull VehicleStepper.Plan plan) {
        if (!this.terrainActive && !this.flies) {
            // See the two fields: a vehicle with nothing to say about terrain AND nothing to say about
            // flight leaves the renderer's own body rotation alone, because taking it over would replace it
            // with the value it already had.
            //
            // The second term is the isInert() trap's FOURTH appearance and is named here rather than only
            // on the field, because this is the line it would have bitten. An aircraft's terrain response
            // is normally NONE — there is nothing under it to lean against — so gated on the terrain alone
            // this method would compute a pitch and a roll from the pilot's own stick every step and push
            // not one float, with nothing anywhere to point at. That is driftBankDegrees and
            // launchEfficiency a third time, and the disjunction is what stops a fourth.
            return false;
        }
        final float pitch = plan.terrain().pitchDegrees();
        final float yaw = plan.move().yawDegrees();
        final float roll = plan.terrain().bankDegrees();
        // The roll is part of the comparison and is compared differently; see the field for why the byte
        // granularity is the wrong question for it. Leaving it out of the gate was what made a bank that
        // moved on its own — the common case, a vehicle leaning into a turn it has already settled the
        // heading of — never reach the visual at all.
        if (this.rotationSeeded
                && !TerrainSolver.isVisiblyDifferent(pitch, this.sentPitchDegrees)
                && !TerrainSolver.isVisiblyDifferent(yaw, this.sentYawDegrees)
                && roll == this.sentRollDegrees) {
            return false;
        }
        this.sentPitchDegrees = pitch;
        this.sentYawDegrees = yaw;
        this.sentRollDegrees = roll;
        this.rotationSeeded = true;
        this.visual.setBodyRotation(pitch, yaw, roll);
        return true;
    }

    /**
     * One console line about one step of one aircraft, for the first few steps each aircraft ever takes.
     *
     * <h2>Why this exists, and why it is shaped like the climb diagnostic beside it</h2>
     * An aircraft's whole attitude is decided from a support flag this layer <em>substitutes</em> for one
     * kind of root and reads honestly for another, and every consequence of getting that wrong is silent:
     * the airspeed, the heat, the braking and the control surfaces all behave perfectly while the pitch,
     * the bank and the coordinated turn stay at exactly zero, because they are the four values
     * {@code FlightSolver}'s runway branch writes. Five diagnoses from source in a row were wrong about an
     * adjacent bug of the same shape, and the one that found it read a log. So: one line carrying every
     * premise, so a single flight says <em>which</em> premise failed rather than that something did.
     *
     * <h2>How to read the line</h2>
     * <ul>
     *   <li>{@code offGround=false} on every line while the aircraft is plainly in the air → the support
     *       flag is being substituted or the geometric corroboration is finding a surface it should not;
     *       every zero attitude below it follows from this one field and nothing else is worth reading.</li>
     *   <li>{@code offGround=true} with {@code pitch} and {@code roll} still zero while the pilot holds a
     *       stick → the steering is not reaching the solver; compare {@code stick} on the same line, which
     *       is the resolved axis pair rather than the raw keys.</li>
     *   <li>Attitudes that move and {@code pushed=false} on every line → the rotation gate refused, which
     *       for an aircraft means {@code flies=false}, i.e. the profile is a flyer that declared no
     *       {@code FlightResponse} and is being driven rather than flown.</li>
     *   <li>{@code dy} commanded non-zero and achieved zero while off the ground → the platform's
     *       collision is refusing the climb, which is a block, not this layer.</li>
     *   <li>{@code dx}/{@code dz} achieved equal to commanded while the aircraft is plainly inside terrain
     *       → the in-place write is not resolving collision at all; {@code kind} names which writer ran,
     *       and a {@code TELEPORT} explains it on its own.</li>
     * </ul>
     *
     * <p>Bounded, server-wide and never replenished, for {@link #CLIMB_DIAGNOSTIC_BUDGET}'s stated reasons
     * — a compiled bound rather than a {@code diagnostics.yml} key, because nothing about an aircraft flies
     * differently at 40 lines or at 400 and the line's whole value is to be present in the first minute of
     * a live reproduction. Routed through {@link SimulationLogger#note(String)}, which the production
     * binding writes at INFO and a test fake discards, so no test asserts on it and no suite is slowed by
     * it.
     *
     * @param plan           the step just decided and applied
     * @param offGround      the support flag as this step read it, which is the field every other one
     *                       below is downstream of
     * @param stokeDemand    the commanded power, which under {@code FLIGHT} is the whole throttle
     * @param relocated      whether the write was an asynchronous teleport, which displaces nothing this
     *                       method can measure and discards a velocity
     * @param pushedRotation whether the attitude reached the visual; see {@link #pushRotation}
     * @param fromX          the root's x before the write
     * @param fromY          the root's y before the write
     * @param fromZ          the root's z before the write
     */
    private void noteFlightStep(
            @NotNull VehicleStepper.Plan plan,
            boolean offGround,
            float stokeDemand,
            boolean relocated,
            boolean pushedRotation,
            double fromX,
            double fromY,
            double fromZ
    ) {
        // The cheapest term first and the budget second, so a server with no aircraft on it pays one
        // boolean field read per vehicle per step and never touches the shared counter.
        if (!this.flies || FLIGHT_DIAGNOSTIC_BUDGET.getAndDecrement() <= 0) {
            return;
        }
        final VehicleState next = plan.move().next();
        this.logger.note("flight " + this.rig.getName() + " " + this.uniqueIdentifier
                + " offGround=" + offGround
                + " flies=" + this.flies
                + " terrainActive=" + this.terrainActive
                + " ticks=" + plan.ticks()
                + " stoke=" + stokeDemand
                + " heat=" + next.heat()
                + " speed=" + next.forwardSpeedBlocksPerTick()
                + " stick=" + plan.steering().throttle() + "/" + plan.steering().turn()
                + " pitch=" + plan.terrain().pitchDegrees()
                + " roll=" + plan.terrain().bankDegrees()
                + " yaw=" + plan.move().yawDegrees()
                + " sink=" + plan.terrain().next().stallSinkBlocksPerTick()
                + " kind=" + plan.kind()
                + " pushed=" + pushedRotation
                + " want=" + plan.move().deltaX() + "," + plan.move().deltaY() + ","
                        + plan.move().deltaZ()
                + (relocated
                        ? " got=relocating"
                        : " got=" + (this.sample.x() - fromX) + "," + (this.sample.y() - fromY) + ","
                                + (this.sample.z() - fromZ))
                + (FLIGHT_DIAGNOSTIC_BUDGET.get() <= 0 ? " (last line; budget spent)" : ""));
    }

    /**
     * Asks the pilot what to hold this step.
     *
     * <h2>Why the elapsed time is converted twice</h2>
     * The pilot needs the measured, clamped tick count, and so does {@link VehicleStepper#plan}, which
     * computes it from the same nanoseconds a moment later. Both call {@link VehicleStepper#elapsedTicks}
     * on the same two inputs, so the two figures are the same number by construction rather than by
     * agreement — and the alternative, threading the value into the plan, would mean a caller could hand
     * the stepper an elapsed time it had not measured. The conversion is a divide and a min.
     *
     * <h2>Why the heading comes from the state and the position from the sample</h2>
     * The position has to be the entity's real one: a vehicle that was pushed, stopped by a wall or
     * relocated by somebody else must be told where it actually is, which is what the sample read at the
     * top of this step carries. The heading, by contrast, is this layer's own — it is the value the solver
     * is about to integrate, and steering against the entity's yaw instead would aim at a bearing the
     * renderer has already been handed something else for.
     *
     * <h2>Containment, and why there is no detach</h2>
     * A pilot that throws costs this step's intent and nothing else: the failure is reported and the
     * vehicle coasts, which is a vehicle rolling to a stop rather than a control loop that died.
     * Deliberately <em>not</em> the detach policy a {@link VehicleController} gets — a detached controller
     * costs the behaviour it was adding, while a detached pilot would leave an autonomous vehicle parked
     * in the world for ever with nothing in the log to connect it to.
     *
     * <h2>The one allocation a piloted step makes</h2>
     * The context, and it is deliberate. The rest of this class reuses buffers because a control step
     * must not allocate — but a buffer handed to consumer code is a buffer a consumer can retain and read
     * a later step out of, and the whole argument for a pilot being safe off its own thread is that what
     * it receives is an immutable value. One small record per step for a vehicle that actually has a
     * pilot is the price of that, and it is paid by no other vehicle.
     *
     * @param current      the configuration generation this whole step is being decided against
     * @param elapsedNanos nanoseconds since the previous step
     * @return what the pilot asked for, or {@link RiderIntent#NONE} if it asked for nothing or threw
     */
    private @NotNull RiderIntent pilotIntent(
            @NotNull VehicleSettings current,
            long elapsedNanos
    ) {
        final float ticks = VehicleStepper.elapsedTicks(elapsedNanos, current.maxStepTicks());
        try {
            return this.pilot.steer(new PilotContext(this, this.sample.x(), this.sample.y(),
                    this.sample.z(), this.state, this.profile, ticks));
        } catch (final RuntimeException thrown) {
            this.logger.error("The pilot of vehicle " + this.uniqueIdentifier + " on "
                    + this.host.describe() + " failed to steer; it will coast this step", thrown);
            return RiderIntent.NONE;
        }
    }

    /**
     * Tells the pilot the vehicle is finished, once.
     *
     * <p>Contained for the reason every other consumer-facing hook on the teardown is: this runs on
     * whichever thread got to the teardown first, including the platform's retired callback, and a hook
     * that threw there would abandon the rest of the release — the carriers, the riders, the visual.
     * Skipped entirely when there is no pilot.
     */
    private void closePilot() {
        if (!this.piloted) {
            return;
        }
        try {
            this.pilot.onClosed(this);
        } catch (final RuntimeException thrown) {
            this.logger.error("The pilot of vehicle " + this.uniqueIdentifier + " on "
                    + this.host.describe() + " failed to close", thrown);
        }
    }

    /**
     * Resolves the consumer's listener for each seat, once, when the seats are resolved.
     *
     * <p>Owning thread only, from {@link #start()}. An address the rig has no seat for is logged rather
     * than refused; see {@link VehicleControls#unmatched}.
     */
    private void resolveSeatListeners() {
        final SeatPlan plan = this.seats.plan();
        final VehicleControls controls = this.setup.controls();
        final SeatInputListener[] resolved = new SeatInputListener[plan.size()];
        for (final VehicleSeat seat : plan.seats()) {
            resolved[seat.index()] = controls.listenerFor(seat);
        }
        this.seatListeners = resolved;

        final List<String> unmatched = controls.unmatched(plan);
        if (!unmatched.isEmpty()) {
            // Through the chart sink rather than the simulation logger, which only reports a throwable:
            // this is the same kind of finding the seat chart carries — a vehicle's seats not being what
            // somebody believed — and it belongs beside the chart in the same console, at the same
            // severity, as a component.
            this.chartSink.warn(Component.text("Vehicle " + this.uniqueIdentifier + " on "
                    + this.host.describe() + " has seat input listeners for seats the rig '"
                    + this.rig.getName() + "' does not declare: " + String.join(", ", unmatched)
                    + ". They will never fire: either the rig is missing those seats, or the controls"
                    + " address the wrong ones."));
        }
    }

    /**
     * Hands one occupied seat's input to the consumer's listener, then to the consumer's controller.
     *
     * <p>The body of {@link #inputVisitor}. One {@link SeatInput} is built and both are given it, which
     * is what makes the controller an adaptation of the per-seat mechanism rather than a second copy of
     * it: the two cannot disagree about what a rider did, and a consumer that supplies both pays one
     * allocation. Nothing is built at all for a seat with no listener and no controller, so a vehicle
     * whose consumer wired one of four seats still allocates one value per step rather than four.
     *
     * <p>The listener first and the controller second, which is specific before general — the order
     * {@link VehicleControls#listenerFor} already composes a seat's own bindings in, extended one step
     * outwards. See {@link VehicleController#onPlayerInput}, which promises it.
     *
     * <h2>Two containments, and why they are not the same one</h2>
     * Anything either of them throws is contained. It has to be: the platform swallows whatever escapes
     * a scheduled body and keeps the task alive, so an exception let through here would silently stop
     * the rest of this step — including the seats after this one — for as long as the consumer's bug
     * lasts.
     *
     * <p>They are contained <em>differently</em>, on purpose. A {@link SeatInputListener} is a function
     * with no state of its own, so one that throws costs that seat's reaction and nothing else, and its
     * own documentation promises a log line every time — loud, because a listener nobody notices has
     * stopped working is worse. A {@link VehicleController} holds the kind's invariants in fields, so one
     * that keeps throwing has state nothing should be built on: it is throttled and eventually detached
     * by {@link VehicleControllerDispatch}, which is the policy the input layer applies to a bound
     * handler for the same reason.
     */
    private void dispatchSeatInput(
            @NotNull VehicleSeat seat,
            @NotNull Player rider,
            @NotNull InputSnapshot input,
            @NotNull InputState previous
    ) {
        final SeatInputListener listener = listenerFor(seat);
        final boolean controllerActive = this.controller.isActive();
        if (listener == null && !controllerActive) {
            return;
        }
        final SeatInput value = new SeatInput(this, seat, rider, input, previous, seat.isDriver());
        if (listener != null) {
            try {
                listener.onInput(value);
            } catch (final RuntimeException thrown) {
                this.logger.error("A seat input listener for seat #" + seat.index() + " '" + seat.name()
                        + "' of vehicle " + this.uniqueIdentifier + " on " + this.host.describe()
                        + " failed", thrown);
            }
        }
        if (controllerActive) {
            this.controller.playerInput(value);
        }
    }

    /**
     * This seat's composed listener, or {@code null} when the consumer wired nothing for it.
     *
     * <p>An array read rather than a resolution: {@link #resolveSeatListeners()} composed them once at
     * start, because composing allocates and a control step must not. The bounds check covers a seat
     * index outside the plan the listeners were resolved against, which a vehicle whose start was
     * unwound can be asked about.
     */
    private @Nullable SeatInputListener listenerFor(@NotNull VehicleSeat seat) {
        final SeatInputListener[] listeners = this.seatListeners;
        final int index = seat.index();
        if (index < 0 || index >= listeners.length) {
            return null;
        }
        return listeners[index];
    }

    /**
     * {@code rider} has just been seated in {@code seat}.
     *
     * <p>From {@link SeatEvents}, on the owning thread, inside the mount that caused it. The message is
     * about which seat they got, because that is the thing they cannot see: a seat is an invisible
     * carrier on a locator, so nothing on screen distinguishes driving from being carried.
     *
     * <p>The consumer's controller is told afterwards, so a controller that throws cannot cost the rider
     * the one message about this that they can see. The seat is already theirs and the occupancy has
     * already been published by this point, which is what lets the hook's documentation promise that
     * {@link #getSeating()} agrees with what it is told.
     */
    private void seated(@NotNull VehicleSeat seat, @NotNull Player rider) {
        send(rider, seat.isDriver() ? VehicleNotice.NOW_DRIVER : VehicleNotice.NOW_PASSENGER, seat);
        this.controller.seated(this, seat, rider);
    }

    /**
     * {@code rider} is no longer in {@code seat}.
     *
     * <p>From {@link SeatEvents}, so it covers every way a seat empties that this layer observes: asked
     * for, held sneak, disconnected, carrier removed, model gone. Not the shutdown path —
     * {@link VehicleSeats#release()} reports nothing, on purpose.
     *
     * <p>When it was the <strong>driver's</strong> seat the steering goes neutral immediately rather
     * than waiting for the next step to recompute it, so a reader that looks between the two sees a
     * vehicle with no driver and no steering rather than the last thing the departed rider asked for.
     * Nobody is promoted; see the class note.
     *
     * <p>The consumer's controller is told last, for the reason {@link #seated} tells it last. Note that
     * {@link VehicleSeats} publishes the new occupancy <em>after</em> the pass this is called from, so
     * the hook's own documentation tells a controller to read its arguments rather than
     * {@link #getSeating()} — a departure is not symmetrical with an arrival here, and saying so is
     * cheaper than making one pass publish per seat.
     */
    private void vacated(@NotNull VehicleSeat seat, @NotNull Player rider) {
        if (seat.isDriver()) {
            this.steering = VehicleSteering.NEUTRAL;
            // And the commanded heat, which is the half a consumer cannot be relied on to do. A fireman
            // who stands up would otherwise leave the firebox commanded at whatever they last asked for
            // for the rest of the vehicle's life — a vehicle abandoned at full heat for ever, which is
            // the version of this bug this layer has already paid for once on a held bone. Cleared here
            // rather than in the step, because "the seat emptied" is an event and the step is a poll.
            this.stokeDemand = 0F;
            // And NOT the hold, which is the one thing here that deliberately survives the seat
            // emptying. The two look alike and are opposites: a stoke demand is a lever somebody is
            // holding, so it dies with the hand on it, while a hold is a grid marshal's instruction that
            // predates anybody boarding and outlives them standing up. Released here, a rider stepping
            // off during a countdown would send their own sled down the hill with nobody aboard — and the
            // consumer could not put the hold back, because it never asked for it to be lifted. See
            // Vehicle#holdStill, which states the asymmetry on the published surface so a consumer meets
            // it before relying on either.
            //
            // And NOT anything delivered to the furnace, which survives for a third reason again: an
            // impulse is neither a lever nor a standing instruction but an event that has already
            // happened, and it cannot go stale because the next step consumes it. A rider standing up a
            // tick after their partner ate something would otherwise throw that item away.
        }
        // Before the message rather than after it, so a rider's last action bar is empty and their last
        // chat line is the dismount. An action bar carries no duration, so without this they keep the
        // line this vehicle last sent them until the client's own fade expires.
        clearHud(rider);
        send(rider, VehicleNotice.DISMOUNTED, seat);
        this.controller.vacated(this, seat, rider);
    }

    /**
     * Tells {@code rider} why they are not aboard, if the outcome is worth a message.
     *
     * <h2>And tells the OPERATOR, because four causes share one sentence</h2>
     * {@link VehicleNotice#CANNOT_BOARD} is the notice for {@link BoardingOutcome#CANNOT_BOARD},
     * {@code CARRIER_UNAVAILABLE}, {@code MODEL_GONE} and {@code NOT_ALIVE} — four unrelated things, one
     * of which is transient and retryable and three of which are not. A rider is told the same sentence
     * for all four, which is right: none of them is their fault and none is actionable by them.
     *
     * <p>Nothing told the operator anything, and that cost a real diagnosis. A server reported "one
     * player cannot board and another can", and the refusal that produces it leaves <strong>no trace at
     * all</strong>: {@code CARRIER_UNAVAILABLE} is returned when {@code Entity#addPassenger} answers
     * false, and that call is {@code startRiding(vehicle, true, true)} — <em>force</em> — so the rider's
     * own {@code canRide} and the seat's {@code canAddPassenger} are both skipped. What can still refuse
     * is therefore: already riding that thing, the passenger cycle, the platform's cross-region rule,
     * and <strong>a cancelled {@code EntityMountEvent}</strong>. The last is another plugin's decision,
     * is routinely per player, and is invisible from here — so without this line the only honest answer
     * to "why him and not her" is to read somebody else's source.
     *
     * <p>Logged once per rider per vehicle rather than per attempt, because a player who cannot board
     * will click again and a log that scrolls is a log nobody reads. The outcome is named, so the three
     * non-transient causes are distinguishable from the one that is.
     */
    private void notify(@NotNull Player rider, @NotNull BoardingResult result) {
        final VehicleNotice notice = result.outcome().notice();
        if (notice != null) {
            send(rider, notice, result.seat());
        }
        if (result.outcome() == BoardingOutcome.CARRIER_UNAVAILABLE
                && this.reportedBoardingRefusals.add(rider.getUniqueId())) {
            // Through the chart sink and not the logger: this is an operator-facing warning about a
            // vehicle rather than a failure that threw, and SimulationLogger carries only error(message,
            // thrown). The same seam resolveSeatListeners() already warns a server through, so a refusal
            // and an unmatched seat listener reach one console at one severity.
            this.chartSink.warn(Component.text("Could not seat " + rider.getName() + " in seat '"
                    + (result.seat() == null ? "?" : result.seat().name()) + "' of "
                    + this.host.describe() + ": the platform refused the mount. The rider was told"
                    + " \"cannot board\", which is the same sentence three other causes use. With force"
                    + " mounting, what refuses is: they are already riding it, a passenger cycle, a"
                    + " cross-region mount, or ANOTHER PLUGIN CANCELLING EntityMountEvent - the last is"
                    + " per player and is the usual answer to \"why this player and not that one\"."
                    + " Logged once per rider per vehicle."));
        }
    }

    /**
     * Renders one notice and sends it.
     *
     * <p>Sending a message is region-independent — it is a packet to one connection and touches no
     * entity — so this is safe from the owning thread, which is where every caller already is. Anything
     * the consumer's renderer throws is reported rather than allowed to abort a mount: a message is the
     * least important thing happening at that moment.
     */
    private void send(
            @NotNull Player rider,
            @NotNull VehicleNotice notice,
            @Nullable VehicleSeat seat
    ) {
        try {
            final VehicleNoticeContext context = VehicleNoticeContext.of(
                    rider, this.rig.getName(), this.seats.occupancy(), seat);
            final Optional<Component> message = this.setup.messages().render(notice, context);
            message.ifPresent(rider::sendMessage);
        } catch (final RuntimeException thrown) {
            this.logger.error("Rendering the " + notice.key() + " message of vehicle "
                    + this.uniqueIdentifier + " on " + this.host.describe() + " failed", thrown);
        }
    }

    /**
     * Writes one plan to the world.
     *
     * <p>Heading first, then the displacement, matching the order the solver integrated them in: a
     * vehicle that turns while accelerating travels along the heading it ends the step with, so applying
     * the translation first would put it a half-step behind its own controls.
     *
     * <p>This performs the operation {@link VehicleStepper.Plan#kind()} names and makes no choice of its
     * own. It used to make one — a {@link MoveKind#LOCAL} became a relocation here when the host had no
     * in-place move — and that was the half of the decision the plan could not see, which is why a climb
     * it had granted was then silently discarded. The capability now goes into the plan, so the kind that
     * arrives is the kind that can happen.
     *
     * <p>{@link MoveKind#NONE} with a changed heading is a real case rather than a leftover: a vehicle
     * turning on the spot has no displacement at all and still has to be written, which is why the
     * heading is applied on its own branch instead of alongside the move.
     */
    private void apply(@NotNull VehicleStepper.Plan plan, @NotNull VehicleState previous) {
        final VehicleMove move = plan.move();

        if (plan.kind() == MoveKind.TELEPORT) {
            // The relocation carries the heading with it, so there is nothing to write separately.
            relocate(move);
            return;
        }

        if (move.yawDegrees() != previous.yawDegrees()) {
            this.host.setYaw(move.yawDegrees());
        }
        if (plan.kind() == MoveKind.LOCAL) {
            // Partly applied is a normal outcome, not a failure: the entity ends up where the blocks let
            // it go, which is what gives a vehicle its wall stop and its slab climb. The state keeps the
            // commanded speed either way, because the next step reads the real position back and the
            // displacement it computes is measured from there.
            this.host.moveLocal(move.deltaX(), move.deltaY(), move.deltaZ());
        }
    }

    /**
     * Sends the vehicle to an absolute destination through the platform's asynchronous teleport.
     *
     * <p>The destination is the position just read plus the decided displacement, never a position this
     * layer remembered: a vehicle that was pushed, blocked or relocated by somebody else has to carry on
     * from where it actually is.
     *
     * <p>Marks the vehicle as relocating before starting, so the loop stops deciding until the platform
     * reports back. The callback does nothing but clear that flag, because it runs on whichever thread
     * finished the relocation — which is the destination region's, not ours.
     *
     * <h2>The sample is left describing the destination</h2>
     * Because the rest of the step still has to seat people, and the one position that is both known and
     * useful at this point is the one the relocation was just given. The entity itself cannot be read: it
     * is transiently out of the world, and reading it anyway answers either the old position or nothing.
     *
     * <p>So the seat follow that runs after this puts every rider where the vehicle is <em>going</em>,
     * and each carrier gets there by the mechanism it already uses for a root that moved — its own
     * in-place write, or its own relocation past the carrier step ceiling. The alternative, which this
     * replaces, was to skip the follow entirely: the carriers are not passengers of the root, so the
     * platform's teleport does not bring them, and on a host with no in-place move — where every
     * displaced step is a relocation — the riders were therefore never moved at all while the vehicle
     * was driving.
     *
     * <p>A relocation that fails leaves the carriers one step ahead of a root that did not move, and the
     * next step reads the real position and brings them back. That is the smaller error: a failed
     * relocation is a root that is being removed, and the step after it tears the vehicle down.
     */
    private void relocate(@NotNull VehicleMove move) {
        this.relocating = true;
        // A climb armed against the terrain the vehicle is leaving is a rise applied against terrain
        // nobody has looked at, so it is forgotten here — on this thread, synchronously, rather than in
        // the completion callback, which runs on the destination region's. The angles survive, because
        // they are about how the model is sitting and not about where it is; snapping them flat across
        // a relocation would be visible and wrong.
        //
        // A read-modify-write of a volatile field, which an inspection flags and which is correct here:
        // this field has exactly ONE writer — the control step, which is this thread and which is the only
        // thread a vehicle is ever decided on — and `volatile` is carrying publication to readers rather
        // than mutual exclusion between writers. Every other write of it is the same shape and the same
        // thread (#stepOnce, #mount, #stop, and the consumer-requested relocation), which is what makes a
        // compare-and-set here a cost with no hazard to buy off. The field's own javadoc states the
        // contract: one store of one complete value per step, read from anywhere.
        this.attitude = this.attitude.withoutClimb();
        // And the flight, for the reason the consumer-requested path states: teleportAsync hands the
        // entity a zero velocity, so there is no arc left on the far side of this.
        this.airborneTicks = 0F;

        final double toX = this.sample.x() + move.deltaX();
        // The vertical is dropped rather than carried. A relocation applies an absolute position with no
        // interpolation, so a rise inside one snaps however carefully it was spread — which is the whole
        // point of spreading it. The stepper refuses to produce one for any step whose write it knows
        // will be a relocation, which now includes every step of a host with no in-place move at all; so
        // this is the belt to that braces rather than the only guard.
        final double toY = this.sample.y();
        final double toZ = this.sample.z() + move.deltaZ();

        this.host.teleport(toX, toY, toZ, move.yawDegrees(), _ -> this.relocating = false);

        // After the call rather than before it, so that nothing can read a destination this layer has
        // not actually asked for. See the class note above for what reads it.
        this.sample.set(toX, toY, toZ, move.yawDegrees());
    }

    /**
     * Re-dispatches the control loop if configuration moved its period.
     *
     * <p>Explicit rather than detected per step, for the reason
     * {@link pandastic.studio.models.internal.binding.RiggedModelImpl#reload()} is: a repeating task's
     * rate belongs to the platform, so the only way to change it is to cancel and dispatch again, which
     * a task cannot do to itself from inside its own body.
     *
     * <p>Cancels before dispatching, never the other way round: two live loops would both difference the
     * same clock field and each would see half the elapsed time, so the vehicle would travel at half
     * speed while apparently being decided twice as often.
     *
     * @return whether the loop was re-dispatched
     */
    public synchronized boolean reload() {
        if (!this.alive) {
            return false;
        }
        final long periodTicks = this.settings.current().controlPeriodTicks();
        if (periodTicks == this.scheduledPeriodTicks) {
            return false;
        }

        final VehicleTask previous = this.controlTask;
        this.controlTask = null;
        if (previous != null) {
            previous.cancel();
        }

        final VehicleTask scheduled = this.host.repeat(this::step, this::onRootRetired, periodTicks);
        if (scheduled == null) {
            // The root retired while we were re-dispatching, and we have just cancelled the only task
            // that would have told us. Nothing else will, so stop here.
            stop(false);
            return false;
        }
        this.controlTask = scheduled;
        this.scheduledPeriodTicks = periodTicks;
        return true;
    }

    /** The root entity, and the only thing allowed to touch it. */
    public @NotNull VehicleHost host() {
        return this.host;
    }

    /** The model riding on this vehicle. */
    public @NotNull VehicleVisual visual() {
        return this.visual;
    }

    /**
     * This vehicle's seats: who is in them, and the carriers they are riding.
     *
     * <p>Exposed for the same reason {@link #host()} and {@link #visual()} are — the layers above this
     * one are assembled from internal types — and used by nothing in production. A test drives it
     * directly, because the seating rules are worth asserting without a control loop around them.
     */
    public @NotNull VehicleSeats seats() {
        return this.seats;
    }

    /**
     * The consumer's controller for this vehicle, wrapped in its containment.
     *
     * <p>Exposed for the same reason {@link #seats()} is — a test drives it directly — and for a
     * diagnostic: {@link VehicleControllerDispatch#isDetached()} is the only way to find out that a
     * vehicle has given up on its controller without reading the log.
     */
    public @NotNull VehicleControllerDispatch controllerDispatch() {
        return this.controller;
    }

    /**
     * What steers this vehicle while the driver's seat is empty.
     *
     * <p>{@link VehiclePilot#NONE} when there is nothing. Exposed for the same reason
     * {@link #controllerDispatch()} is — a test drives it directly, and a diagnostic has no other way to
     * find out whether a vehicle that is not moving is one nothing is piloting or one whose pilot is
     * asking for nothing.
     */
    public @NotNull VehiclePilot pilot() {
        return this.pilot;
    }

    /** Whether this handle has torn down and can no longer start. */
    public synchronized boolean isStopped() {
        return this.stopped;
    }

    /** The period the live control loop was dispatched at, or the last one if it is not running. */
    public synchronized long scheduledPeriodTicks() {
        return this.scheduledPeriodTicks;
    }

    /** Whether a relocation is in flight, during which the loop decides nothing new. */
    public boolean isRelocating() {
        return this.relocating;
    }

    /**
     * How the model is currently sitting on the terrain, and any climb in flight.
     *
     * <p>One read of one immutable value published whole by the control step, so it is safe from any
     * thread — the same contract {@link #getState()} has. Deliberately not on the published api: it is
     * internal state of a reaction, and a consumer that wants to know how a vehicle is leaning is asking
     * for something the renderer is already showing them.
     */
    public @NotNull TerrainAttitude getAttitude() {
        return this.attitude;
    }

    private void requireOwningThread(@NotNull String verb) {
        if (this.host.isOwnedByCurrentThread()) {
            return;
        }
        // Guarded here because the platform will not guard it: a position write or a mount from a thread
        // that does not own the entity is undefined rather than merely racy, and it fails silently.
        throw new IllegalStateException("Vehicle " + this.uniqueIdentifier + " on "
                + this.host.describe() + " cannot be " + verb + " from this thread: the operation reads"
                + " and writes the root entity, which is only defined on the thread that owns it."
                + " Schedule it on that thread.");
    }

    @Override
    public @NotNull String toString() {
        return "Vehicle[" + this.rig.getName() + " on " + this.host.describe()
                + ", alive=" + this.alive + "]";
    }
}
