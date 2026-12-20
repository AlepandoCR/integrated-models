package pandastic.studio.models.internal.vehicle;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.vehicle.RiderIntent;
import pandastic.studio.models.internal.nms.MovementBridge;
import pandastic.studio.models.internal.nms.RiderInputBridge;

import java.util.Objects;
import java.util.UUID;

/**
 * A vehicle hosted on a Bukkit entity: the only class in this package that names a platform type.
 *
 * <h2>The entity scheduler, not the region scheduler</h2>
 * A vehicle changes region for a living. The entity scheduler is the only dispatcher that tracks that:
 * it guarantees the body runs on whichever region owns the entity <em>at that moment</em>, with the
 * entity actually present, and it reports the entity's removal through a retired callback. A region
 * scheduler is pinned to the region the task was posted from, so the first time the vehicle drives across
 * a boundary it is being written from the wrong thread — silently, because the platform has no strict
 * check to fire.
 *
 * <p>Two of its documented properties shape the code below. Scheduling can fail, returning null, if the
 * entity is already gone; and the retired callback runs in critical code that must not remove entities,
 * load chunks or load worlds. The first is why {@link #repeat} is nullable and the second is why
 * {@link VehicleImpl} declines to dismount from that path.
 *
 * <h2>The four ways this class can move an entity, and why there are four</h2>
 * <ul>
 *   <li>{@link #setYaw(float)} goes through plain Bukkit. A rotation is not subject to the owned-chunk
 *       rule, so no adapter is needed and none is used.</li>
 *   <li>{@link #moveLocal} goes through the Mojang-mapped seam, because the operation that applies a
 *       displacement <em>with collision</em> is not exposed by Bukkit at all. Without it a vehicle would
 *       either pass through walls or have to reimplement collision, and the second is worse than the
 *       first.</li>
 *   <li>{@link #teleport} goes through the platform's own asynchronous teleport, deliberately and not
 *       through the seam. It is the supported path for leaving a region, it carries the whole passenger
 *       tree, and it has to keep working when there is no adapter at all.</li>
 *   <li>{@link #launchVertical} goes through plain Bukkit too, and it is the only one of the four that
 *       does not move the entity at all: it hands the platform a <em>velocity</em> and lets the
 *       platform's own physics perform the arc. That is why it needs no adapter and why nothing vertical
 *       ever reaches the threshold the other three are judged against.</li>
 * </ul>
 *
 * <h2>It also spawns the seat carriers, and does not seat anybody on the root</h2>
 * A rider sits on a <strong>locator</strong> of the model, through an invisible carrier entity — see
 * {@link SeatCarrier} — so this class spawns carriers in the root's world and has no {@code mount} at
 * all. The root's own {@link #dismount()} survives for one reason only: a passenger somebody else put on
 * it must not be left aboard a vehicle that has stopped.
 *
 * <h2>Why ownership is checked rather than assumed</h2>
 * {@code Bukkit.isOwnedByCurrentRegion(entity)} is documented as the only appropriate way to check for
 * ownership of an entity, because retrieving its location is undefined unless the current region owns it.
 * Undefined, not racy: there is no exception and no log line, just a coordinate assembled from two
 * different ticks — or a position write that is discarded. The check costs a thread-local read, and the
 * alternative is a class of corruption that cannot be reproduced on demand.
 */
public final class EntityVehicleHost implements VehicleHost {

    /**
     * Initial delay of the control loop, in ticks.
     *
     * <p><strong>A platform constraint, not a tunable.</strong> The entity scheduler treats any delay
     * below one tick as one tick, so this is the earliest a dispatched task can run — and the earliest is
     * what is wanted, because until the first step lands the vehicle is not being driven.
     */
    private static final long INITIAL_DELAY_TICKS = 1L;

    /**
     * Delay of a deferred teardown step, in ticks.
     *
     * <p><strong>The same platform constraint.</strong> {@link #submit} exists to get world mutation onto
     * the owning thread, and one tick is the soonest the scheduler will do that.
     */
    private static final long DEFERRED_DELAY_TICKS = 1L;

    /**
     * Pitch written alongside every heading.
     *
     * <p><strong>Structural.</strong> This layer is authoritative about the heading and has no opinion
     * about the pitch, and the platform's rotation call takes both — so the pitch has to be something.
     * Level is the only value that is not a decision: a vehicle's model is posed by the rig, so a pitched
     * root entity would tilt the hitbox away from the thing a player sees without changing the thing
     * they see.
     */
    private static final float LEVEL_PITCH_DEGREES = 0F;

    /**
     * Largest height above its own column's surface at which a root still counts as standing on it, in
     * blocks.
     *
     * <h2>A platform fact, derived — not a tunable</h2>
     * The discriminator this tolerance has to make is between two populations with a measured gap
     * between them. A root that is <em>standing</em> on its surface and merely carries a stale support
     * flag sits at a height of exactly zero above it, give or take double rounding: nothing vertical has
     * moved it since the platform's own collision last rested it there. A root that is genuinely in the
     * air is displaced by its own physics, and the <strong>smallest</strong> vertical step the platform's
     * integrator ever takes is the first settling tick from rest: {@code (0 − 0.08) × 0.98 = 0.0784}
     * blocks — the gravity and drag constants of {@code LivingEntity.travelInAir} on this server, the
     * same recurrence the launch work measured flights against. Every later fall tick is larger. Half
     * that smallest step separates the two populations with the same margin on both sides, and no value
     * an operator could choose would classify anything differently: below it only float slop, above it
     * only real motion. A key here would be the switch labelled "permit misclassification". See
     * {@link #restsOnItsColumn}.
     */
    private static final double GROUND_CONTACT_TOLERANCE_BLOCKS = (0.08D * 0.98D) / 2.0D;

    private final @NotNull Plugin plugin;
    private final @NotNull Entity entity;
    private final @NotNull UUID rootId;
    private final @NotNull MovementBridge movement;
    private final @NotNull RiderInputBridge input;
    private final boolean localMove;

    /**
     * The last column ahead this region was allowed to read, so that a refused walk reports the ground it
     * last saw instead of reporting none.
     *
     * <p>Per host rather than per sample, and the whole argument is on {@link TerrainAheadMemory}. One
     * host is one vehicle, and this field is written and read only by {@link #probeTerrain} — which runs
     * on the thread that owns the root entity — so it is region-confined exactly as the
     * {@link TerrainSample} it feeds and the {@link TerrainSampleGate} that rations it are. Nothing here
     * is volatile and nothing needs to be.
     */
    private final @NotNull TerrainAheadMemory ahead = new TerrainAheadMemory();

    /**
     * @param plugin   whose scheduler owns the control loop
     * @param entity   the root entity
     * @param movement the Mojang-mapped movement seam. Never absent as an object: a server with no
     *                 adapter gets a bridge whose methods all decline, which this class turns into
     *                 "every move is a teleport" rather than into a vehicle that does not work
     * @param input    where the rider's held keys are read from
     */
    public EntityVehicleHost(
            @NotNull Plugin plugin,
            @NotNull Entity entity,
            @NotNull MovementBridge movement,
            @NotNull RiderInputBridge input
    ) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.entity = Objects.requireNonNull(entity, "entity");
        this.movement = Objects.requireNonNull(movement, "movement");
        this.input = Objects.requireNonNull(input, "input");
        // Captured once, because it is the one thing the teardown path needs from a thread that may not
        // own the entity, and because reading it after removal is not guaranteed to work.
        this.rootId = entity.getUniqueId();
        // Asked once. The answer is a property of the adapter rather than of the entity, so a per-step
        // call would be a virtual dispatch per vehicle per tick for a constant.
        this.localMove = movement.supportsLocalMove();
    }

    @Override
    public @NotNull UUID rootId() {
        return this.rootId;
    }

    @Override
    public boolean isAlive() {
        return this.entity.isValid();
    }

    @Override
    public boolean isOwnedByCurrentThread() {
        return Bukkit.isOwnedByCurrentRegion(this.entity);
    }

    /**
     * {@inheritDoc}
     *
     * <p>Read through the entity every time rather than captured once at construction, because an entity
     * can be moved between worlds by anything — another plugin, a portal, a command — and a cached answer
     * would then be the one thing a world check must not be: confidently wrong.
     */
    @Override
    public @NotNull UUID worldId() {
        return this.entity.getWorld().getUID();
    }

    @Override
    public boolean readInto(@NotNull VehicleSample sample) {
        Objects.requireNonNull(sample, "sample");
        if (!this.entity.isValid()) {
            return false;
        }
        // One read of each coordinate, straight into the caller's buffer. Legal only because this runs
        // on the owning region thread, and cheap enough per tick per vehicle: the component getters
        // avoid allocating the Location that getLocation() would.
        final double x = this.entity.getX();
        final double y = this.entity.getY();
        final double z = this.entity.getZ();
        sample.set(
                x,
                y,
                z,
                this.entity.getYaw(),
                // Two terms. The platform's own flag, believed only for a root whose own physics is what
                // writes it; and otherwise the geometric fact the flag is a cache of. A root whose flag
                // says grounded is grounded. A root whose flag says airborne, and a root whose flag means
                // nothing, are both asked the blocks — see restsOnItsColumn for why the flag alone cannot
                // be trusted off the platform's own tick, and physicsOwnsVertical for when it means
                // nothing at all.
                //
                // The second term used to be an unconditional SUPPORTED for a root whose physics does not
                // fall it, and that was this layer's longest-silent inversion: it is the condition an
                // AIRCRAFT root is required to be in — a flying profile's root must have gravity switched
                // off or the platform's own fall beats everything the aircraft commands — so every
                // aircraft on the server read as standing on the ground for the whole of its life, and
                // FlightSolver's runway branch was the only branch it ever took. No pitch, no bank, no
                // coordinated turn and a vertical floored at zero, with every coefficient in the file
                // correct. The substitution's own argument does not survive the case either: "it cannot be
                // put into the air by being handed a velocity, so it must keep its friction and its climb"
                // is about a root nothing lifts, and this layer lifts an aircraft itself, as a
                // displacement. The geometry answers both roots correctly instead of trading one for the
                // other — a weightless root resting on its column still reads grounded, so a ground
                // vehicle on a marker or gravity-off root keeps the friction and the climb that
                // substitution was protecting.
                (physicsOwnsVertical(this.entity) && this.entity.isOnGround())
                        || restsOnItsColumn(x, y, z));
        return true;
    }

    /**
     * Whether the root is standing on the surface of the column it is in, read from the blocks.
     *
     * <h2>Why the support flag needs corroborating at all</h2>
     * {@code Entity.move} writes {@code onGround = verticalCollision && movement.y < 0}
     * unconditionally, so this layer's own horizontal in-place writes set it {@code false} on every
     * driven step — and the only thing that ever sets it {@code true} again is the platform's own
     * per-tick settling move ({@code travelInAir}'s {@code −0.0784} against the ground). That restore
     * runs only while the root's self-tick runs. A root whose self-tick the platform is not running —
     * an entity the activation range left inactive with no player in range, an armour stand on a server
     * with {@code armor-stands.tick: false}, any future throttling — therefore reads
     * <em>permanently airborne from the first driven step</em>, which costs it its friction, its
     * acceleration from rest and its climb, silently, with every coefficient correct. The flag is a
     * cache of a geometric fact; when the cache says "in the air", the fact itself is one short column
     * scan away, using the same collision-shape reading the probe already trusts for every climb.
     *
     * <h2>What it costs, and when</h2>
     * Nothing on a healthy server: a root whose self-tick runs reads {@code onGround == true} at the top
     * of every driven control step (the settling move is the last vertical writer each tick), so the
     * short-circuit above never reaches this. It is evaluated only while the flag reads false — a real
     * flight, a real fall, or the stale case it exists for — and is then two to four block reads in the
     * root's own column, which the owning region may always read. A genuinely airborne root pays those
     * reads per step for the length of its flight; the probe ahead of it costs more.
     *
     * <p>And it is evaluated on <em>every</em> step of a root whose own physics does not own its vertical,
     * because for that root the flag answers nothing and there is no cheaper fact to short-circuit on. An
     * aircraft is the case: two to four block reads per aircraft per control step, in the column it is
     * already in, against a terrain probe it does not take at all — {@code VehicleImpl.sampleTerrain}
     * returns before reading a block for an inert terrain response, which is what an aircraft's is.
     *
     * <h2>What it deliberately does not change</h2>
     * A mid-climb root hangs <em>above</em> its own column by the rise already applied, so it reads
     * either way here depending on how far the climb has lifted it — and both readings are safe, by the
     * two halves that already exist: a grounded verdict takes the ordinary servo path, and an airborne
     * one is protected from cancelling the climb by {@code VehicleStepper.isAirborne}'s own third term.
     * A launch leaves the lip faster than the tolerance in its first tick at every speed a launch is
     * worth having at ({@code v₀ > 0.0392} blocks/tick; below that the "arc" is beneath one tick of the
     * platform's own gravity). And a descending arc that happens to cross the tolerance band at a tick
     * boundary reads grounded one step before the platform would have said so — the step on which it is
     * landing anyway.
     *
     * @param x the root's x, as this step read it
     * @param y the root's y, as this step read it
     * @param z the root's z, as this step read it
     * @return whether the root stands within {@link #GROUND_CONTACT_TOLERANCE_BLOCKS} of the highest
     *         collision face below it in its own column
     */
    private boolean restsOnItsColumn(double x, double y, double z) {
        final double surface = surfaceIn(
                this.entity.getWorld(),
                (int) Math.floor(x),
                (int) Math.floor(z),
                y,
                // One block down is the whole window: a surface further below than the tolerance cannot
                // satisfy the comparison, and the extra block is what lets a fence or a wall in the cell
                // below answer with the over-cell collision top it actually has.
                y - 1.0D);
        return !Double.isNaN(surface) && y - surface <= GROUND_CONTACT_TOLERANCE_BLOCKS;
    }

    /**
     * Whether the platform's own physics moves this root vertically.
     *
     * <h2>The one place in this plugin that asks what type a root is, and why it has to</h2>
     * Because {@link org.bukkit.entity.Entity#isOnGround()} is only ever restored by a vertical move, and
     * a root that never makes one would read as airborne for ever after this layer's first in-place
     * write. {@code Entity.move} sets the flag from {@code verticalCollision && movement.y < 0}
     * unconditionally, so a horizontal displacement with no rise sets it false; the platform's own
     * descending move on the following tick is what sets it true again. Take that move away and the flag
     * is false until the vehicle is destroyed — and a vehicle that is permanently airborne never applies
     * friction and never climbs a step, with nothing anywhere to point at.
     *
     * <p>An {@code ArmorStand} — which is what a vehicle root usually is — runs
     * {@code LivingEntity.travel} only under its own {@code hasPhysics()}, which the 26.3 server computes
     * as {@code !isMarker() && !isNoGravity()}; {@code isEffectiveAi()} gates on the same predicate. So
     * those are exactly the two conditions asked here, through Bukkit: gravity for any entity, and
     * marker-ness for an armour stand. A root that fails either has a support flag that means
     * <strong>nothing</strong> — it is never written true and never written false by anything the platform
     * does — so {@link #readInto} asks the blocks instead of believing it.
     *
     * <p>It used to answer <strong>grounded</strong> unconditionally for such a root, on the argument that
     * "it cannot be put into the air by being handed a velocity, so it must keep its friction and its
     * climb". The conclusion is right and the premise is not universal: an <em>aircraft</em> root is
     * required to be in exactly this state, because a flying profile's vertical is commanded as a
     * displacement and the platform's own fall would otherwise beat it — so this layer lifts that root
     * itself, and the substitution told every aircraft on the server it was standing on the ground for the
     * whole of its life. The geometric reading keeps the conclusion without the premise: a weightless root
     * resting on its column reads grounded and keeps both, and one that is genuinely in the air reads what
     * it is.
     *
     * <p>Read <strong>every step and never cached</strong>, which is {@link #worldId()}'s lesson:
     * {@code setGravity} and {@code setMarker} can be called by anything at any time, and a cached answer
     * would be the one thing this question must not be — confidently wrong. Two interface calls on the
     * handle, both plain field reads.
     *
     * <h2>One root kind it does not cover, named rather than left to be discovered</h2>
     * Gravity and marker-ness are the two conditions an <em>armour stand</em> runs its vertical move
     * under, and an armour stand is what a vehicle root is in practice. They are not the same question as
     * "does this class have a vertical move at all", and one kind of root answers the two differently: a
     * display or an interaction entity reports {@code hasGravity()} true and never falls, because
     * {@code Display.tick()} on the 26.3 server contains no {@code move} call at all — it does
     * interpolation bookkeeping and nothing else. Such a root therefore reads as airborne from the first
     * in-place write this layer makes and never reads grounded again, which costs it its friction and its
     * climb. Nothing in this project builds one and {@code VehicleBinder} does not refuse one either, so
     * it is reachable by a consumer and is stated here rather than in a report nobody reads next year.
     * The predicate that would cover it is a third condition — that the root is a
     * {@link org.bukkit.entity.LivingEntity}, which is what runs the {@code travel} pass — and it is
     * deliberately not added here without the decision to add it.
     *
     * @param entity the root
     * @return whether its own physics owns its vertical axis
     */
    private static boolean physicsOwnsVertical(@NotNull Entity entity) {
        if (!entity.hasGravity()) {
            return false;
        }
        return !(entity instanceof ArmorStand stand) || !stand.isMarker();
    }

    /**
     * {@inheritDoc}
     *
     * <p>The column the root entity is in, which this region owns by definition, and then the columns
     * ahead of it along {@code headingDegrees} that {@code runBlocks} covers, which it may not. Each of
     * those is read only after {@link Bukkit#isOwnedByCurrentRegion(World, int, int)} and
     * {@link World#isChunkLoaded(int, int)} both say yes — ownership because the read is otherwise
     * illegal, and loadedness because a read of an unloaded chunk is a chunk <em>load</em>, which is the
     * one operation a ticking region is least allowed to perform inline. {@code isChunkLoaded} is the
     * query that answers it without performing it; nothing on this path can generate or load a chunk. The
     * walk stops at the first column that fails either test rather than skipping it, because a column
     * past one that could not be read is a column whose own near face nobody has seen. See the seam's own
     * note for why the refusal was chosen over a deferred answer.
     *
     * <h2>A refused walk reports the ground it last saw, which is not the same as refusing to answer</h2>
     * The two guards above and the walk's own stopping rule are <strong>unchanged</strong>: nothing here
     * reads a column it may not, and the walk still stops at the first refusal rather than skipping past
     * it. What changed is what is <em>reported</em> when the walk found nothing at all. It used to report
     * {@link TerrainSample#isAheadKnown()} false, which makes {@link TerrainSample#rise()} exactly zero
     * and arms no climb — so a vehicle standing beside a region boundary accelerated and steered
     * perfectly and silently stopped stepping onto blocks, with nothing logged. On Folia the boundaries
     * follow the players, so that symptom follows them too; see {@link TerrainAheadMemory} for the report
     * it was diagnosed from and for the second symptom, a climb in flight being cancelled because the
     * look-ahead crossed a boundary mid-rise.
     *
     * <p>So the three outcomes are now, in order:
     *
     * <ul>
     *   <li><strong>The nearest column was readable.</strong> Everything is as it was, and the memory is
     *       brought up to date — which includes <em>deleting</em> it when the column that was read held no
     *       surface. A ledge has to keep reading as a ledge, because the launch and the climb cancel both
     *       hang off that, and a measurement supersedes a memory in both directions.</li>
     *   <li><strong>Refused, and the memory still describes ground ahead.</strong> The remembered surface
     *       is reported, with its run and clearance reduced by the approach the vehicle has made since —
     *       so a carried reading closes on the vehicle exactly as a measured one would. The sample says
     *       {@link TerrainSample#isAheadCarried()} so a reader can tell; no decision in the engine
     *       branches on it, and that is argued where it is reported rather than here.</li>
     *   <li><strong>Refused, with no usable memory.</strong> Bit-identical to what this method reported
     *       before the memory existed: no ahead support, no rise, no climb.</li>
     * </ul>
     *
     * <p>The column under the vehicle is read on all three, because it is never refused — the chunk a
     * ticking entity is in is owned by the region ticking it.
     *
     * <p>Both questions are skipped for a column in the vehicle's own chunk, which is where the nearest
     * one spends fifteen sixteenths of its life. That is not a shortcut around the rule — it is the rule,
     * restated: the chunk the ticking entity is in is owned by the region ticking it and is loaded by
     * construction.
     *
     * <h2>What the walk costs, because this is the only thing in the plugin that reads blocks</h2>
     * Two of the columns are scanned downward and the rest are not, which is what keeps a longer run
     * affordable:
     *
     * <ul>
     *   <li>the vehicle's own column, from its base down to {@code reachBlocks} below — four reads at the
     *       shipped reach;</li>
     *   <li>the <strong>nearest</strong> column ahead, from {@code reachBlocks} above to the same below,
     *       because it is the only one a <em>downhill</em> answer can come from: a vehicle nosing over a
     *       ledge is reacting to the ground immediately in front of it;</li>
     *   <li>every column past it, upward only, from the vehicle's own surface to {@code reachBlocks}
     *       above — two reads at the shipped reach, because the only question left is whether that column
     *       is <em>higher</em>, and a column that is not is one the vehicle will drive onto without
     *       doing anything about it.</li>
     * </ul>
     *
     * So the run grows the cost by about two reads a column rather than by a whole column scan, and it
     * only grows at all for a vehicle actually moving — see {@link TerrainSampling#probeRunBlocks}.
     *
     * <h2>The nearest column that differs is the one reported</h2>
     * Not the furthest, and not an average. The walk stops at the first column higher than the vehicle's
     * own surface, because that is the obstacle the vehicle meets first and the one a climb has to clear;
     * {@link TerrainSample#aheadRunBlocks()} carries how far away it was, which is what makes the grade
     * gentler for a step further off. When nothing ahead is higher the nearest column's own full reading
     * is reported, which is what gives the flat and downhill answers their old behaviour exactly.
     */
    @Override
    public boolean probeTerrain(
            @NotNull TerrainSample sample,
            float reachBlocks,
            float headingDegrees,
            float runBlocks
    ) {
        Objects.requireNonNull(sample, "sample");
        if (!this.entity.isValid()) {
            // Forgotten as well as reported, because a root that has gone is not a root whose next
            // reading continues this one: nothing will ever approach that column again.
            this.ahead.forget();
            sample.unavailable();
            return false;
        }

        final World world = this.entity.getWorld();
        final double x = this.entity.getX();
        final double y = this.entity.getY();
        final double z = this.entity.getZ();

        // The column the vehicle is in, scanned downward from the block its base is inside. Starting at
        // the base rather than above it is what makes a vehicle already part-way into a step read the top
        // of that step as its surface, which is the honest answer and the one that leaves the climb that
        // is in flight alone.
        final int ownX = (int) Math.floor(x);
        final int ownZ = (int) Math.floor(z);
        final double surfaceY = surfaceIn(world, ownX, ownZ, y, y - reachBlocks - 1.0D);

        // Minecraft yaw grows clockwise from +Z, so the facing is (-sin, cos). The same convention
        // VehicleSolver projects its displacement into, so the probe looks where the vehicle is going.
        final double heading = Math.toRadians(headingDegrees);
        final double stepX = -Math.sin(heading);
        final double stepZ = Math.cos(heading);
        final int columns = columnsIn(runBlocks);

        // What will be reported, and what the walk has most recently looked at. Two pairs rather than
        // one: the reported column is the nearest that differs and the walk may have gone past it
        // without finding anything, in which case the clearance still has to be the reported one's.
        boolean aheadReadable = false;
        double surfaceYAhead = TerrainSample.NO_SURFACE;
        double aheadRun = TerrainSample.PROBE_RUN_BLOCKS;
        int reportedX = ownX;
        int reportedZ = ownZ;
        int walkedX = ownX;
        int walkedZ = ownZ;

        for (int column = 1; column <= columns; column++) {
            final double run = (double) column * (double) TerrainSample.PROBE_RUN_BLOCKS;
            final int columnX = (int) Math.floor(x + stepX * run);
            final int columnZ = (int) Math.floor(z + stepZ * run);
            if (column > 1 && columnX == walkedX && columnZ == walkedZ) {
                // The ray has not left the previous column yet, which happens whenever the heading is
                // near an axis and the entity sits deep inside a block. Re-reading it would be the same
                // reads for the same answer.
                continue;
            }
            if (!isReadable(world, columnX, columnZ, ownX, ownZ)) {
                // Stop rather than skip: see the method note.
                break;
            }
            walkedX = columnX;
            walkedZ = columnZ;

            if (column == 1) {
                // The one column scanned both ways, and the one reported unless something higher turns
                // up further out — which is what gives flat ground and a ledge exactly the answer they
                // had before the walk existed.
                aheadReadable = true;
                surfaceYAhead =
                        surfaceIn(world, columnX, columnZ, y + reachBlocks, y - reachBlocks - 1.0D);
                aheadRun = run;
                reportedX = columnX;
                reportedZ = columnZ;
                if (isHigherThan(surfaceYAhead, surfaceY)) {
                    break;
                }
                if (Double.isNaN(surfaceY)) {
                    // Nothing under the vehicle to be higher than, so no column further out can be the
                    // obstacle and walking on would be reads for an answer that cannot change.
                    break;
                }
                continue;
            }

            // Upward only, from the vehicle's own surface: the only question left is whether this column
            // is higher, and the answer is NO_SURFACE when it is not.
            final double columnSurface =
                    surfaceIn(world, columnX, columnZ, y + reachBlocks, surfaceY);
            if (isHigherThan(columnSurface, surfaceY)) {
                surfaceYAhead = columnSurface;
                aheadRun = run;
                reportedX = columnX;
                reportedZ = columnZ;
                break;
            }
        }

        if (aheadReadable) {
            final double clearance = clearanceTo(x, z, stepX, stepZ, reportedX, reportedZ);
            // Unconditionally, including for a column that held no surface: remember() is also what
            // deletes a memory a measurement has superseded, and keeping both halves in one call is what
            // makes them impossible to split up.
            this.ahead.remember(x, y, z, stepX, stepZ, surfaceYAhead, aheadRun, clearance);
            sample.set(y, surfaceY, true, surfaceYAhead, aheadRun, clearance);
            return true;
        }

        if (this.ahead.describesGroundAhead(x, y, z, stepX, stepZ)) {
            sample.set(y, surfaceY, true, this.ahead.surfaceYAhead(),
                    this.ahead.runBlocksFrom(x, z), this.ahead.clearanceBlocksFrom(x, z), true);
            return true;
        }

        // Nothing readable and nothing usable remembered, which is what this method reported for every
        // refusal before the memory existed. Forgetting here rather than leaving the reading to be
        // re-tested is what stops a value that has failed a bound coming back: the bounds are not
        // monotone in the heading, so a vehicle that turned away and back could otherwise resume acting
        // on a reading it had already been judged to have left behind.
        this.ahead.forget();
        sample.set(y, surfaceY, false, surfaceYAhead, aheadRun, TerrainSample.NO_CLEARANCE);
        return true;
    }

    /**
     * Whether a column's surface stands above the vehicle's own, with either being absent meaning no.
     *
     * <p>A comparison and not a subtraction, so that {@link TerrainSample#NO_SURFACE} — which is a NaN —
     * answers {@code false} on both sides rather than propagating. A column with no surface in the
     * scanned window is not higher, and a vehicle with no surface under it has nothing for a column to be
     * higher than.
     */
    private static boolean isHigherThan(double columnSurface, double surfaceY) {
        return !Double.isNaN(columnSurface) && !Double.isNaN(surfaceY) && columnSurface > surfaceY;
    }

    /**
     * How many columns a run of {@code runBlocks} covers.
     *
     * <p>Rounded up, because a run that reaches a fraction of the way into a column is a run that has to
     * ask about that column, and floored at one: the nearest column is the whole of what a grade or a
     * step is read from, so a probe that asked about none would read the ground and learn nothing.
     */
    private static int columnsIn(float runBlocks) {
        if (!Float.isFinite(runBlocks)) {
            return 1;
        }
        return Math.max(1, (int) Math.ceil(runBlocks / TerrainSample.PROBE_RUN_BLOCKS));
    }

    /**
     * Whether this region may read the column at {@code (blockX, blockZ)} right now.
     *
     * <p>True for free when it shares the vehicle's own chunk; see the probe's note for why that is the
     * rule rather than an exception to it.
     */
    private static boolean isReadable(
            @NotNull World world,
            int blockX,
            int blockZ,
            int ownX,
            int ownZ
    ) {
        final int chunkX = blockX >> 4;
        final int chunkZ = blockZ >> 4;
        if (chunkX == ownX >> 4 && chunkZ == ownZ >> 4) {
            return true;
        }
        return Bukkit.isOwnedByCurrentRegion(world, chunkX, chunkZ)
                && world.isChunkLoaded(chunkX, chunkZ);
    }

    /**
     * How far the vehicle may still travel along its heading before its own box touches a column.
     *
     * <h2>Why the entity's width is in it</h2>
     * Because the thing that stops the vehicle is its bounding box, not its centre. The platform resolves
     * a move's y axis before its horizontal ones, so a rise large enough by the time the <em>box</em>
     * reaches the face clears the step inside that same write — and a rise that is still going when the
     * box arrives is a vehicle stopped dead with its climb half finished. Half a width is therefore the
     * margin, and it is read from the entity rather than configured: it is a property of whichever root
     * the consumer chose, and a key for it would be the same fact stated twice.
     *
     * <p>The entry distance is the later of the two per-axis crossings, which is what makes it the entry
     * into the square rather than into the slab: a ray already inside the column on one axis gives a
     * negative crossing there and the other axis decides. Zero means the box is already touching, which
     * is the honest answer and the one that gets a wedged vehicle its one-tick rise.
     */
    private double clearanceTo(
            double x,
            double z,
            double stepX,
            double stepZ,
            int blockX,
            int blockZ
    ) {
        final double entry = Math.max(
                axisEntry(x, stepX, blockX), axisEntry(z, stepZ, blockZ));
        if (!Double.isFinite(entry)) {
            // Travelling parallel to both faces, which only happens for a zero heading vector. There is
            // no arrival to race, so there is no clearance to report.
            return TerrainSample.NO_CLEARANCE;
        }
        return Math.max(0.0D, entry - this.entity.getWidth() / 2.0D);
    }

    /**
     * Distance along one axis until {@code from} enters the block coordinate {@code block}.
     *
     * <p>Negative when it is already inside, which is what lets the caller take the later of the two;
     * {@link Double#NEGATIVE_INFINITY} when there is no motion on this axis at all, so that the other one
     * decides and a zero vector reports no crossing anywhere.
     */
    private static double axisEntry(double from, double direction, int block) {
        if (direction > 0.0D) {
            return ((double) block - from) / direction;
        }
        if (direction < 0.0D) {
            return ((double) block + 1.0D - from) / direction;
        }
        return Double.NEGATIVE_INFINITY;
    }

    /**
     * The top face of the highest non-passable block in one column, between two world heights.
     *
     * <p>Passability rather than solidity, because the question is whether the vehicle would be stopped
     * by it: a block with no collision — grass, a torch, water — is not a surface a vehicle rests on or
     * climbs onto, however solid its material is.
     *
     * <h2>The face is the block's own collision height, not the top of its cell</h2>
     * This returned {@code blockY + 1} for the whole of 2.0.0, which reads every non-passable block as a
     * full cube — and that one addition is the entire reason a vehicle only ever stepped onto whole
     * blocks. It is two defects, not one, because the same function answers both columns of the probe:
     * <ul>
     *   <li>A slab, a snow layer or a carpet <em>ahead</em> read as a full block of rise, so the step was
     *       either refused for exceeding {@code stepHeightBlocks} or armed half a block too tall and the
     *       vehicle finished the climb floating above the thing it climbed.</li>
     *   <li>A vehicle standing <em>on</em> a slab read its own surface half a block above where it
     *       actually sat, so the full block in front of it was no longer higher at all: {@code rise()}
     *       came out zero and nothing was armed. That is "it climbs the first half of a slab and never
     *       reaches the next block" — the half it climbed was the ahead column's over-reading, and the
     *       stall after it was the own column's.</li>
     * </ul>
     *
     * <p>So the height comes from {@link org.bukkit.block.Block#getCollisionShape()}, whose boxes are
     * block-relative and whose highest face is where a colliding entity comes to rest: 0.5 on a slab,
     * {@code layers × 0.125} on snow, 0.875 on soul sand, and 1.5 on a fence — which is taller than its
     * own cell and correctly so, since that is the collision a vehicle cannot drive over. The collision
     * shape and not {@link org.bukkit.block.Block#getBoundingBox()}: the latter is the <em>outline</em>,
     * which says 1.0 for soul sand and one layer more than it holds for snow.
     *
     * <p>Non-passable is exactly "the collision shape is not empty" on this platform, so the shape always
     * has a box here and the full-cube fallback below is unreachable rather than a policy. It is kept
     * because the alternative to a wrong height is a {@link TerrainSample#NO_SURFACE} that would make a
     * vehicle fall through whatever a future block shape turns out to be.
     *
     * @param world   the root entity's world, which is the only one this layer reads
     * @param blockX  the column's x
     * @param blockZ  the column's z
     * @param fromY   the world y to start at, scanning downward, clamped to the world's ceiling
     * @param toY     the world y to stop at, clamped to the world's floor
     * @return the top face of the first such block, or {@link TerrainSample#NO_SURFACE}
     */
    private static double surfaceIn(
            @NotNull World world,
            int blockX,
            int blockZ,
            double fromY,
            double toY
    ) {
        final int top = Math.min((int) Math.floor(fromY), world.getMaxHeight() - 1);
        final int bottom = Math.max((int) Math.floor(toY), world.getMinHeight());
        for (int blockY = top; blockY >= bottom; blockY--) {
            final Block block = world.getBlockAt(blockX, blockY, blockZ);
            if (!block.isPassable()) {
                // The top face, not the block's own coordinate: a vehicle stands on the face.
                return blockY + collisionTopOf(block);
            }
        }
        return TerrainSample.NO_SURFACE;
    }

    /**
     * How far up one non-passable block's collision reaches, measured from its own cell's floor.
     *
     * <p>The highest face of any of its collision boxes, which is where an entity falling onto it stops.
     * Not clamped to one: a fence reaches 1.5 and that is the height a vehicle has to clear.
     *
     * @param block a block already known not to be passable
     * @return the block-relative top of its collision, or {@code 1} for the cube fallback described in
     *         {@link #surfaceIn}
     */
    private static double collisionTopOf(@NotNull Block block) {
        double top = Double.NEGATIVE_INFINITY;
        for (final BoundingBox box : block.getCollisionShape().getBoundingBoxes()) {
            top = Math.max(top, box.getMaxY());
        }
        return Double.isFinite(top) ? top : 1.0D;
    }

    @Override
    public @Nullable VehicleTask repeat(
            @NotNull Runnable body,
            @NotNull Runnable retired,
            long periodTicks
    ) {
        Objects.requireNonNull(body, "body");
        Objects.requireNonNull(retired, "retired");
        // The platform hands the body its own handle; the vehicle has no use for it, since it keeps the
        // one returned here and that is the handle it must cancel by hand on disable.
        final ScheduledTask task = this.entity.getScheduler().runAtFixedRate(
                this.plugin, ignoredTask -> body.run(), retired, INITIAL_DELAY_TICKS, periodTicks);
        return task == null ? null : new PlatformVehicleTask(task);
    }

    @Override
    public boolean submit(@NotNull Runnable work) {
        Objects.requireNonNull(work, "work");
        // No retired callback: the whole reason to defer is that the work must not run in critical code,
        // and a retired callback is critical code. A false return says it will never run, which is what
        // the caller needs to know.
        return this.entity.getScheduler().execute(this.plugin, work, null, DEFERRED_DELAY_TICKS);
    }

    @Override
    public boolean supportsLocalMove() {
        return this.localMove;
    }

    @Override
    public boolean moveLocal(double deltaX, double deltaY, double deltaZ) {
        return this.movement.moveLocal(this.entity, deltaX, deltaY, deltaZ);
    }

    /**
     * {@inheritDoc}
     *
     * <p>Read, modify, write — through {@code getVelocity()} and {@code setVelocity(Vector)}, which are
     * the only accessors the platform api offers for the delta. Two {@code Vector}s per launch, which
     * happens once per flight rather than once per step.
     *
     * <p>Three platform facts make this one call rather than several, each read out of the 26.3 server.
     * {@code CraftEntity.setVelocity} fires <strong>no event</strong>, so no listener on another thread
     * can be reached by it; its only side effect beyond {@code setDeltaMovement} is
     * {@code syncVelocity = true}, i.e. one motion packet for a root whose position this layer corrects
     * every tick anyway. And it stores an {@code Exception} into {@code CraftServer.excessiveVelEx} for
     * any component outside {@code ±4.0} — which is why {@code vehicle.yml}'s own launch ceiling is
     * checked against that figure rather than against anything of this plugin's invention.
     */
    @Override
    public boolean launchVertical(double blocksPerTick) {
        final Vector velocity = this.entity.getVelocity();
        // The horizontal components are kept, deliberately: see the seam. setY returns the same Vector,
        // so this is one allocation from the read and one from the platform's own conversion.
        this.entity.setVelocity(velocity.setY(blocksPerTick));
        return true;
    }

    /**
     * {@inheritDoc}
     *
     * <p>The handle's own delta, read through the one accessor the platform api offers. It allocates a
     * {@code Vector} — {@code CraftEntity.getVelocity()} is {@code getDeltaMovement()} handed to
     * {@code CraftVector.toBukkit} — and there is no component getter beside it the way there is for the
     * position, so this is one small object per <em>airborne</em> step and nothing at all on a grounded
     * one, because the caller does not ask.
     *
     * <p>It is read <strong>after</strong> this step's own {@link #moveLocal}, and that is safe rather
     * than merely convenient: {@code Entity.move} revises the delta only through
     * {@code restituteMovementAfterCollisions}, whose y term is guarded by the entity's
     * {@code verticalCollision} flag (bytecode 95–99) and whose x and z terms are guarded by the
     * respective axis collisions. A horizontal in-place write that clips a wall therefore zeroes the
     * horizontal delta and leaves the pending fall untouched, which is exactly the component asked for
     * here.
     */
    @Override
    public double verticalVelocityBlocksPerTick() {
        return this.entity.getVelocity().getY();
    }

    @Override
    public void clearFallDistance() {
        // One field write on the handle, and the whole of what it buys is in the seam's javadoc.
        this.entity.setFallDistance(0F);
    }

    @Override
    public void setYaw(float yawDegrees) {
        this.entity.setRotation(yawDegrees, LEVEL_PITCH_DEGREES);
    }

    @Override
    public void teleport(
            double x,
            double y,
            double z,
            float yawDegrees,
            @NotNull BooleanSink whenDone
    ) {
        Objects.requireNonNull(whenDone, "whenDone");
        // The destination's world is the entity's own: this layer never moves a vehicle between worlds,
        // because a world change is a content decision rather than a movement one.
        final Location destination = new Location(
                this.entity.getWorld(), x, y, z, yawDegrees, LEVEL_PITCH_DEGREES);
        this.entity.teleportAsync(destination, PlayerTeleportEvent.TeleportCause.PLUGIN)
                // whenComplete rather than thenAccept: a relocation that failed has to clear the gate
                // just as surely as one that succeeded, or the vehicle never decides anything again.
                .whenComplete((succeeded, failure) ->
                        whenDone.accept(failure == null && Boolean.TRUE.equals(succeeded)));
    }

    @Override
    public boolean dismount() {
        return this.entity.eject();
    }

    @Override
    public @Nullable SeatCarrier spawnCarrier(
            @NotNull String entityTypeName,
            double x,
            double y,
            double z,
            float yawDegrees
    ) {
        Objects.requireNonNull(entityTypeName, "entityTypeName");
        // The movement seam is shared with the root's, so a server with no adapter moves its carriers the
        // same way it moves its vehicles: through the platform's asynchronous teleport, expensively.
        return EntitySeatCarrier.spawn(
                this.plugin, this.entity, this.movement, entityTypeName, x, y, z, yawDegrees);
    }

    @Override
    public boolean isClientSteered(@NotNull Player candidate) {
        Objects.requireNonNull(candidate, "rider");
        // The authoritative answer when an adapter is present. When one is not, the bridge declines and
        // this returns false — which is why the type-level refusal in ClientSteeredRoots exists and is
        // consulted as well rather than instead.
        return this.movement.isClientSteered(this.entity, candidate);
    }

    @Override
    public @NotNull RiderIntent intentOf(@NotNull Player candidate) {
        Objects.requireNonNull(candidate, "rider");
        return RiderIntent.ofBits(this.input.currentInput(candidate));
    }

    @Override
    public @NotNull String describe() {
        return this.entity.getType() + " " + this.rootId;
    }

    /** The root entity this host drives. */
    public @NotNull Entity entity() {
        return this.entity;
    }

    @Override
    public @NotNull String toString() {
        return "EntityVehicleHost[" + describe() + "]";
    }

    /**
     * Adapts a platform task to the two methods the vehicle layer uses.
     *
     * <p>{@code cancel()} returns nothing useful on this scheduler and {@code isCancelled()} is the whole
     * of the state worth exposing — a task whose entity retired reports itself cancelled, which is how a
     * diagnostic can tell a loop that was stopped from one that stopped itself.
     */
    private record PlatformVehicleTask(@NotNull ScheduledTask task) implements VehicleTask {

        @Override
        public void cancel() {
            this.task.cancel();
        }

        @Override
        public boolean isCancelled() {
            return this.task.isCancelled();
        }
    }
}
