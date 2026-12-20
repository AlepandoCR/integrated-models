package pandastic.studio.models.api.vehicle;

import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.model.Model;

import java.util.List;
import java.util.Optional;

/**
 * One modelled vehicle: the handle a downstream plugin holds onto.
 *
 * <h2>Server-authoritative, and what that costs</h2>
 * The server decides where this vehicle is. The rider's keys are an <em>input</em> to that decision and
 * nothing more — no position the client sends is ever accepted, and no prediction the client makes is
 * ever honoured. The rider therefore sees their own input a round trip late, which is the price of a
 * vehicle whose speed, turn rate and collision behaviour are things the server can state rather than
 * things the client can be persuaded of.
 *
 * <p>The alternative is worse and is easy to reach by accident: a vehicle whose
 * {@code getControllingPassenger()} is the rider is a vehicle the <em>client</em> simulates and whose
 * position the server merely validates. That is a different product. It is smoother, it is unauthoritative,
 * and any server-side movement applied to it fights the client's prediction forever — the vehicle
 * visibly rubber-bands between what the server decided and what the client already drew.
 * {@link VehicleBinder#create} refuses a root entity the server would hand to the client for exactly
 * this reason, which is a refusal at mount time rather than a mystery at drive time.
 *
 * <h2>One server entity, however many displays</h2>
 * A vehicle is a single root entity carrying the hitbox, the collision and the position the server
 * replicates, with the rig's display entities posed on top of it by the rendering pipeline. It is
 * <strong>not</strong> several server entities that have to tick in lockstep, and that is not a
 * simplification: a construct spread across several entities cannot be coherently ticked on a regionised
 * server, because the entities can end up in different regions and there is no moment at which both
 * threads agree about where the construct is.
 *
 * <h2>Thread rules a consumer has to respect</h2>
 * <ul>
 *   <li>{@link #mount(Player)} and {@link #dismount()} must be called from the thread that owns the root
 *       entity — which is where an event handler for that entity, or a task on its own scheduler,
 *       already runs. Called from anywhere else they throw rather than corrupting a mount.</li>
 *   <li>{@link #despawn()} may be called from any thread, at any time, any number of times. It has to
 *       be: the most common caller is the platform telling us the entity is gone, and the second most
 *       common is the plugin shutting down.</li>
 *   <li>{@link #getState()}, {@link #getSteering()}, {@link #getGroundSpeedBlocksPerTick()},
 *       {@link #getAirborneTicks()}, {@link #isAirborne()}, {@link #getRider()}, {@link #isAlive()},
 *       {@link #getProfile()} and {@link #getRig()} are safe from any thread. Each is one read of one
 *       immutable value, published whole.</li>
 *   <li>{@link #stokeMotor(float)} is safe from any thread: one volatile write of one float, which the
 *       control step reads once per step.</li>
 *   <li>{@link #addHeat(float)} is safe from any thread: one atomic accumulation of one float, which the
 *       control step drains once per step. An accumulation rather than a write, so two impulses delivered
 *       between two steps both arrive.</li>
 *   <li>{@link #holdStill(boolean)} and {@link #isHeldStill()} are safe from any thread, for the same
 *       reason and at the same cost: one volatile write of one boolean, read once per step.</li>
 *   <li>{@link #relocate(Location, boolean)} is safe from any thread: called from the thread that owns
 *       the root entity it performs the relocation and answers whether it happened, and called from
 *       anywhere else it defers the work to that thread and answers whether it was accepted.</li>
 * </ul>
 *
 * <h2>Single use</h2>
 * A vehicle is created once and despawned once, like a
 * {@link pandastic.studio.models.api.binding.RiggedModel} and for the same reason: the visual it carries
 * caches a transformer per bone against a tracker, and a handle that could be revived would have to
 * decide what those point at after the tracker is gone. Every answer to that is a vehicle that looks
 * alive and renders nowhere.
 *
 * <h2>It is a {@link Model}</h2>
 * Identity, name, rig, spawned state, {@code despawn}/{@code close}, viewers and the appearance surface
 * are that interface's, so a plugin holding a mixed collection of this plugin's models can shut a vehicle
 * down and ask what it is without knowing it is a vehicle. What this subinterface adds is everything
 * about <em>driving</em>: the profile, the state, the steering and the rider.
 *
 * <h2>The appearance surface, and the one setter a vehicle ignores</h2>
 * {@link Model}'s setters and its animation vocabulary reach the model this vehicle carries, which is a
 * real rigged model bound to the root entity — so scale, tint, glow, glint, brightness, view range,
 * visibility, the four per-bone operations and the four animation calls all do on a vehicle what they do
 * on anything else this plugin owns. They may be called from any thread: the model defers each one to the
 * thread that owns the entity, which is <em>not</em> the rule {@link #mount(Player)} and
 * {@link #dismount()} have, because those touch the root entity itself.
 *
 * <p>Two of {@link Model}'s methods stay inert on a vehicle, and both for a reason rather than for want
 * of wiring. {@link #setRotation(float, float)} is the whole-model rotation, which the terrain layer
 * writes every step from the attitude the vehicle decided; a consumer's value would be overwritten within
 * a step on a vehicle that reacts to terrain, and would freeze the model's heading away from the entity's
 * on one that does not. {@link #show(Player)} and {@link #hide(Player)} keep the root's documented
 * default: a vehicle is seen by whoever can see the entity it is built on.
 *
 * <p>A vehicle created with no model at all — a cart made of displays somebody else owns — ignores the
 * whole surface, which is {@link Model}'s documented behaviour for a kind that cannot express an
 * operation rather than a special case of this one.
 */
public interface Vehicle extends Model {

    /**
     * {@inheritDoc}
     *
     * <p>Always empty on a vehicle, deliberately. The root entity is an implementation choice this
     * interface does not expose — a caller that could reach it could mount a rider on it directly, which
     * is precisely the thing {@link VehicleBinder#create} refuses in order to stay authoritative.
     */
    @Override
    default @NotNull Optional<Entity> getEntity() {
        return Optional.empty();
    }

    /**
     * {@inheritDoc}
     *
     * <p><strong>A vehicle ignores this</strong>, and is the one kind that does. The whole-model rotation
     * has exactly one writer on a vehicle — the control step, which pushes the pitch, heading and bank
     * its terrain response decided, every step it has something new to say. A value set from outside that
     * loop would be replaced on the next step of a vehicle that reacts to terrain, and on a vehicle that
     * does not it would take the model's rotation away from the renderer's own body smoothing and leave
     * it pointing wherever the caller left it while the vehicle drove off.
     *
     * <p>So it is a documented no-op rather than a surprise, which is {@link Model}'s own rule for a kind
     * that cannot express one of these. The rest of the appearance surface is routed; see the class
     * documentation.
     *
     * @param pitchDegrees ignored
     * @param yawDegrees ignored
     */
    @Override
    default void setRotation(float pitchDegrees, float yawDegrees) {
        // The terrain layer owns the whole-model rotation on a vehicle. See above.
    }

    /** How this vehicle drives. Fixed for its life; create another to change it. */
    @NotNull VehicleProfile getProfile();

    /**
     * How the vehicle is moving right now.
     *
     * <p>A snapshot, published whole by the control loop. Reading it twice can straddle two steps, so a
     * caller that needs a coherent pair of numbers should take one state and use it.
     *
     * @return the current state
     */
    @NotNull VehicleState getState();

    /**
     * What the rider is currently asking for, as the control loop last resolved it.
     *
     * <p>{@link VehicleSteering#NEUTRAL} when nobody is riding. Exposed so a plugin can react to the
     * jump key, which this layer carries and deliberately does not act on — <em>unless</em> the vehicle's
     * profile {@link VehicleProfile#drifts()}, in which case jump together with a steering key is the
     * drift control and the result is published as {@link VehicleState#driftSide()}. The flag stays
     * readable either way, so a consumer may bind it as well; what changes for a drifting profile is that
     * this layer reads it too.
     *
     * @return the current steering
     */
    @NotNull VehicleSteering getSteering();

    /**
     * Who is <strong>driving</strong>, if anybody.
     *
     * <p>The rider in the seat the rig declared as the driver's, which is the one whose input steers.
     * Empty when that seat is free, when the rig declares none, and when its locator did not resolve —
     * so a vehicle can be full of passengers and answer empty here, which is the right answer for a
     * question whose subject is who is steering. {@link #getRiders()} is everybody.
     *
     * <p>Empty rather than stale when the driver dismounted, disconnected or was removed: the control
     * loop re-checks every seat each step, so nothing about the answer depends on an event having been
     * delivered. Nobody is promoted into the empty seat; see {@link #board(Player)}.
     *
     * @return the driver, or empty
     */
    @NotNull Optional<Player> getRider();

    /**
     * How fast this vehicle is <strong>actually travelling</strong>, in blocks per tick.
     *
     * <h2>Why this is not {@link VehicleState#forwardSpeedBlocksPerTick()}</h2>
     * That figure is what the solver <em>decided</em>, and it stays at the top speed the rider is asking
     * for even when the vehicle is going nowhere: a partly applied move is a normal outcome — a wall, a
     * fence, a slab — and the state keeps the commanded speed either way, because the next step measures
     * its displacement from wherever the vehicle really ended up. So a sled pinned against a wall
     * publishes full speed on {@link #getState()} and zero here.
     *
     * <p>This one is <strong>measured</strong>: the difference between the position the control step read
     * before it wrote the move and the position it read back afterwards, divided by the ticks it
     * integrated. Horizontal only — a vehicle climbing a hill is not travelling faster for rising.
     *
     * <h2>What it does when a step could not measure</h2>
     * It holds its last value rather than flashing zero. Three steps cannot measure: one that integrated
     * no time at all, one whose write went through the asynchronous teleport (where the only position
     * available is the destination the move commanded, so differencing it would hand the commanded speed
     * straight back), and one that decided nothing because the rider is asking for nothing and the
     * vehicle has already stopped. A vehicle relocating every step therefore shows a stale figure, which
     * is cosmetic and is the better of the two behaviours.
     *
     * <p>Safe from any thread: one read of one float, published by the control step.
     *
     * @return blocks per tick, never negative
     */
    float getGroundSpeedBlocksPerTick();

    /**
     * How long this vehicle has been off the ground, in <strong>measured</strong> ticks.
     *
     * <h2>What it is counting</h2>
     * The elapsed time of every consecutive control step that found the root unsupported, added up, and
     * reset to exactly {@code 0F} on the first step that finds it supported again. Measured rather than
     * counted, for the reason every other figure in this layer is: a region thread's period is a request,
     * and a step that integrated four ticks of a stall contributed four.
     *
     * <h2>What makes a vehicle airborne, and the two kinds that never are</h2>
     * The platform's own support flag on the root entity, read once at the top of the step — which is the
     * only point at which it is honest, since this layer's own in-place write clobbers it. Only a
     * {@link VehicleKind#followsSlope()} kind is ever judged airborne: a flyer and a submarine hold their
     * altitude by travelling, so their support flag is false for their whole lives and counting it would
     * be publishing "in the air" about a vehicle that is simply flying.
     *
     * <p>A relocation resets it. The platform's asynchronous teleport hands the entity a zero velocity,
     * so whatever the vehicle was doing vertically does not survive one — and a figure that outlived the
     * flight it measured would be the single thing in this interface that described a vehicle that no
     * longer exists.
     *
     * <p>The value lags the world by one tick, and that is the platform's and not ours: the support flag
     * is written by the entity's own vertical move, which happens after this step. So the step that
     * leaves a ledge still reads supported and the next one is the first to report the flight.
     *
     * <p>Safe from any thread: one read of one float, published whole by the control step.
     *
     * @return measured ticks off the ground, exactly {@code 0F} while supported and never negative
     */
    float getAirborneTicks();

    /**
     * Whether this vehicle is off the ground.
     *
     * <p>A {@code default} over {@link #getAirborneTicks()} for the reason
     * {@link VehicleState#isDrifting()} is one: two questions about one value, and the cheap one is asked
     * far more often. A consumer wanting the <em>edge</em> — the instant a jump started or ended — has it
     * by comparing this against its own previous answer inside
     * {@link VehicleController#onStep(Vehicle, float)}, which already runs on the root's own thread once
     * per step; the engine deliberately publishes no launch event for it.
     *
     * @return whether the control loop last found the root unsupported
     */
    default boolean isAirborne() {
        return getAirborneTicks() > 0F;
    }

    /**
     * Commands this vehicle's furnace to a fraction of full scale.
     *
     * <h2>Only a MANUAL motor reads this</h2>
     * {@link MotorTransmission#MANUAL} is the transmission for a vehicle whose heat is somebody's
     * <em>job</em> — a locomotive with a fireman shovelling coal — and for it this is the whole input:
     * the solver blends the live heat toward whatever was last commanded here, at
     * {@link MotorResponse#manualHeatBlendPerTick()}, and derives nothing from the driving actions.
     *
     * <p>On an {@link MotorTransmission#AUTOMATIC} motor, and on a vehicle with no motor at all, this is
     * a <strong>documented no-op</strong> rather than a throw — the shape
     * {@link #setRotation(float, float)} has, and this project's stated rule for an operation a kind
     * cannot express. An automatic furnace is heated by the throttle and the drift, which is a statement
     * about the vehicle rather than a lever anybody holds, so there is nothing for a caller to command.
     * The value is still stored, so a consumer that copies one profile's file onto a manual vehicle finds
     * its stoking already wired.
     *
     * <h2>One volatile write, from any thread</h2>
     * The control step reads it exactly once, beside the one configuration read that decides the rest of
     * the step, so a writer cannot land between two readers and make the gauge and the physics disagree.
     * That also means a value written now is honoured by the <em>next</em> step: one step of lag, which
     * on a shovel is invisible.
     *
     * <h2>The engine clears it when the driver's seat empties</h2>
     * Deliberately, and it is the half a consumer cannot be relied on to do: a fireman who stands up
     * would otherwise leave the firebox commanded at whatever they last asked for, for the rest of the
     * vehicle's life. A vehicle abandoned at full heat for ever is the version of that bug this layer has
     * already paid for once, on a held yoke.
     *
     * @param fraction how hot to command the furnace, as a fraction of full scale. Values outside
     *                 {@code [0, 1]} are clamped by the motor law rather than refused, because a caller
     *                 integrating its own boiler should not have to clamp twice
     * @throws IllegalArgumentException if {@code fraction} is not finite. Refused here rather than in the
     *                                  step, so a caller's bad arithmetic fails at the caller rather than
     *                                  on a region thread one step later
     */
    void stokeMotor(float fraction);

    /**
     * Delivers heat to this vehicle's furnace, or takes it away.
     *
     * <h2>Why this is on the api at all, and why it is heat rather than speed</h2>
     * A race item: one thing a crew eats to go faster, another to slow the crew in front. Nothing else in
     * this interface expresses either. {@link #stokeMotor(float)} is a <em>level</em> and only a
     * {@link MotorTransmission#MANUAL} furnace reads it, so it cannot touch the automatic one almost every
     * driven vehicle has; {@link VehicleProfile} is fixed for a vehicle's life; and
     * {@link #relocate(Location, boolean)} is about where a vehicle is rather than how it is going.
     *
     * <p>Heat, and deliberately not a transient speed multiplier, because <strong>heat already is
     * speed</strong>: {@link MotorResponse#speedFactor(float)} is {@code 1 + heat · (M − 1)} and the rails
     * {@link VehicleSolver} clamps against are {@link VehicleProfile#hottestForwardSpeedBlocksPerTick()}
     * whatever the heat happens to be. So this writes into a quantity that is already clamped into
     * {@code [0, 1]} and already inside every cross-file product an operator's files are checked by —
     * {@code maxSpeed × maxBoost × heat.maxSpeedMultiplier} against the simulation's own step ceiling, and
     * that again against the local-move threshold. <strong>It therefore needs no new bound and introduces
     * no new product</strong>, where a second multiplier would need both and could push one step past the
     * threshold that decides a teleport. {@link VehicleSolver}'s own notes warn about exactly that shape
     * for the drift.
     *
     * <h2>A delta, not a level — and it accumulates</h2>
     * The argument is a signed fraction of full scale <em>delivered</em>, not a heat to hold. Three reasons,
     * and the first is about what the caller can know:
     *
     * <ul>
     *   <li>A level would have to be read back, blended and surrendered, and the thing that owns a
     *       vehicle's heat is the motor law. "Chill the crew in front by a fifth of their gauge" is
     *       intrinsically relative, and an absolute write would also have to decide what happens to the
     *       law that was about to move it.</li>
     *   <li>Two deliveries between two steps <strong>both arrive</strong>. That is why the engine
     *       accumulates rather than storing the last value, which is what {@link #stokeMotor(float)} does
     *       and is right for a lever: two crews chilling the same victim in one step, or a crew boosting
     *       while a rival chills them, is a real outcome in a race and a plain write would silently drop
     *       one of them.</li>
     *   <li>It composes with itself without the caller knowing the step rate. Equal and opposite impulses
     *       between two steps cancel exactly.</li>
     * </ul>
     *
     * <h2>A step change, with no duration key, because the law is already the decay</h2>
     * Nothing here fades, times out or latches, and there is deliberately no window to configure. The
     * impulse moves the heat once and the motor law carries it from there, which is a different and correct
     * behaviour under each transmission:
     *
     * <ul>
     *   <li><strong>{@link MotorTransmission#AUTOMATIC}</strong> — the shipped shape for anything driven.
     *       The two cooling rates are a share of the heat the vehicle <em>has</em>, so a gift decays
     *       geometrically at {@link MotorResponse#coastCoolPerTick()} the moment the rider lifts and at
     *       {@link MotorResponse#brakeCoolPerTick()} if they brake, while a rider holding the throttle
     *       keeps it — correctly, since a held throttle was taking them to the ceiling anyway and the gift
     *       only gets them there sooner. A theft has to be re-earned at
     *       {@link MotorResponse#throttleHeatPerTick()}, which is what makes it cost time rather than a
     *       moment.</li>
     *   <li><strong>{@link MotorTransmission#MANUAL}</strong> — honoured too, and this is the decision
     *       worth arguing about. The blend pulls the heat back toward the commanded fraction at
     *       {@link MotorResponse#manualHeatBlendPerTick()}, so the impulse is transient <em>by
     *       construction</em>; at that term's own default of exactly {@code 1}, which snaps, it is one step
     *       of effect and then gone. On an aircraft — where {@code ControlScheme.FLIGHT} makes the heat the
     *       throttle — that reads as a shove of thrust reclaimed at whatever rate the airframe's file
     *       declares, which is honest.</li>
     * </ul>
     *
     * <p>It is <strong>not</strong> a documented no-op on either, and that is the one place this method
     * deliberately differs from {@link #stokeMotor(float)}. That one has nothing to mean on an automatic
     * furnace, because an automatic furnace has no lever for a caller to hold — which is this project's
     * stated shape for an operation a kind cannot express, the one {@link #setRotation(float, float)} also
     * takes. An impulse has an unambiguous meaning on every furnace there is: it gained or lost this much
     * heat. Making it silent on one transmission would mean a race plugin's own item did nothing on a
     * consumer's manual vehicle with nothing anywhere to point at.
     *
     * <h2>What the gauge says, which is the whole of what a victim sees</h2>
     * The impulse reaches {@link VehicleState#heatRatePerTick()} divided by the step, exactly as the boost's
     * own impulse does and for the reason that one had to be fixed: a figure published as "what the law
     * asked for this step" that omits the largest thing that happened to the furnace is a gauge pointing
     * the wrong way on the one step somebody is watching it. So a chill publishes a negative rate on the
     * step it lands and a rider HUD built on {@code signum} of it shows a falling gauge; the heat itself is
     * the figure the bar draws.
     *
     * <p>The rate is published <em>before the unit clamp</em>, which is this layer's documented contract
     * and the only asymmetry: chilling a nearly cold furnace by a half publishes the whole half while the
     * heat only falls as far as zero. That is the same rail behaviour a redlined vehicle on full throttle
     * already has.
     *
     * <h2>One accumulation, from any thread, drained once per step</h2>
     * The control step drains it exactly once, beside the one configuration read and the hold, so a
     * deliverer cannot land between two readers and make the gauge and the physics disagree within a step.
     * A delivery is therefore honoured by the <em>next</em> step: one step of lag.
     *
     * <p>Two steps consume nothing, and the difference between them is deliberate. A <strong>held</strong>
     * vehicle discards it — {@link #holdStill(boolean)} replaces the motor law with rest, so the impulse
     * has nothing to be applied by, and holding it back for the release would make it a latch that fired at
     * a moment nobody asked for. A step skipped because a <strong>relocation</strong> is in flight decides
     * nothing at all and therefore drains nothing, so an impulse delivered across one lands on the first
     * step after it — which is consistent with a relocation keeping the heat it found, as
     * {@link #relocate(Location, boolean)} already documents.
     *
     * <p>It is also <strong>not</strong> cleared when the driver's seat empties, where
     * {@link #stokeMotor(float)}'s demand is. A lever dies with the hand on it; a delivery has already
     * happened and cannot go stale, because it is consumed within one step of being made.
     *
     * <p>There is deliberately <strong>no reader</strong> for the pending amount, unlike
     * {@link #isHeldStill()}. It would answer about a transient that the next step is about to consume, and
     * the thing a caller actually wants is {@link #getState()}'s heat — which is a fact rather than an
     * instruction in flight.
     *
     * <p>And there is <strong>no configuration key</strong>, for the reason a bone hold and a grid hold have
     * none: how much heat an item is worth is a consumer's instruction, not an operator's calibration.
     *
     * @param fraction how much heat to deliver, as a signed fraction of full scale. Positive heats,
     *                 negative chills, and exactly {@code 0F} is accepted and does nothing. The result is
     *                 clamped into {@code [0, 1]} with the heat it lands in rather than being refused here,
     *                 because a caller computing a share of somebody else's gauge should not have to clamp
     *                 twice — {@link #stokeMotor(float)}'s own rule
     * @return whether this vehicle <em>accepted</em> the delivery. {@code false} for a vehicle that is no
     *         longer {@link #isAlive()}, which decides nothing, and {@code false} for one whose profile
     *         declares no furnace at all — {@link VehicleProfile#hasMotor()}, a reference comparison
     *         against {@link MotorResponse#NONE}. The second refusal is the
     *         {@code groundLaunchEfficiency} argument: a plugin that shipped a hay cart with no motor did
     *         not ask for a third plugin to be able to heat it, and a stored heat on such a vehicle would
     *         be arithmetically inert and visible only on a gauge that was then lying.
     *         <p>Both conditions are facts that are fixed for the rest of this vehicle's life, which is
     *         what lets the answer mean something. Being <strong>held</strong> is deliberately not one of
     *         them even though a held step discards the impulse: a hold can be lifted between this call
     *         and the step that would honour it, so an answer of {@code false} would be a guess either
     *         way. {@link #isHeldStill()} is the question to ask, before delivering rather than after
     * @throws IllegalArgumentException if {@code fraction} is not finite. Refused here rather than in the
     *                                  step, so a caller's bad arithmetic fails at the caller rather than
     *                                  on a region thread one step later — and because a non-finite heat is
     *                                  what {@link VehicleState} refuses by name
     */
    boolean addHeat(float fraction);

    /**
     * Holds this vehicle where it is, or lets it go.
     *
     * <h2>Why this is on the api at all</h2>
     * A race start line: the vehicles are on the grid, the riders are already aboard, and nothing may
     * move until a countdown ends. Nothing else in this interface expresses that. {@link VehiclePilot} is
     * consulted only when the driver's seat is <strong>empty</strong> — a rider always wins — so a plugin
     * cannot steer a boarded vehicle to a standstill, and what was left was to call
     * {@link #relocate(Location, boolean)} back onto the grid once a tick: a leash that permits a step of
     * creep every time rather than stillness.
     *
     * <h2>What a held vehicle does, and why each half is a decision</h2>
     * <ul>
     *   <li><strong>It ignores the rider.</strong> The control step does not resolve the rider's keys
     *       into a motion at all — the solver is not reached — so there is no throttle, no brake, no
     *       turn, no boost, no drift and no heat to be earned, and none of those is switched off by a
     *       coefficient somebody could later find and change. {@link #getSteering()} still reports what
     *       the rider is asking for, because that is a statement about the rider rather than about the
     *       vehicle, and a {@link SeatInputListener} and a {@link VehicleController} still see every
     *       key.</li>
     *   <li><strong>It publishes rest</strong>, which is exactly {@link VehicleState#atRest()} of the
     *       state it came into the step with: the speeds go to zero, the heading is kept, and the heat,
     *       the published heat trend and the boost timer are kept — a hold is not a reason to empty a
     *       furnace, which is the rule {@code relocate(…, true)} already follows. The heat neither rises
     *       nor falls while the hold is in force, because the motor law is part of the step the hold
     *       replaces; a hold is therefore not a radiator either.</li>
     *   <li><strong>It writes no displacement</strong> — not a small one, and not a correcting one. There
     *       is no position, no heading and no climb's rise to write, so the asynchronous teleport cannot
     *       be reached by a held step at all.</li>
     *   <li><strong>It launches nothing.</strong> A launch is the vehicle's own speed redirected off the
     *       grade it remembers climbing, and a held step has a speed of exactly zero and forgets the
     *       grade. A vehicle held at the lip of a ramp sits at the lip.</li>
     *   <li><strong>Its lean settles to level and its nose keeps lying along the ground.</strong> Not
     *       frozen where the hold found it: a vehicle that is not turning has a roll target of level, and
     *       a sled standing on the grid still leaning into a corner it is no longer taking reads as a bug
     *       in the model. The pitch is the hillside's, and the hillside has not moved.</li>
     * </ul>
     *
     * <h2>What it is not: the root entity is not frozen</h2>
     * Gravity, buoyancy and collision are the server's own and stay the server's own; this layer's
     * promise is only that <em>it</em> writes nothing. A vehicle held in mid-air therefore falls, straight
     * down, and arrives still held — the honest behaviour for a weight that was never this plugin's to
     * carry, and {@link #isAirborne()} keeps reporting the flight while it happens. On the ground, where
     * a start line is, the server's own gravity nets to nothing and the vehicle is still.
     *
     * <h2>What releases it</h2>
     * {@code holdStill(false)}, {@link #despawn()} and {@link #relocate(Location, boolean)} — a
     * relocation is a vehicle being <em>sent somewhere</em>, and a hold is a statement about where it is
     * standing, so carrying one across a relocation would pin the vehicle at a destination the hold never
     * described. Hold after sending, not before.
     *
     * <p>It is deliberately <strong>not</strong> released by the driver's seat emptying, which is exactly
     * where {@link #stokeMotor(float)}'s demand is cleared, and the difference is the point: a stoke
     * demand is a lever somebody is holding, so it dies with the hand on it, while a grid hold predates
     * boarding and outlives a rider standing up. A vehicle set free by somebody leaving their seat would
     * set off down the hill with nobody aboard.
     *
     * <h2>One volatile write, from any thread</h2>
     * The control step reads it exactly once, beside the one configuration read that decides the rest of
     * the step, so a writer cannot land between two readers and leave half a step held. A hold asked for
     * now is therefore honoured by the <em>next</em> step: one step of lag, which on a countdown is
     * invisible.
     *
     * <p>Neither this nor {@link #isHeldStill()} is a {@code default}, and that is
     * {@link #relocate(Location, boolean)}'s reason rather than a style: there is one implementation, and
     * a default answering {@code false} would make a missing override silent — a countdown that believed
     * it was holding a grid full of sleds that had already left it. The inert shape
     * {@link #setRotation(float, float)} has is for an operation a kind genuinely cannot express; every
     * kind of vehicle can be told to stand still.
     *
     * <p>There is no configuration key for any of this. A hold is a consumer's instruction, not an
     * operator's calibration — the argument the per-bone hold on {@link Model} already makes — and a
     * countdown's length belongs to whoever is counting.
     *
     * @param held whether to hold this vehicle still. Idempotent in both directions
     * @return whether this vehicle will honour the instruction. {@code false} — for either value of
     *         {@code held} — for a vehicle that is no longer {@link #isAlive()}, which honours nothing:
     *         it decides nothing, so there is nothing left for a hold to stop, and a countdown is
     *         entitled to be told that what it was holding has gone rather than finding out when the
     *         grid is empty
     */
    boolean holdStill(boolean held);

    /**
     * Whether this vehicle is being held still.
     *
     * <p>What {@link #holdStill(boolean)} last set, and {@code false} for a vehicle that has been
     * despawned — the teardown releases the hold, so a handle that outlives its vehicle does not report
     * one being enforced by a loop that has stopped. A hold asked for since the last step reads
     * {@code true} here before that step has honoured it, which is the right answer for a question about
     * the instruction rather than about the step.
     *
     * <p>Safe from any thread: one read of one boolean.
     *
     * @return whether this vehicle is held
     */
    boolean isHeldStill();

    /**
     * Sends this vehicle to an absolute destination, optionally stopping it.
     *
     * <h2>Why this is on the api at all</h2>
     * A consumer that owns the root entity can teleport it, and that works — the control loop reads the
     * position fresh every step and its plan is a relative displacement, so the vehicle carries on from
     * wherever it now is. What a consumer cannot reach is the rest of what a relocation is in this layer:
     * the gate that stops the loop deciding while the platform is mid-teleport, the forgotten climb, the
     * sample left describing the destination so the seat follow puts riders where the vehicle is going,
     * and the state. So a plain {@code Entity#teleportAsync} on the root leaves the vehicle doing its old
     * speed on its old heading at its new position, which reads as a vehicle that was shoved rather than
     * one that was sent back.
     *
     * <h2>{@code halt}</h2>
     * {@code true} replaces the state with {@link VehicleState#atRest()} carrying the destination's yaw,
     * so the vehicle arrives stopped and pointing where it was sent. The motor's heat and boost timer are
     * kept, because {@code atRest()} keeps them and a penalty is not a reason to empty a furnace.
     * {@code false} keeps speed and heading, which is the "shove" semantics a consumer may want.
     *
     * <p>Either way a relocation <strong>releases a hold</strong>: see
     * {@link #holdStill(boolean)} for why a statement about where a vehicle is standing cannot survive
     * the vehicle being sent somewhere else.
     *
     * <h2>What the answer means, and why it is not one thing</h2>
     * Called from the thread that owns the root entity — which is where a
     * {@link VehicleController#onStep} hook and anything scheduled beside it already runs — the work
     * happens inline and {@code true} means the relocation was started. Called from anywhere else the
     * work is deferred to that thread and {@code true} means it was accepted: the conditions are
     * re-checked there, so a vehicle that dies in the meantime relocates nothing and reports nothing. A
     * caller that needs the stronger answer already has the stronger position to ask from.
     *
     * <p>Answers {@code false} for a despawned vehicle, for a relocation already in flight, for a
     * non-finite coordinate or heading, for a destination whose world is {@code null}, and for a
     * destination in a world other than the root's — this layer's relocation is same-world by
     * construction, so a cross-world destination is refused rather than silently applied to the
     * coordinates of the world the vehicle is already in.
     *
     * @param destination where to send it, and which way to leave it pointing. The pitch is ignored: a
     *                    vehicle's pitch is what the terrain response decided and not a thing a caller
     *                    sets; see {@link #setRotation(float, float)}
     * @param halt        whether to arrive stopped
     * @return whether the relocation was started, or accepted; see above
     */
    boolean relocate(@NotNull Location destination, boolean halt);

    /**
     * Every seat this vehicle's rig declares, indexed, with the driver's first.
     *
     * <p>Fixed for the vehicle's life and safe from any thread: it is derived from the rig, which does
     * not change. Which of these seats anybody can actually sit on is {@link #getSeating()}'s question,
     * because that depends on the live model.
     *
     * @return the plan
     */
    @NotNull SeatPlan getSeatPlan();

    /**
     * Who is in which seat, right now.
     *
     * <p>A snapshot, published whole by the thread that seats people, and safe to read from any thread.
     * Reading it twice can straddle two steps, so a caller asking more than one question should take one
     * occupancy and use it — the same rule {@link #getState()} has.
     *
     * @return the current occupancy
     */
    @NotNull SeatOccupancy getSeating();

    /** Everybody aboard, in seat index order — so the driver first, when there is one. */
    default @NotNull List<Player> getRiders() {
        return getSeating().riders();
    }

    /** What this vehicle says to its riders. The consumer's, supplied at creation. */
    @NotNull VehicleMessages getMessages();

    /** What each seat's inputs do beyond steering. The consumer's, supplied at creation. */
    @NotNull VehicleControls getControls();

    /**
     * Seats {@code rider} in the lowest free seat.
     *
     * <p>The boolean form of {@link #board(Player)}, kept because it is the question most callers have.
     * Everything the richer form says about the boarding rule, the notifications and the driver's seat
     * applies unchanged.
     *
     * <p>Must run on the thread that owns the root entity; see the class documentation.
     *
     * @param rider who to seat
     * @return {@code true} if the rider is now aboard
     * @throws IllegalStateException if called from a thread that does not own the root entity, or if
     *                               seating them in the driver's seat would hand the vehicle's movement
     *                               to their client
     */
    boolean mount(@NotNull Player rider);

    /**
     * Seats {@code rider} in the lowest free seat, and says what happened.
     *
     * <h2>The boarding rule</h2>
     * The <strong>lowest free index</strong>, where free means usable and empty. Since the driver's seat
     * is {@link SeatPlan#DRIVER_INDEX}, the first player to board drives, the second takes index 1 — the
     * second seat — and so on until every usable seat is taken.
     *
     * <p>Full is a normal outcome: the rider is told, through this vehicle's own
     * {@link VehicleNotice#VEHICLE_FULL} message, and {@link BoardingOutcome#VEHICLE_FULL} comes back.
     * It is neither a silent {@code false} nor an exception.
     *
     * <h2>What happens when the driver leaves and passengers stay</h2>
     * <strong>Nothing is promoted.</strong> The driver's seat empties, the vehicle coasts to a stop and
     * carries its passengers undriven, and the next player to board takes the driver's seat — because
     * boarding fills the lowest free index and that is now the lowest free index.
     *
     * <p>Three reasons, and the first is about the player rather than the code. Promotion would put
     * somebody in control of a moving vehicle without their asking, and the one thing it cannot do is
     * ask them. It would also have to move them between seats mid-step, which means releasing one
     * carrier and spawning another and re-asking the authority question about the new seat — a question
     * whose answer can be "no", at which point a passenger who was riding happily has been thrown off.
     * And it would break what a seat index is for: a consumer who wired seat 2 to aim a weapon would
     * find that rider steering instead, with no event to react to.
     *
     * <p>A consumer that <em>wants</em> promotion has it in one call and in the open:
     * {@code vehicle.board(passenger, SeatPlan.DRIVER_INDEX)} after
     * {@link #dismount(Player)}. Deliberately two steps, because each of them is a thing the plugin
     * should mean.
     *
     * <p>Must run on the thread that owns the root entity.
     *
     * @param rider who to seat
     * @return what happened, and which seat when it worked
     * @throws IllegalStateException if called from a thread that does not own the root entity, or if
     *                               seating them in the driver's seat would hand the vehicle's movement
     *                               to their client — the authority refusal, which is a bug in the
     *                               caller's choice of entity type rather than a condition of the world
     */
    @NotNull BoardingResult board(@NotNull Player rider);

    /**
     * Seats {@code rider} in one particular seat.
     *
     * <p>For a menu, a command or a consumer that knows which seat it means. Unlike
     * {@link #board(Player)} this never falls back to another seat: an occupied one answers
     * {@link BoardingOutcome#SEAT_TAKEN} and an index no seat has answers
     * {@link BoardingOutcome#NO_SUCH_SEAT}, both with the configured message.
     *
     * <p>Must run on the thread that owns the root entity.
     *
     * @param rider     who to seat
     * @param seatIndex the seat's index, as {@link #getSeatPlan()} numbers them
     * @return what happened
     * @throws IllegalStateException if called from a thread that does not own the root entity, or if the
     *                               seat is the driver's and their client would be the authority
     */
    @NotNull BoardingResult board(@NotNull Player rider, int seatIndex);

    /**
     * Puts every rider back on the ground.
     *
     * <p>Must run on the thread that owns the root entity. Note that a rider can also leave without this
     * being called at all: holding sneak dismounts through the server's own path, and the control loop
     * notices on its next step and sends {@link VehicleNotice#DISMOUNTED} then.
     *
     * @return whether there was anybody to remove
     * @throws IllegalStateException if called from a thread that does not own the root entity
     */
    boolean dismount();

    /**
     * Puts one rider back on the ground, leaving everybody else aboard.
     *
     * <p>Must run on the thread that owns the root entity.
     *
     * @param rider who to put down
     * @return whether they were in one of this vehicle's seats
     * @throws IllegalStateException if called from a thread that does not own the root entity
     */
    boolean dismount(@NotNull Player rider);

    /**
     * {@inheritDoc}
     *
     * <p>On a vehicle, "spawned" is "being controlled and rendered". {@link #isAlive()} is the name the
     * vehicle layer's own documentation uses for it and answers the same question.
     */
    @Override
    boolean isSpawned();

    /**
     * Stops the control loop, puts any rider down and releases the visual.
     *
     * <p>Idempotent and safe from any thread. Does <strong>not</strong> remove the root entity: the
     * caller supplied it, so the caller owns its lifetime — a vehicle despawned at shutdown should leave
     * behind an entity that can be picked up again on the next start.
     */
    @Override
    void despawn();
}
