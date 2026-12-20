package pandastic.studio.models.internal.config;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.ai.AiActivity;
import pandastic.studio.models.api.ai.AiBounds;
import pandastic.studio.models.api.animation.PoseAnimationBounds;
import pandastic.studio.models.api.boss.BossBounds;
import pandastic.studio.models.api.input.InputTuning;
import pandastic.studio.models.api.locomotion.BindingBounds;
import pandastic.studio.models.api.locomotion.GaitTuning;
import pandastic.studio.models.api.math.IkTolerance;
import pandastic.studio.models.api.physics.DriverBounds;
import pandastic.studio.models.api.physics.PhysicsTuning;
import pandastic.studio.models.api.render.CadenceBounds;
import pandastic.studio.models.api.render.EmissionCadence;
import pandastic.studio.models.api.rig.ProfileBounds;
import pandastic.studio.models.api.rig.ProfileDefaults;
import pandastic.studio.models.api.rig.RigBounds;
import pandastic.studio.models.api.rig.SeatBounds;
import pandastic.studio.models.api.vehicle.FlightBounds;
import pandastic.studio.models.api.vehicle.MotorBounds;
import pandastic.studio.models.api.vehicle.TerrainBounds;
import pandastic.studio.models.api.vehicle.TerrainResponse;
import pandastic.studio.models.api.vehicle.VehicleBounds;
import pandastic.studio.models.internal.menu.ModelAppearance;
import pandastic.studio.models.api.rig.AnimationOwnership;
import pandastic.studio.models.internal.rig.RigDiagnostic;
import pandastic.studio.models.internal.sim.ClipSelector;
import pandastic.studio.models.internal.sim.ClipSettings;
import pandastic.studio.models.internal.sim.ClipSettingsSource;

// The menu value type's nested records, imported by their own simple names. The outer type cannot be
// imported: pandastic.studio.models.internal.menu.MenuSettings and the MenuSettings declaration in this
// package share a simple name, which is the deliberate shadow this project uses for every file whose
// consumer-side value has no api counterpart. Only the outer name is therefore written in full, once,
// in menuSettings(...) below.
import pandastic.studio.models.internal.menu.MenuSettings.Animation;
import pandastic.studio.models.internal.command.StatusSettings;
import pandastic.studio.models.internal.menu.MenuSettings.Appearance;
import pandastic.studio.models.internal.menu.MenuSettings.Layout;
import pandastic.studio.models.internal.menu.MenuSettings.Picker;
import pandastic.studio.models.internal.menu.MenuSettings.Session;

// The view, binding, command and input value types are in exactly the same position and cannot be imported
// either: pandastic.studio.models.internal.view.ViewSettings, pandastic.studio.models.internal.binding
// .BindingSettings, pandastic.studio.models.internal.command.CommandSettings and
// pandastic.studio.models.internal.input.InputSettings share their simple names with the declarations
// of view.yml, binding.yml, command.yml and input.yml in this package, so each is written in full once,
// in viewSettings(...), bindingSettings(...), commandSettings(...) and inputSettings(...) below.
//
// StatusSettings, which the command settings carry and which holds what the two status reports say, is
// NOT in that position: nothing in this package shares that simple name, so it is imported normally.
//
// pandastic.studio.models.internal.vehicle.VehicleSettings is the same case once more, and the sharpest
// of them: it shadows the declaration of vehicle.yml in this package, which this class takes as a
// parameter. Only its nested TerrainDefaults is constructed here, and the outer name is therefore
// written in full in terrainDefaults(...) below rather than imported.

import java.util.List;
import java.util.Locale;
import java.util.StringJoiner;
import java.util.regex.Pattern;

/**
 * Turns the loaded configurations into one validated {@link ConfigSnapshot}, or into the list of
 * reasons it refused to.
 *
 * <h2>Validate first, construct second</h2>
 * Every value is checked before a single api value object is built. That ordering is the whole point:
 * the api types validate their own components and throw {@code IllegalArgumentException} when a
 * component is out of range, and an exception from a record constructor can name the component but not
 * the <em>file and key</em> the component came from. Checking first means an operator who typed
 * {@code minMass: -1} is told which file and which key, instead of being shown a stack trace from a
 * constructor they have never heard of.
 *
 * <h2>The checks that span two files</h2>
 * Two invariants in this project are statements about two files at once, and both are enforced here
 * because nowhere else can see both sides:
 * <ul>
 *   <li>the renderer's dirty threshold must sit at or above the solver's rest threshold, or a model the
 *       physics calls settled is a model the renderer keeps re-emitting, forever;</li>
 *   <li>the simulation loop must run at least as often as emission, since emission happens on a whole
 *       number of simulation steps.</li>
 * </ul>
 * There is a third, inside {@code physics.yml} alone: the integrator's stability bound is a statement
 * about the stiffness coefficient, the lightest legal mass and the substep rate together, so no one of
 * those three can be validated on its own.
 *
 * <h2>Pure</h2>
 * No disk, no clock, no logger, no plugin. Hand it one configuration per file and it returns an answer, which
 * is what makes the whole validation layer testable without a server.
 */
public final class ConfigMapper {

    /**
     * Ceiling applied to the coefficients whose only real constraint is "finite and not absurd".
     *
     * <p>A shared ceiling rather than a per-key one, because a per-key ceiling would be a number
     * invented to look authoritative. What these bounds are actually for is catching a misplaced
     * decimal point and an accidental {@code 1e30}, both of which this catches equally well.
     */
    private static final float COEFFICIENT_CEILING = 100_000F;

    /** Ceiling on the angular amplitudes, in radians. Half a turn is already past anatomy. */
    private static final float MAX_AMPLITUDE_RADIANS = (float) Math.PI;

    /**
     * The largest single hit a player can plausibly land, in the platform's own damage units.
     *
     * <p>An input-sanity figure (category 4) and nothing reads it to decide what a hit costs. A netherite
     * axe with Sharpness V, critical, is about twenty points; this is the figure cross-file check A
     * multiplies by the two conversion ceilings to catch "one hit kills any boss this file admits". It is
     * written down here rather than configured for exactly the reason the four permitted literal categories
     * exist: a key for it would let an operator configure away the check, and the only two outcomes of
     * changing it are "the check is looser" and "the check is tighter than any real weapon".
     */
    private static final double PLAUSIBLE_PLAYER_HIT = 20.0D;

    /**
     * Ceiling on a boss's pool, in this plugin's own health units.
     *
     * <p>An input-sanity ceiling on a key that is itself a ceiling, which is the shape every other
     * {@code max…} in this class has. A pool is a {@code double}; past about {@code 1e15} a hit of one point
     * stops moving it at all, so a figure above that would describe a boss nothing can damage. This is three
     * orders of magnitude below that, which is where a misplaced decimal point still gets caught.
     */
    private static final double MAX_BOSS_POOL = 1.0E15D;

    /**
     * Ceiling on an arena's reach, in blocks.
     *
     * <p>Twice the largest simulation distance a server realistically runs. The key itself is a correctness
     * bound rather than a cost one — an arena wider than the view distance counts players who cannot see the
     * fight — so what this catches is a figure typed in centimetres.
     */
    private static final double MAX_ARENA_RADIUS_BLOCKS = 1_024.0D;

    /** Ceiling on the blend and clamp durations, in seconds. */
    private static final float MAX_DURATION_SECONDS = 10F;

    /**
     * Ceiling on an animation blend ramp, in ticks.
     *
     * <p>An input-sanity ceiling. Two hundred ticks is ten seconds, which is longer than any animation this
     * format is for — and a ramp longer than the animation's own duration is already reported as a warning
     * naming both numbers, so what is left for this to catch is a figure typed in milliseconds.
     */
    private static final int MAX_BLEND_TICKS = 200;

    /**
     * Ceiling on how many bones one animation file may name, and on how many keyframes one of its channels
     * may carry.
     *
     * <p>An input-sanity ceiling on two keys that are themselves input-sanity ceilings, which is the shape
     * {@code MAX_BOSS_POOL} has. The rig bone ceiling is bounded at 65 536 for the same reason and this is
     * two orders below it, because an animation is hand-authored where a rig may be generated from a model.
     */
    private static final int MAX_ANIMATION_ELEMENTS = 4_096;

    /**
     * Ceiling on how many animations may be live on one model at once.
     *
     * <p>The one animation key that bounds per-step work, so this is the one whose ceiling is about cost:
     * the stage walks every live animation's every track every step, and at 256 times the track ceiling one
     * model would be sixteen thousand track evaluations per step. Nothing reads it to decide how a bone
     * moves.
     */
    private static final int MAX_CONCURRENT_ANIMATIONS = 256;

    /**
     * Ceiling on how often an animation may change a stepped channel, in transitions per second.
     *
     * <p>An input-sanity ceiling, and the derivation is the client's own tick: a renderer state change is
     * consumed once per client tick like everything else, so twenty a second is the most that can produce
     * twenty distinct visible changes and a figure above it buys dispatches nobody sees. Deliberately
     * <em>not</em> checked against {@code render.yml}'s {@code emissionHz} — see the key's own comment for
     * why that relation is a derivation rather than an invariant.
     */
    private static final int MAX_BONE_STATE_TRANSITIONS_PER_SECOND = EmissionCadence.CLIENT_TICK_HZ;

    /**
     * Ceiling on an input gesture window, in milliseconds.
     *
     * <p>An input-sanity ceiling. Ten seconds is already an order of magnitude past any gesture a
     * player performs deliberately, so what this catches is a figure typed in nanoseconds or a decimal
     * point in the wrong place. Nothing reads it to decide how a gesture is judged.
     */
    private static final int MAX_INPUT_WINDOW_MILLIS = 10_000;

    /**
     * Ceiling on how many input bindings the controller may be configured to hold.
     *
     * <p>An input-sanity ceiling, and a generous one: every live binding is evaluated against every
     * publication for every player it is scoped to, so a server that genuinely wants ten thousand of
     * them has a design problem this number is not going to fix. What it catches is a key set to a
     * figure that was meant to be a different key.
     */
    private static final int MAX_INPUT_BINDINGS = 10_000;

    /**
     * Ceiling on an interpolation window, in client ticks.
     *
     * <p>The server re-sends an entity's position unprompted every 60 ticks and that restarts the
     * client's countdown, so a window of 60 or more can never complete. Like the client tick rate this
     * is a protocol fact rather than a preference, which is why it bounds a key instead of being one.
     */
    private static final int MAX_WINDOW_TICKS = 59;

    /**
     * Shortest default reach vector accepted, in model-space units.
     *
     * <p>An input-sanity floor rather than a tuning value: only the vector's direction is used, since
     * {@link pandastic.studio.models.api.rig.PhysicsProfile} normalises it, so its magnitude is
     * meaningless right up to the point where it is too small to divide by. This sits an order of
     * magnitude above the length that api refuses, so a vector that passes here is always one it can
     * normalise — and an operator who zeroed all three components gets a sentence instead of an
     * exception from a record constructor.
     */
    private static final float MIN_REACH_LENGTH = 1.0E-3F;

    /**
     * Ceiling on an air speed, in blocks per tick.
     *
     * <p>An input-sanity ceiling. A hundred blocks a tick is two thousand blocks a second, so anything
     * this catches is a decimal point rather than a preference — the same ceiling the gait's own speeds
     * are held to.
     */
    private static final float MAX_WIND_SPEED_BLOCKS_PER_TICK = 100F;

    /**
     * Ceiling on an oscillation rate in the ambient field, in hertz.
     *
     * <p>An input-sanity ceiling, and the same one {@code breathRateHz} carries: a field cycling faster
     * than the client tick rate cannot reach a viewer as anything but noise, whatever the server
     * computes.
     */
    private static final float MAX_FIELD_RATE_HZ = 20F;

    /**
     * Ceiling on the gust's harmonic ratio.
     *
     * <p>An input-sanity ceiling. Multiplied by the gust rate this is the fastest thing in the field,
     * and past this the second oscillation is faster than anything that can be put on the wire — so what
     * it catches is a typo rather than a choice.
     */
    private static final float MAX_HARMONIC_RATIO = 32F;

    /**
     * Ceiling on a bearing, in degrees.
     *
     * <p>An input-sanity ceiling: any finite angle is mathematically fine, and a full turn either way
     * is as far as a bearing anybody meant can be from zero.
     */
    private static final float MAX_BEARING_DEGREES = 360F;

    /**
     * Ceiling on the wind's direction sway, in degrees.
     *
     * <p>An input-sanity ceiling. Half a turn either side already lets the wind reverse, which is past
     * wandering.
     */
    private static final float MAX_SWAY_DEGREES = 180F;

    /**
     * Ceiling on a sensor period, in ticks.
     *
     * <p>An input-sanity figure: a sensor that runs once every six thousand ticks — five minutes — has
     * stopped being a sensor, and the memory it writes will have expired long before it runs again.
     * Nothing reads this to decide how a creature behaves.
     */
    private static final int MAX_SENSOR_PERIOD_TICKS = 6_000;

    /**
     * Ceiling on a scan radius, in blocks.
     *
     * <p>An input-sanity figure, sized by what the operation costs rather than by what is meaningful:
     * two hundred and fifty-six blocks is already past any server's view distance, so a value above it
     * is a misplaced decimal point rather than an intention.
     */
    private static final float MAX_SCAN_RADIUS_BLOCKS = 256F;

    /**
     * Ceiling on a memory expiry, in ticks.
     *
     * <p>An input-sanity figure. Twenty-four million ticks is about two weeks of game time, by which
     * point the distinction between a long expiry and no expiry has stopped existing — and the server
     * has an explicit no-expiry form for the case where that is what was meant.
     */
    private static final int MAX_MEMORY_EXPIRY_TICKS = 24_000_000;

    /**
     * Ceiling on a vehicle speed or acceleration, in blocks per tick.
     *
     * <p>An input-sanity ceiling, and the same figure the gait's own speeds are held to: a hundred blocks
     * a tick is two thousand blocks a second, so anything this catches is a decimal point rather than a
     * preference. The ceiling that actually constrains a vehicle is the pair of cross-checks against
     * {@code maxStepBlocks} and {@code maxLocalStepBlocks}, which are far tighter.
     */
    private static final float MAX_VEHICLE_SPEED_BLOCKS_PER_TICK = 100F;

    /**
     * Ceiling on a vehicle's boost multiplier.
     *
     * <p>An input-sanity figure. Sixteen times top speed is past anything a boost key means, and the real
     * constraint on it is the cross-check against the teleport thresholds rather than this.
     */
    private static final float MAX_VEHICLE_BOOST_MULTIPLIER = 16F;

    /**
     * Ceiling on the operator's drift turn ceiling.
     *
     * <p>An input-sanity figure, and separate from the boost ceiling above because it bounds a different
     * kind of multiplier — a turn rate rather than a speed — and sharing one constant would make a future
     * edit to either silently move the other. Four is already a vehicle that rotates four times faster in
     * a drift than its own profile says it can turn, which is a pivot and not a corner; the real
     * constraint is the product check {@code VehicleProfile.requireWithin} performs against
     * {@code maxTurnRateDegreesPerTick}, and nothing reads this to decide how a vehicle drifts.
     */
    private static final float MAX_VEHICLE_DRIFT_TURN_MULTIPLIER = 4F;

    /**
     * Ceiling on the operator's heat speed ceiling.
     *
     * <p>An input-sanity figure, and its own constant rather than the boost's for the reason the drift's
     * is its own: it bounds a different multiplier, and sharing one would make a future edit to either
     * silently move the other. Four times top speed is far past anything a furnace means, and the real
     * constraint is the pair of cross-file product checks against the two teleport thresholds — which
     * bite well below this and which name the key that has to come down. Nothing reads this to decide
     * how fast a hot vehicle goes.
     */
    private static final float MAX_VEHICLE_HEAT_SPEED_MULTIPLIER = 4F;

    /**
     * Ceiling on the operator's heat torque ceiling.
     *
     * <p>An input-sanity figure, and deliberately looser than the speed one above because torque has no
     * teleport hazard at all: it only changes how fast a vehicle reaches a speed the rails already
     * bound. Sixteen times a profile's own acceleration is a vehicle that reaches top speed in under a
     * tick, which is a switch rather than a machine but costs the server nothing; the real constraint is
     * the product check {@code VehicleProfile.requireWithin} performs against
     * {@code maxAccelerationBlocksPerTickSquared}.
     */
    private static final float MAX_VEHICLE_HEAT_TORQUE_MULTIPLIER = 16F;

    /**
     * Ceiling on how often a rider HUD may be re-sent, in sends per second.
     *
     * <p>An input-sanity figure catching a misplaced decimal point, not a judgement about smoothness. The
     * client consumes an action bar once per client tick, so twenty a second is the most a send can
     * change anything at all and everything above it is bandwidth nobody sees — the same protocol fact
     * {@code EmissionCadence.CLIENT_TICK_HZ} states for the pose pipeline. The useful figure is a small
     * fraction of this and is the operator's own key.
     */
    private static final float MAX_VEHICLE_HUD_SENDS_PER_SECOND = 20F;

    /**
     * Ceiling on the rendered width of one rider HUD line, in characters.
     *
     * <p>An input-sanity figure. A chat line is bounded at 256 characters by the protocol and an action
     * bar is far narrower than that on screen, so a ceiling here only catches a file that meant to say
     * something else — the useful figure is sixty to eighty, which is where the screen edge clips it.
     */
    private static final int MAX_VEHICLE_HUD_LINE_WIDTH = 256;

    /**
     * Ceiling on how many rider HUD elements plugins may register in total.
     *
     * <p>An input-sanity figure, the role {@code input.yml}'s binding ceiling plays for a registry a
     * third plugin writes to. Each element is one call per rider per refresh, so the figure that matters
     * is small; this only catches a decimal point.
     */
    private static final int MAX_VEHICLE_HUD_ELEMENTS = 256;

    /**
     * Ceiling on a terrain angle, in degrees.
     *
     * <p>A geometric fact rather than an input-sanity figure, in the sense
     * {@link #VIEW_CONE_LIMIT_DEGREES} is one. A quarter turn lays a model on its side; past it the
     * vehicle is upside down. So an angle beyond this is not a steeper lean — it is a model whose roof
     * is where its wheels were, which no scaling of the term can turn back into a lean.
     */
    private static final float MAX_TERRAIN_ANGLE_DEGREES = 90F;

    /**
     * Ceiling on a step height, in blocks.
     *
     * <p>An input-sanity figure, sized by what the game itself steps: a player walks up a slab, a horse
     * climbs a block, and nothing climbs two. Four blocks is therefore a vehicle flying over a wall
     * rather than climbing a step — and the honest way to ask for that is {@code VehicleKind.FLYER}.
     * The figure that constrains a real server is the operator's own {@code terrain.maxStepHeightBlocks},
     * far below it.
     */
    private static final float MAX_TERRAIN_STEP_HEIGHT_BLOCKS = 4F;

    /**
     * Largest velocity component the platform will accept without complaining, in blocks per tick.
     *
     * <p>An input-sanity ceiling, and the one whose figure is <strong>quoted rather than chosen</strong>.
     * {@code CraftEntity.setVelocity} asks {@code isUnsafeVelocity(Vector)}, which tests each of the three
     * components against {@code ±4.0} (bytecode 16–63 of that method on the 26.3 server) and stores an
     * {@code Exception} into {@code CraftServer.excessiveVelEx} when any of them is outside — so a
     * configuration that permits a larger launch buys a server warning per jump and nothing else. Nothing
     * reads this to decide how a vehicle moves; it only bounds what a file may say.
     */
    private static final float MAX_SAFE_VELOCITY_BLOCKS_PER_TICK = 4F;

    /**
     * Ceiling on a vehicle's control period, in ticks.
     *
     * <p>An input-sanity figure. A vehicle whose position is decided once a second is not a vehicle a
     * rider can steer, and twenty ticks is that second.
     */
    private static final int MAX_CONTROL_PERIOD_TICKS = 20;

    /**
     * Ceiling on the distance a vehicle may move before its ground is read again, in blocks.
     *
     * <p><strong>Structure rather than an input-sanity figure</strong>, and derived rather than written:
     * it is the width of one column of the world, so a vehicle that has moved this far has left the
     * column it was in when the reading was taken, and every distance in that reading — the run to the
     * obstacle, the clearance to its face — is now wrong by a whole column. A deadband past it names a
     * reading that is not stale but is about different ground, and the sampler re-reads at this distance
     * whatever the file says — so a larger value would be a key an operator could set and watch do
     * nothing.
     *
     * <p>Note this is <em>not</em> the probe's look-ahead, which is no longer one column and is no longer
     * a constant: see {@code terrain.maxProbeColumnsAhead} and
     * {@code TerrainSampling#probeRunBlocks}. The two were the same number until 2.0.0 and the
     * coincidence is gone; what makes this one a column is that a column is where the vehicle stands.
     */
    private static final float MAX_TERRAIN_SAMPLE_DEADBAND_BLOCKS =
            pandastic.studio.models.internal.vehicle.TerrainSample.PROBE_RUN_BLOCKS;

    /**
     * Ceiling on how many columns ahead one reading of the ground may walk.
     *
     * <p>An input-sanity figure, and a generous one: the look-ahead a climb needs is the vehicle's speed
     * times the ticks it spends rising plus the ticks between two readings, and at this file's own speed
     * and duration ceilings that is under eight blocks. Past it an operator is paying for columns no
     * vehicle this server permits can reach while a climb is still in flight.
     */
    private static final int MAX_TERRAIN_PROBE_COLUMNS = 8;

    /**
     * Ceiling on a turn before a vehicle's ground is read again, in degrees.
     *
     * <p>An input-sanity figure, and the widest one that still means anything: half a turn is the
     * furthest two headings can be apart, because the difference is normalised onto the seam. A value
     * above it would describe a vehicle that has to turn further than any turn exists.
     */
    private static final float MAX_TURN_DEADBAND_DEGREES = 180F;

    /**
     * Ceiling on the gap between two readings of the ground, in ticks.
     *
     * <p>An input-sanity figure. Twenty ticks is a second, by which point a vehicle at any permitted
     * speed has crossed several columns and the reading it is holding is about ground it drove past — and
     * the sampler's own column override has fired many times over anyway.
     */
    private static final int MAX_TERRAIN_SAMPLE_INTERVAL_TICKS = 20;

    /**
     * Ceiling on how long a reading of the ground may be kept, in ticks.
     *
     * <p>An input-sanity figure, and generous because what this bounds is the answer to "the world
     * changed rather than the vehicle". Two hundred ticks is ten seconds: a parked vehicle that notices a
     * ramp built under it ten seconds late is a slow reaction, while one that never notices is a vehicle
     * sunk into the ground until somebody drives it.
     */
    private static final int MAX_TERRAIN_SAMPLE_AGE_TICKS = 200;

    /**
     * Ceiling on the gap one control step will integrate across, in ticks.
     *
     * <p>An input-sanity figure: a hundred ticks is five seconds, by which point a vehicle catching up
     * has crossed more ground than any single step should and the honest answer is to lose the distance.
     */
    private static final float MAX_STEP_TICKS = 100F;

    /**
     * Ceiling on an in-place position write, in blocks.
     *
     * <p><strong>A platform constraint rather than an input-sanity figure.</strong> A chunk is sixteen
     * blocks wide and a write is legal only inside the chunks the ticking region already owns, so a
     * displacement of a chunk width or more cannot be inside the owned set whatever the entity's position
     * within its own chunk — and on this platform that failure is silent. The margin below it is the
     * operator's to choose; the ceiling is not.
     */
    private static final float MAX_LOCAL_STEP_BLOCKS = 16F;

    /**
     * Ceiling on the seats one rig may declare.
     *
     * <p>An input-sanity figure. Sixty-four riders on one model is a bus nobody modelled, and what this
     * catches is a digit rather than a choice — the figure that constrains a real server is the
     * operator's own {@code maxSeats}, far below it.
     */
    private static final int MAX_SEATS = 64;

    /**
     * Ceiling on a rider's offset from their seat's locator, in blocks.
     *
     * <p>An input-sanity figure, and a generous one: a seat <em>is</em> its locator, so an offset is a
     * trim and sixteen blocks of trim is a rider sitting next to the model rather than on it. The
     * operator's own {@code maxSeatOffsetBlocks} is what expresses that judgement; this only catches a
     * misplaced decimal point.
     */
    private static final float MAX_SEAT_OFFSET_BLOCKS = 16F;

    /**
     * Ceiling on the vertical trim applied to a seat carrier, in blocks.
     *
     * <p>An input-sanity figure, symmetric because a trim's sign is a direction. It compensates for the
     * carrier entity type's own passenger height, and no entity in the game sits its rider four blocks
     * from its feet — so what this catches is a seat offset written into the server's key by mistake.
     */
    private static final float MAX_SEAT_CARRIER_OFFSET_BLOCKS = 4F;

    /**
     * Ceiling on the gap between two columns of the seat chart, in spaces.
     *
     * <p>An input-sanity figure. Sixteen spaces already pushes a column past the width of most consoles,
     * and nothing reads this to decide anything about a seat.
     */
    private static final int MAX_SEAT_CHART_COLUMN_GAP = 16;

    /**
     * Ceiling on the gap between two columns of a status report, in spaces.
     *
     * <p>An input-sanity figure, and the same one the seat chart uses rather than a shared constant: the
     * two reports are drawn by different layers against different files, and one number serving both
     * would make an edit to either file's ceiling a question about the other. Sixteen spaces already
     * pushes a column past the width of most consoles, and nothing reads this to decide anything.
     */
    private static final int MAX_STATUS_COLUMN_GAP = 16;

    /**
     * Ceiling on a menu session's idle timeout, in seconds.
     *
     * <p>An input-sanity figure. An hour of idleness is already longer than any session anybody meant,
     * and the key exists because nothing reports that a dialog was closed — a timeout past this is
     * indistinguishable from never forgetting, which is the state the key exists to avoid.
     */
    private static final float MAX_MENU_TIMEOUT_SECONDS = 3_600F;

    /**
     * Ceiling on how many menu sessions may be held.
     *
     * <p>An input-sanity figure, sized against the largest player count anybody runs: a session is a
     * page number and a selected id, so the ceiling bounds a handful of kilobytes rather than anything
     * that could matter.
     */
    private static final int MAX_MENU_SESSIONS = 100_000;

    /**
     * Ceiling on a menu page size.
     *
     * <p>An input-sanity figure, and the only menu bound chosen by how the controls behave rather than by
     * what the protocol allows: the picker's chooser is cycled rather than scrolled, so a page of a
     * hundred entries is ninety-nine clicks to reach the last one.
     */
    private static final int MAX_MENU_PAGE_SIZE = 64;

    /**
     * Ceiling on a thumbnail's width or height.
     *
     * <p>An input-sanity figure. A thumbnail wider than this is bigger than the dialog it sits in, so
     * what it catches is a number that was meant to be the body width.
     */
    private static final int MAX_THUMBNAIL_EXTENT = 256;

    /**
     * Ceiling on a dialog element's width.
     *
     * <p>A protocol bound rather than an input-sanity figure, which is why it is taken from the menu
     * layer's own constant instead of being written again here: the client clamps a wider element, so
     * anything above it is a number that is discarded rather than a wider element. Written in full
     * because the menu value type and the {@link MenuSettings} declaration in this package share a simple
     * name on purpose.
     */
    private static final int MAX_DIALOG_ELEMENT_WIDTH =
            pandastic.studio.models.internal.menu.MenuSettings.MAX_ELEMENT_WIDTH;

    /**
     * Ceiling on every distance in {@code view.yml}, in blocks.
     *
     * <p>A platform bound rather than an input-sanity figure. The largest view distance a server may run
     * is 32 chunks, which is 512 blocks, so past this nothing reaches anybody however generous the culler
     * is — a range beyond it is not a wider range, it is a range that no longer binds anything.
     *
     * <p>Shared across every distance key in that file for the reason {@link #COEFFICIENT_CEILING} gives:
     * the individual keys have no ceiling of their own that is not invented, and the relationships that do
     * constrain them are checked against each other rather than against a figure.
     */
    private static final double MAX_VIEW_DISTANCE_BLOCKS = 512D;

    /**
     * Ceiling on the assumed viewer speed, in blocks per tick.
     *
     * <p>An input-sanity ceiling, and the same figure the gait's and the vehicle's speeds are held to: a
     * hundred blocks a tick is two thousand blocks a second, so what it catches is a decimal point.
     * Deliberately loose, because this is the one speed in the project where over-stating the value is the
     * safe direction — it is what a hysteresis margin is proven against rather than something anything is
     * clamped to.
     */
    private static final double MAX_VIEWER_SPEED_BLOCKS_PER_TICK = 100D;

    /**
     * Half-angle at which the view bowtie degenerates, in degrees.
     *
     * <p>A geometric fact rather than a chosen bound. The angular test admits a model near the look axis
     * in <em>either</em> direction, so at 90 degrees the two halves meet across the perpendicular plane
     * and every direction is inside: an operator who sets a half-angle there has not widened the test,
     * they have deleted it. Exclusive at the other end too, where a cone of zero width admits nothing at
     * all.
     */
    private static final double VIEW_CONE_LIMIT_DEGREES = 90D;

    /**
     * Ceiling on a position sampling period, in ticks.
     *
     * <p>An input-sanity figure: twenty ticks is a second, and a decision taken from a sample a second
     * old is not a decision about where anybody is. Shared by the viewer sampler in {@code view.yml} and
     * the anchor sampler in {@code binding.yml} because it is the same quantity measured on two subjects,
     * and it is the same second {@link #MAX_CONTROL_PERIOD_TICKS} is for the same reason.
     */
    private static final int MAX_SAMPLE_PERIOD_TICKS = 20;

    /**
     * Ceiling on how many models one viewer may be handed in a single pass.
     *
     * <p>An input-sanity figure sized by what the key is for rather than by what the protocol allows.
     * Showing a model re-sends every bone at full state, so a pass serving hundreds of them is precisely
     * the burst the budget exists to break up — past this the key has stopped being a budget.
     */
    private static final int MAX_SPAWN_BUDGET_PER_VIEWER = 256;

    /**
     * The charset a resource location — and therefore a material name — is allowed to use.
     *
     * <p>A structural fact about the identifier rather than a bound on anything: the namespace and the
     * path are both restricted to these characters by the game itself, so a name outside them cannot
     * resolve whatever is installed. It is a shape test and nothing more; see {@link #checkMaterial}.
     */
    private static final Pattern MATERIAL_NAME =
            Pattern.compile("[a-z0-9_.-]+(:[a-z0-9_./-]+)?");

    private ConfigMapper() {
    }

    /**
     * Validates the loaded configurations and builds the snapshot they describe, taking the declared
     * defaults for {@code ai.yml}.
     *
     * <p>Kept as an overload rather than folded into the longer form so that a caller which has nothing
     * to say about the AI layer — every test of the other files, and the declared-defaults path — is not
     * made to construct a configuration it does not care about. The delegation uses a fresh generated
     * instance, which starts at its own declared defaults, so the two forms agree about everything
     * except what the caller supplied.
     *
     * @param physics     the loaded {@code physics.yml}
     * @param gait        the loaded {@code gait.yml}
     * @param render      the loaded {@code render.yml}
     * @param simulation  the loaded {@code simulation.yml}
     * @param diagnostics the loaded {@code diagnostics.yml}
     * @return the snapshot, or the diagnostics explaining why there is none
     */
    @Contract(value = "_, _, _, _, _ -> new", pure = true)
    public static @NotNull Result map(
            @NotNull PhysicsSettings physics,
            @NotNull GaitSettings gait,
            @NotNull RenderSettings render,
            @NotNull SimulationSettings simulation,
            @NotNull DiagnosticsSettings diagnostics
    ) {
        return map(physics, gait, render, simulation, diagnostics, new AiConfig());
    }

    /**
     * Validates the loaded configurations and builds the snapshot they describe, taking the declared
     * defaults for {@code vehicle.yml}.
     *
     * <p>Kept as an overload for the same reason the five-argument form is: a caller which has nothing to
     * say about vehicles should not have to construct a configuration it does not care about. Note the
     * asymmetry with the five-argument form, which also defaults the AI file — both exist because each
     * was added by a phase that did not want to rewrite every existing call site, and collapsing them now
     * would do exactly that.
     *
     * @param physics     the loaded {@code physics.yml}
     * @param gait        the loaded {@code gait.yml}
     * @param render      the loaded {@code render.yml}
     * @param simulation  the loaded {@code simulation.yml}
     * @param diagnostics the loaded {@code diagnostics.yml}
     * @param ai          the loaded {@code ai.yml}
     * @return the snapshot, or the diagnostics explaining why there is none
     */
    @Contract(value = "_, _, _, _, _, _ -> new", pure = true)
    public static @NotNull Result map(
            @NotNull PhysicsSettings physics,
            @NotNull GaitSettings gait,
            @NotNull RenderSettings render,
            @NotNull SimulationSettings simulation,
            @NotNull DiagnosticsSettings diagnostics,
            @NotNull AiSettings ai
    ) {
        return map(physics, gait, render, simulation, diagnostics, ai, new VehicleConfig());
    }

    /**
     * Validates the loaded configurations and builds the snapshot they describe, taking the declared
     * defaults for {@code menu.yml}.
     *
     * <p>Kept as an overload for the same reason the shorter forms are, and with the same asymmetry: each
     * exists because a phase added a file and did not want to rewrite every existing call site. Note that
     * defaulting this file is cheap in a way defaulting the others is not — the declared menu defaults are
     * a complete, working set of labels, so a test that ignores them is not testing against a half-built
     * screen.
     *
     * @param physics     the loaded {@code physics.yml}
     * @param gait        the loaded {@code gait.yml}
     * @param render      the loaded {@code render.yml}
     * @param simulation  the loaded {@code simulation.yml}
     * @param diagnostics the loaded {@code diagnostics.yml}
     * @param ai          the loaded {@code ai.yml}
     * @param vehicle     the loaded {@code vehicle.yml}
     * @return the snapshot, or the diagnostics explaining why there is none
     */
    @Contract(value = "_, _, _, _, _, _, _ -> new", pure = true)
    public static @NotNull Result map(
            @NotNull PhysicsSettings physics,
            @NotNull GaitSettings gait,
            @NotNull RenderSettings render,
            @NotNull SimulationSettings simulation,
            @NotNull DiagnosticsSettings diagnostics,
            @NotNull AiSettings ai,
            @NotNull VehicleSettings vehicle
    ) {
        return map(physics, gait, render, simulation, diagnostics, ai, vehicle, new MenuConfig());
    }

    /**
     * Validates the loaded configurations and builds the snapshot they describe, taking the declared
     * defaults for {@code view.yml} and {@code binding.yml}.
     *
     * <p>Kept as an overload for the same reason the shorter forms are, and with the same asymmetry: each
     * exists because a phase added a file and did not want to rewrite every existing call site. This one
     * defaults two files rather than one because the two arrived together — the culler and the anchor
     * sampler are the region-thread half of the same pipeline.
     *
     * @param physics     the loaded {@code physics.yml}
     * @param gait        the loaded {@code gait.yml}
     * @param render      the loaded {@code render.yml}
     * @param simulation  the loaded {@code simulation.yml}
     * @param diagnostics the loaded {@code diagnostics.yml}
     * @param ai          the loaded {@code ai.yml}
     * @param vehicle     the loaded {@code vehicle.yml}
     * @param menu        the loaded {@code menu.yml}
     * @return the snapshot, or the diagnostics explaining why there is none
     */
    @Contract(value = "_, _, _, _, _, _, _, _ -> new", pure = true)
    public static @NotNull Result map(
            @NotNull PhysicsSettings physics,
            @NotNull GaitSettings gait,
            @NotNull RenderSettings render,
            @NotNull SimulationSettings simulation,
            @NotNull DiagnosticsSettings diagnostics,
            @NotNull AiSettings ai,
            @NotNull VehicleSettings vehicle,
            @NotNull MenuSettings menu
    ) {
        return map(physics, gait, render, simulation, diagnostics, ai, vehicle, menu,
                new ViewConfig(), new BindingConfig());
    }

    /**
     * Validates the loaded configurations and builds the snapshot they describe, taking the declared
     * defaults for {@code command.yml}.
     *
     * <p>Kept as an overload for the same reason the shorter forms are: a caller which has nothing to
     * say about the reload command's wording should not have to construct a configuration for it. Like
     * the menu defaults, these are a complete working set of lines, so a test that ignores them is not
     * testing against a half-built reply.
     *
     * @param physics     the loaded {@code physics.yml}
     * @param gait        the loaded {@code gait.yml}
     * @param render      the loaded {@code render.yml}
     * @param simulation  the loaded {@code simulation.yml}
     * @param diagnostics the loaded {@code diagnostics.yml}
     * @param ai          the loaded {@code ai.yml}
     * @param vehicle     the loaded {@code vehicle.yml}
     * @param menu        the loaded {@code menu.yml}
     * @param view        the loaded {@code view.yml}
     * @param binding     the loaded {@code binding.yml}
     * @return the snapshot, or the diagnostics explaining why there is none
     */
    @Contract(value = "_, _, _, _, _, _, _, _, _, _ -> new", pure = true)
    public static @NotNull Result map(
            @NotNull PhysicsSettings physics,
            @NotNull GaitSettings gait,
            @NotNull RenderSettings render,
            @NotNull SimulationSettings simulation,
            @NotNull DiagnosticsSettings diagnostics,
            @NotNull AiSettings ai,
            @NotNull VehicleSettings vehicle,
            @NotNull MenuSettings menu,
            @NotNull ViewSettings view,
            @NotNull BindingSettings binding
    ) {
        return map(physics, gait, render, simulation, diagnostics, ai, vehicle, menu, view, binding,
                new CommandConfig());
    }

    /**
     * Validates the loaded configurations and builds the snapshot they describe, taking the declared
     * defaults for {@code input.yml}.
     *
     * <p>Kept as an overload for the same reason the shorter forms are: a caller which has nothing to
     * say about how input is judged should not have to construct a configuration for it. Like the menu
     * and command defaults these are a complete working set, so a test that ignores them is judging
     * combinations against real windows rather than against zeroes.
     *
     * @param physics     the loaded {@code physics.yml}
     * @param gait        the loaded {@code gait.yml}
     * @param render      the loaded {@code render.yml}
     * @param simulation  the loaded {@code simulation.yml}
     * @param diagnostics the loaded {@code diagnostics.yml}
     * @param ai          the loaded {@code ai.yml}
     * @param vehicle     the loaded {@code vehicle.yml}
     * @param menu        the loaded {@code menu.yml}
     * @param view        the loaded {@code view.yml}
     * @param binding     the loaded {@code binding.yml}
     * @param command     the loaded {@code command.yml}
     * @return the snapshot, or the diagnostics explaining why there is none
     */
    @Contract(value = "_, _, _, _, _, _, _, _, _, _, _ -> new", pure = true)
    public static @NotNull Result map(
            @NotNull PhysicsSettings physics,
            @NotNull GaitSettings gait,
            @NotNull RenderSettings render,
            @NotNull SimulationSettings simulation,
            @NotNull DiagnosticsSettings diagnostics,
            @NotNull AiSettings ai,
            @NotNull VehicleSettings vehicle,
            @NotNull MenuSettings menu,
            @NotNull ViewSettings view,
            @NotNull BindingSettings binding,
            @NotNull CommandSettings command
    ) {
        return map(physics, gait, render, simulation, diagnostics, ai, vehicle, menu, view, binding,
                command, new InputConfig());
    }

    /**
     * Validates the loaded configurations and builds the snapshot they describe, taking the declared
     * defaults for {@code boss.yml}.
     *
     * <p>Kept as an overload for the reason the shorter forms are: a caller which has nothing to say about
     * bosses should not have to construct a configuration it does not care about. Like the menu, command
     * and input defaults these are a complete working set, so a test that ignores them is validating
     * against real ceilings rather than against zeroes.
     *
     * @param physics     the loaded {@code physics.yml}
     * @param gait        the loaded {@code gait.yml}
     * @param render      the loaded {@code render.yml}
     * @param simulation  the loaded {@code simulation.yml}
     * @param diagnostics the loaded {@code diagnostics.yml}
     * @param ai          the loaded {@code ai.yml}
     * @param vehicle     the loaded {@code vehicle.yml}
     * @param menu        the loaded {@code menu.yml}
     * @param view        the loaded {@code view.yml}
     * @param binding     the loaded {@code binding.yml}
     * @param command     the loaded {@code command.yml}
     * @param input       the loaded {@code input.yml}
     * @return the snapshot, or the diagnostics explaining why there is none
     */
    @Contract(value = "_, _, _, _, _, _, _, _, _, _, _, _ -> new", pure = true)
    public static @NotNull Result map(
            @NotNull PhysicsSettings physics,
            @NotNull GaitSettings gait,
            @NotNull RenderSettings render,
            @NotNull SimulationSettings simulation,
            @NotNull DiagnosticsSettings diagnostics,
            @NotNull AiSettings ai,
            @NotNull VehicleSettings vehicle,
            @NotNull MenuSettings menu,
            @NotNull ViewSettings view,
            @NotNull BindingSettings binding,
            @NotNull CommandSettings command,
            @NotNull InputSettings input
    ) {
        return map(physics, gait, render, simulation, diagnostics, ai, vehicle, menu, view, binding,
                command, input, new BossConfig());
    }

    /**
     * Validates the loaded configurations and builds the snapshot they describe, taking the declared
     * defaults for {@code animation.yml}.
     *
     * <p>Kept as an overload for the reason the shorter forms are, and this one defaults a file whose
     * declared values are complete and working: an animation loaded against them is loaded against real
     * ceilings rather than against zeroes, so a test that ignores this file is not testing a degenerate
     * loader.
     *
     * @param physics     the loaded {@code physics.yml}
     * @param gait        the loaded {@code gait.yml}
     * @param render      the loaded {@code render.yml}
     * @param simulation  the loaded {@code simulation.yml}
     * @param diagnostics the loaded {@code diagnostics.yml}
     * @param ai          the loaded {@code ai.yml}
     * @param vehicle     the loaded {@code vehicle.yml}
     * @param menu        the loaded {@code menu.yml}
     * @param view        the loaded {@code view.yml}
     * @param binding     the loaded {@code binding.yml}
     * @param command     the loaded {@code command.yml}
     * @param input       the loaded {@code input.yml}
     * @param boss        the loaded {@code boss.yml}
     * @return the snapshot, or the diagnostics explaining why there is none
     */
    @Contract(value = "_, _, _, _, _, _, _, _, _, _, _, _, _ -> new", pure = true)
    public static @NotNull Result map(
            @NotNull PhysicsSettings physics,
            @NotNull GaitSettings gait,
            @NotNull RenderSettings render,
            @NotNull SimulationSettings simulation,
            @NotNull DiagnosticsSettings diagnostics,
            @NotNull AiSettings ai,
            @NotNull VehicleSettings vehicle,
            @NotNull MenuSettings menu,
            @NotNull ViewSettings view,
            @NotNull BindingSettings binding,
            @NotNull CommandSettings command,
            @NotNull InputSettings input,
            @NotNull BossSettings boss
    ) {
        return map(physics, gait, render, simulation, diagnostics, ai, vehicle, menu, view, binding,
                command, input, boss, new AnimationConfig());
    }

    /**
     * Validates every loaded configuration and builds the snapshot they describe.
     *
     * <p>The snapshot comes back at revision {@link ConfigSnapshot#UNPUBLISHED}; stamping it is
     * {@link ConfigService}'s job, because only the service knows which publication this is.
     *
     * @param physics     the loaded {@code physics.yml}
     * @param gait        the loaded {@code gait.yml}
     * @param render      the loaded {@code render.yml}
     * @param simulation  the loaded {@code simulation.yml}
     * @param diagnostics the loaded {@code diagnostics.yml}
     * @param ai          the loaded {@code ai.yml}
     * @param vehicle     the loaded {@code vehicle.yml}
     * @param menu        the loaded {@code menu.yml}
     * @param view        the loaded {@code view.yml}
     * @param binding     the loaded {@code binding.yml}
     * @param command     the loaded {@code command.yml}
     * @param input       the loaded {@code input.yml}
     * @param boss        the loaded {@code boss.yml}
     * @param animation   the loaded {@code animation.yml}
     * @return the snapshot, or the diagnostics explaining why there is none
     */
    @Contract(value = "_, _, _, _, _, _, _, _, _, _, _, _, _, _ -> new", pure = true)
    public static @NotNull Result map(
            @NotNull PhysicsSettings physics,
            @NotNull GaitSettings gait,
            @NotNull RenderSettings render,
            @NotNull SimulationSettings simulation,
            @NotNull DiagnosticsSettings diagnostics,
            @NotNull AiSettings ai,
            @NotNull VehicleSettings vehicle,
            @NotNull MenuSettings menu,
            @NotNull ViewSettings view,
            @NotNull BindingSettings binding,
            @NotNull CommandSettings command,
            @NotNull InputSettings input,
            @NotNull BossSettings boss,
            @NotNull AnimationSettings animation
    ) {
        final ConfigChecks checks = new ConfigChecks();

        checkPhysics(physics, checks);
        checkGait(gait, checks);
        checkRender(render, checks);
        checkSimulation(simulation, checks);
        final AnimationOwnership ownership = checkOwnership(render, checks);
        final RigDiagnostic.Severity severity = checkSeverity(diagnostics, checks);
        checkAi(ai, checks);
        checkVehicle(vehicle, checks);
        checkMenu(menu, checks);
        checkView(view, checks);
        checkBinding(binding, checks);
        checkCommand(command, checks);
        checkInput(input, checks);
        checkBoss(boss, checks);
        checkAnimation(animation, checks);
        checkAcrossFiles(physics, render, simulation, vehicle, boss, view, checks);

        if (!checks.isEmpty() || severity == null || ownership == null) {
            return new Result(null, checks.toList());
        }

        final ConfigSnapshot snapshot = new ConfigSnapshot(
                ConfigSnapshot.UNPUBLISHED,
                physicsTuning(physics),
                profileBounds(physics),
                profileDefaults(physics),
                rigBounds(physics),
                seatBounds(vehicle),
                gaitTuning(gait),
                bindingBounds(gait),
                cadenceBounds(render),
                driverBounds(simulation),
                ikTolerance(simulation),
                renderOptions(render, ownership),
                simulationOptions(simulation),
                new ConfigSnapshot.DiagnosticsOptions(diagnostics.logRigDiagnostics(), severity,
                        diagnostics.logConfigReloadSummary()),
                new ConfigSnapshot.RigOptions(
                        physics.rigStabilityMargin(), physics.rigMinReachLengthBlocks()),
                decorationOptions(simulation),
                aiBounds(ai),
                aiOptions(ai),
                vehicleBounds(vehicle),
                vehicleOptions(vehicle),
                menuSettings(menu),
                viewSettings(view),
                bindingSettings(binding),
                commandSettings(command),
                clipSettings(gait),
                inputSettings(input),
                bossSettings(boss),
                animationBounds(animation),
                animationOptions(animation)
        );
        return new Result(snapshot, List.of());
    }

    // =================================================================================================
    // Validation
    // =================================================================================================

    /**
     * Checks {@code physics.yml}, including the two stability bounds that span its own keys.
     *
     * @param physics the loaded configuration
     * @param checks  the accumulator receiving the complaints
     */
    private static void checkPhysics(@NotNull PhysicsSettings physics, @NotNull ConfigChecks checks) {
        final ConfigFile file = ConfigFile.PHYSICS;

        final float stiffnessToRate = checks.above(file, "stiffnessToRate",
                physics.stiffnessToRate(), 0F, COEFFICIENT_CEILING);
        final float dampingToRate = checks.above(file, "dampingToRate",
                physics.dampingToRate(), 0F, COEFFICIENT_CEILING);
        checks.inRange(file, "gravityToRate", physics.gravityToRate(), 0F, COEFFICIENT_CEILING);
        checks.inRange(file, "windToRadians", physics.windToRadians(), 0F, COEFFICIENT_CEILING);
        checks.inRange(file, "turnToSpeed", physics.turnToSpeed(), 0F, COEFFICIENT_CEILING);

        // A margin of 1 trusts an exclusive bound compared in float; 0 would clamp every damping to
        // zero. Both ends are refused rather than silently tolerated.
        checks.above(file, "rigStabilityMargin", physics.rigStabilityMargin(), 0F, 1F);
        checks.above(file, "rigMinReachLengthBlocks", physics.rigMinReachLengthBlocks(),
                0F, COEFFICIENT_CEILING);

        final int substepRateHz = checks.inRange(file, "substepRateHz", physics.substepRateHz(), 1, 1_000);
        checks.inRange(file, "maxSubsteps", physics.maxSubsteps(), 1, 64);
        checks.above(file, "restEpsilonRadians", physics.restEpsilonRadians(), 0F, 0.1F);

        final float minMass = checks.above(file, "minMass", physics.minMass(), 0F, 10_000F);
        final float maxMass = checks.above(file, "maxMass", physics.maxMass(), 0F, 10_000F);
        checks.below(file, "minMass", minMass, file, "maxMass", maxMass);
        final float maxGravity = checks.inRange(file, "maxGravity", physics.maxGravity(), 0F, 1_000F);
        final float maxWind = checks.inRange(file, "maxWind", physics.maxWind(), 0F, 1_000F);
        checks.inRange(file, "maxCollisionRadius", physics.maxCollisionRadius(), 0F, 64F);
        checks.above(file, "collisionRadiusToRadians", physics.collisionRadiusToRadians(), 0F, 100F);
        checks.above(file, "defaultLimitDegrees", physics.defaultLimitDegrees(), 0F, 180F);
        checks.inRange(file, "maxBones", physics.maxBones(), 1, 65_536);

        checkStability(stiffnessToRate, dampingToRate, minMass, substepRateHz, checks);
        checkProfileDefaults(physics, minMass, maxMass, maxGravity, maxWind, checks);
    }

    /**
     * Checks the coefficients a rig file inherits, and checks them against the bounds in the same file.
     *
     * <p>The second half is the one worth having. Defaults and bounds are independent keys, and a rig
     * file is entitled to omit every coefficient — in which case the profile that gets built is made
     * entirely of these defaults and is then validated against those bounds. An operator who narrowed a
     * bound past its own default has therefore broken every bone on the server that trusted the default,
     * and the only symptom without this check is a per-bone rig warning naming a value that appears
     * nowhere in the rig file. One complaint about two keys in one file is the honest report.
     *
     * <p>The complaint names the {@code default*} key rather than the bound, on the same reasoning as
     * {@code defaultStrideLength} in {@code gait.yml}: an operator who edited a bound did so
     * deliberately, so the value that is wrong relative to the other two is the default.
     *
     * @param physics     the loaded configuration
     * @param minMass     the validated mass floor
     * @param maxMass     the validated mass ceiling
     * @param maxGravity  the validated gravity ceiling
     * @param maxWind     the validated wind ceiling
     * @param checks      the accumulator receiving the complaints
     */
    private static void checkProfileDefaults(
            @NotNull PhysicsSettings physics,
            float minMass,
            float maxMass,
            float maxGravity,
            float maxWind,
            @NotNull ConfigChecks checks
    ) {
        final ConfigFile file = ConfigFile.PHYSICS;

        // Fractions by definition, so the range is the word's meaning rather than a bound in this file.
        checks.inRange(file, "defaultStiffness", physics.defaultStiffness(), 0F, 1F);
        checks.inRange(file, "defaultDamping", physics.defaultDamping(), 0F, 1F);
        checks.inRange(file, "defaultLag", physics.defaultLag(), 0F, 1F);

        final float mass = checks.above(file, "defaultMass", physics.defaultMass(), 0F, 10_000F);
        final float wind = checks.inRange(file, "defaultWind", physics.defaultWind(), 0F, 1_000F);
        final float pendulumGravity = checks.inRange(file, "defaultPendulumGravity",
                physics.defaultPendulumGravity(), 0F, 1_000F);
        final float springGravity = checks.inRange(file, "defaultSpringGravity",
                physics.defaultSpringGravity(), 0F, 1_000F);
        final float clothStripGravity = checks.inRange(file, "defaultClothStripGravity",
                physics.defaultClothStripGravity(), 0F, 1_000F);
        final float dragGravity = checks.inRange(file, "defaultDragGravity",
                physics.defaultDragGravity(), 0F, 1_000F);

        final float reachX = checks.inRange(file, "defaultReachX", physics.defaultReachX(),
                -COEFFICIENT_CEILING, COEFFICIENT_CEILING);
        final float reachY = checks.inRange(file, "defaultReachY", physics.defaultReachY(),
                -COEFFICIENT_CEILING, COEFFICIENT_CEILING);
        final float reachZ = checks.inRange(file, "defaultReachZ", physics.defaultReachZ(),
                -COEFFICIENT_CEILING, COEFFICIENT_CEILING);
        checkReachLength(reachX, reachY, reachZ, checks);

        // Mass is the two-sided one, because it has a floor as well as a ceiling.
        if (!Float.isNaN(mass) && !Float.isNaN(minMass) && !Float.isNaN(maxMass)
                && (mass < minMass || mass > maxMass)) {
            checks.reject(file, "defaultMass", "must be within the mass bounds [" + minMass + ", "
                    + maxMass + "] it is validated against, but is " + mass
                    + ": a bone that declares no mass inherits this one");
        }
        checkDefaultCeiling(checks, "defaultWind", wind, "maxWind", maxWind);
        checkDefaultCeiling(checks, "defaultPendulumGravity", pendulumGravity, "maxGravity", maxGravity);
        checkDefaultCeiling(checks, "defaultSpringGravity", springGravity, "maxGravity", maxGravity);
        checkDefaultCeiling(checks, "defaultClothStripGravity", clothStripGravity,
                "maxGravity", maxGravity);
        checkDefaultCeiling(checks, "defaultDragGravity", dragGravity, "maxGravity", maxGravity);
    }

    /**
     * Checks that the three reach components describe a direction at all.
     *
     * <p>Reported against {@code defaultReachX} with the other two named in the message, because the
     * three keys are one value and no single one of them is at fault.
     *
     * @param reachX the x component
     * @param reachY the y component
     * @param reachZ the z component
     * @param checks the accumulator receiving the complaints
     */
    private static void checkReachLength(
            float reachX,
            float reachY,
            float reachZ,
            @NotNull ConfigChecks checks
    ) {
        if (Float.isNaN(reachX) || Float.isNaN(reachY) || Float.isNaN(reachZ)) {
            // Already rejected on its own key; a derived complaint would only add noise.
            return;
        }
        final float length = (float) Math.sqrt(
                (double) reachX * reachX + (double) reachY * reachY + (double) reachZ * reachZ);
        if (length < MIN_REACH_LENGTH) {
            checks.reject(ConfigFile.PHYSICS, "defaultReachX", "together with defaultReachY and"
                    + " defaultReachZ has to describe a direction, but [" + reachX + ", " + reachY + ", "
                    + reachZ + "] is " + length + " long and the shortest vector that can be normalised"
                    + " is " + MIN_REACH_LENGTH + ". Use [0, -1, 0] for a bone that hangs.");
        }
    }

    /**
     * Checks one seeded coefficient against the ceiling it will be validated against.
     *
     * @param checks   the accumulator receiving the complaints
     * @param key      the {@code default*} key being checked
     * @param value    its loaded value
     * @param boundKey the key carrying the ceiling
     * @param bound    the ceiling
     */
    private static void checkDefaultCeiling(
            @NotNull ConfigChecks checks,
            @NotNull String key,
            float value,
            @NotNull String boundKey,
            float bound
    ) {
        if (Float.isNaN(value) || Float.isNaN(bound) || value <= bound) {
            return;
        }
        checks.reject(ConfigFile.PHYSICS, key, "must not exceed " + boundKey + ", which is " + bound
                + ", but is " + value + ": a bone that declares no value for it inherits this default"
                + " and is then refused by that bound");
    }

    /**
     * Checks the integrator's two stability bounds, both of which are statements about three keys at
     * once.
     *
     * <p>The spring bound is the familiar one: semi-implicit Euler survives only while
     * {@code omega * h} stays under {@link PhysicsTuning#STABILITY_LIMIT}, and the fastest spring a rig can ask for
     * is the stiffest coefficient on the lightest legal mass. The damping bound is the one that
     * actually bites, because the velocity update is explicit: a step multiplies velocity by
     * {@code (1 - damping * dampingToRate * h / mass)}, so once {@code dampingToRate * h} passes 2 the
     * velocity can flip sign and grow without limit for a rig whose damping is below its mass — which
     * is exactly the rig the rest of the project believes is safe.
     *
     * <p>Both are refused rather than clamped. A clamp here would quietly change the meaning of every
     * rig file on the server.
     *
     * @param stiffnessToRate the stiffness conversion factor
     * @param dampingToRate   the damping conversion factor
     * @param minMass         the lightest mass a rig may declare
     * @param substepRateHz   the substep rate
     * @param checks          the accumulator receiving the complaints
     */
    private static void checkStability(
            float stiffnessToRate,
            float dampingToRate,
            float minMass,
            int substepRateHz,
            @NotNull ConfigChecks checks
    ) {
        if (!Float.isFinite(stiffnessToRate) || !Float.isFinite(dampingToRate)
                || !Float.isFinite(minMass) || minMass <= 0F || substepRateHz <= 0) {
            // Already rejected above; the derived bounds would only add noise.
            return;
        }

        final float substepSeconds = 1F / substepRateHz;
        final float fastestSpring = (float) Math.sqrt(stiffnessToRate / minMass);
        if (fastestSpring * substepSeconds >= PhysicsTuning.STABILITY_LIMIT) {
            checks.reject(ConfigFile.PHYSICS, "stiffnessToRate",
                    "is unstable at substepRateHz " + substepRateHz + " with minMass " + minMass
                            + ": the fastest legal spring is " + fastestSpring
                            + " rad/s and the integrator needs rate * step below " + PhysicsTuning.STABILITY_LIMIT
                            + ". Lower stiffnessToRate, raise minMass, or raise substepRateHz.");
        }
        if (dampingToRate * substepSeconds > PhysicsTuning.STABILITY_LIMIT) {
            checks.reject(ConfigFile.PHYSICS, "dampingToRate",
                    "is unstable at substepRateHz " + substepRateHz + ": the explicit velocity update"
                            + " needs dampingToRate / substepRateHz at most " + PhysicsTuning.STABILITY_LIMIT
                            + ", so the ceiling here is " + (PhysicsTuning.STABILITY_LIMIT * substepRateHz) + ".");
        }
    }

    /**
     * Checks {@code gait.yml}.
     *
     * @param gait   the loaded configuration
     * @param checks the accumulator receiving the complaints
     */
    private static void checkGait(@NotNull GaitSettings gait, @NotNull ConfigChecks checks) {
        final ConfigFile file = ConfigFile.GAIT;

        checks.inRange(file, "counterPhaseCycles", gait.counterPhaseCycles(), 0F, 1F);
        checks.above(file, "restingLegExtension", gait.restingLegExtension(), 0F, 1F);
        checks.inRange(file, "movementDeadbandBlocksPerTick",
                gait.movementDeadbandBlocksPerTick(), 0F, 1F);
        checks.inRange(file, "sneakTorsoPitchRadians", gait.sneakTorsoPitchRadians(),
                0F, MAX_AMPLITUDE_RADIANS);
        final float walkSpeed = checks.above(file, "fullStrideSpeedBlocksPerTick",
                gait.fullStrideSpeedBlocksPerTick(), 0F, 100F);
        final float sprintSpeed = checks.above(file, "sprintSpeedBlocksPerTick",
                gait.sprintSpeedBlocksPerTick(), 0F, 100F);
        // Strictly below, not merely at most: the sprint blend divides by the gap between the two, so
        // equal speeds are a division by zero and an inverted pair runs the blend backwards — the
        // sprint amplitudes would be expressed while standing still.
        checks.below(file, "fullStrideSpeedBlocksPerTick", walkSpeed,
                file, "sprintSpeedBlocksPerTick", sprintSpeed);
        checks.inRange(file, "strideToFootReach", gait.strideToFootReach(), 0F, 1F);
        checks.inRange(file, "footLiftFraction", gait.footLiftFraction(), 0F, 1F);
        // Signed, unlike the amplitudes below: the sign selects which way the ankle rolls, so a rig
        // whose foot bone points backward wants both negated.
        checks.inRange(file, "footToeOffRadians", gait.footToeOffRadians(),
                -MAX_AMPLITUDE_RADIANS, MAX_AMPLITUDE_RADIANS);
        checks.inRange(file, "footHeelStrikeRadians", gait.footHeelStrikeRadians(),
                -MAX_AMPLITUDE_RADIANS, MAX_AMPLITUDE_RADIANS);

        final float maxIkReach = checks.above(file, "maxIkReachFraction",
                gait.maxIkReachFraction(), 0F, 1F);
        final float minIkDown = checks.above(file, "minIkDownFraction",
                gait.minIkDownFraction(), 0F, 1F);
        // An empty clamp window is not merely odd: the foot target would be clamped to a radius below
        // the minimum depth and above the maximum reach at the same time, and which one wins is an
        // ordering detail of the solver rather than a decision anybody made.
        checks.below(file, "minIkDownFraction", minIkDown, file, "maxIkReachFraction", maxIkReach);

        checks.inRange(file, "legSwingRadians", gait.legSwingRadians(), 0F, MAX_AMPLITUDE_RADIANS);
        checks.inRange(file, "sprintLegSwingRadians", gait.sprintLegSwingRadians(),
                0F, MAX_AMPLITUDE_RADIANS);
        checks.inRange(file, "armSwingRadians", gait.armSwingRadians(), 0F, MAX_AMPLITUDE_RADIANS);
        checks.inRange(file, "forearmCurlRadians", gait.forearmCurlRadians(), 0F, MAX_AMPLITUDE_RADIANS);
        checks.above(file, "attackDurationSeconds", gait.attackDurationSeconds(), 0F, 10F);
        checks.inRange(file, "attackUpperArmRadians", gait.attackUpperArmRadians(),
                -MAX_AMPLITUDE_RADIANS, MAX_AMPLITUDE_RADIANS);
        checks.inRange(file, "attackForearmRadians", gait.attackForearmRadians(),
                -MAX_AMPLITUDE_RADIANS, MAX_AMPLITUDE_RADIANS);
        checks.inRange(file, "torsoLeanRadians", gait.torsoLeanRadians(), 0F, MAX_AMPLITUDE_RADIANS);
        checks.inRange(file, "torsoBobRadians", gait.torsoBobRadians(), 0F, MAX_AMPLITUDE_RADIANS);
        checks.inRange(file, "torsoBobHarmonic", gait.torsoBobHarmonic(), 0F, 8F);
        checks.inRange(file, "torsoSwayRadians", gait.torsoSwayRadians(), 0F, MAX_AMPLITUDE_RADIANS);
        checks.inRange(file, "torsoTwistRadians", gait.torsoTwistRadians(), 0F, MAX_AMPLITUDE_RADIANS);

        checks.above(file, "breathRateHz", gait.breathRateHz(), 0F, 20F);
        checks.inRange(file, "breathRadians", gait.breathRadians(), 0F, MAX_AMPLITUDE_RADIANS);

        checks.above(file, "amplitudeBlendSeconds", gait.amplitudeBlendSeconds(), 0F, MAX_DURATION_SECONDS);
        checks.above(file, "airborneBlendSeconds", gait.airborneBlendSeconds(), 0F, MAX_DURATION_SECONDS);
        checks.above(file, "sneakBlendSeconds", gait.sneakBlendSeconds(), 0F, MAX_DURATION_SECONDS);
        checks.above(file, "maxStepSeconds", gait.maxStepSeconds(), 0F, MAX_DURATION_SECONDS);

        checks.above(file, "maxGaitSpeedBlocksPerTick", gait.maxGaitSpeedBlocksPerTick(), 0F, 1_000F);
        checks.above(file, "maxPhaseAdvancePerStep", gait.maxPhaseAdvancePerStep(), 0F, 1_000F);

        // An int, so the file cannot express a fractional count and the wrap always lands on a
        // breathing zero crossing. Only the floor needs checking.
        checks.inRange(file, "elapsedWrapBreathCycles", gait.elapsedWrapBreathCycles(), 1, 1_000_000);
        checks.above(file, "settledAmplitude", gait.settledAmplitude(), 0F, 1F);

        final float minSegment = checks.above(file, "minSegmentLength", gait.minSegmentLength(), 0F, 1_024F);
        final float maxSegment = checks.above(file, "maxSegmentLength", gait.maxSegmentLength(), 0F, 1_024F);
        checks.below(file, "minSegmentLength", minSegment, file, "maxSegmentLength", maxSegment);

        final float minStride = checks.above(file, "minStrideLength", gait.minStrideLength(), 0F, 1_024F);
        final float maxStride = checks.above(file, "maxStrideLength", gait.maxStrideLength(), 0F, 1_024F);
        checks.below(file, "minStrideLength", minStride, file, "maxStrideLength", maxStride);
        checks.inRange(file, "maxScale", gait.maxScale(), 1F, 64F);

        // The default has to be a legal profile value, or every gait profile that omits a stride is
        // rejected by its own constructor the first time a rig is loaded. The complaint names the
        // default rather than the bound, because the default is the value that is wrong relative to the
        // other two and the operator who edited a bound did so on purpose.
        final float defaultStride = gait.defaultStrideLength();
        if (!Float.isNaN(defaultStride) && !Float.isNaN(minStride) && !Float.isNaN(maxStride)
                && (defaultStride < minStride || defaultStride > maxStride)) {
            checks.reject(file, "defaultStrideLength", "must be within the stride bounds ["
                    + minStride + ", " + maxStride + "] it is validated against, but is " + defaultStride);
        }
        checks.inRange(file, "defaultHeadStabilise", gait.defaultHeadStabilise(), 0F, 1F);
        checks.inRange(file, "defaultHandStabilise", gait.defaultHandStabilise(), 0F, 1F);

        checkClips(gait, checks);
    }

    /**
     * Checks the clip-driving thresholds.
     *
     * <p>One cross-field rule and three input-sanity ceilings. The rule is that the walk threshold has
     * to sit strictly below the run threshold, and it is refused rather than clamped because the two
     * being equal leaves no speed at all at which the walk clip plays — a model that only ever stands or
     * sprints, with nothing in the log to explain it.
     *
     * <p>The hysteresis band is <strong>not</strong> cross-checked against the gap between the two
     * thresholds, deliberately. A margin wider than the gap makes the run state harder to reach and the
     * walk state stickier, which is a legitimate thing to want on a server whose owners accelerate
     * sharply; it is never incoherent, only conservative. {@link ClipSelector} resolves it in a fixed
     * order, so the outcome is defined for any margin.
     *
     * @param gait   the loaded configuration
     * @param checks the accumulator receiving the complaints
     */
    private static void checkClips(@NotNull GaitSettings gait, @NotNull ConfigChecks checks) {
        final ConfigFile file = ConfigFile.GAIT;

        // Zero is legal for the walk threshold and means "any movement at all plays the walk", which is
        // a reasonable thing to want from a model whose idle and walk differ only slightly. The run
        // threshold is exclusive-above-zero only because the rule below already forces it past the walk
        // one, and a run threshold of zero would leave nothing below it.
        final float walk = checks.inRange(
                file, "clipWalkSpeedBlocksPerTick", gait.clipWalkSpeedBlocksPerTick(), 0F, 1_000F);
        final float run = checks.above(
                file, "clipRunSpeedBlocksPerTick", gait.clipRunSpeedBlocksPerTick(), 0F, 1_000F);
        checks.below(file, "clipWalkSpeedBlocksPerTick", walk,
                file, "clipRunSpeedBlocksPerTick", run);

        checks.inRange(file, "clipSpeedHysteresisBlocksPerTick",
                gait.clipSpeedHysteresisBlocksPerTick(), 0F, 1_000F);
        checks.inRange(file, "clipMinimumHoldSeconds",
                gait.clipMinimumHoldSeconds(), 0F, MAX_DURATION_SECONDS);
        checks.inRange(file, "clipBlendInTicks", gait.clipBlendInTicks(), 0, MAX_WINDOW_TICKS);
        checks.inRange(file, "clipBlendOutTicks", gait.clipBlendOutTicks(), 0, MAX_WINDOW_TICKS);
    }

    /**
     * The clip-driving settings {@code gait.yml} describes.
     *
     * <p>Carried whole by the snapshot, like {@code view.yml}'s and {@code binding.yml}'s, so that
     * {@code ConfigService::clips} satisfies {@link ClipSettingsSource} directly and with a stable
     * identity. Built once per reload rather than per read, which is the half of that guarantee this
     * method is responsible for.
     */
    private static @NotNull ClipSettings clipSettings(@NotNull GaitSettings gait) {
        return new ClipSettings(
                gait.clipDrivingEnabled(),
                gait.clipWalkSpeedBlocksPerTick(),
                gait.clipRunSpeedBlocksPerTick(),
                gait.clipSpeedHysteresisBlocksPerTick(),
                gait.clipMinimumHoldSeconds(),
                gait.clipBlendInTicks(),
                gait.clipBlendOutTicks());
    }

    /**
     * Checks {@code render.yml}.
     *
     * @param render the loaded configuration
     * @param checks the accumulator receiving the complaints
     */
    private static void checkRender(@NotNull RenderSettings render, @NotNull ConfigChecks checks) {
        final ConfigFile file = ConfigFile.RENDER;

        // The ceiling is the client tick rate, and it is not negotiable: a display entity consumes its
        // pending-update flags once per client tick, so a second packet inside one tick only replaces
        // the target the single interpolation step will aim at. Paying for packets nobody can see is
        // refused rather than silently clamped, because the operator who raised it expected something.
        checks.inRange(file, "emissionHz", render.emissionHz(), 1, EmissionCadence.CLIENT_TICK_HZ);

        final int minTicks = checks.inRange(file, "minInterpolationTicks",
                render.minInterpolationTicks(), 1, MAX_WINDOW_TICKS);
        final int maxTicks = checks.inRange(file, "maxInterpolationTicks",
                render.maxInterpolationTicks(), 1, MAX_WINDOW_TICKS);
        if (minTicks > maxTicks) {
            checks.reject(file, "minInterpolationTicks", "must not exceed maxInterpolationTicks, which is "
                    + maxTicks + ", but is " + minTicks);
        }

        checks.inRange(file, "viewerEmissionHz", render.viewerEmissionHz(),
                1, EmissionCadence.CLIENT_TICK_HZ);
        checkViewerRateCoherence(render.viewerEmissionHz(), render.emissionHz(), checks);

        checks.above(file, "boneDirtyEpsilonRadians", render.boneDirtyEpsilonRadians(), 0F, 0.1F);
        checks.inRange(file, "boneNamesInMessage", render.boneNamesInMessage(), 1, 4_096);
    }

    /**
     * Checks that the pose rate and the per-viewer rate can produce a cadence at all.
     *
     * <p>{@link #checkRateCoherence} one level down and for the identical reason, against a different
     * pair of keys: a per-viewer pass happens <em>inside</em> a pose emission, so its interval is
     * counted in pose emissions rather than in loop steps. A per-viewer rate above the pose rate would
     * promise updates on steps where no pose was computed, and one that does not divide cleanly makes
     * the per-viewer interval alternate between two lengths while its interpolation window — sized once,
     * from the rate — matches only one of them, so a tracked head would ease for part of every second
     * interval and then sit still.
     *
     * <p>Checked here rather than left to {@code EmissionCadence}'s own constructor for the reason the
     * pose pair is: publishing a snapshot the render layer cannot build a cadence from would turn a
     * diagnostic naming two keys into an exception thrown inside an emission, after the reload had been
     * reported as applied.
     *
     * @param viewerHz   the configured per-viewer rate
     * @param emissionHz the configured pose emission rate
     * @param checks     the accumulator receiving the complaints
     */
    private static void checkViewerRateCoherence(
            int viewerHz,
            int emissionHz,
            @NotNull ConfigChecks checks
    ) {
        if (viewerHz < 1 || emissionHz < 1) {
            // Already rejected on its own key; a derived complaint would only add noise.
            return;
        }
        if (emissionHz < viewerHz) {
            checks.reject(ConfigFile.RENDER, "viewerEmissionHz", "must not exceed emissionHz, which is "
                    + emissionHz + ", but is " + viewerHz + ": a per-viewer update is staged inside a"
                    + " pose emission, so a faster rate would promise packets on steps where no pose"
                    + " was computed");
            return;
        }
        if (emissionHz % viewerHz != 0) {
            checks.reject(ConfigFile.RENDER, "viewerEmissionHz", "must divide emissionHz, which is "
                    + emissionHz + ", but " + emissionHz + " / " + viewerHz + " leaves a remainder: the"
                    + " interval between two per-viewer updates would alternate between two lengths and"
                    + " the interpolation window can only match one of them");
        }
    }

    /**
     * Checks {@code simulation.yml}.
     *
     * @param simulation the loaded configuration
     * @param checks     the accumulator receiving the complaints
     */
    private static void checkSimulation(
            @NotNull SimulationSettings simulation,
            @NotNull ConfigChecks checks
    ) {
        final ConfigFile file = ConfigFile.SIMULATION;

        checks.inRange(file, "loopRateHz", simulation.loopRateHz(), 1, 1_000);
        checks.above(file, "errorLogIntervalSeconds", simulation.errorLogIntervalSeconds(), 0F, 3_600F);
        checks.above(file, "maxStepBlocks", simulation.maxStepBlocks(), 0F, 1_000F);
        checks.above(file, "maxVerticalStepBlocks", simulation.maxVerticalStepBlocks(), 0F, 1_000F);
        checks.above(file, "ikDegenerateTargetBlocks", simulation.ikDegenerateTargetBlocks(), 0F, 1F);

        checkDecoration(simulation, checks);
    }

    /**
     * Checks the ambient field a decoration is driven by.
     *
     * <p>Every bound here is an input-sanity ceiling rather than a statement about how a bone moves: the
     * field is a sum of two sines and nothing in it has a stability condition, so what these catch is a
     * misplaced decimal point. The two that are not ceilings are the ones where zero is undefined rather
     * than merely small — a wavelength is divided by, and a gust frozen at zero frequency would leave a
     * per-position constant offset no operator could have meant.
     *
     * <p>Deliberately <strong>no</strong> cross-check against {@code loopRateHz} or {@code emissionHz},
     * unlike the emission rate's. A driver pass rate above the loop rate is wasteful rather than
     * incoherent — the extra passes publish samples the simulation never reads, and the simulation still
     * reads the most recent one — and a gust faster than half the emission rate aliases into something
     * blurry rather than into something wrong. Refusing either would mean refusing a configuration that
     * works, which is a worse failure than the one it would prevent.
     *
     * @param simulation the loaded configuration
     * @param checks     the accumulator receiving the complaints
     */
    private static void checkDecoration(
            @NotNull SimulationSettings simulation,
            @NotNull ConfigChecks checks
    ) {
        final ConfigFile file = ConfigFile.SIMULATION;

        checks.inRange(file, "decorationDriverUpdateHz", simulation.decorationDriverUpdateHz(), 1, 1_000);

        checks.inRange(file, "decorationWindBaseSpeedBlocksPerTick",
                simulation.decorationWindBaseSpeedBlocksPerTick(), 0F, MAX_WIND_SPEED_BLOCKS_PER_TICK);
        checks.inRange(file, "decorationWindGustSpeedBlocksPerTick",
                simulation.decorationWindGustSpeedBlocksPerTick(), 0F, MAX_WIND_SPEED_BLOCKS_PER_TICK);

        checks.above(file, "decorationWindGustRateHz", simulation.decorationWindGustRateHz(),
                0F, MAX_FIELD_RATE_HZ);
        checks.above(file, "decorationWindGustHarmonicRatio",
                simulation.decorationWindGustHarmonicRatio(), 0F, MAX_HARMONIC_RATIO);
        // A fraction by definition, so the range is the word's meaning rather than a bound in this file.
        checks.inRange(file, "decorationWindGustHarmonicWeight",
                simulation.decorationWindGustHarmonicWeight(), 0F, 1F);
        checks.above(file, "decorationWindGustWavelengthBlocks",
                simulation.decorationWindGustWavelengthBlocks(), 0F, COEFFICIENT_CEILING);

        checks.inRange(file, "decorationWindDirectionDegrees",
                simulation.decorationWindDirectionDegrees(), -MAX_BEARING_DEGREES, MAX_BEARING_DEGREES);
        checks.inRange(file, "decorationWindDirectionSwayDegrees",
                simulation.decorationWindDirectionSwayDegrees(), 0F, MAX_SWAY_DEGREES);
        checks.inRange(file, "decorationWindDirectionSwayRateHz",
                simulation.decorationWindDirectionSwayRateHz(), 0F, MAX_FIELD_RATE_HZ);
        checks.inRange(file, "decorationWindVerticalFraction",
                simulation.decorationWindVerticalFraction(), 0F, 1F);
    }

    /**
     * Resolves the diagnostic severity threshold by name.
     *
     * <p>Refused rather than defaulted when the name is not a constant. An operator who wrote
     * {@code WARN} meant {@code WARNING}, and quietly substituting the default would leave them
     * believing a threshold is in effect that is not.
     *
     * @param diagnostics the loaded configuration
     * @param checks      the accumulator receiving the complaints
     * @return the resolved severity, or {@code null} when the name does not name one
     */
    private static @Nullable RigDiagnostic.Severity checkSeverity(
            @NotNull DiagnosticsSettings diagnostics,
            @NotNull ConfigChecks checks
    ) {
        // Tested for null despite the declaration's @NotNull: the annotation documents the default
        // method's return, and the generated class reads the key through getString, which answers null
        // for a key that is present with an empty value. "severity:" on its own line is a real edit an
        // operator can make, and it must produce a diagnostic rather than a NullPointerException.
        final String declared = diagnostics.rigDiagnosticSeverity();
        if (declared != null) {
            for (final RigDiagnostic.Severity candidate : RigDiagnostic.Severity.values()) {
                if (candidate.name().equalsIgnoreCase(declared.trim())) {
                    return candidate;
                }
            }
        }
        final StringJoiner accepted = new StringJoiner(", ");
        for (final RigDiagnostic.Severity candidate : RigDiagnostic.Severity.values()) {
            accepted.add(candidate.name());
        }
        checks.reject(ConfigFile.DIAGNOSTICS, "rigDiagnosticSeverity",
                "must be one of " + accepted + " but is "
                        + (declared == null ? "empty" : "'" + declared + "'"));
        return null;
    }

    /**
     * Checks {@code ai.yml}.
     *
     * <p>Every ceiling here is an input-sanity bound rather than a derived one: nothing in this file
     * participates in an equation, so there is no value whose legality depends on another's. What the
     * bounds catch is a misplaced decimal point and a figure an operator would not have meant — a
     * hundred sensors per creature, a scan the width of a render distance, a memory that outlives the
     * world.
     *
     * <p>The one relationship worth checking is the sensor period range, because a maximum below the
     * minimum leaves no legal period at all and every plan would then fail with a message about the
     * plan rather than about this file. {@link pandastic.studio.models.api.ai.AiBounds} refuses that
     * pairing too, from its own constructor, but an exception out of a record is a stack trace rather
     * than a sentence naming two keys.
     *
     * @param ai     the loaded configuration
     * @param checks the accumulator receiving the complaints
     */
    private static void checkAi(@NotNull AiSettings ai, @NotNull ConfigChecks checks) {
        final ConfigFile file = ConfigFile.AI;

        // Bounded above by the cardinality of the server's frozen activity registry rather than by a
        // sanity figure: there are exactly that many slots and no configuration can produce more.
        checks.inRange(file, "maxActivities", ai.maxActivities(), 1, AiActivity.COUNT);
        checks.inRange(file, "maxBehavioursPerActivity", ai.maxBehavioursPerActivity(), 1, 256);
        checks.inRange(file, "maxPriority", ai.maxPriority(), 0, 4_096);
        checks.inRange(file, "maxSensors", ai.maxSensors(), 0, 64);
        checks.inRange(file, "maxMemoriesPerPlan", ai.maxMemoriesPerPlan(), 1, 1_024);

        final int minPeriod = checks.inRange(file, "minSensorPeriodTicks",
                ai.minSensorPeriodTicks(), 1, MAX_SENSOR_PERIOD_TICKS);
        final int maxPeriod = checks.inRange(file, "maxSensorPeriodTicks",
                ai.maxSensorPeriodTicks(), 1, MAX_SENSOR_PERIOD_TICKS);
        checks.atMost(file, "minSensorPeriodTicks", minPeriod, file, "maxSensorPeriodTicks", maxPeriod);

        checks.above(file, "maxScanRadiusBlocks", ai.maxScanRadiusBlocks(), 0F, MAX_SCAN_RADIUS_BLOCKS);
        checks.inRange(file, "maxMemoryExpiryTicks", ai.maxMemoryExpiryTicks(), 1,
                MAX_MEMORY_EXPIRY_TICKS);

        checks.inRange(file, "faultLogIntervalSeconds", ai.faultLogIntervalSeconds(), 0F,
                MAX_DURATION_SECONDS);
        checks.inRange(file, "faultsBeforeDisable", ai.faultsBeforeDisable(), 1, 1_000);
    }

    /**
     * Checks {@code vehicle.yml}.
     *
     * <p>Two of the five relationships here are inside this file and the other three are the same
     * subject seen from a different one, so only the first two live in this method:
     *
     * <ul>
     *   <li>{@code maxStepTicks} must admit {@code controlPeriodTicks}, or every ordinary step is clamped
     *       and every vehicle on the server silently runs slow — a symptom with no log line and no
     *       obvious cause, since nothing about the vehicle looks wrong except its speed;</li>
     *   <li>the fastest permitted per-tick step — top speed times the boost ceiling — must fit inside
     *       {@code maxLocalStepBlocks}, or a vehicle at full speed pays a scheduled teleport per tick.
     *       That one is reported against the boost rather than the speed, because an operator who raised
     *       a speed ceiling meant it and a boost is the cheaper of the two to give up.</li>
     * </ul>
     *
     * <p>The seating half and the terrain half have relationships of their own and are checked in
     * {@link #checkSeats} and {@link #checkTerrain}; both are different subjects in the same file.
     *
     * @param vehicle the loaded configuration
     * @param checks  the accumulator receiving the complaints
     */
    private static void checkVehicle(@NotNull VehicleSettings vehicle, @NotNull ConfigChecks checks) {
        final ConfigFile file = ConfigFile.VEHICLE;

        final float maxSpeed = checks.above(file, "maxSpeedBlocksPerTick",
                vehicle.maxSpeedBlocksPerTick(), 0F, MAX_VEHICLE_SPEED_BLOCKS_PER_TICK);
        checks.above(file, "maxAccelerationBlocksPerTickSquared",
                vehicle.maxAccelerationBlocksPerTickSquared(), 0F,
                MAX_VEHICLE_SPEED_BLOCKS_PER_TICK);
        // A full turn a tick either way is already past anything a visual can follow, and the api
        // refuses a non-positive ceiling because it would admit no profile at all.
        checks.above(file, "maxTurnRateDegreesPerTick", vehicle.maxTurnRateDegreesPerTick(),
                0F, MAX_BEARING_DEGREES);
        // One rather than zero: a multiplier's identity is its floor, and a ceiling below it would
        // refuse even a profile that declares no boost.
        final float maxBoost = checks.inRange(file, "maxBoostMultiplier",
                vehicle.maxBoostMultiplier(), 1F, MAX_VEHICLE_BOOST_MULTIPLIER);
        // One for the same reason the boost floor is one. The real constraint on a drift turn is the
        // product check VehicleProfile performs against maxTurnRateDegreesPerTick, which no key here
        // can stand in for; this only catches a misplaced decimal point.
        checks.inRange(file, "maxDriftTurnMultiplier", vehicle.maxDriftTurnMultiplier(),
                1F, MAX_VEHICLE_DRIFT_TURN_MULTIPLIER);
        // A fraction, and both ends are legal for opposite reasons: zero says the operator has no
        // opinion, and one forbids speed-sensitive steering outright. Above one there is nothing to
        // demand, because a profile's authority can only ever lower its own rate, so such a ceiling
        // would refuse every profile ever written.
        checks.inRange(file, "minTurnAuthorityAtTopSpeed", vehicle.minTurnAuthorityAtTopSpeed(),
                0F, 1F);

        final float maxHeatSpeed = checkMotor(vehicle, checks);
        checkHud(vehicle, checks);

        checkTerrain(vehicle, checks);
        final float maxSink = checkFlight(vehicle, checks);

        final int controlPeriod = checks.inRange(file, "controlPeriodTicks",
                vehicle.controlPeriodTicks(), 1, MAX_CONTROL_PERIOD_TICKS);
        final float maxStepTicks = checks.above(file, "maxStepTicks", vehicle.maxStepTicks(),
                0F, MAX_STEP_TICKS);
        final float maxLocalStep = checks.above(file, "maxLocalStepBlocks",
                vehicle.maxLocalStepBlocks(), 0F, MAX_LOCAL_STEP_BLOCKS);
        checks.above(file, "restSpeedBlocksPerTick", vehicle.restSpeedBlocksPerTick(), 0F, 1F);

        // One rather than zero: a ceiling of zero would not limit a vehicle rig, it would make every
        // vehicle rig on the server unrideable. Zero offset, by contrast, is legal and means "the
        // locator, exactly", which is where a well-placed locator already is.
        checks.inRange(file, "maxSeats", vehicle.maxSeats(), 1, MAX_SEATS);
        checks.inRange(file, "maxSeatOffsetBlocks", vehicle.maxSeatOffsetBlocks(),
                0F, MAX_SEAT_OFFSET_BLOCKS);

        checkSeats(vehicle, checks);

        checks.atMost(file, "controlPeriodTicks", controlPeriod, file, "maxStepTicks", maxStepTicks);

        // The heat factor is part of this product, and leaving it out is a silent per-tick scheduled
        // teleport at top heat. The figure that matters is the fastest single step this server will ever
        // see, which is a hot boosted vehicle at its top speed — not the cold boosted one this check was
        // written against before a furnace existed.
        if (!Float.isNaN(maxSpeed) && !Float.isNaN(maxBoost) && !Float.isNaN(maxHeatSpeed)
                && !Float.isNaN(maxLocalStep)
                && maxSpeed * maxBoost * maxHeatSpeed > maxLocalStep) {
            checks.reject(file, "maxBoostMultiplier", "times maxSpeedBlocksPerTick times"
                    + " heat.maxSpeedMultiplier is " + (maxSpeed * maxBoost * maxHeatSpeed)
                    + " blocks per tick, which exceeds maxLocalStepBlocks, set to "
                    + maxLocalStep + ": a hot vehicle at full speed would pay a scheduled teleport every"
                    + " tick. Lower the boost, lower the speed, lower the heat multiplier, or raise"
                    + " maxLocalStepBlocks.");
        }
        // The same product plus the stall sink, which is the whole of the flight half's cross-file
        // arithmetic and the one place an aircraft can cost more than its own declared speeds. Every other
        // part of a flying step is a PROJECTION of the airspeed — cos across the ground, sin upward — so
        // its magnitude is the airspeed and the product above already bounds it; a sink is added on top of
        // that, so it is checked on top of that. A recovering aircraft is the reachable worst case: it has
        // the speed a dive bought it and a sink that has not finished blending out.
        //
        // Reported against the sink rather than against the speed, for maxBoostMultiplier's own reason one
        // branch above — an operator who raised a speed ceiling meant it — and with the remedy named,
        // because a server that flies nothing takes the term out of the product by setting one key to zero.
        if (!Float.isNaN(maxSpeed) && !Float.isNaN(maxBoost) && !Float.isNaN(maxHeatSpeed)
                && !Float.isNaN(maxLocalStep) && !Float.isNaN(maxSink)
                && maxSpeed * maxBoost * maxHeatSpeed + maxSink > maxLocalStep) {
            checks.reject(file, "flight.maxStallSinkBlocksPerTick", "added to maxSpeedBlocksPerTick"
                    + " times maxBoostMultiplier times heat.maxSpeedMultiplier is "
                    + (maxSpeed * maxBoost * maxHeatSpeed + maxSink)
                    + " blocks per tick, which exceeds maxLocalStepBlocks, set to " + maxLocalStep
                    + ": an aircraft recovering from a stall at full speed would pay a scheduled teleport,"
                    + " which is the path that drops the vertical outright and would stop the recovery"
                    + " dead. Lower the sink, lower the speed, raise maxLocalStepBlocks — or, if nothing"
                    + " on this server flies, set flight.maxStallSinkBlocksPerTick to 0 and the term"
                    + " leaves this product entirely.");
        }
    }

    /**
     * Checks the four {@code flight.max*} ceilings of {@code vehicle.yml}.
     *
     * <h2>Four range checks and no pairs, which is what makes this the shortest check in the file</h2>
     * Every other group here has an inherited default to check each ceiling against — {@code physics.yml}'s
     * profile defaults, {@code vehicle.yml}'s own {@code terrain.<kind>*} half — and the flight half
     * deliberately has none: flight is a regime a plugin opts into rather than a coefficient a kind
     * inherits, so there is no {@code flight.flyerPitchRate} for a ceiling to be narrower than. See
     * {@link VehicleSettings#flightMaxPitchRateDegreesPerTick()}.
     *
     * <p>Zero is legal on all four and together they are {@code VehicleBounds.NO_FLIGHT}, which is a server
     * saying "nothing here flies" — the statement every configuration written before the flight layer made,
     * and the one the api turns into a refusal naming the key. The upper figures are input sanity and
     * nothing reads them to decide how an aircraft moves: the two angle rates share
     * {@link #MAX_BEARING_DEGREES} with {@code maxTurnRateDegreesPerTick} because they are the same
     * quantity on another axis, and the two blocks-per-tick figures share
     * {@link #MAX_VEHICLE_SPEED_BLOCKS_PER_TICK} with the speeds for the same reason.
     *
     * @param vehicle the loaded configuration
     * @param checks  the accumulator receiving the complaints
     * @return the validated stall-sink ceiling, which {@link #checkVehicle} needs for its one product
     */
    private static float checkFlight(
            @NotNull VehicleSettings vehicle,
            @NotNull ConfigChecks checks
    ) {
        final ConfigFile file = ConfigFile.VEHICLE;

        checks.inRange(file, "flight.maxPitchRateDegreesPerTick",
                vehicle.flightMaxPitchRateDegreesPerTick(), 0F, MAX_BEARING_DEGREES);
        checks.inRange(file, "flight.maxRollRateDegreesPerTick",
                vehicle.flightMaxRollRateDegreesPerTick(), 0F, MAX_BEARING_DEGREES);
        checks.inRange(file, "flight.maxSpeedCouplingBlocksPerTickSquared",
                vehicle.flightMaxSpeedCouplingBlocksPerTickSquared(), 0F,
                MAX_VEHICLE_SPEED_BLOCKS_PER_TICK);
        return checks.inRange(file, "flight.maxStallSinkBlocksPerTick",
                vehicle.flightMaxStallSinkBlocksPerTick(), 0F, MAX_VEHICLE_SPEED_BLOCKS_PER_TICK);
    }

    /**
     * Checks the two heat ceilings of {@code vehicle.yml}.
     *
     * <p>Separate from {@link #checkVehicle} because it is its own subject and because its first value is
     * needed by two <em>products</em> rather than on its own — the local one at the end of
     * {@link #checkVehicle} and the cross-file one in {@link #checkVehicleAgainstDriverBounds} — which is
     * why it is returned rather than merely checked.
     *
     * <p>Two keys and deliberately no more. The heat a motor response carries is a fraction clamped into
     * the unit range by the api, so no rate however absurd can teleport a vehicle, NaN anything or cost
     * one extra packet; a boost impulse is clamped by the same range, so every value above one is
     * identical to one; and a burst duration and a cooldown are a balance statement about one vehicle,
     * exactly as the drift's own minimum speed is. Each refusal is a proof rather than an omission, and
     * the file says so where an operator will read it.
     *
     * @param vehicle the loaded configuration
     * @param checks  the accumulator receiving the complaints
     * @return the heat speed ceiling, unclamped, or {@code NaN} if it was rejected
     */
    private static float checkMotor(@NotNull VehicleSettings vehicle, @NotNull ConfigChecks checks) {
        final ConfigFile file = ConfigFile.VEHICLE;
        // One rather than zero for both, by the same argument the boost floor uses: these bound
        // multipliers, so the identity is the floor, and a ceiling below it would refuse every profile
        // including one that declares no motor at all.
        final float maxHeatSpeed = checks.inRange(file, "heat.maxSpeedMultiplier",
                vehicle.heatMaxSpeedMultiplier(), 1F, MAX_VEHICLE_HEAT_SPEED_MULTIPLIER);
        checks.inRange(file, "heat.maxTorqueMultiplier", vehicle.heatMaxTorqueMultiplier(),
                1F, MAX_VEHICLE_HEAT_TORQUE_MULTIPLIER);
        return maxHeatSpeed;
    }

    /**
     * Checks the four rider-HUD keys of {@code vehicle.yml}.
     *
     * <p>Every one of them is about cost rather than behaviour, which is what makes them the operator's:
     * the engine performs the send, so the engine owns the packet. What a HUD <em>says</em> is the
     * consumer's own published template and is validated where it is mounted.
     *
     * <p>Note that the send rate is checked as a range and then applied as a <em>clamp</em> rather than a
     * refusal — a consumer asking for more is not wrong, it is expensive. The range here only catches a
     * file whose own ceiling is a misplaced decimal point.
     *
     * @param vehicle the loaded configuration
     * @param checks  the accumulator receiving the complaints
     */
    private static void checkHud(@NotNull VehicleSettings vehicle, @NotNull ConfigChecks checks) {
        final ConfigFile file = ConfigFile.VEHICLE;
        checks.above(file, "hud.maxSendsPerSecond", vehicle.hudMaxSendsPerSecond(),
                0F, MAX_VEHICLE_HUD_SENDS_PER_SECOND);
        // One rather than zero: a width ceiling of zero would not bound a line, it would drop every
        // contribution on the server. The switch is how a HUD is turned off.
        checks.inRange(file, "hud.maxLineWidth", vehicle.hudMaxLineWidth(),
                1, MAX_VEHICLE_HUD_LINE_WIDTH);
        // Zero IS legal here and is not the same as off: it refuses third-party contributions while a
        // consumer's own template keeps working, which is a configuration an operator might well want.
        checks.inRange(file, "hud.maxElements", vehicle.hudMaxElements(),
                0, MAX_VEHICLE_HUD_ELEMENTS);
    }

    /**
     * Checks the seating half of {@code vehicle.yml}.
     *
     * <p>Separate from {@link #checkVehicle} because it is a different subject with its own relationship:
     * the follow deadband has to stay <em>below</em> the carrier's step ceiling, or every displacement is
     * either ignored or teleported and a carrier is never moved in place at all — which looks like seats
     * that do not follow and costs a scheduled teleport per rider per tick when they do.
     *
     * <p>The carrier's entity type is checked only for being present. Whether it names a real type, and
     * whether that type is one the server would let a rider's client steer, is answered where an entity
     * can be named — this class is a pure validator and must not reach the platform. An unrecognised or
     * refused type leaves every seat unoccupiable and reported, which is a loud failure rather than a
     * silent one.
     *
     * <p>Every label may be blank. A blank line is how an operator removes it, which is the convention
     * every other template in this project follows; only a key with no value at all is refused, because
     * that is a file that means something the author did not write.
     *
     * @param vehicle the loaded configuration
     * @param checks  the accumulator receiving the complaints
     */
    private static void checkSeats(@NotNull VehicleSettings vehicle, @NotNull ConfigChecks checks) {
        final ConfigFile file = ConfigFile.VEHICLE;

        checks.text(file, "seatCarrierEntityType", vehicle.seatCarrierEntityType());
        checks.inRange(file, "seatCarrierOffsetYBlocks", vehicle.seatCarrierOffsetYBlocks(),
                -MAX_SEAT_CARRIER_OFFSET_BLOCKS, MAX_SEAT_CARRIER_OFFSET_BLOCKS);
        final float carrierStep = checks.above(file, "seatMaxCarrierStepBlocks",
                vehicle.seatMaxCarrierStepBlocks(), 0F, MAX_LOCAL_STEP_BLOCKS);
        final float deadband = checks.inRange(file, "seatFollowDeadbandBlocks",
                vehicle.seatFollowDeadbandBlocks(), 0F, MAX_LOCAL_STEP_BLOCKS);
        checks.below(file, "seatFollowDeadbandBlocks", deadband,
                file, "seatMaxCarrierStepBlocks", carrierStep);

        checks.inRange(file, "seatChartColumnGap", vehicle.seatChartColumnGap(),
                0, MAX_SEAT_CHART_COLUMN_GAP);
        checks.optionalText(file, "seatChartTop", vehicle.seatChartTop());
        checks.optionalText(file, "seatChartTitle", vehicle.seatChartTitle());
        checks.optionalText(file, "seatChartRowPrefix", vehicle.seatChartRowPrefix());
        checks.optionalText(file, "seatChartSeatCell", vehicle.seatChartSeatCell());
        checks.optionalText(file, "seatChartLocatorLabel", vehicle.seatChartLocatorLabel());
        checks.optionalText(file, "seatChartBoneLabel", vehicle.seatChartBoneLabel());
        checks.optionalText(file, "seatChartUnresolvedLabel", vehicle.seatChartUnresolvedLabel());
        checks.optionalText(file, "seatChartDriverLabel", vehicle.seatChartDriverLabel());
        checks.optionalText(file, "seatChartPassengerLabel", vehicle.seatChartPassengerLabel());
        checks.optionalText(file, "seatChartOffsetCell", vehicle.seatChartOffsetCell());
        checks.optionalText(file, "seatChartOnLocatorLabel", vehicle.seatChartOnLocatorLabel());
        checks.optionalText(file, "seatChartSummary", vehicle.seatChartSummary());
        checks.optionalText(file, "seatChartUnusableNote", vehicle.seatChartUnusableNote());
        checks.optionalText(file, "seatChartBottom", vehicle.seatChartBottom());
    }

    /**
     * Checks the terrain half of {@code vehicle.yml}: the six ceilings, and the per-kind defaults against
     * them.
     *
     * <h2>Why zero is legal for every ceiling and not for the blend floor</h2>
     * A ceiling of zero is a server saying "no vehicle here leans" — the statement
     * {@code VehicleBounds.NO_TERRAIN} made before these keys existed, and the only response it admits is
     * the inert one. A <em>blend</em> of zero is not a statement at all: the blend is the fraction of the
     * remaining difference a model closes each tick, so at zero it closes none of it and never arrives at
     * the angle it was asked for. The api refuses that at construction, so it is refused here with the
     * key named instead.
     *
     * <h2>Why the step duration's ceiling is the interpolation window's</h2>
     * Because it is one. A climb is applied as an interpolated transform, and the server re-sends an
     * entity's position unprompted every sixty ticks, restarting the client's countdown — so a climb
     * spread over more ticks than that can never complete. {@link #MAX_WINDOW_TICKS} is the same protocol
     * fact measured on the same thing.
     *
     * @param vehicle the loaded configuration
     * @param checks  the accumulator receiving the complaints
     */
    private static void checkTerrain(@NotNull VehicleSettings vehicle, @NotNull ConfigChecks checks) {
        final ConfigFile file = ConfigFile.VEHICLE;

        final float maxBank = checks.inRange(file, "terrain.maxBankDegrees",
                vehicle.terrainMaxBankDegrees(), 0F, MAX_TERRAIN_ANGLE_DEGREES);
        final float maxSlope = checks.inRange(file, "terrain.maxSlopePitchDegrees",
                vehicle.terrainMaxSlopePitchDegrees(), 0F, MAX_TERRAIN_ANGLE_DEGREES);
        final float maxAccelerationPitch = checks.inRange(file, "terrain.maxAccelerationPitchDegrees",
                vehicle.terrainMaxAccelerationPitchDegrees(), 0F, MAX_TERRAIN_ANGLE_DEGREES);
        final float maxStepHeight = checks.inRange(file, "terrain.maxStepHeightBlocks",
                vehicle.terrainMaxStepHeightBlocks(), 0F, MAX_TERRAIN_STEP_HEIGHT_BLOCKS);
        // One rather than zero: a climb takes at least the tick it is applied in, so a ceiling of zero
        // would admit no response at all rather than forbidding climbing — which is what a step height
        // of zero is for, and the two are not the same statement.
        final int maxStepDuration = checks.inRange(file, "terrain.maxStepDurationTicks",
                vehicle.terrainMaxStepDurationTicks(), 1, MAX_WINDOW_TICKS);
        final float minBlend = checks.above(file, "terrain.minAngleBlendPerTick",
                vehicle.terrainMinAngleBlendPerTick(), 0F, 1F);
        // One rather than an input-sanity figure, because the api refuses an efficiency above one by
        // name: a ceiling above it would be a permission no profile could ever use.
        final float maxLaunch = checks.inRange(file, "terrain.maxLaunchEfficiency",
                vehicle.terrainMaxLaunchEfficiency(), 0F, 1F);

        checkTerrainDefaults(vehicle, maxBank, maxSlope, maxAccelerationPitch, maxStepHeight,
                maxStepDuration, minBlend, maxLaunch, checks);
        checkTerrainSampling(vehicle, checks);
    }

    /**
     * Checks the six keys that decide how often a vehicle reads the ground, and how far.
     *
     * <p>A different subject from the angles above: these are about cost, not about behaviour. Two of the
     * bounds are worth more than a range check and are the reason this is its own method.
     *
     * <ul>
     *   <li><strong>The deadband is capped at one block</strong>, which is the probe's own look-ahead and
     *       therefore structure rather than taste. A vehicle that has moved a whole column is standing in
     *       the column its last reading called "ahead", so a larger deadband describes a reading that is
     *       not stale but simply about somewhere else — and the sampler overrides it regardless, which
     *       would make the key one an operator could set and watch do nothing.</li>
     *   <li><strong>The age must not be below the interval.</strong> The age is the override and is
     *       checked first, so an age under the interval fires on the first step past it and the deadband
     *       suppresses nothing: the file would then describe a saving the server does not make. Both keys
     *       are named in the complaint, because the fix is in whichever of the two the operator did not
     *       mean to leave where it was.</li>
     * </ul>
     *
     * @param vehicle the loaded configuration
     * @param checks  the accumulator receiving the complaints
     */
    private static void checkTerrainSampling(
            @NotNull VehicleSettings vehicle,
            @NotNull ConfigChecks checks
    ) {
        final ConfigFile file = ConfigFile.VEHICLE;

        // Zero is legal on all three thresholds and together they mean "read on every step", which is
        // what every vehicle did before these keys existed.
        checks.inRange(file, "terrain.sampleMoveDeadbandBlocks",
                vehicle.terrainSampleMoveDeadbandBlocks(), 0F, MAX_TERRAIN_SAMPLE_DEADBAND_BLOCKS);
        checks.inRange(file, "terrain.sampleTurnDeadbandDegrees",
                vehicle.terrainSampleTurnDeadbandDegrees(), 0F, MAX_TURN_DEADBAND_DEGREES);
        final int interval = checks.inRange(file, "terrain.sampleMinIntervalTicks",
                vehicle.terrainSampleMinIntervalTicks(), 0, MAX_TERRAIN_SAMPLE_INTERVAL_TICKS);
        final int maxAge = checks.inRange(file, "terrain.sampleMaxAgeTicks",
                vehicle.terrainSampleMaxAgeTicks(), 1, MAX_TERRAIN_SAMPLE_AGE_TICKS);
        checks.atMost(file, "terrain.sampleMinIntervalTicks", (float) interval,
                file, "terrain.sampleMaxAgeTicks", (float) maxAge);
        // One column is the floor because it is the grid unit: a probe that asks about no column ahead
        // reads the ground under the vehicle and learns nothing from it.
        checks.inRange(file, "terrain.maxProbeColumnsAhead",
                vehicle.terrainMaxProbeColumnsAhead(),
                pandastic.studio.models.internal.vehicle.TerrainSampling.NEAREST_COLUMN_ONLY,
                MAX_TERRAIN_PROBE_COLUMNS);
    }

    /**
     * Checks the terrain response each vehicle kind inherits, and checks each against the ceiling in the
     * same file it will be validated against.
     *
     * <p>The second half is the one worth having, and it is the reasoning {@link #checkProfileDefaults}
     * gives applied to a different file. A plugin is entitled to declare no terrain response at all — in
     * which case the response a vehicle of that kind gets is made entirely of these defaults and is then
     * validated against those ceilings. An operator who narrowed a ceiling past its own default has
     * therefore broken every vehicle of that kind on the server, and the only symptom without this check
     * is a refusal naming a value that appears nowhere in the plugin that asked for the vehicle.
     *
     * <p>Each complaint names the {@code terrain.<kind>*} key rather than the ceiling, for the reason
     * {@code defaultStrideLength} in {@code gait.yml} gives: an operator who edited a ceiling did so
     * deliberately, so the value that is wrong relative to the other is the default.
     *
     * <p>Only the terms a kind honours are checked, because only those have keys. There is no ground
     * acceleration pitch, and no slope or step for anything but a ground vehicle; see
     * {@link pandastic.studio.models.api.vehicle.VehicleKind}.
     *
     * @param vehicle              the loaded configuration
     * @param maxBank              the validated roll ceiling
     * @param maxSlope             the validated slope pitch ceiling
     * @param maxAccelerationPitch the validated acceleration pitch ceiling
     * @param maxStepHeight        the validated step ceiling
     * @param maxStepDuration      the validated climb duration ceiling
     * @param minBlend             the validated blend floor
     * @param maxLaunch            the validated launch ceiling
     * @param checks               the accumulator receiving the complaints
     */
    private static void checkTerrainDefaults(
            @NotNull VehicleSettings vehicle,
            float maxBank,
            float maxSlope,
            float maxAccelerationPitch,
            float maxStepHeight,
            int maxStepDuration,
            float minBlend,
            float maxLaunch,
            @NotNull ConfigChecks checks
    ) {
        final ConfigFile file = ConfigFile.VEHICLE;

        // Every angle is a magnitude: which way the model leans is the solver's, taken from the sign of
        // the input, so a negative figure here does not mirror a lean, it names no lean at all.
        final float groundBank = checks.inRange(file, "terrain.groundBankDegrees",
                vehicle.defaultGroundBankDegrees(), 0F, MAX_TERRAIN_ANGLE_DEGREES);
        final float groundSlope = checks.inRange(file, "terrain.groundSlopePitchDegrees",
                vehicle.defaultGroundSlopePitchDegrees(), 0F, MAX_TERRAIN_ANGLE_DEGREES);
        final float groundStepHeight = checks.inRange(file, "terrain.groundStepHeightBlocks",
                vehicle.defaultGroundStepHeightBlocks(), 0F, MAX_TERRAIN_STEP_HEIGHT_BLOCKS);
        // One rather than zero, and the api agrees: a step takes at least the tick it is applied in.
        // Zero blocks is how climbing is turned off; zero ticks is a duration nothing can mean.
        final int groundStepDuration = checks.inRange(file, "terrain.groundStepDurationTicks",
                vehicle.defaultGroundStepDurationTicks(), 1, MAX_WINDOW_TICKS);
        final float groundBlend = checks.above(file, "terrain.groundAngleBlendPerTick",
                vehicle.defaultGroundAngleBlendPerTick(), 0F, 1F);
        // Zero is the identity and the shipped value, so this range check exists for the operator who
        // turns the feature on: the api refuses anything outside [0, 1] by name, and a complaint naming
        // the key an operator edited is better than one naming a vehicle they have never heard of.
        final float groundLaunch = checks.inRange(file, "terrain.groundLaunchEfficiency",
                vehicle.defaultGroundLaunchEfficiency(), 0F, 1F);

        final float flyerBank = checks.inRange(file, "terrain.flyerBankDegrees",
                vehicle.defaultFlyerBankDegrees(), 0F, MAX_TERRAIN_ANGLE_DEGREES);
        final float flyerPitch = checks.inRange(file,
                "terrain.flyerAccelerationPitchDegrees",
                vehicle.defaultFlyerAccelerationPitchDegrees(), 0F, MAX_TERRAIN_ANGLE_DEGREES);
        final float flyerBlend = checks.above(file, "terrain.flyerAngleBlendPerTick",
                vehicle.defaultFlyerAngleBlendPerTick(), 0F, 1F);

        final float submarineBank = checks.inRange(file, "terrain.submarineBankDegrees",
                vehicle.defaultSubmarineBankDegrees(), 0F, MAX_TERRAIN_ANGLE_DEGREES);
        final float submarinePitch = checks.inRange(file,
                "terrain.submarineAccelerationPitchDegrees",
                vehicle.defaultSubmarineAccelerationPitchDegrees(), 0F, MAX_TERRAIN_ANGLE_DEGREES);
        final float submarineBlend = checks.above(file, "terrain.submarineAngleBlendPerTick",
                vehicle.defaultSubmarineAngleBlendPerTick(), 0F, 1F);

        final float boatBank = checks.inRange(file, "terrain.boatBankDegrees",
                vehicle.defaultBoatBankDegrees(), 0F, MAX_TERRAIN_ANGLE_DEGREES);
        final float boatPitch = checks.inRange(file, "terrain.boatAccelerationPitchDegrees",
                vehicle.defaultBoatAccelerationPitchDegrees(), 0F, MAX_TERRAIN_ANGLE_DEGREES);
        final float boatBlend = checks.above(file, "terrain.boatAngleBlendPerTick",
                vehicle.defaultBoatAngleBlendPerTick(), 0F, 1F);

        checkTerrainCeiling(checks, "terrain.groundBankDegrees", groundBank,
                "terrain.maxBankDegrees", maxBank);
        checkTerrainCeiling(checks, "terrain.flyerBankDegrees", flyerBank,
                "terrain.maxBankDegrees", maxBank);
        checkTerrainCeiling(checks, "terrain.submarineBankDegrees", submarineBank,
                "terrain.maxBankDegrees", maxBank);
        checkTerrainCeiling(checks, "terrain.boatBankDegrees", boatBank,
                "terrain.maxBankDegrees", maxBank);

        checkTerrainCeiling(checks, "terrain.groundSlopePitchDegrees", groundSlope,
                "terrain.maxSlopePitchDegrees", maxSlope);

        checkTerrainCeiling(checks, "terrain.flyerAccelerationPitchDegrees", flyerPitch,
                "terrain.maxAccelerationPitchDegrees", maxAccelerationPitch);
        checkTerrainCeiling(checks, "terrain.submarineAccelerationPitchDegrees",
                submarinePitch, "terrain.maxAccelerationPitchDegrees", maxAccelerationPitch);
        checkTerrainCeiling(checks, "terrain.boatAccelerationPitchDegrees", boatPitch,
                "terrain.maxAccelerationPitchDegrees", maxAccelerationPitch);

        checkTerrainCeiling(checks, "terrain.groundStepHeightBlocks", groundStepHeight,
                "terrain.maxStepHeightBlocks", maxStepHeight);
        // Both keys named, because an operator who forbade jumping on this server did so deliberately and
        // the figure that is wrong relative to the other is then the default.
        checkTerrainCeiling(checks, "terrain.groundLaunchEfficiency", groundLaunch,
                "terrain.maxLaunchEfficiency", maxLaunch);
        if (groundStepDuration > maxStepDuration) {
            checks.reject(file, "terrain.groundStepDurationTicks",
                    "must not exceed terrain.maxStepDurationTicks, which is " + maxStepDuration
                            + ", but is " + groundStepDuration + ": a ground vehicle whose profile"
                            + " declares no terrain response inherits this default and is then refused"
                            + " by that ceiling");
        }

        checkTerrainBlendFloor(checks, "terrain.groundAngleBlendPerTick", groundBlend,
                minBlend);
        checkTerrainBlendFloor(checks, "terrain.flyerAngleBlendPerTick", flyerBlend,
                minBlend);
        checkTerrainBlendFloor(checks, "terrain.submarineAngleBlendPerTick", submarineBlend,
                minBlend);
        checkTerrainBlendFloor(checks, "terrain.boatAngleBlendPerTick", boatBlend, minBlend);
    }

    /**
     * Checks one inherited terrain angle against the ceiling it will be validated against.
     *
     * @param checks   the accumulator receiving the complaints
     * @param key      the {@code terrain.<kind>*} key being checked
     * @param value    its loaded value
     * @param boundKey the key carrying the ceiling
     * @param bound    the ceiling
     */
    private static void checkTerrainCeiling(
            @NotNull ConfigChecks checks,
            @NotNull String key,
            float value,
            @NotNull String boundKey,
            float bound
    ) {
        if (Float.isNaN(value) || Float.isNaN(bound) || value <= bound) {
            return;
        }
        checks.reject(ConfigFile.VEHICLE, key, "must not exceed " + boundKey + ", which is " + bound
                + ", but is " + value + ": a vehicle of that kind whose profile declares no terrain"
                + " response inherits this default and is then refused by that ceiling");
    }

    /**
     * Checks one inherited blend against the floor it will be validated against.
     *
     * <p>Separate from {@link #checkTerrainCeiling} because the blend is the one terrain term whose
     * dangerous direction is downward: a model that closes too little of the remaining difference each
     * tick is still leaning into a turn that ended.
     *
     * @param checks the accumulator receiving the complaints
     * @param key    the {@code terrain.<kind>*} key being checked
     * @param value  its loaded value
     * @param floor  the slowest blend this server permits
     */
    private static void checkTerrainBlendFloor(
            @NotNull ConfigChecks checks,
            @NotNull String key,
            float value,
            float floor
    ) {
        if (Float.isNaN(value) || Float.isNaN(floor) || value >= floor) {
            return;
        }
        checks.reject(ConfigFile.VEHICLE, key, "must be at least terrain.minAngleBlendPerTick, which is "
                + floor + ", but is " + value + ": a vehicle of that kind whose profile declares no"
                + " terrain response inherits this default and is then refused by that floor");
    }

    /**
     * Checks {@code menu.yml}.
     *
     * <h2>What the numeric bounds are and are not</h2>
     * Most of them are input-sanity figures. Two are not, and the distinction matters because only one
     * kind can be loosened:
     * <ul>
     *   <li><strong>The element widths are a protocol bound.</strong> The client clamps a dialog
     *       element's width, so a larger value is a number it discards rather than a wider element.
     *       Refusing it means an operator hears about it instead of wondering why nothing changed.</li>
     *   <li><strong>The colour range is a protocol bound.</strong> A channel is one byte on the wire.
     *       Narrowing the range is a legitimate thing for a server to do; widening it past 255 asks for
     *       values that cannot be transmitted.</li>
     * </ul>
     *
     * <h2>Why the labels are checked at all</h2>
     * Because a blank one is invisible rather than wrong. An operator who deletes the Wear button's label
     * gets a button with no text on it and no indication of what happened, so the keys where blank is
     * <em>not</em> a legitimate value are refused here — and the ones where it is, which are the optional
     * lines and the tooltips, are checked only for the null a key-with-no-value reads back as.
     *
     * <h2>The material is the one key this file does not own</h2>
     * Its legal values are the server's, so it is resolved here rather than range-checked: a name no
     * material has, or one that is not an item, cannot become a thumbnail and the operator would
     * otherwise discover that as a missing picture.
     *
     * @param menu   the loaded configuration
     * @param checks the accumulator receiving the complaints
     */
    private static void checkMenu(@NotNull MenuSettings menu, @NotNull ConfigChecks checks) {
        final ConfigFile file = ConfigFile.MENU;

        checks.above(file, "session.timeoutSeconds", menu.sessionTimeoutSeconds(),
                0F, MAX_MENU_TIMEOUT_SECONDS);
        checks.inRange(file, "session.maxSessions", menu.sessionMaxSessions(), 1, MAX_MENU_SESSIONS);

        checkWidth(checks, "layout.bodyWidth", menu.layoutBodyWidth());
        checkWidth(checks, "layout.inputWidth", menu.layoutInputWidth());
        checkWidth(checks, "layout.buttonWidth", menu.layoutButtonWidth());
        checks.text(file, "layout.pageIndicator", menu.layoutPageIndicator());
        checks.text(file, "layout.nextPageLabel", menu.layoutNextPageLabel());
        checks.text(file, "layout.previousPageLabel", menu.layoutPreviousPageLabel());
        checks.text(file, "layout.backLabel", menu.layoutBackLabel());
        checks.text(file, "layout.closeLabel", menu.layoutCloseLabel());

        checkPickerMenu(menu, checks);
        checkAppearanceMenu(menu, checks);
        checkAnimationMenu(menu, checks);
    }

    /**
     * Checks the {@code picker.*} half of {@code menu.yml}.
     *
     * @param menu   the loaded configuration
     * @param checks the accumulator receiving the complaints
     */
    private static void checkPickerMenu(@NotNull MenuSettings menu, @NotNull ConfigChecks checks) {
        final ConfigFile file = ConfigFile.MENU;

        checks.text(file, "picker.title", menu.pickerTitle());
        checks.optionalText(file, "picker.heading", menu.pickerHeading());
        checks.inRange(file, "picker.pageSize", menu.pickerPageSize(), 1, MAX_MENU_PAGE_SIZE);
        checks.text(file, "picker.chooserLabel", menu.pickerChooserLabel());
        checks.text(file, "picker.emptyMessage", menu.pickerEmptyMessage());
        checks.text(file, "picker.wearLabel", menu.pickerWearLabel());
        checks.optionalText(file, "picker.wearTooltip", menu.pickerWearTooltip());
        checks.text(file, "picker.removeLabel", menu.pickerRemoveLabel());
        checks.optionalText(file, "picker.removeTooltip", menu.pickerRemoveTooltip());
        checks.text(file, "picker.refreshLabel", menu.pickerRefreshLabel());
        checks.optionalText(file, "picker.refreshTooltip", menu.pickerRefreshTooltip());
        checks.text(file, "picker.reloadLabel", menu.pickerReloadLabel());
        checks.optionalText(file, "picker.reloadTooltip", menu.pickerReloadTooltip());
        checks.text(file, "picker.appearanceLabel", menu.pickerAppearanceLabel());
        checks.text(file, "picker.animationsLabel", menu.pickerAnimationsLabel());
        checks.text(file, "picker.wornLine", menu.pickerWornLine());
        checks.text(file, "picker.nothingWornLine", menu.pickerNothingWornLine());
        checks.text(file, "picker.unknownModelMessage", menu.pickerUnknownModelMessage());
        checks.text(file, "picker.wornMessage", menu.pickerWornMessage());
        checks.text(file, "picker.removedMessage", menu.pickerRemovedMessage());
        checks.text(file, "picker.reloadedMessage", menu.pickerReloadedMessage());

        checkMaterial(checks, menu.pickerThumbnailMaterial());
        checks.optionalText(file, "picker.thumbnailItemModel", menu.pickerThumbnailItemModel());
        checks.inRange(file, "picker.thumbnailWidth", menu.pickerThumbnailWidth(),
                1, MAX_THUMBNAIL_EXTENT);
        checks.inRange(file, "picker.thumbnailHeight", menu.pickerThumbnailHeight(),
                1, MAX_THUMBNAIL_EXTENT);
        checks.optionalText(file, "picker.thumbnailDescription", menu.pickerThumbnailDescription());
    }

    /**
     * Checks the {@code appearance.*} half of {@code menu.yml}, including the three relationships inside
     * it.
     *
     * <p>The relationships are the only interesting part. A slider needs a range to have a handle at all,
     * a step larger than its range leaves the handle one position, and a default outside the range is a
     * state the screen can display and the player can never return to — which is what Reset would do to
     * them.
     *
     * @param menu   the loaded configuration
     * @param checks the accumulator receiving the complaints
     */
    private static void checkAppearanceMenu(@NotNull MenuSettings menu, @NotNull ConfigChecks checks) {
        final ConfigFile file = ConfigFile.MENU;

        checks.text(file, "appearance.title", menu.appearanceTitle());
        checks.optionalText(file, "appearance.heading", menu.appearanceHeading());
        checks.text(file, "appearance.glowLabel", menu.appearanceGlowLabel());
        checks.text(file, "appearance.redLabel", menu.appearanceRedLabel());
        checks.text(file, "appearance.greenLabel", menu.appearanceGreenLabel());
        checks.text(file, "appearance.blueLabel", menu.appearanceBlueLabel());
        checks.text(file, "appearance.channelLabelFormat", menu.appearanceChannelLabelFormat());
        checks.text(file, "appearance.scaleLabel", menu.appearanceScaleLabel());
        checks.text(file, "appearance.scaleLabelFormat", menu.appearanceScaleLabelFormat());
        checks.text(file, "appearance.physicsLabel", menu.appearancePhysicsLabel());
        checks.text(file, "appearance.firstPersonArmsLabel", menu.appearanceFirstPersonArmsLabel());
        checks.text(file, "appearance.applyLabel", menu.appearanceApplyLabel());
        checks.text(file, "appearance.resetLabel", menu.appearanceResetLabel());
        checks.text(file, "appearance.swatchGlyph", menu.appearanceSwatchGlyph());
        checks.text(file, "appearance.swatchLine", menu.appearanceSwatchLine());
        checks.optionalText(file, "appearance.swatchNote", menu.appearanceSwatchNote());
        checks.text(file, "appearance.appliedMessage", menu.appearanceAppliedMessage());
        checks.text(file, "appearance.resetMessage", menu.appearanceResetMessage());
        checks.text(file, "appearance.noModelMessage", menu.appearanceNoModelMessage());

        // Both ends are the byte a channel travels in, which is why this is a range test rather than a
        // ceiling: a floor above zero is a server forbidding near-black tints, and that is allowed.
        final int minChannel = checks.inRange(file, "appearance.minChannel", menu.appearanceMinChannel(),
                ModelAppearance.CHANNEL_FLOOR, ModelAppearance.CHANNEL_CEILING);
        final int maxChannel = checks.inRange(file, "appearance.maxChannel", menu.appearanceMaxChannel(),
                ModelAppearance.CHANNEL_FLOOR, ModelAppearance.CHANNEL_CEILING);
        if (minChannel >= maxChannel) {
            checks.reject(file, "appearance.minChannel", "must stay below appearance.maxChannel, which is "
                    + maxChannel + ", but is " + minChannel + ": a slider needs a range to have a handle");
        }
        checkStep(checks, "appearance.channelStep", menu.appearanceChannelStep(),
                maxChannel - (float) minChannel);

        final float minScale = checks.above(file, "appearance.minScale", menu.appearanceMinScale(),
                0F, COEFFICIENT_CEILING);
        final float maxScale = checks.above(file, "appearance.maxScale", menu.appearanceMaxScale(),
                0F, COEFFICIENT_CEILING);
        checks.below(file, "appearance.minScale", minScale, file, "appearance.maxScale", maxScale);
        checkStep(checks, "appearance.scaleStep", menu.appearanceScaleStep(), maxScale - minScale);

        checkChannelDefault(checks, "appearance.defaultRed", menu.appearanceDefaultRed(),
                minChannel, maxChannel);
        checkChannelDefault(checks, "appearance.defaultGreen", menu.appearanceDefaultGreen(),
                minChannel, maxChannel);
        checkChannelDefault(checks, "appearance.defaultBlue", menu.appearanceDefaultBlue(),
                minChannel, maxChannel);

        final float defaultScale = menu.appearanceDefaultScale();
        if (!Float.isNaN(defaultScale) && !Float.isNaN(minScale) && !Float.isNaN(maxScale)
                && (defaultScale < minScale || defaultScale > maxScale)) {
            checks.reject(file, "appearance.defaultScale", "must sit inside the slider range ["
                    + minScale + ", " + maxScale + "], but is " + defaultScale
                    + ": Reset would put the player somewhere the slider cannot return to");
        }
    }

    /**
     * Checks the {@code animation.*} half of {@code menu.yml}.
     *
     * @param menu   the loaded configuration
     * @param checks the accumulator receiving the complaints
     */
    private static void checkAnimationMenu(@NotNull MenuSettings menu, @NotNull ConfigChecks checks) {
        final ConfigFile file = ConfigFile.MENU;

        checks.text(file, "animation.title", menu.animationTitle());
        checks.optionalText(file, "animation.heading", menu.animationHeading());
        checks.inRange(file, "animation.pageSize", menu.animationPageSize(), 1, MAX_MENU_PAGE_SIZE);
        checks.text(file, "animation.emptyMessage", menu.animationEmptyMessage());
        checks.text(file, "animation.entryLabel", menu.animationEntryLabel());
        checks.optionalText(file, "animation.entryTooltip", menu.animationEntryTooltip());
        checks.text(file, "animation.stopLabel", menu.animationStopLabel());
        checks.optionalText(file, "animation.stopTooltip", menu.animationStopTooltip());
        checks.text(file, "animation.playedMessage", menu.animationPlayedMessage());
        checks.text(file, "animation.stoppedMessage", menu.animationStoppedMessage());
        checks.text(file, "animation.unknownAnimationMessage", menu.animationUnknownAnimationMessage());
        checks.text(file, "animation.noModelMessage", menu.animationNoModelMessage());
    }

    /**
     * Checks one dialog element width against the bound the client imposes.
     *
     * @param checks the accumulator receiving the complaints
     * @param key    the key being checked
     * @param width  the loaded width
     */
    private static void checkWidth(@NotNull ConfigChecks checks, @NotNull String key, int width) {
        if (width >= 1 && width <= MAX_DIALOG_ELEMENT_WIDTH) {
            return;
        }
        checks.reject(ConfigFile.MENU, key, "must be within [1, " + MAX_DIALOG_ELEMENT_WIDTH
                + "], but is " + width + ": the client clamps a wider element rather than drawing it,"
                + " so the extra width is discarded");
    }

    /**
     * Checks one slider's granularity against the range it spans.
     *
     * @param checks the accumulator receiving the complaints
     * @param key    the key being checked
     * @param step   the loaded step
     * @param range  the span of the slider
     */
    private static void checkStep(
            @NotNull ConfigChecks checks,
            @NotNull String key,
            float step,
            float range
    ) {
        if (Float.isNaN(range) || range <= 0F) {
            // The range is already rejected on its own keys; a derived complaint would only add noise,
            // and bounding a step by a negative range would produce a sentence nobody can act on.
            return;
        }
        // The ceiling is the span, because a step larger than the range leaves the handle one position.
        checks.above(ConfigFile.MENU, key, step, 0F, range);
    }

    /**
     * Checks one seeded colour channel against the range the sliders offer.
     *
     * @param checks the accumulator receiving the complaints
     * @param key    the {@code default*} key being checked
     * @param value  its loaded value
     * @param min    the slider floor
     * @param max    the slider ceiling
     */
    private static void checkChannelDefault(
            @NotNull ConfigChecks checks,
            @NotNull String key,
            int value,
            int min,
            int max
    ) {
        if (value >= min && value <= max) {
            return;
        }
        checks.reject(ConfigFile.MENU, key, "must sit inside the slider range [" + min + ", " + max
                + "], but is " + value
                + ": Reset would put the player somewhere the slider cannot return to");
    }

    /**
     * Checks that the thumbnail's material name could name a material.
     *
     * <h2>Why this is a shape test and not a lookup</h2>
     * Because the lookup is not available here, and making it available would cost more than it buys.
     * {@code Material.matchMaterial} initialises the server's registry, so calling it would make this
     * class — the one piece of the configuration layer with no disk, no clock and no plugin in it —
     * require a running server, and with it every test of every other file in this package.
     *
     * <p>So what is checked is the resource-location charset, which catches the mistakes a shape test
     * can catch: a name with a space in the middle, punctuation, an empty namespace. A <em>misspelled</em>
     * material passes here and is reported by the surface that fails to resolve it, once, at the point
     * where the registry is actually reachable.
     *
     * @param checks the accumulator receiving the complaints
     * @param name   the loaded material name
     */
    private static void checkMaterial(@NotNull ConfigChecks checks, @Nullable String name) {
        final String declared = checks.text(ConfigFile.MENU, "picker.thumbnailMaterial", name);
        if (declared.isEmpty()) {
            return;
        }
        // The same normalisation Bukkit applies before it parses a material name.
        if (!MATERIAL_NAME.matcher(declared.toLowerCase(Locale.ROOT).replace(' ', '_')).matches()) {
            checks.reject(ConfigFile.MENU, "picker.thumbnailMaterial",
                    "is not shaped like a material name: '" + declared
                            + "'. Write it as ITEM_FRAME or minecraft:item_frame.");
        }
    }

    /**
     * Checks {@code view.yml}, including the three relationships between its own keys.
     *
     * <h2>What the individual bounds are</h2>
     * The distances share one platform-derived ceiling and are otherwise only required to be positive,
     * because no single one of them is wrong on its own — a range of 200 blocks is extravagant rather
     * than incorrect. The two angles are the exception: a half-angle is meaningful only strictly inside
     * {@code (0, 90)}, and that is geometry rather than taste. See {@link #checkHalfAngle}.
     *
     * <h2>Why all three relationships are reported here</h2>
     * {@link pandastic.studio.models.internal.view.ViewSettings} refuses every one of them from its own
     * canonical constructor, and that is the backstop rather than the report. An exception out of a
     * record names the component and not the file and the key it was read from, and two of these three
     * are about a <em>product</em> of keys, so the number at fault belongs to none of them individually
     * — an operator shown "exitMarginBlocks must exceed 40.0" with a file that says 8 would be entirely
     * right not to believe it. So each complaint names every key involved and spells the arithmetic out.
     *
     * <h2>Deliberately no cross-file check</h2>
     * Unlike {@code vehicle.yml}, nothing in another file participates. The culling pass reads a
     * published snapshot and emits packets, which are region-independent, so its rate is not coupled to
     * the simulation loop's; a sample older than a pass is stale rather than incoherent, and the exit
     * margin is already proven against exactly how stale it can be.
     *
     * @param view   the loaded configuration
     * @param checks the accumulator receiving the complaints
     */
    private static void checkView(@NotNull ViewSettings view, @NotNull ConfigChecks checks) {
        final ConfigFile file = ConfigFile.VIEW;

        final double range = checks.above(file, "viewRangeBlocks", view.viewRangeBlocks(),
                0D, MAX_VIEW_DISTANCE_BLOCKS);
        final double near = checks.above(file, "nearRadiusBlocks", view.nearRadiusBlocks(),
                0D, MAX_VIEW_DISTANCE_BLOCKS);
        final double margin = checks.above(file, "exitMarginBlocks", view.exitMarginBlocks(),
                0D, MAX_VIEW_DISTANCE_BLOCKS);
        // Zero is legal for both: no third-person camera to allow for, and a model whose own radius is
        // always reported. Neither is a denominator anywhere.
        checks.inRange(file, "cameraOffsetBlocks", view.cameraOffsetBlocks(),
                0D, MAX_VIEW_DISTANCE_BLOCKS);
        checks.inRange(file, "defaultModelRadiusBlocks", view.defaultModelRadiusBlocks(),
                0D, MAX_VIEW_DISTANCE_BLOCKS);

        final double enter = checkHalfAngle(checks, "coneEnterDegrees", view.coneEnterDegrees());
        final double exit = checkHalfAngle(checks, "coneExitDegrees", view.coneExitDegrees());

        final double speed = checks.above(file, "maxViewerSpeedBlocksPerTick",
                view.maxViewerSpeedBlocksPerTick(), 0D, MAX_VIEWER_SPEED_BLOCKS_PER_TICK);
        final int interval = checks.inRange(file, "sampleIntervalTicks", view.sampleIntervalTicks(),
                1, MAX_SAMPLE_PERIOD_TICKS);
        checks.inRange(file, "spawnBudgetPerViewer", view.spawnBudgetPerViewer(),
                1, MAX_SPAWN_BUDGET_PER_VIEWER);

        checkNearInsideRange(checks, near, range);
        checkConeHysteresis(checks, enter, exit);
        checkMarginSurvivesSampling(checks, margin, speed, interval);
    }

    /**
     * Requires a half-angle to be strictly inside {@code (0, 90)} degrees.
     *
     * <p>Its own check rather than {@link ConfigChecks#above} because both ends are exclusive and the
     * upper one is not a preference: the angular test admits a model near the look axis in either
     * direction, so at 90 degrees the two halves of the bowtie meet and every direction is admitted. An
     * operator who sets a half-angle there has deleted the test rather than widened it, which is a
     * thing worth being told in a sentence.
     *
     * @param checks the accumulator receiving the complaint
     * @param key    the key being checked
     * @param value  the loaded value
     * @return {@code value}, unchanged
     */
    private static double checkHalfAngle(
            @NotNull ConfigChecks checks,
            @NotNull String key,
            double value
    ) {
        if (Double.isNaN(value)) {
            checks.reject(ConfigFile.VIEW, key, "is not a number");
            return value;
        }
        if (value <= 0D || value >= VIEW_CONE_LIMIT_DEGREES) {
            checks.reject(ConfigFile.VIEW, key, "must be greater than 0 and below "
                    + VIEW_CONE_LIMIT_DEGREES + " degrees but is " + value
                    + ": the angular test admits a model near the look axis in either direction, so at"
                    + " 90 the two halves meet and every direction is inside - which is the same as"
                    + " having no angular test at all.");
        }
        return value;
    }

    /**
     * Requires the omnidirectional zone to leave room for the angular test.
     *
     * @param checks the accumulator receiving the complaint
     * @param near   the loaded near radius
     * @param range  the loaded view range
     */
    private static void checkNearInsideRange(
            @NotNull ConfigChecks checks,
            double near,
            double range
    ) {
        if (!isUsableDistance(near) || !isUsableDistance(range)) {
            // Already rejected on its own key; a derived complaint would only add noise.
            return;
        }
        if (near < range) {
            return;
        }
        checks.reject(ConfigFile.VIEW, "nearRadiusBlocks", "must stay inside viewRangeBlocks, which is "
                + range + ", but is " + near + ": everything the range admits would then be inside the"
                + " omnidirectional zone and the angular test could never run, so the direction keys"
                + " would do nothing.");
    }

    /**
     * Requires the exit angle to be wider than the enter angle.
     *
     * @param checks the accumulator receiving the complaint
     * @param enter  the loaded enter half-angle
     * @param exit   the loaded exit half-angle
     */
    private static void checkConeHysteresis(
            @NotNull ConfigChecks checks,
            double enter,
            double exit
    ) {
        if (!isUsableHalfAngle(enter) || !isUsableHalfAngle(exit)) {
            // Already rejected on its own key; a derived complaint would only add noise.
            return;
        }
        if (enter < exit) {
            return;
        }
        checks.reject(ConfigFile.VIEW, "coneEnterDegrees", "must stay below coneExitDegrees, which is "
                + exit + ", but is " + enter + ": with no angular hysteresis a model sitting on the"
                + " boundary is taken away and handed back on alternate passes, and every hand-back"
                + " re-sends every bone.");
    }

    /**
     * Requires the distance hysteresis band to be wider than a viewer's reach between two samples.
     *
     * <p>The anti-flap guarantee, and the one relationship in this file that is about a product rather
     * than a pair. A viewer who can cross the whole band between two samples gets no hysteresis at all:
     * inside on one pass, outside on the next, with a full respawn of every bone per flip. The symptom
     * is a model that strobes while somebody runs past it, which looks like a rendering fault rather
     * than like a configuration one.
     *
     * <p>Reported against the margin because that is the key whose job is to be large enough, and with
     * every term spelled out because the figure at fault is in none of the three keys.
     *
     * @param checks   the accumulator receiving the complaint
     * @param margin   the loaded exit margin
     * @param speed    the loaded assumed viewer speed
     * @param interval the loaded sampling interval
     */
    private static void checkMarginSurvivesSampling(
            @NotNull ConfigChecks checks,
            double margin,
            double speed,
            int interval
    ) {
        if (!isUsableDistance(margin) || !isUsableDistance(speed) || interval < 1) {
            // Already rejected on its own key; a derived complaint would only add noise.
            return;
        }
        final double reach = speed * interval;
        if (margin > reach) {
            return;
        }
        checks.reject(ConfigFile.VIEW, "exitMarginBlocks", "is " + margin
                + " blocks, which does not exceed the " + reach + " blocks a viewer covers between two"
                + " samples at maxViewerSpeedBlocksPerTick " + speed + " over sampleIntervalTicks "
                + interval + ": the hysteresis band could be crossed between samples, so a model would"
                + " flip on and off while somebody runs past it and every flip re-sends every bone."
                + " Raise exitMarginBlocks, lower sampleIntervalTicks, or lower"
                + " maxViewerSpeedBlocksPerTick.");
    }

    /**
     * Whether a positive quantity from {@code view.yml} is worth deriving a second complaint from.
     *
     * <p>Every relationship in that file is between values that are already required to be finite and
     * positive on their own keys, so one that is not has produced a diagnostic the operator will read
     * first. A second complaint derived from it would name a key that is not at fault.
     *
     * @param value the loaded value
     * @return {@code true} when the value passed its own check
     */
    private static boolean isUsableDistance(double value) {
        return !Double.isNaN(value) && value > 0D;
    }

    /**
     * Whether a half-angle from {@code view.yml} is worth deriving a second complaint from.
     *
     * @param degrees the loaded value
     * @return {@code true} when the angle is strictly inside the legal interval
     */
    private static boolean isUsableHalfAngle(double degrees) {
        return !Double.isNaN(degrees) && degrees > 0D && degrees < VIEW_CONE_LIMIT_DEGREES;
    }

    /**
     * Checks {@code binding.yml}.
     *
     * <p>One key, and the floor on it is a platform constraint rather than a preference: the entity
     * scheduler treats any period below one tick as one, so a file saying zero would configure a value
     * that is not the value that runs. Refusing it is what keeps the configured number and the scheduled
     * number the same number.
     *
     * <p>No cross-file check, deliberately. A sampling period longer than the simulation's step means the
     * simulation reads a sample that is a few ticks old, which is the trade the key exists to offer — not
     * an incoherent combination, and the same reasoning that keeps the decoration driver's rate
     * un-cross-checked against the loop.
     *
     * @param binding the loaded configuration
     * @param checks  the accumulator receiving the complaints
     */
    private static void checkBinding(@NotNull BindingSettings binding, @NotNull ConfigChecks checks) {
        checks.inRange(ConfigFile.BINDING, "samplePeriodTicks", binding.samplePeriodTicks(),
                1, MAX_SAMPLE_PERIOD_TICKS);
    }

    /**
     * Checks {@code command.yml}.
     *
     * <h2>Only text, and only presence</h2>
     * There is no number in this file and nothing to put a range on, so every check is one of the two
     * text checks — which is the whole asymmetry worth pinning down. Four of the lines are the command's
     * <em>only</em> answer to whoever typed it, so blanking one produces a command that silently appears
     * to do nothing; those are refused with the key named. The other three are lines an operator may
     * legitimately not want, and emptying a key is how they turn one off, so for those only a key that
     * is present with no value at all is refused.
     *
     * <p>The MiniMessage templates themselves are not parsed here. A malformed tag renders as literal
     * text rather than throwing, and this class deliberately knows nothing about Adventure — see
     * {@link #menuSettings}, which makes the same choice for the same reason.
     *
     * @param command the loaded configuration
     * @param checks  the accumulator receiving the complaints
     */
    private static void checkCommand(@NotNull CommandSettings command, @NotNull ConfigChecks checks) {
        final ConfigFile file = ConfigFile.COMMAND;

        checks.text(file, "menu.notPlayerMessage", command.menuNotPlayerMessage());
        checks.optionalText(file, "reload.startedMessage", command.reloadStartedMessage());
        checks.text(file, "reload.appliedMessage", command.reloadAppliedMessage());
        checks.optionalText(file, "reload.rebuildMessage", command.reloadRebuildMessage());
        checks.text(file, "reload.refusedMessage", command.reloadRefusedMessage());
        checks.text(file, "reload.diagnosticLine", command.reloadDiagnosticLine());
        checks.text(file, "reload.busyMessage", command.reloadBusyMessage());
        checks.text(file, "reload.failedMessage", command.reloadFailedMessage());
        checkCommandStatus(command, checks);
    }

    /**
     * Checks the {@code status.*} section of {@code command.yml}.
     *
     * <h2>Every template is optional, and only the column gap is a number</h2>
     * Unlike the reload section, which refuses a blank where the line is the command's <em>only</em>
     * answer, nothing in a status report is load-bearing on its own: emptying a part label hides one row
     * of a table that still has a summary, and emptying every template is how an operator turns a report
     * off without taking away the permission. So each one is only refused for being present with no
     * value at all, which is a shape of edit rather than an opinion.
     *
     * <p>Split out of {@link #checkCommand} because this section alone is more keys than every other
     * command line put together, and a sixty-line method that is two unrelated halves is harder to audit
     * than two methods.
     *
     * @param command the loaded configuration
     * @param checks  the accumulator receiving the complaints
     */
    private static void checkCommandStatus(
            @NotNull CommandSettings command,
            @NotNull ConfigChecks checks
    ) {
        final ConfigFile file = ConfigFile.COMMAND;

        checks.inRange(file, "status.box.columnGap", command.statusBoxColumnGap(),
                0, MAX_STATUS_COLUMN_GAP);
        checks.optionalText(file, "status.box.top", command.statusBoxTop());
        checks.optionalText(file, "status.box.rowPrefix", command.statusBoxRowPrefix());
        checks.optionalText(file, "status.box.bottom", command.statusBoxBottom());

        checks.optionalText(file, "status.health.title", command.statusHealthTitle());
        checks.optionalText(file, "status.health.partCell", command.statusHealthPartCell());
        checks.optionalText(file, "status.health.stateOk", command.statusHealthStateOk());
        checks.optionalText(file, "status.health.stateDegraded", command.statusHealthStateDegraded());
        checks.optionalText(file, "status.health.stateDown", command.statusHealthStateDown());
        checks.optionalText(file, "status.health.verdictHealthy", command.statusHealthVerdictHealthy());
        checks.optionalText(file, "status.health.verdictDegraded", command.statusHealthVerdictDegraded());
        checks.optionalText(file, "status.health.verdictFaulted", command.statusHealthVerdictFaulted());
        checks.optionalText(file, "status.health.partRenderer", command.statusHealthPartRenderer());
        checks.optionalText(file, "status.health.partConfiguration",
                command.statusHealthPartConfiguration());
        checks.optionalText(file, "status.health.partRigs", command.statusHealthPartRigs());
        checks.optionalText(file, "status.health.partSimulation", command.statusHealthPartSimulation());
        checks.optionalText(file, "status.health.partDrivers", command.statusHealthPartDrivers());
        checks.optionalText(file, "status.health.partAi", command.statusHealthPartAi());
        checks.optionalText(file, "status.health.partInput", command.statusHealthPartInput());
        checks.optionalText(file, "status.health.rendererActive", command.statusHealthRendererActive());
        checks.optionalText(file, "status.health.rendererMissing", command.statusHealthRendererMissing());
        checks.optionalText(file, "status.health.configurationLive",
                command.statusHealthConfigurationLive());
        checks.optionalText(file, "status.health.configurationTrouble",
                command.statusHealthConfigurationTrouble());
        checks.optionalText(file, "status.health.rigsLoaded", command.statusHealthRigsLoaded());
        checks.optionalText(file, "status.health.loopRunning", command.statusHealthLoopRunning());
        checks.optionalText(file, "status.health.loopStopped", command.statusHealthLoopStopped());
        checks.optionalText(file, "status.health.loopRedispatch", command.statusHealthLoopRedispatch());
        checks.optionalText(file, "status.health.aiActive", command.statusHealthAiActive());
        checks.optionalText(file, "status.health.aiUnavailable", command.statusHealthAiUnavailable());
        checks.optionalText(file, "status.health.inputActive", command.statusHealthInputActive());
        checks.optionalText(file, "status.health.inputDegraded", command.statusHealthInputDegraded());
        checks.optionalText(file, "status.health.summary", command.statusHealthSummary());
        checks.optionalText(file, "status.health.gapLine", command.statusHealthGapLine());
        checks.optionalText(file, "status.health.gapEmissionMetrics",
                command.statusHealthGapEmissionMetrics());
        checks.optionalText(file, "status.health.gapRigDiagnostics",
                command.statusHealthGapRigDiagnostics());

        checks.optionalText(file, "status.statistics.title", command.statusStatisticsTitle());
        checks.optionalText(file, "status.statistics.metricCell", command.statusStatisticsMetricCell());
        checks.optionalText(file, "status.statistics.valueCell", command.statusStatisticsValueCell());
        checks.optionalText(file, "status.statistics.noteCell", command.statusStatisticsNoteCell());
        checks.optionalText(file, "status.statistics.metricModels",
                command.statusStatisticsMetricModels());
        checks.optionalText(file, "status.statistics.metricDecorations",
                command.statusStatisticsMetricDecorations());
        checks.optionalText(file, "status.statistics.metricVehicles",
                command.statusStatisticsMetricVehicles());
        checks.optionalText(file, "status.statistics.metricRegistered",
                command.statusStatisticsMetricRegistered());
        checks.optionalText(file, "status.statistics.metricSimulations",
                command.statusStatisticsMetricSimulations());
        checks.optionalText(file, "status.statistics.metricDrivers",
                command.statusStatisticsMetricDrivers());
        checks.optionalText(file, "status.statistics.metricRigs", command.statusStatisticsMetricRigs());
        checks.optionalText(file, "status.statistics.metricRigBones",
                command.statusStatisticsMetricRigBones());
        checks.optionalText(file, "status.statistics.metricPosedBones",
                command.statusStatisticsMetricPosedBones());
        checks.optionalText(file, "status.statistics.metricSimulationRate",
                command.statusStatisticsMetricSimulationRate());
        checks.optionalText(file, "status.statistics.metricEmissionRate",
                command.statusStatisticsMetricEmissionRate());
        checks.optionalText(file, "status.statistics.metricTransformRate",
                command.statusStatisticsMetricTransformRate());
        checks.optionalText(file, "status.statistics.metricInputBindings",
                command.statusStatisticsMetricInputBindings());
        checks.optionalText(file, "status.statistics.metricInputIssues",
                command.statusStatisticsMetricInputIssues());
        checks.optionalText(file, "status.statistics.noteVehicleEntries",
                command.statusStatisticsNoteVehicleEntries());
        checks.optionalText(file, "status.statistics.noteEmissionWindow",
                command.statusStatisticsNoteEmissionWindow());
        checks.optionalText(file, "status.statistics.noteTransformRate",
                command.statusStatisticsNoteTransformRate());
        checks.optionalText(file, "status.statistics.noteRedispatchPending",
                command.statusStatisticsNoteRedispatchPending());
        checks.optionalText(file, "status.statistics.summary", command.statusStatisticsSummary());
    }

    /**
     * Checks {@code input.yml}.
     *
     * <p>Every bound here is an input-sanity ceiling rather than a derived limit: nothing in the input
     * layer reads them to decide how a gesture is judged, they only catch a misplaced decimal point.
     * The one genuine floor is that none of the windows may be zero — a zero double-tap window can
     * never match and a zero repeat interval dispatches on every publication, so zero is a different
     * behaviour rather than a weaker setting, and the value type refuses it too.
     *
     * <p>No key here is a statement about another file. The input layer's windows are compared against
     * a monotonic clock rather than against the simulation's rate or the emission cadence, so there is
     * nothing cross-file to enforce — which is worth saying, because every other timing value in this
     * project has such a relationship.
     *
     * @param input  the loaded configuration
     * @param checks the accumulator receiving the complaints
     */
    private static void checkInput(@NotNull InputSettings input, @NotNull ConfigChecks checks) {
        final ConfigFile file = ConfigFile.INPUT;

        checks.inRange(file, "doubleTapWindowMillis", input.doubleTapWindowMillis(),
                1, MAX_INPUT_WINDOW_MILLIS);
        checks.inRange(file, "holdThresholdMillis", input.holdThresholdMillis(),
                1, MAX_INPUT_WINDOW_MILLIS);
        checks.inRange(file, "repeatIntervalMillis", input.repeatIntervalMillis(),
                1, MAX_INPUT_WINDOW_MILLIS);
        checks.inRange(file, "actionPulseVisibilityMillis", input.actionPulseVisibilityMillis(),
                1, MAX_INPUT_WINDOW_MILLIS);

        checks.inRange(file, "maxBindings", input.maxBindings(), 1, MAX_INPUT_BINDINGS);
        checks.inRange(file, "faultLogIntervalSeconds", input.faultLogIntervalSeconds(), 0F,
                MAX_DURATION_SECONDS);
        checks.inRange(file, "faultsBeforeDisable", input.faultsBeforeDisable(), 1, 1_000);
    }

    /**
     * Checks {@code boss.yml}, every key on its own and the three relationships inside the file.
     *
     * <p>The three in-file relationships are the ones no single key's own range could catch:
     *
     * <ul>
     *   <li><strong>Check C.</strong> {@code minHitCooldownTicks ≤ defaultHitCooldownTicks ≤
     *       maxHitCooldownTicks} — the {@code minSensorPeriodTicks}/{@code maxSensorPeriodTicks} precedent,
     *       plus the default being <em>inside</em> its own pair, which {@code ai.yml} has no equivalent of
     *       because it has no default. Without it a boss that states no cooldown is refused by the very
     *       bounds that supplied its value, which reads as a bug in this plugin rather than in the
     *       file.</li>
     *   <li><strong>Check B.</strong> {@code maxTelegraphTicks + maxRecoveryTicks ≤
     *       maxAttackCooldownTicks}. If the wind-up plus the recovery exceed the cooldown, the cooldown is
     *       never the binding constraint and the configured number is not the number in force.</li>
     *   <li><strong>Check E.</strong> {@code minPlayerHealthExponent ≤ maxPlayerHealthExponent} —
     *       {@code AiBounds}' own "a set of bounds that cannot admit any plan at all" check, which here
     *       would leave no legal roster exponent and refuse every boss with a message about the boss.</li>
     * </ul>
     *
     * <p>The remaining two of the five live in {@link #checkAcrossFiles}, because they span files.
     *
     * @param boss   the loaded configuration
     * @param checks the accumulator receiving the complaints
     */
    private static void checkBoss(@NotNull BossSettings boss, @NotNull ConfigChecks checks) {
        final ConfigFile file = ConfigFile.BOSS;

        checks.above(file, "maxBasePool", boss.maxBasePool(), 0.0D, MAX_BOSS_POOL);
        checks.inRange(file, "maxLevel", boss.maxLevel(), 1, 10_000);
        checks.inRange(file, "maxLevelHealthGrowth", boss.maxLevelHealthGrowth(), 0.0D,
                COEFFICIENT_CEILING);
        checks.inRange(file, "maxPlayerHealthGrowth", boss.maxPlayerHealthGrowth(), 0.0D,
                COEFFICIENT_CEILING);

        // Check E, and the floor's own reason: at 0 the roster factor is a constant and below 0 it inverts,
        // so a bigger party would get a smaller boss. The floor key is where that is enforced; this pair is
        // where a configuration that leaves no legal exponent at all is caught.
        final double minExponent = checks.inRange(file, "minPlayerHealthExponent",
                boss.minPlayerHealthExponent(), 0.0D, COEFFICIENT_CEILING);
        final double maxExponent = checks.inRange(file, "maxPlayerHealthExponent",
                boss.maxPlayerHealthExponent(), 0.0D, COEFFICIENT_CEILING);
        if (!Double.isNaN(minExponent) && !Double.isNaN(maxExponent) && minExponent > maxExponent) {
            checks.reject(file, "minPlayerHealthExponent", "is " + minExponent + ", which exceeds"
                    + " maxPlayerHealthExponent, set to " + maxExponent + ": that leaves no legal roster"
                    + " exponent at all, so every boss would be refused with a message about the boss"
                    + " rather than about this file.");
        }

        checks.above(file, "maxArenaRadiusBlocks", boss.maxArenaRadiusBlocks(), 0.0D,
                MAX_ARENA_RADIUS_BLOCKS);
        checks.inRange(file, "rosterGraceTicks", boss.rosterGraceTicks(), 0, 20 * 60 * 10);

        // Check C. The default has to be inside its own pair, or a boss that states no cooldown is refused
        // by the bounds this same file supplied.
        final int minCooldown = checks.inRange(file, "minHitCooldownTicks",
                boss.minHitCooldownTicks(), 0, 20 * 60);
        final int maxCooldown = checks.inRange(file, "maxHitCooldownTicks",
                boss.maxHitCooldownTicks(), 0, 20 * 60);
        final int defaultCooldown = checks.inRange(file, "defaultHitCooldownTicks",
                boss.defaultHitCooldownTicks(), 0, 20 * 60);
        if (minCooldown > maxCooldown) {
            checks.reject(file, "minHitCooldownTicks", "is " + minCooldown + ", which exceeds"
                    + " maxHitCooldownTicks, set to " + maxCooldown + ": that leaves no legal per-attacker"
                    + " cooldown at all.");
        } else if (defaultCooldown < minCooldown || defaultCooldown > maxCooldown) {
            checks.reject(file, "defaultHitCooldownTicks", "is " + defaultCooldown + ", outside the ["
                    + minCooldown + ", " + maxCooldown + "] that minHitCooldownTicks and"
                    + " maxHitCooldownTicks describe: a boss that states no cooldown of its own would be"
                    + " refused by the very bounds this file gave it.");
        }

        checks.inRange(file, "maxVanillaToBossDamage", boss.maxVanillaToBossDamage(), 1.0D,
                COEFFICIENT_CEILING);
        checks.inRange(file, "maxRecoveryVulnerability", boss.maxRecoveryVulnerability(), 1.0D,
                COEFFICIENT_CEILING);

        checks.inRange(file, "maxPhases", boss.maxPhases(), 1, 256);
        checks.inRange(file, "maxAttacksPerPhase", boss.maxAttacksPerPhase(), 1, 256);
        final int minAttackCooldown = checks.inRange(file, "minAttackCooldownTicks",
                boss.minAttackCooldownTicks(), 0, 20 * 60 * 60);
        final int maxAttackCooldown = checks.inRange(file, "maxAttackCooldownTicks",
                boss.maxAttackCooldownTicks(), 0, 20 * 60 * 60);
        if (minAttackCooldown > maxAttackCooldown) {
            checks.reject(file, "minAttackCooldownTicks", "is " + minAttackCooldown + ", which exceeds"
                    + " maxAttackCooldownTicks, set to " + maxAttackCooldown + ": that leaves no legal"
                    + " attack cooldown at all.");
        }
        final int maxTelegraph = checks.inRange(file, "maxTelegraphTicks",
                boss.maxTelegraphTicks(), 0, 20 * 60 * 10);
        final int maxRecovery = checks.inRange(file, "maxRecoveryTicks",
                boss.maxRecoveryTicks(), 0, 20 * 60 * 10);

        // Check B. Reported with the sum spelled out rather than through the plain two-value check, because
        // the number that is too large belongs to no key on its own.
        final long busiest = (long) maxTelegraph + maxRecovery;
        if (busiest > maxAttackCooldown) {
            checks.reject(file, "maxTelegraphTicks", "plus maxRecoveryTicks is " + busiest
                    + " ticks, which exceeds maxAttackCooldownTicks, set to " + maxAttackCooldown
                    + ": a boss is busy for the whole wind-up and the whole recovery, so the cooldown"
                    + " would never be the binding constraint and the configured cooldown would not be"
                    + " the number in force. Lower the telegraph, lower the recovery, or raise the"
                    + " cooldown ceiling.");
        }

        checks.inRange(file, "maxAttackPoolFractionCost", boss.maxAttackPoolFractionCost(), 0.0D, 1.0D);
        checks.inRange(file, "stepPeriodTicks", boss.stepPeriodTicks(), 1, 20 * 60);

        checks.inRange(file, "maxLiveModelledProjectilesPerBoss",
                boss.maxLiveModelledProjectilesPerBoss(), 0, 1_024);
        checks.inRange(file, "maxLiveVanillaProjectilesPerBoss",
                boss.maxLiveVanillaProjectilesPerBoss(), 0, 1_024);
        checks.inRange(file, "maxProjectileLifetimeTicks", boss.maxProjectileLifetimeTicks(), 1,
                20 * 60 * 10);
        checks.inRange(file, "maxLiveSummonsPerBoss", boss.maxLiveSummonsPerBoss(), 0, 1_024);
        checks.inRange(file, "maxSummonSpreadBlocks", boss.maxSummonSpreadBlocks(), 0.0D,
                MAX_ARENA_RADIUS_BLOCKS);
        checks.inRange(file, "summonSpawnBudgetPerStep", boss.summonSpawnBudgetPerStep(), 1, 1_024);

        checks.inRange(file, "faultLogIntervalSeconds", boss.faultLogIntervalSeconds(), 0F,
                MAX_DURATION_SECONDS);
        checks.inRange(file, "faultsBeforeDisable", boss.faultsBeforeDisable(), 1, 1_000);
    }

    /**
     * Checks {@code animation.yml}, every key on its own and nothing across files.
     *
     * <h2>Why there is no cross-file check here, which is a decision rather than an omission</h2>
     * The obvious candidate is {@code maxBoneStateTransitionsPerSecond} against {@code render.yml}'s
     * {@code emissionHz}, since the default's derivation is that eight sits under ten. It is deliberately
     * <strong>not</strong> an invariant: the two rates do not measure the same thing — one is a per-model
     * metadata update and the other is a packet per dirty bone — so the comparison justifies the default's
     * magnitude without bounding anything. Making it a refusal would mean an operator who lowered
     * {@code emissionHz} to save bandwidth got {@code animation.yml} refused at them for a file they had not
     * touched, which is the shape of complaint {@code checkViewerRateCoherence} exists to produce only where
     * something would genuinely break.
     *
     * <p>Note also the two ramps: the pair being longer than an animation's own duration is a real problem,
     * and it is checked <em>per animation by the loader</em> rather than here, because the duration is the
     * file's and these two are only the default a file inherits.
     *
     * @param animation the loaded configuration
     * @param checks    the accumulator receiving the complaints
     */
    private static void checkAnimation(
            @NotNull AnimationSettings animation,
            @NotNull ConfigChecks checks
    ) {
        final ConfigFile file = ConfigFile.ANIMATION;

        checks.inRange(file, "blendInTicks", animation.blendInTicks(), 0, MAX_BLEND_TICKS);
        checks.inRange(file, "blendOutTicks", animation.blendOutTicks(), 0, MAX_BLEND_TICKS);

        checks.inRange(file, "maxTracksPerAnimation", animation.maxTracksPerAnimation(), 1,
                MAX_ANIMATION_ELEMENTS);
        checks.inRange(file, "maxKeyframesPerChannel", animation.maxKeyframesPerChannel(), 1,
                MAX_ANIMATION_ELEMENTS);
        checks.inRange(file, "maxConcurrentAnimations", animation.maxConcurrentAnimations(), 1,
                MAX_CONCURRENT_ANIMATIONS);
        // Zero is legal and is the honest way to forbid the stepped channels server-wide; see the key.
        checks.inRange(file, "maxBoneStateTransitionsPerSecond",
                animation.maxBoneStateTransitionsPerSecond(), 0,
                MAX_BONE_STATE_TRANSITIONS_PER_SECOND);
    }

    /**
     * Checks the invariants that span two files, and the one that spans a platform fact.
     *
     * <p>The odd one out is {@link #checkLaunchAgainstUnsafeVelocity}, whose four keys are all in
     * {@code vehicle.yml} and whose ceiling is the server's own. It lives here rather than in
     * {@link #checkTerrain} because what makes it hard to find is the same thing: it is a
     * <em>product</em> of keys from two unrelated halves of a file, so no single key's own range check
     * could ever catch it, which is exactly the property every other check in this method has.
     *
     * @param physics    the loaded {@code physics.yml}
     * @param render     the loaded {@code render.yml}
     * @param simulation the loaded {@code simulation.yml}
     * @param vehicle    the loaded {@code vehicle.yml}
     * @param boss       the loaded {@code boss.yml}
     * @param view       the loaded {@code view.yml}
     * @param checks     the accumulator receiving the complaints
     */
    private static void checkAcrossFiles(
            @NotNull PhysicsSettings physics,
            @NotNull RenderSettings render,
            @NotNull SimulationSettings simulation,
            @NotNull VehicleSettings vehicle,
            @NotNull BossSettings boss,
            @NotNull ViewSettings view,
            @NotNull ConfigChecks checks
    ) {
        checkVehicleAgainstDriverBounds(vehicle, simulation, checks);
        checkLaunchAgainstUnsafeVelocity(vehicle, checks);
        checkOneHitCannotKillAnyBoss(boss, checks);
        checkGraceWindowContainsARosterSample(boss, view, checks);

        // A rig the solver has declared settled must be a rig the renderer declares silent. With the
        // thresholds the other way round, the last few substeps of float noise stay above the
        // renderer's epsilon forever and a motionless model emits packets for the rest of its life.
        checks.atMost(ConfigFile.PHYSICS, "restEpsilonRadians", physics.restEpsilonRadians(),
                ConfigFile.RENDER, "boneDirtyEpsilonRadians", render.boneDirtyEpsilonRadians());

        checkRateCoherence(render.emissionHz(), simulation.loopRateHz(), checks);
    }

    /**
     * Cross-file check <strong>A</strong>: that no single swing can kill any boss this file admits.
     *
     * <p>{@code maxVanillaToBossDamage × maxRecoveryVulnerability × PLAUSIBLE_PLAYER_HIT ≤ maxBasePool}.
     * The two ceilings are both multipliers on the <em>same</em> figure — the conversion is applied to the
     * platform's damage and the recovery vulnerability multiplies the conversion — so the thing that is too
     * large belongs to no key on its own, which is exactly the property that makes a product check the only
     * one that can catch it.
     *
     * <p>At the shipped defaults it is {@code 1000 × 4 × 20 = 80 000} against {@code 1e9}, which uses 0.008%
     * of the headroom. What it catches is an operator who raised the conversion ceiling by three orders of
     * magnitude for one fast boss and left the pool ceiling where it was, after which every boss on the
     * server dies to one critical hit and the symptom is a bossfight that ends before the dialog closes.
     *
     * <p><strong>The comparison is against the base-pool ceiling and that is the conservative side.</strong>
     * A boss's total is its base times a level factor and a roster factor, both of which are at least one, so
     * {@code poolFor(...) >= basePool} always and a hit that cannot spend the largest base this file admits
     * cannot spend any total either. The key was called {@code maxTotalPool} when this check was written and
     * the sentence above read as a comparison against the largest pool rather than the smallest, which was
     * the wrong reading of a check that happened to be right.
     *
     * <p>Note which keys this is <em>not</em> about: the pool a particular boss has is the consumer's
     * {@code basePool}, bounded by {@code maxBasePool} on its own, and the growth factors are checked
     * individually. This check is about the two conversion ceilings and nothing else.
     *
     * @param boss   the loaded {@code boss.yml}
     * @param checks the accumulator receiving the complaints
     */
    private static void checkOneHitCannotKillAnyBoss(
            @NotNull BossSettings boss,
            @NotNull ConfigChecks checks
    ) {
        final double conversion = boss.maxVanillaToBossDamage();
        final double vulnerability = boss.maxRecoveryVulnerability();
        final double pool = boss.maxBasePool();
        if (Double.isNaN(conversion) || Double.isNaN(vulnerability) || Double.isNaN(pool)
                || conversion < 1.0D || vulnerability < 1.0D || pool <= 0.0D) {
            // Every one of these is already rejected on its own key; a derived complaint would add noise.
            return;
        }
        final double worst = conversion * vulnerability * PLAUSIBLE_PLAYER_HIT;
        if (worst > pool) {
            checks.reject(ConfigFile.BOSS, "maxVanillaToBossDamage", "times maxRecoveryVulnerability"
                    + " times a plausible " + PLAUSIBLE_PLAYER_HIT + "-point player hit is " + worst
                    + " pool points, which exceeds maxBasePool, set to " + pool + ": one critical hit"
                    + " from a netherite axe could spend the whole pool of any boss this file admits, so"
                    + " the fight would end before anybody saw it. Lower the conversion ceiling, lower the"
                    + " recovery vulnerability, or raise maxBasePool.");
        }
    }

    /**
     * Cross-file check <strong>D</strong>: that the grace window contains at least one roster sample.
     *
     * <h2>The one whose absence would have been silent</h2>
     * The window exists so the pool can be decided from the <em>high-water</em> roster count rather than
     * from whoever happened to be standing there at the instant the fight started. That count is read off
     * the per-viewer position index, which is refreshed every {@code sampleIntervalTicks} by one task per
     * player on that player's own thread. So a window shorter than one sampling interval contains no new
     * reading at all: the pool is decided from the count at engagement, the high-water tracking is
     * arithmetic over one number, and {@code rosterGraceTicks} is a key that is configured, documented and
     * read by nothing.
     *
     * <p>That is precisely the shape this project keeps finding — {@code staleAfterMillis},
     * {@code useDefaultActivity}, {@code driftAngleBlendPerTick} — and it is cheap to check once. The
     * complaint names both keys because the operator edited one of them and the fix might be in either.
     *
     * @param boss   the loaded {@code boss.yml}
     * @param view   the loaded {@code view.yml}
     * @param checks the accumulator receiving the complaints
     */
    private static void checkGraceWindowContainsARosterSample(
            @NotNull BossSettings boss,
            @NotNull ViewSettings view,
            @NotNull ConfigChecks checks
    ) {
        final int grace = boss.rosterGraceTicks();
        final int sample = view.sampleIntervalTicks();
        if (grace < 0 || sample < 1) {
            // Both already rejected on their own keys.
            return;
        }
        if (grace < sample) {
            checks.reject(ConfigFile.BOSS, "rosterGraceTicks", "is " + grace + " tick(s), which is"
                    + " shorter than sampleIntervalTicks in view.yml, set to " + sample + ": the arena"
                    + " roster is read from the per-viewer position index and that index is only"
                    + " refreshed every " + sample + " tick(s), so the window would contain no new"
                    + " reading at all. The pool would then be decided entirely from the count at the"
                    + " instant the fight started and this key would be read by nothing. Raise"
                    + " rosterGraceTicks, or lower sampleIntervalTicks.");
        }
    }

    /**
     * Checks that the fastest permitted vehicle is still movement rather than a teleport.
     *
     * <p>The pose pipeline differences an entity's position once per tick and discards any delta above
     * {@code maxStepBlocks} as a teleport, because a teleport fed to the wind term launches every bone in
     * the rig at once. That filter is exactly right for a portal and exactly wrong for a vehicle whose
     * top speed happens to sit above the threshold: at full speed the gait is handed a motionless owner,
     * so the legs stop moving precisely when the vehicle is going fastest, and nothing anywhere says why.
     *
     * <p>Checked against the boosted top speed rather than the plain one, since that is the fastest delta
     * the sampler will ever see, and reported against the vehicle file because {@code maxStepBlocks} is a
     * statement about what entities on this server do in general while the vehicle ceiling is a statement
     * about what this plugin may add to that.
     *
     * @param vehicle    the loaded {@code vehicle.yml}
     * @param simulation the loaded {@code simulation.yml}
     * @param checks     the accumulator receiving the complaints
     */
    private static void checkVehicleAgainstDriverBounds(
            @NotNull VehicleSettings vehicle,
            @NotNull SimulationSettings simulation,
            @NotNull ConfigChecks checks
    ) {
        final float maxSpeed = vehicle.maxSpeedBlocksPerTick();
        final float maxBoost = vehicle.maxBoostMultiplier();
        final float maxHeatSpeed = vehicle.heatMaxSpeedMultiplier();
        final float maxStep = simulation.maxStepBlocks();
        if (Float.isNaN(maxSpeed) || Float.isNaN(maxBoost) || Float.isNaN(maxHeatSpeed)
                || Float.isNaN(maxStep)) {
            // Already rejected on its own key; a derived complaint would only add noise.
            return;
        }
        // The heat factor belongs in this product, and it is the tighter of the two checks: this is why
        // heat.maxSpeedMultiplier ships at 1.15 rather than something rounder. maxStepBlocks is 1.5 and
        // the other two factors already consume exactly 1.25, so the hard ceiling on the third is 1.2 and
        // one part in a thousand above it refuses the shipped default configuration outright. 1.2 itself
        // passes only because 1.25f * 1.2f ties and round-to-even returns exactly 1.5; a default relying
        // on that would be one float bit away from a plugin that will not start.
        final float hottest = maxSpeed * maxBoost * maxHeatSpeed;
        if (hottest > maxStep) {
            // Reported with the product spelled out rather than through the plain two-value check,
            // because the number that is too large belongs to no key on its own and an operator
            // reading "maxSpeedBlocksPerTick is 1.25" when the file says 0.5 would stop trusting the
            // diagnostics.
            checks.reject(ConfigFile.VEHICLE, "maxSpeedBlocksPerTick", "times maxBoostMultiplier times"
                    + " heat.maxSpeedMultiplier is "
                    + hottest + " blocks per tick, which exceeds maxStepBlocks in simulation.yml, set to "
                    + maxStep + ": the pose pipeline would discard a full-speed vehicle's movement as a"
                    + " teleport, so its gait would freeze exactly when it is going fastest. Lower the"
                    + " speed, lower the boost, lower the heat multiplier, or raise maxStepBlocks.");
        }
    }

    /**
     * Checks that the largest launch this file admits is one the platform will accept without complaining.
     *
     * <h2>Why this is the only new bound a launch owes, which is four proofs rather than four omissions</h2>
     * A launch is {@code efficiency × speed × sinθ} with the efficiency at most one and {@code sinθ} at
     * most {@code 0.7071}, so it is always <em>below the speed the vehicle already had</em> — and that
     * speed is a product this file already checks against {@code simulation.yml}'s {@code maxStepBlocks}.
     * So: the launch is never a component of a {@code VehicleMove}, which leaves
     * {@code maxLocalStepBlocks} untouched; {@code DriverBounds.maxStepBlocks} is documented as a
     * <em>horizontal</em> translation and the pose pipeline's teleport filter is axis-split, which leaves
     * {@code checkVehicleAgainstDriverBounds} untouched; {@code maxVerticalStepBlocks} already tolerates
     * the platform's own terminal velocity for every falling entity on the server; and no per-step
     * quantity here scales with the step, which leaves {@code maxStepTicks} untouched.
     *
     * <p>What <em>is</em> left is the platform's own opinion of a velocity, and that is a different
     * threshold measured on a different thing: {@link #MAX_SAFE_VELOCITY_BLOCKS_PER_TICK}. At the shipped
     * defaults the product is about {@code 1.0} and at the live server's own figures about {@code 1.7},
     * both comfortably inside it — so this check exists for the operator who raises three keys at once
     * and would otherwise buy a stored exception per jump with nothing naming the combination.
     *
     * <h2>It asks the published method, so {@code sin 45°} is a literal nowhere</h2>
     * The product is computed by {@link #worstLaunchBlocksPerTick(float, float, float, float)}, which
     * builds a {@link TerrainResponse} carrying the operator's own ceiling and asks it
     * {@code launchSpeedBlocksPerTick(hottest, MAX_GRADE)} — the same call the solver makes. A check that
     * recomputed the trigonometry could compute it differently from the layer that performs the launch,
     * which is the hazard {@code VehicleProfile.turnRateDegreesPerTick} exists to prevent, applied to a
     * validator.
     *
     * @param vehicle the loaded {@code vehicle.yml}
     * @param checks  the accumulator receiving the complaints
     */
    private static void checkLaunchAgainstUnsafeVelocity(
            @NotNull VehicleSettings vehicle,
            @NotNull ConfigChecks checks
    ) {
        final float maxLaunch = vehicle.terrainMaxLaunchEfficiency();
        final float maxSpeed = vehicle.maxSpeedBlocksPerTick();
        final float maxBoost = vehicle.maxBoostMultiplier();
        final float maxHeatSpeed = vehicle.heatMaxSpeedMultiplier();
        if (Float.isNaN(maxLaunch) || maxLaunch < 0F || maxLaunch > 1F
                || Float.isNaN(maxSpeed) || Float.isNaN(maxBoost) || Float.isNaN(maxHeatSpeed)) {
            // Every one of these is already rejected on its own key, and the efficiency has to be inside
            // the api's own range before a response can be built to ask: a derived complaint would add
            // noise, and building the response anyway would throw out of the validator.
            return;
        }
        final float worst = worstLaunchBlocksPerTick(maxLaunch, maxSpeed, maxBoost, maxHeatSpeed);
        if (worst > MAX_SAFE_VELOCITY_BLOCKS_PER_TICK) {
            checks.reject(ConfigFile.VEHICLE, "terrain.maxLaunchEfficiency", "times the sine of the"
                    + " steepest grade a block grid expresses times maxSpeedBlocksPerTick times"
                    + " maxBoostMultiplier times heat.maxSpeedMultiplier is " + worst
                    + " blocks per tick, which exceeds the " + MAX_SAFE_VELOCITY_BLOCKS_PER_TICK
                    + " the platform accepts in a velocity component: CraftEntity.setVelocity stores an"
                    + " exception into CraftServer.excessiveVelEx for anything larger, so every jump on"
                    + " this server would buy one. Lower the launch efficiency, the speed, the boost or"
                    + " the heat multiplier.");
        }
    }

    /**
     * The largest launch a {@code vehicle.yml} permits, in blocks per tick <em>upward</em>.
     *
     * <h2>One definition, two readers</h2>
     * {@link #checkLaunchAgainstUnsafeVelocity} refuses a figure above
     * {@link #MAX_SAFE_VELOCITY_BLOCKS_PER_TICK}, and {@code ModelRuntime.start()} prints the figure that
     * passed — the line an operator checks against before believing anything else about this layer. A
     * second copy of the arithmetic would let the complaint and the enable line describe different
     * servers, and the line whose whole purpose is to be checked against would be the one that was
     * wrong. This is {@code VehicleProfile.turnRateDegreesPerTick}'s discipline — a quantity two sites
     * must not disagree about has one home — applied to a validator and a report.
     *
     * <h2>{@code sin 45°} is a literal nowhere</h2>
     * The trigonometry is {@link TerrainResponse#launchSpeedBlocksPerTick(float, float)}'s, asked at
     * {@link TerrainResponse#MAX_GRADE} — the steepest grade a block grid expresses between two adjacent
     * columns, and the same call {@code TerrainSolver.climb} makes on the step a ramp runs out. Every
     * other component of the response built here is an identity: no lean, no pitch, no step, the snapping
     * blend a response with no angles already has, and no drift. The only thing it is for is the one
     * method.
     *
     * @param maxLaunchEfficiency    {@code terrain.maxLaunchEfficiency}, which must already be finite and
     *                               in {@code [0, 1]} — {@link TerrainResponse} refuses anything else,
     *                               which is why both callers reach this only past that key's own check
     * @param maxSpeedBlocksPerTick  {@code maxSpeedBlocksPerTick}
     * @param maxBoostMultiplier     {@code maxBoostMultiplier}
     * @param maxHeatSpeedMultiplier {@code heat.maxSpeedMultiplier}
     * @return the upward velocity the fastest, most boosted, hottest vehicle this file admits may be
     *         handed when the surface it was climbing ends
     */
    public static float worstLaunchBlocksPerTick(
            float maxLaunchEfficiency,
            float maxSpeedBlocksPerTick,
            float maxBoostMultiplier,
            float maxHeatSpeedMultiplier
    ) {
        final TerrainResponse atTheCeiling = new TerrainResponse(
                0F, 0F, 0F, 0F, 1, 1F, 0F, 1F, 0F, 0, maxLaunchEfficiency, 1F);
        return atTheCeiling.launchSpeedBlocksPerTick(
                maxSpeedBlocksPerTick * maxBoostMultiplier * maxHeatSpeedMultiplier,
                TerrainResponse.MAX_GRADE);
    }

    /**
     * Checks that the loop rate and the emission rate can produce a cadence at all.
     *
     * <p>Emission happens every <em>whole</em> number of simulation steps, so the two rates have to be
     * a clean multiple. They are not interchangeable settings that merely look odd together: a loop
     * slower than emission would emit poses that were never computed, and a loop that is not a multiple
     * of the emission rate makes the interval between two updates alternate between two lengths — so the
     * interpolation window, which is sized once, covers one of them and not the other, and the motion
     * eases for part of every second interval and then sits still. {@link EmissionCadence} refuses both,
     * loudly, at construction.
     *
     * <p>Which is exactly why they are checked here. Publishing a snapshot the layer that builds the
     * cadence cannot use would convert a diagnostic naming two keys into an exception thrown somewhere
     * downstream, after the reload had already been reported as applied.
     *
     * @param emissionHz the configured emission rate
     * @param loopRateHz the configured loop rate
     * @param checks     the accumulator receiving the complaints
     */
    private static void checkRateCoherence(int emissionHz, int loopRateHz, @NotNull ConfigChecks checks) {
        if (emissionHz < 1 || loopRateHz < 1) {
            // Already rejected on its own key; a derived complaint would only add noise.
            return;
        }
        if (loopRateHz < emissionHz) {
            checks.reject(ConfigFile.RENDER, "emissionHz", "must not exceed loopRateHz in simulation.yml,"
                    + " which is " + loopRateHz + ", but is " + emissionHz
                    + ": a slower loop would emit poses that were never computed");
            return;
        }
        if (loopRateHz % emissionHz != 0) {
            checks.reject(ConfigFile.RENDER, "emissionHz", "must divide loopRateHz in simulation.yml,"
                    + " which is " + loopRateHz + ", but " + loopRateHz + " / " + emissionHz
                    + " leaves a remainder: the interval between two updates would alternate between two"
                    + " lengths and the interpolation window can only match one of them");
        }
    }

    // =================================================================================================
    // Construction of the api value objects
    //
    // Every call into the api module lives in this block and nowhere else, so the shape of the api
    // value types is coupled to exactly one method each.
    // =================================================================================================

    /**
     * Builds the solver's calibration.
     *
     * @param physics the validated configuration
     * @return the tuning the solver reads every substep
     */
    private static @NotNull PhysicsTuning physicsTuning(@NotNull PhysicsSettings physics) {
        return new PhysicsTuning(
                physics.stiffnessToRate(),
                physics.dampingToRate(),
                physics.gravityToRate(),
                physics.windToRadians(),
                physics.turnToSpeed(),
                physics.substepRateHz(),
                physics.maxSubsteps(),
                physics.restEpsilonRadians());
    }

    /**
     * Builds the bounds a rig's physics profile is validated against.
     *
     * @param physics the validated configuration
     * @return the profile bounds
     */
    private static @NotNull ProfileBounds profileBounds(@NotNull PhysicsSettings physics) {
        return new ProfileBounds(
                physics.minMass(),
                physics.maxMass(),
                physics.maxGravity(),
                physics.maxWind(),
                physics.maxCollisionRadius(),
                physics.collisionRadiusToRadians(),
                physics.defaultLimitDegrees());
    }

    /**
     * Builds the coefficients a rig file inherits for anything it omits.
     *
     * <p>Chains {@link ProfileDefaults#requireWithin(ProfileBounds)} as a backstop rather than as the
     * check that reports the problem: {@link #checkProfileDefaults} has already refused this
     * combination with a diagnostic naming the file and the key, so reaching the throw means the
     * validator and the api disagree about what is legal — a defect in one of them, and one that should
     * not be papered over by publishing a snapshot no rig can load against.
     *
     * @param physics the validated configuration
     * @return the profile defaults
     */
    private static @NotNull ProfileDefaults profileDefaults(@NotNull PhysicsSettings physics) {
        return new ProfileDefaults(
                physics.defaultStiffness(),
                physics.defaultDamping(),
                physics.defaultLag(),
                physics.defaultMass(),
                physics.defaultWind(),
                physics.defaultPendulumGravity(),
                physics.defaultSpringGravity(),
                physics.defaultClothStripGravity(),
                physics.defaultDragGravity(),
                physics.defaultReachX(),
                physics.defaultReachY(),
                physics.defaultReachZ())
                .requireWithin(profileBounds(physics));
    }

    /**
     * Builds the bounds a rig as a whole is validated against.
     *
     * @param physics the validated configuration
     * @return the rig bounds
     */
    private static @NotNull RigBounds rigBounds(@NotNull PhysicsSettings physics) {
        return new RigBounds(physics.maxBones());
    }

    /**
     * Builds the bounds a rig file's {@code seats} section is validated against.
     *
     * <p>From {@code vehicle.yml} rather than {@code physics.yml}, unlike every other bound a rig is
     * read against: what these describe is a vehicle's passenger budget, and an operator looking for it
     * looks in the vehicle file. The rig loader is simply where it is enforced, because a seat is
     * declared in a rig file.
     *
     * @param vehicle the validated configuration
     * @return the seat bounds
     */
    private static @NotNull SeatBounds seatBounds(@NotNull VehicleSettings vehicle) {
        return new SeatBounds(vehicle.maxSeats(), vehicle.maxSeatOffsetBlocks());
    }

    /**
     * Builds the walk cycle's calibration.
     *
     * <p>A builder rather than a constructor because thirty positional {@code float}s in a row is a
     * defect waiting to happen: two transposed arguments compile, pass every type check, and produce a
     * model that walks slightly wrong.
     *
     * @param gait the validated configuration
     * @return the gait tuning the walk cycle reads
     */
    private static @NotNull GaitTuning gaitTuning(@NotNull GaitSettings gait) {
        return GaitTuning.builder()
                .counterPhaseCycles(gait.counterPhaseCycles())
                .restingLegExtension(gait.restingLegExtension())
                .movementDeadbandBlocksPerTick(gait.movementDeadbandBlocksPerTick())
                .sneakTorsoPitchRadians(gait.sneakTorsoPitchRadians())
                .fullStrideSpeedBlocksPerTick(gait.fullStrideSpeedBlocksPerTick())
                .sprintSpeedBlocksPerTick(gait.sprintSpeedBlocksPerTick())
                .strideToFootReach(gait.strideToFootReach())
                .footLiftFraction(gait.footLiftFraction())
                .footToeOffRadians(gait.footToeOffRadians())
                .footHeelStrikeRadians(gait.footHeelStrikeRadians())
                .maxIkReachFraction(gait.maxIkReachFraction())
                .minIkDownFraction(gait.minIkDownFraction())
                .legSwingRadians(gait.legSwingRadians())
                .sprintLegSwingRadians(gait.sprintLegSwingRadians())
                .armSwingRadians(gait.armSwingRadians())
                .forearmCurlRadians(gait.forearmCurlRadians())
                .attackDurationSeconds(gait.attackDurationSeconds())
                .attackUpperArmRadians(gait.attackUpperArmRadians())
                .attackForearmRadians(gait.attackForearmRadians())
                .torsoLeanRadians(gait.torsoLeanRadians())
                .torsoBobRadians(gait.torsoBobRadians())
                .torsoBobHarmonic(gait.torsoBobHarmonic())
                .torsoSwayRadians(gait.torsoSwayRadians())
                .torsoTwistRadians(gait.torsoTwistRadians())
                .breathRateHz(gait.breathRateHz())
                .breathRadians(gait.breathRadians())
                .amplitudeBlendSeconds(gait.amplitudeBlendSeconds())
                .airborneBlendSeconds(gait.airborneBlendSeconds())
                .sneakBlendSeconds(gait.sneakBlendSeconds())
                .maxStepSeconds(gait.maxStepSeconds())
                .maxGaitSpeedBlocksPerTick(gait.maxGaitSpeedBlocksPerTick())
                .maxPhaseAdvancePerStep(gait.maxPhaseAdvancePerStep())
                .elapsedWrapBreathCycles(gait.elapsedWrapBreathCycles())
                .settledAmplitude(gait.settledAmplitude())
                .defaultStrideLength(gait.defaultStrideLength())
                .defaultHeadStabilise(gait.defaultHeadStabilise())
                .defaultHandStabilise(gait.defaultHandStabilise())
                .build();
    }

    /**
     * Builds the bounds a locomotion binding and a gait profile are validated against.
     *
     * @param gait the validated configuration
     * @return the binding bounds
     */
    private static @NotNull BindingBounds bindingBounds(@NotNull GaitSettings gait) {
        return new BindingBounds(
                gait.minSegmentLength(),
                gait.maxSegmentLength(),
                gait.minStrideLength(),
                gait.maxStrideLength(),
                gait.maxScale());
    }

    /**
     * Builds the window an emission cadence may choose from.
     *
     * @param render the validated configuration
     * @return the cadence bounds
     */
    private static @NotNull CadenceBounds cadenceBounds(@NotNull RenderSettings render) {
        return new CadenceBounds(render.minInterpolationTicks(), render.maxInterpolationTicks());
    }

    /**
     * Builds the per-tick movement a driver sample treats as real.
     *
     * @param simulation the validated configuration
     * @return the driver bounds
     */
    private static @NotNull DriverBounds driverBounds(@NotNull SimulationSettings simulation) {
        return new DriverBounds(simulation.maxStepBlocks(), simulation.maxVerticalStepBlocks());
    }

    /**
     * Builds the degenerate-target guard of the two-bone solver.
     *
     * @param simulation the validated configuration
     * @return the IK tolerance
     */
    private static @NotNull IkTolerance ikTolerance(@NotNull SimulationSettings simulation) {
        return new IkTolerance(simulation.ikDegenerateTargetBlocks());
    }

    /**
     * Collects the render values the api has no type for.
     *
     * @param render the validated configuration
     * @return the render options
     */
    private static @NotNull ConfigSnapshot.RenderOptions renderOptions(
            @NotNull RenderSettings render,
            @NotNull AnimationOwnership ownership
    ) {
        return new ConfigSnapshot.RenderOptions(
                render.emissionHz(),
                render.jitterTolerance(),
                render.boneDirtyEpsilonRadians(),
                render.boneNamesInMessage(),
                ownership,
                render.viewerEmissionHz());
    }

    /**
     * Resolves the animation-owned bone policy by name.
     *
     * <p>Refused rather than defaulted when the name is not a policy, for the reason
     * {@link #checkSeverity} is: an operator who wrote {@code render} meant {@code renderer}, and
     * quietly substituting the shipped default would leave them believing a policy is in force that is
     * not — with the symptom being a model that still flickers after they changed the key.
     *
     * @param render the loaded configuration
     * @param checks the accumulator receiving the complaints
     * @return the resolved policy, or {@code null} when the name does not name one
     */
    private static @Nullable AnimationOwnership checkOwnership(
            @NotNull RenderSettings render,
            @NotNull ConfigChecks checks
    ) {
        // Nullable despite the declaration's @NotNull, for the reason spelled out in checkSeverity: the
        // generated class reads the key through getString, which answers null for a key that is present
        // with an empty value, and "animationOwnedBonePolicy:" alone on a line is a real edit.
        final AnimationOwnership resolved = AnimationOwnership.parse(render.animationOwnedBonePolicy());
        if (resolved != null) {
            return resolved;
        }
        final String declared = render.animationOwnedBonePolicy();
        checks.reject(ConfigFile.RENDER, "animationOwnedBonePolicy",
                "must be one of " + AnimationOwnership.keys() + " but is "
                        + (declared == null ? "empty" : "'" + declared + "'"));
        return null;
    }

    /**
     * Collects the simulation values the api has no type for.
     *
     * @param simulation the validated configuration
     * @return the simulation options
     */
    private static @NotNull ConfigSnapshot.SimulationOptions simulationOptions(
            @NotNull SimulationSettings simulation
    ) {
        return new ConfigSnapshot.SimulationOptions(
                simulation.loopRateHz(),
                simulation.errorLogIntervalSeconds());
    }

    /**
     * Collects the ambient field a decoration is driven by.
     *
     * <p>Separate from {@link #simulationOptions} even though both come out of {@code simulation.yml},
     * because the two are read by different layers at different rates — once per driver pass against
     * once per simulation step — and a reader that took one of them has no use for the other.
     *
     * @param simulation the validated configuration
     * @return the decoration options
     */
    private static @NotNull ConfigSnapshot.DecorationOptions decorationOptions(
            @NotNull SimulationSettings simulation
    ) {
        return new ConfigSnapshot.DecorationOptions(
                simulation.decorationDriverUpdateHz(),
                simulation.decorationWindBaseSpeedBlocksPerTick(),
                simulation.decorationWindGustSpeedBlocksPerTick(),
                simulation.decorationWindGustRateHz(),
                simulation.decorationWindGustHarmonicRatio(),
                simulation.decorationWindGustHarmonicWeight(),
                simulation.decorationWindGustWavelengthBlocks(),
                simulation.decorationWindDirectionDegrees(),
                simulation.decorationWindDirectionSwayDegrees(),
                simulation.decorationWindDirectionSwayRateHz(),
                simulation.decorationWindVerticalFraction());
    }

    /**
     * The limits a plan is validated against.
     *
     * <p>The tick counts and the radius are declared as {@code int} and {@code float} in the file and
     * widened here, because that is how the rest of this project's declarations are typed and because
     * an operator does not think in longs. The widening is exact for every value the validator admits:
     * the tick ceilings are well inside the range a {@code float} represents without loss, and the
     * radius is a quantity whose last bit has never mattered to anything.
     *
     * @param ai the loaded configuration
     * @return the bounds
     */
    /**
     * The boss layer's own bundle: the api bounds and this plugin's operating values, together.
     *
     * <p>Nested rather than sitting beside each other in the snapshot, unlike every other bounds in this
     * project, and the reason is the read pattern: a boss step and a boss hit each read the ceilings and the
     * operating values in one breath, so two components would be two volatile reads for one decision. The
     * ticks are widened to {@code long} here because that is the precision the api speaks in — a tick count
     * compared against a world's own {@code getFullTime()} has to be a {@code long} or it wraps after about
     * three and a half years of uptime.
     *
     * @param boss the loaded configuration
     * @return the bundle
     */
    private static @NotNull pandastic.studio.models.internal.boss.BossSettings bossSettings(
            @NotNull BossSettings boss
    ) {
        return new pandastic.studio.models.internal.boss.BossSettings(
                new BossBounds(
                        boss.maxBasePool(),
                        boss.maxLevel(),
                        boss.maxLevelHealthGrowth(),
                        boss.maxPlayerHealthGrowth(),
                        boss.minPlayerHealthExponent(),
                        boss.maxPlayerHealthExponent(),
                        boss.maxArenaRadiusBlocks(),
                        boss.minHitCooldownTicks(),
                        boss.maxHitCooldownTicks(),
                        boss.defaultHitCooldownTicks(),
                        boss.maxVanillaToBossDamage(),
                        boss.maxRecoveryVulnerability(),
                        boss.maxPhases(),
                        boss.maxAttacksPerPhase(),
                        boss.minAttackCooldownTicks(),
                        boss.maxAttackCooldownTicks(),
                        boss.maxTelegraphTicks(),
                        boss.maxRecoveryTicks(),
                        boss.maxAttackPoolFractionCost(),
                        boss.maxLiveModelledProjectilesPerBoss(),
                        boss.maxLiveVanillaProjectilesPerBoss(),
                        boss.maxProjectileLifetimeTicks(),
                        boss.maxLiveSummonsPerBoss(),
                        boss.maxSummonSpreadBlocks()),
                boss.rosterGraceTicks(),
                boss.stepPeriodTicks(),
                boss.summonSpawnBudgetPerStep(),
                // Widened to double before the multiply, for the reason every other interval in this class
                // is: a float second count times a billion lands in a range where consecutive floats are
                // hundreds of nanoseconds apart.
                (long) ((double) boss.faultLogIntervalSeconds() * 1_000_000_000.0D),
                boss.faultsBeforeDisable());
    }

    /**
     * The ceilings an animation file is loaded within.
     *
     * <p>Beside {@link #animationOptions} rather than containing it, which is {@code physics.yml}'s own
     * arrangement and deliberately not {@code boss.yml}'s: the bounds are handed to the loader for one
     * bounded read, the rest is read by the stage once per step, so the two halves have two consumers.
     *
     * @param animation the loaded configuration
     * @return the bounds
     */
    private static @NotNull PoseAnimationBounds animationBounds(
            @NotNull AnimationSettings animation
    ) {
        return new PoseAnimationBounds(
                animation.maxTracksPerAnimation(),
                animation.maxKeyframesPerChannel(),
                animation.maxConcurrentAnimations(),
                animation.maxBoneStateTransitionsPerSecond());
    }

    /**
     * The values of {@code animation.yml} that no api type carries.
     *
     * @param animation the loaded configuration
     * @return the options
     */
    private static @NotNull ConfigSnapshot.AnimationOptions animationOptions(
            @NotNull AnimationSettings animation
    ) {
        return new ConfigSnapshot.AnimationOptions(
                animation.blendInTicks(),
                animation.blendOutTicks());
    }

    private static @NotNull AiBounds aiBounds(@NotNull AiSettings ai) {
        return new AiBounds(
                ai.maxActivities(),
                ai.maxBehavioursPerActivity(),
                ai.maxPriority(),
                ai.maxSensors(),
                ai.minSensorPeriodTicks(),
                ai.maxSensorPeriodTicks(),
                ai.maxScanRadiusBlocks(),
                ai.maxMemoryExpiryTicks(),
                ai.maxMemoriesPerPlan());
    }

    /**
     * The values of {@code ai.yml} that no api type carries.
     *
     * @param ai the loaded configuration
     * @return the options
     */
    private static @NotNull ConfigSnapshot.AiOptions aiOptions(@NotNull AiSettings ai) {
        return new ConfigSnapshot.AiOptions(
                ai.faultLogIntervalSeconds(),
                ai.faultsBeforeDisable());
    }

    /**
     * The limits a vehicle profile is validated against.
     *
     * <p>Through the canonical constructor with the terrain ceilings nested inside, which is what
     * {@link VehicleBounds} carries rather than six flattened copies — one bounds object is checked
     * against one profile object, component for component, so {@code VehicleProfile.requireWithin}
     * validates a whole profile in one call. {@link VehicleBounds#withoutTerrain} is the api's
     * compatibility form for a configuration that declares no terrain ceilings; this file now does.
     *
     * @param vehicle the loaded configuration
     * @return the bounds
     */
    private static @NotNull VehicleBounds vehicleBounds(@NotNull VehicleSettings vehicle) {
        return new VehicleBounds(
                vehicle.maxSpeedBlocksPerTick(),
                vehicle.maxAccelerationBlocksPerTickSquared(),
                vehicle.maxTurnRateDegreesPerTick(),
                vehicle.maxBoostMultiplier(),
                vehicle.maxDriftTurnMultiplier(),
                vehicle.minTurnAuthorityAtTopSpeed(),
                terrainBounds(vehicle),
                motorBounds(vehicle),
                flightBounds(vehicle));
    }

    /**
     * How briskly anything on this server may be flown.
     *
     * <p>The operator's half of the flight negotiation, exactly as {@link #terrainBounds} is of the angles
     * and {@link #motorBounds} is of the furnace. Nested inside {@link VehicleBounds} for the reason those
     * two are: the snapshot stores the bounds whole, so this object's identity is stable for as long as
     * the configuration behind it is and the vehicle layer's settings source hands it through.
     *
     * @param vehicle the validated configuration
     * @return the flight ceilings
     */
    private static @NotNull FlightBounds flightBounds(@NotNull VehicleSettings vehicle) {
        return new FlightBounds(
                vehicle.flightMaxPitchRateDegreesPerTick(),
                vehicle.flightMaxRollRateDegreesPerTick(),
                vehicle.flightMaxSpeedCouplingBlocksPerTickSquared(),
                vehicle.flightMaxStallSinkBlocksPerTick());
    }

    /**
     * How much a full furnace may multiply, on this server.
     *
     * <p>The operator's half of the motor negotiation, exactly as {@link #terrainBounds} is of the
     * angles. Nested inside {@link VehicleBounds} rather than handed about separately, which is what gets
     * it identity stability for free: it is built once per reload, stored whole inside the bounds the
     * snapshot carries, and handed through by the vehicle layer's settings source.
     *
     * @param vehicle the validated configuration
     * @return the motor ceilings
     */
    private static @NotNull MotorBounds motorBounds(@NotNull VehicleSettings vehicle) {
        return new MotorBounds(
                vehicle.heatMaxSpeedMultiplier(),
                vehicle.heatMaxTorqueMultiplier());
    }

    /**
     * How far any vehicle on this server may lean, pitch and climb.
     *
     * <p>The operator's half of the terrain negotiation, exactly as {@link VehicleBounds} is of the
     * speeds. A plugin cannot know how far a lean reads as broken on a given server, so it does not get
     * to decide it.
     *
     * @param vehicle the validated configuration
     * @return the terrain ceilings
     */
    private static @NotNull TerrainBounds terrainBounds(@NotNull VehicleSettings vehicle) {
        return new TerrainBounds(
                vehicle.terrainMaxBankDegrees(),
                vehicle.terrainMaxSlopePitchDegrees(),
                vehicle.terrainMaxAccelerationPitchDegrees(),
                vehicle.terrainMaxStepHeightBlocks(),
                vehicle.terrainMaxStepDurationTicks(),
                vehicle.terrainMinAngleBlendPerTick(),
                vehicle.terrainMaxLaunchEfficiency());
    }

    /**
     * The values of {@code vehicle.yml} that no api type carries.
     *
     * @param vehicle the loaded configuration
     * @return the options
     */
    private static @NotNull ConfigSnapshot.VehicleOptions vehicleOptions(
            @NotNull VehicleSettings vehicle
    ) {
        return new ConfigSnapshot.VehicleOptions(
                vehicle.controlPeriodTicks(),
                vehicle.maxStepTicks(),
                vehicle.maxLocalStepBlocks(),
                vehicle.restSpeedBlocksPerTick(),
                seatSettings(vehicle),
                terrainDefaults(vehicle),
                terrainSampling(vehicle),
                // Straight through: a switch has nothing to validate and no bound to fall outside
                // of, which is why it is read here and not given a check of its own.
                vehicle.boardOnRightClick(),
                hudSettings(vehicle));
    }

    /**
     * What the operator permits a vehicle's rider HUD to cost.
     *
     * <p>Assembled here rather than in the vehicle layer's settings source for the reason
     * {@link #seatSettings} and {@link #terrainSampling} are: the snapshot stores the object whole, so
     * the source hands it through and its identity is stable for as long as the configuration behind it
     * is. A source that rebuilt it per read would hand a fresh object to every step.
     *
     * @param vehicle the validated configuration
     * @return the HUD cost rules
     */
    private static @NotNull pandastic.studio.models.internal.vehicle.HudSettings hudSettings(
            @NotNull VehicleSettings vehicle
    ) {
        return new pandastic.studio.models.internal.vehicle.HudSettings(
                vehicle.hudEnabled(),
                vehicle.hudMaxSendsPerSecond(),
                vehicle.hudMaxLineWidth(),
                vehicle.hudMaxElements());
    }

    /**
     * How often a vehicle may read the blocks under it.
     *
     * <p>Assembled here rather than in the vehicle layer's settings source for the reason
     * {@link #seatSettings} and {@link #terrainDefaults} are: the snapshot stores the object whole, so
     * the source hands it through and its identity is stable for as long as the configuration behind it
     * is. A source that rebuilt it per read would hand a fresh object to every step.
     *
     * @param vehicle the validated configuration
     * @return the sampling rules
     */
    private static @NotNull pandastic.studio.models.internal.vehicle.TerrainSampling terrainSampling(
            @NotNull VehicleSettings vehicle
    ) {
        return new pandastic.studio.models.internal.vehicle.TerrainSampling(
                vehicle.terrainSampleMoveDeadbandBlocks(),
                vehicle.terrainSampleTurnDeadbandDegrees(),
                vehicle.terrainSampleMinIntervalTicks(),
                vehicle.terrainSampleMaxAgeTicks(),
                vehicle.terrainMaxProbeColumnsAhead(),
                vehicle.terrainSampleOnlyWhenSeen());
    }

    /**
     * The terrain response each vehicle kind inherits when a profile declares none of its own.
     *
     * <p>Assembled here rather than in the vehicle layer's settings source so that the snapshot stores
     * the object whole — the same reasoning {@link #seatSettings} carries: a source that rebuilt it per
     * read would hand a consumer a fresh object every time, and a consumer comparing it by identity would
     * conclude the configuration had changed on every call.
     *
     * <h2>Why the terms a kind ignores are zero rather than configurable</h2>
     * They are identity values, not tunables. A ground vehicle takes its pitch from the hill it is on, so
     * a key for its acceleration pitch would be a key nothing reads; the three water and air kinds have
     * no surface beneath them, so a slope, a step height and a climb duration would be the same. The
     * duration is written as {@code 1} rather than {@code 0} because {@code TerrainResponse} refuses a
     * climb shorter than the tick it is applied in — with no height to climb, one tick is the structural
     * minimum and means nothing more than "no climb".
     *
     * <h2>And why none of the four drifts, which is why there are no sixteen more keys</h2>
     * Every response below is built through {@code TerrainResponse}'s six-argument form, whose drift half
     * is the pass-through identity: no drift lean, no overshoot, no flip waypoint, and a drift blend equal
     * to the ordinary one. That is deliberate and it is not a gap. These are what a vehicle whose
     * <em>plugin says nothing about terrain</em> inherits, and drifting is a per-vehicle decision — a
     * racing sled drifts, the cart carrying the sled's fuel does not, and both are {@code GROUND}. A
     * server-wide "every ground vehicle drifts" default would turn the jump key into the drift control
     * for every consumer on the server at once, including ones that already bind it. The operator's half
     * of drifting is the one ceiling, {@code maxDriftTurnMultiplier}, which is the thing an operator can
     * actually judge.
     *
     * <h2>The ground response is the one built through the canonical form, and only for the launch</h2>
     * Its last two arguments are {@code terrain.groundLaunchEfficiency} and, as the run-up rate,
     * {@code terrain.groundAngleBlendPerTick} — the same pass-through the twelve-argument form's own
     * compatibility constructor supplies, written out here because it is a <em>configured</em> value
     * rather than a literal and an operator can see which key it came from. The other three kinds keep
     * the six-argument form: they have no surface to leave, so a launch efficiency on any of them would
     * be a term nothing reads.
     *
     * @param vehicle the validated configuration
     * @return the per-kind defaults
     */
    private static @NotNull pandastic.studio.models.internal.vehicle.VehicleSettings.TerrainDefaults
            terrainDefaults(@NotNull VehicleSettings vehicle) {
        return new pandastic.studio.models.internal.vehicle.VehicleSettings.TerrainDefaults(
                new TerrainResponse(
                        vehicle.defaultGroundBankDegrees(),
                        vehicle.defaultGroundSlopePitchDegrees(),
                        0F,
                        vehicle.defaultGroundStepHeightBlocks(),
                        vehicle.defaultGroundStepDurationTicks(),
                        vehicle.defaultGroundAngleBlendPerTick(),
                        // The drift half, as the six-argument form's own pass-through identity: no drift
                        // lean, no overshoot, no waypoint, and a drift blend equal to the ordinary one.
                        // See the note above for why there are no sixteen drift keys.
                        0F,
                        vehicle.defaultGroundAngleBlendPerTick(),
                        0F,
                        0,
                        vehicle.defaultGroundLaunchEfficiency(),
                        vehicle.defaultGroundAngleBlendPerTick()),
                new TerrainResponse(
                        vehicle.defaultFlyerBankDegrees(),
                        0F,
                        vehicle.defaultFlyerAccelerationPitchDegrees(),
                        0F,
                        1,
                        vehicle.defaultFlyerAngleBlendPerTick()),
                new TerrainResponse(
                        vehicle.defaultSubmarineBankDegrees(),
                        0F,
                        vehicle.defaultSubmarineAccelerationPitchDegrees(),
                        0F,
                        1,
                        vehicle.defaultSubmarineAngleBlendPerTick()),
                new TerrainResponse(
                        vehicle.defaultBoatBankDegrees(),
                        0F,
                        vehicle.defaultBoatAccelerationPitchDegrees(),
                        0F,
                        1,
                        vehicle.defaultBoatAngleBlendPerTick()));
    }

    /**
     * Everything the seating layer reads, as one value.
     *
     * <p>Assembled here rather than in the vehicle layer's settings source so that the snapshot stores
     * the object whole — which is what makes the vehicle source able to hand it through without building
     * anything, and therefore what keeps its identity stable across two reads with the configuration
     * unchanged. The chart's templates stay MiniMessage source for the reason
     * {@link #menuSettings} gives: every one of them carries a placeholder whose value only exists when a
     * chart is built.
     *
     * @param vehicle the validated configuration
     * @return the seat settings
     */
    private static @NotNull pandastic.studio.models.internal.vehicle.SeatSettings seatSettings(
            @NotNull VehicleSettings vehicle
    ) {
        return new pandastic.studio.models.internal.vehicle.SeatSettings(
                vehicle.seatCarrierEntityType(),
                vehicle.seatCarrierOffsetYBlocks(),
                vehicle.seatMaxCarrierStepBlocks(),
                vehicle.seatFollowDeadbandBlocks(),
                vehicle.logSeatChart(),
                new pandastic.studio.models.internal.vehicle.SeatSettings.Chart(
                        vehicle.seatChartTop(),
                        vehicle.seatChartTitle(),
                        vehicle.seatChartRowPrefix(),
                        vehicle.seatChartSeatCell(),
                        vehicle.seatChartLocatorLabel(),
                        vehicle.seatChartBoneLabel(),
                        vehicle.seatChartUnresolvedLabel(),
                        vehicle.seatChartDriverLabel(),
                        vehicle.seatChartPassengerLabel(),
                        vehicle.seatChartOffsetCell(),
                        vehicle.seatChartOnLocatorLabel(),
                        vehicle.seatChartSummary(),
                        vehicle.seatChartUnusableNote(),
                        vehicle.seatChartBottom(),
                        vehicle.seatChartColumnGap()));
    }

    /**
     * Everything a menu says and every bound it offers, as one value.
     *
     * <h2>Why the whole record rather than an options record beside it</h2>
     * Every other file in this package is mapped into either an api value type or a nested
     * {@code ConfigSnapshot} options record. This one goes straight to the menu layer's own value, and
     * the reason is arithmetic: the record has one component per key and there are seventy of them, so a
     * nested options record would be a second declaration of the same seventy components whose only job
     * is to be copied into the first. The duplication would be the defect, not the coupling.
     *
     * <h2>Why the text is not parsed here</h2>
     * The labels stay MiniMessage source rather than becoming components. Half of them carry a
     * placeholder whose value only exists when a screen is built — the model being previewed, the page
     * the player is on — so a component parsed at reload time would have to be re-parsed anyway. It also
     * keeps this class free of Adventure, which is what lets it stay a pure validator.
     *
     * @param menu the validated configuration
     * @return the menu settings
     */
    private static @NotNull pandastic.studio.models.internal.menu.MenuSettings menuSettings(
            @NotNull MenuSettings menu
    ) {
        return new pandastic.studio.models.internal.menu.MenuSettings(
                new Session(menu.sessionTimeoutSeconds(), menu.sessionMaxSessions()),
                new Layout(
                        menu.layoutBodyWidth(),
                        menu.layoutInputWidth(),
                        menu.layoutButtonWidth(),
                        menu.layoutPageIndicator(),
                        menu.layoutNextPageLabel(),
                        menu.layoutPreviousPageLabel(),
                        menu.layoutBackLabel(),
                        menu.layoutCloseLabel()),
                new Picker(
                        menu.pickerTitle(),
                        menu.pickerHeading(),
                        menu.pickerPageSize(),
                        menu.pickerChooserLabel(),
                        menu.pickerEmptyMessage(),
                        menu.pickerWearLabel(),
                        menu.pickerWearTooltip(),
                        menu.pickerRemoveLabel(),
                        menu.pickerRemoveTooltip(),
                        menu.pickerRefreshLabel(),
                        menu.pickerRefreshTooltip(),
                        menu.pickerReloadLabel(),
                        menu.pickerReloadTooltip(),
                        menu.pickerAppearanceLabel(),
                        menu.pickerAnimationsLabel(),
                        menu.pickerWornLine(),
                        menu.pickerNothingWornLine(),
                        menu.pickerUnknownModelMessage(),
                        menu.pickerWornMessage(),
                        menu.pickerRemovedMessage(),
                        menu.pickerReloadedMessage(),
                        menu.pickerThumbnailMaterial(),
                        menu.pickerThumbnailItemModel(),
                        menu.pickerThumbnailWidth(),
                        menu.pickerThumbnailHeight(),
                        menu.pickerThumbnailDescription()),
                new Appearance(
                        menu.appearanceTitle(),
                        menu.appearanceHeading(),
                        menu.appearanceGlowLabel(),
                        menu.appearanceRedLabel(),
                        menu.appearanceGreenLabel(),
                        menu.appearanceBlueLabel(),
                        menu.appearanceChannelLabelFormat(),
                        menu.appearanceScaleLabel(),
                        menu.appearanceScaleLabelFormat(),
                        menu.appearancePhysicsLabel(),
                        menu.appearanceFirstPersonArmsLabel(),
                        menu.appearanceApplyLabel(),
                        menu.appearanceResetLabel(),
                        menu.appearanceSwatchGlyph(),
                        menu.appearanceSwatchLine(),
                        menu.appearanceSwatchNote(),
                        menu.appearanceAppliedMessage(),
                        menu.appearanceResetMessage(),
                        menu.appearanceNoModelMessage(),
                        menu.appearanceMinChannel(),
                        menu.appearanceMaxChannel(),
                        menu.appearanceChannelStep(),
                        menu.appearanceMinScale(),
                        menu.appearanceMaxScale(),
                        menu.appearanceScaleStep(),
                        new ModelAppearance(
                                menu.appearanceDefaultGlow(),
                                menu.appearanceDefaultRed(),
                                menu.appearanceDefaultGreen(),
                                menu.appearanceDefaultBlue(),
                                menu.appearanceDefaultScale(),
                                menu.appearanceDefaultPhysics(),
                                menu.appearanceDefaultFirstPersonArms())),
                new Animation(
                        menu.animationTitle(),
                        menu.animationHeading(),
                        menu.animationPageSize(),
                        menu.animationEmptyMessage(),
                        menu.animationEntryLabel(),
                        menu.animationEntryTooltip(),
                        menu.animationStopLabel(),
                        menu.animationStopTooltip(),
                        menu.animationPlayedMessage(),
                        menu.animationStoppedMessage(),
                        menu.animationUnknownAnimationMessage(),
                        menu.animationNoModelMessage()));
    }

    /**
     * What governs the culling decision, as one value.
     *
     * <h2>Why the view layer's own type rather than an options record</h2>
     * For the reason {@link #menuSettings} gives in the small: the record has one component per key and
     * nothing else, so a nested options record beside it would be a second declaration of the same
     * eleven components whose only job is to be copied into the first. It also happens to be the type
     * with the most to say about <em>why</em> these eleven numbers are what they are, and a reader
     * following a value back from the culler should arrive there rather than here.
     *
     * <h2>The constructor is a backstop, not the check</h2>
     * It refuses all three of the relationships {@link #checkView} has already refused with a diagnostic
     * naming the keys. Reaching the throw therefore means the validator and the value type disagree
     * about what is legal — a defect in one of them, and not one to be papered over by publishing a
     * snapshot whose settings no pass can be run with. Exactly the arrangement
     * {@link #profileDefaults} uses.
     *
     * @param view the validated configuration
     * @return the view settings
     */
    private static @NotNull pandastic.studio.models.internal.view.ViewSettings viewSettings(
            @NotNull ViewSettings view
    ) {
        return new pandastic.studio.models.internal.view.ViewSettings(
                view.viewRangeBlocks(),
                view.nearRadiusBlocks(),
                view.exitMarginBlocks(),
                view.coneEnterDegrees(),
                view.coneExitDegrees(),
                view.cameraOffsetBlocks(),
                view.defaultModelRadiusBlocks(),
                view.maxViewerSpeedBlocksPerTick(),
                view.sampleIntervalTicks(),
                view.honourClientViewDistance(),
                view.spawnBudgetPerViewer());
    }

    /**
     * What the binding layer reads when it dispatches a sampler, as one value.
     *
     * <p>The period is declared as an {@code int} in the file and widened to the {@code long} the
     * platform's scheduler takes, because that is how the rest of this project's declarations are typed
     * and because an operator does not think in longs. The widening is exact for every value the
     * validator admits, all of which are under a second's worth of ticks.
     *
     * @param binding the validated configuration
     * @return the binding settings
     */
    private static @NotNull pandastic.studio.models.internal.binding.BindingSettings bindingSettings(
            @NotNull BindingSettings binding
    ) {
        return new pandastic.studio.models.internal.binding.BindingSettings(
                binding.samplePeriodTicks());
    }

    /**
     * Every line the reload command says, as one value.
     *
     * <p>The command layer's own type rather than a nested options record, for the reason
     * {@link #menuSettings} gives: it has one component per key and nothing else, so an options record
     * beside it would be a second declaration of the same seven whose only job is to be copied into the
     * first.
     *
     * <p>The templates stay MiniMessage source. Every one of them carries a placeholder whose value only
     * exists when the command answers — the revision that was published, the rig count, the diagnostic
     * being listed — so a component parsed here would have to be re-parsed anyway, and parsing it here
     * would put Adventure into a class whose whole value is being a pure validator.
     *
     * @param command the validated configuration
     * @return the command settings
     */
    /**
     * What the input layer reads when it judges one observation, as one value.
     *
     * <p>Carried whole by the snapshot, like the view, binding, command and clip settings, so
     * {@code ConfigService::input} satisfies {@code InputSettingsSource} directly and with a stable
     * identity — which is what lets one dispatch read it once without putting an allocation on a path
     * that runs on a network thread.
     *
     * <p>The millisecond-to-nanosecond conversion happens here rather than in the file, because an
     * operator thinks in milliseconds and a monotonic clock does not.
     *
     * @param input the validated configuration
     * @return the input settings
     */
    private static @NotNull pandastic.studio.models.internal.input.InputSettings inputSettings(
            @NotNull InputSettings input
    ) {
        return new pandastic.studio.models.internal.input.InputSettings(
                InputTuning.ofMillis(
                        input.doubleTapWindowMillis(),
                        input.holdThresholdMillis(),
                        input.repeatIntervalMillis()),
                input.packetSourceEnabled(),
                input.actionCaptureEnabled(),
                input.actionPulseVisibilityMillis() * InputTuning.NANOS_PER_MILLISECOND,
                input.maxBindings(),
                (long) ((double) input.faultLogIntervalSeconds() * 1_000_000_000.0D),
                input.faultsBeforeDisable());
    }

    private static @NotNull pandastic.studio.models.internal.command.CommandSettings commandSettings(
            @NotNull CommandSettings command
    ) {
        return new pandastic.studio.models.internal.command.CommandSettings(
                command.menuNotPlayerMessage(),
                command.reloadStartedMessage(),
                command.reloadAppliedMessage(),
                command.reloadRebuildMessage(),
                command.reloadRefusedMessage(),
                command.reloadDiagnosticLine(),
                command.reloadBusyMessage(),
                command.reloadFailedMessage(),
                statusSettings(command));
    }

    /**
     * Every line the two status commands say, as one value.
     *
     * <p>A nested record rather than more components on {@link #commandSettings}, unlike the rest of this
     * file's one-component-per-key mappings: the status section alone is more keys than every other
     * command line put together, and the three groups below — the box, the health report, the statistics
     * report — are read by different methods of the reporter. Grouping them is what lets
     * {@code StatusReport.health} take the health labels and nothing else.
     *
     * <p>Carried whole by the snapshot through the command settings, so {@code ConfigService::command}
     * keeps satisfying the command layer's source directly and with a stable identity.
     *
     * @param command the validated configuration
     * @return the status settings
     */
    private static @NotNull StatusSettings statusSettings(@NotNull CommandSettings command) {
        return new StatusSettings(
                command.statusVerbose(),
                command.statusShowKnownGaps(),
                new StatusSettings.Box(
                        command.statusBoxTop(),
                        command.statusBoxRowPrefix(),
                        command.statusBoxBottom(),
                        command.statusBoxColumnGap()),
                new StatusSettings.Health(
                        command.statusHealthTitle(),
                        command.statusHealthPartCell(),
                        command.statusHealthStateOk(),
                        command.statusHealthStateDegraded(),
                        command.statusHealthStateDown(),
                        command.statusHealthVerdictHealthy(),
                        command.statusHealthVerdictDegraded(),
                        command.statusHealthVerdictFaulted(),
                        command.statusHealthPartRenderer(),
                        command.statusHealthPartConfiguration(),
                        command.statusHealthPartRigs(),
                        command.statusHealthPartSimulation(),
                        command.statusHealthPartDrivers(),
                        command.statusHealthPartAi(),
                        command.statusHealthPartInput(),
                        command.statusHealthRendererActive(),
                        command.statusHealthRendererMissing(),
                        command.statusHealthConfigurationLive(),
                        command.statusHealthConfigurationTrouble(),
                        command.statusHealthRigsLoaded(),
                        command.statusHealthLoopRunning(),
                        command.statusHealthLoopStopped(),
                        command.statusHealthLoopRedispatch(),
                        command.statusHealthAiActive(),
                        command.statusHealthAiUnavailable(),
                        command.statusHealthInputActive(),
                        command.statusHealthInputDegraded(),
                        command.statusHealthSummary(),
                        command.statusHealthGapLine(),
                        command.statusHealthGapEmissionMetrics(),
                        command.statusHealthGapRigDiagnostics()),
                new StatusSettings.Statistics(
                        command.statusStatisticsTitle(),
                        command.statusStatisticsMetricCell(),
                        command.statusStatisticsValueCell(),
                        command.statusStatisticsNoteCell(),
                        command.statusStatisticsMetricModels(),
                        command.statusStatisticsMetricDecorations(),
                        command.statusStatisticsMetricVehicles(),
                        command.statusStatisticsMetricRegistered(),
                        command.statusStatisticsMetricSimulations(),
                        command.statusStatisticsMetricDrivers(),
                        command.statusStatisticsMetricRigs(),
                        command.statusStatisticsMetricRigBones(),
                        command.statusStatisticsMetricPosedBones(),
                        command.statusStatisticsMetricSimulationRate(),
                        command.statusStatisticsMetricEmissionRate(),
                        command.statusStatisticsMetricTransformRate(),
                        command.statusStatisticsMetricInputBindings(),
                        command.statusStatisticsMetricInputIssues(),
                        command.statusStatisticsNoteVehicleEntries(),
                        command.statusStatisticsNoteEmissionWindow(),
                        command.statusStatisticsNoteTransformRate(),
                        command.statusStatisticsNoteRedispatchPending(),
                        command.statusStatisticsSummary()));
    }

    /**
     * What came out of one mapping attempt: the snapshot, or everything that was wrong.
     *
     * <p>The same shape as {@link pandastic.studio.models.internal.rig.RigLoadResult}, deliberately —
     * a reader who has met one has met the other. The difference is that this one has no partial
     * success to report: either every file was good and there is a snapshot, or there is none.
     *
     * @param snapshot    the validated snapshot, or {@code null} when it was refused
     * @param diagnostics everything that was wrong, empty on success
     */
    public record Result(@Nullable ConfigSnapshot snapshot, @NotNull List<ConfigDiagnostic> diagnostics) {

        public Result {
            diagnostics = List.copyOf(diagnostics);
            if ((snapshot == null) == diagnostics.isEmpty()) {
                throw new IllegalArgumentException(
                        "A mapping result carries either a snapshot or at least one diagnostic");
            }
        }

        /** Whether a snapshot came out of this mapping. */
        public boolean isSuccess() {
            return this.snapshot != null;
        }

        /**
         * The snapshot, for a caller that treats a refusal as a programming error rather than as
         * operator input — which is exactly what {@link ConfigSnapshot#defaults()} is.
         *
         * @return the snapshot
         * @throws IllegalStateException if the mapping was refused, with every diagnostic in the message
         */
        public @NotNull ConfigSnapshot snapshotOrThrow() {
            if (this.snapshot == null) {
                final StringJoiner joined = new StringJoiner("; ");
                for (final ConfigDiagnostic diagnostic : this.diagnostics) {
                    joined.add(diagnostic.format());
                }
                throw new IllegalStateException("The configuration was refused: " + joined);
            }
            return this.snapshot;
        }
    }
}
