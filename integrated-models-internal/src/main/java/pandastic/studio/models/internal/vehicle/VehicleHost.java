package pandastic.studio.models.internal.vehicle;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.vehicle.RiderIntent;

import java.util.UUID;

/**
 * One root entity, the thread allowed to touch it, and every way this layer is permitted to move it.
 *
 * <h2>The seam the whole Folia argument rests on</h2>
 * On a regionised server an entity may only be touched from the thread ticking the region that owns it,
 * and the platform has no strict checking mode — a cross-region read or write fails <em>silently</em>
 * rather than throwing, leaving a torn coordinate or a position that was never applied. So every
 * operation that touches the world lives behind this one object, whose implementation is the only place
 * in the vehicle layer that names a platform type. Everything else in the package — the steering
 * translation, the solver, the step plan, the teleport decision, the mount rules, the teardown ordering —
 * is logic over this seam and is exercised against a substitute.
 *
 * <h2>Why the scheduler is the entity's and not its region's</h2>
 * An entity scheduler follows its entity across region and world changes, and reports its removal
 * through a retired callback. A region-scheduled task is pinned to the region it was posted from, so a
 * control loop dispatched that way writes positions from the wrong thread the moment the vehicle drives
 * over a boundary — which is precisely what a vehicle does for a living, and it does it silently.
 *
 * <h2>Why there are two ways to move and they are not interchangeable</h2>
 * {@link #moveLocal} writes inside the chunks the region already owns and is the ordinary case;
 * {@link #teleport} is a scheduled transaction that removes the entity and its whole passenger tree from
 * the world and re-adds it on the destination region, later. A ticking region cannot expand its owned
 * chunk set mid-tick, so there is no third option and no trick: a displacement that might leave the
 * owned set has to take the slow path. Which of the two a step needs is
 * {@link pandastic.studio.models.api.vehicle.MoveKind}'s decision, made above this seam from a
 * configured threshold.
 *
 * <p>{@link #moveLocal} may also be unavailable — see {@link #supportsLocalMove()} — because it is the
 * one operation here that needs the Mojang-mapped seam, and that seam can be absent on a Minecraft
 * version no shipped adapter was built for. A host that answers false is not broken; it is a host whose
 * every move costs a teleport.
 */
public interface VehicleHost {

    /**
     * The root entity's identity.
     *
     * <p>On the seam rather than read through the entity, because it is the one thing about the root this
     * layer needs from a thread that may not own it: the teardown path runs from anywhere and has to say
     * which vehicle it belonged to. An identity never changes, so a host is expected to capture it once.
     *
     * @return the root entity's unique identifier
     */
    @NotNull UUID rootId();

    /** Whether the root entity still exists. Only meaningful on the owning thread. */
    boolean isAlive();

    /**
     * Which world the root entity is in, if this host has one.
     *
     * <h2>Why a host has to be able to answer this</h2>
     * Because {@link #teleport} cannot change worlds. It applies the destination inside the world the
     * root is already in, so a caller handing it coordinates meant for another world gets those
     * coordinates <em>here</em> — a vehicle that silently appears somewhere nobody asked for rather than
     * an operation that reports it could not be done. The one caller that takes an absolute destination
     * from outside this layer,
     * {@link pandastic.studio.models.api.vehicle.Vehicle#relocate(org.bukkit.Location, boolean)}, refuses
     * such a destination, and this is what it asks.
     *
     * <p>One read of one final identity on the world object rather than on the entity, so it is cheap and
     * carries no region rule of its own; it is nevertheless only asked on the owning thread, because the
     * world an entity is in is a property of the entity.
     *
     * @return the world's identity, or {@code null} from a host with no world at all — a substitute host
     *         in a test, which makes no claim and therefore refuses no destination
     */
    default @Nullable UUID worldId() {
        return null;
    }

    /**
     * Whether the calling thread is the one allowed to read and mutate the root entity.
     *
     * <p>The guard on this layer's own entry points. The platform will not guard them, so an entry point
     * that happens to be called from the wrong thread produces a corrupt read or a position write that
     * goes nowhere, with no diagnostic at all.
     */
    boolean isOwnedByCurrentThread();

    /**
     * Fills {@code sample} with the root entity's current position, heading and ground state.
     *
     * <p><strong>Owning thread only</strong> — in practice from the body of a task {@link #repeat}
     * dispatched. Everything about the value is undefined otherwise.
     *
     * <p>The ground state is filled unconditionally and by every host, which is what makes
     * {@link pandastic.studio.models.api.vehicle.Vehicle#isAirborne()} correct for every profile — it is
     * deliberately not routed through the terrain sample, which a profile with no terrain response never
     * takes. See {@link VehicleSample#onGround()} for the one point in a step at which it is honest.
     *
     * @param sample a buffer the caller owns and reuses; untouched if this returns {@code false}
     * @return {@code false} if the root entity no longer exists, in which case the vehicle driving it
     *         should stop. This is the second of the two ways a vehicle learns its root is gone, and the
     *         one that catches an entity that is dead but whose scheduler has not been retired yet
     */
    boolean readInto(@NotNull VehicleSample sample);

    /**
     * Fills {@code sample} with what the root entity is standing on and what is ahead of it.
     *
     * <h2>Why this is on the entity seam and not a world one</h2>
     * Because the thread rule is the same rule. A block read is legal only on the region that owns the
     * block, and the region that owns the vehicle's own column is the region that owns the vehicle — so
     * the one object that already knows which thread may touch the root is the one object that can answer
     * this safely. A second seam would be a second place to get the rule wrong.
     *
     * <h2>The look-ahead probe, and what is done about it</h2>
     * The column under the vehicle is always safe: the caller is on the thread that owns the entity, and
     * a region owns the entities in the chunks it owns. The column <em>ahead</em> is not, because a
     * region boundary is a chunk boundary and a vehicle crosses them for a living. Folia neither stops
     * that read nor reports it.
     *
     * <p>So the probe is <strong>clamped to the owning region</strong>: a column ahead is read only when
     * the calling region owns it and it is loaded, and the walk outward stops at the first column that
     * fails either test. The alternative — asking the neighbouring region and using its answer on a
     * later step — was rejected: the answer would arrive for a column the vehicle has already driven
     * into, it would need a second writer into state the control step reads, and the moment it is most
     * wrong is exactly the moment it is needed, a vehicle crossing a boundary at speed.
     *
     * <h2>What a refusal costs, which was stated too cheaply here and was a live defect</h2>
     * This paragraph used to say that a refused sample "costs one step of a vehicle not noticing a step
     * up", and that is only true if the refusal lasts one step. On Folia the region boundaries follow the
     * players, so a refusal lasts as long as a boundary sits near a vehicle — and for all of it
     * {@link TerrainSample#rise()} was exactly zero, so the vehicle silently stopped stepping onto blocks
     * while steering and accelerating perfectly, with nothing logged. See {@link TerrainAheadMemory},
     * which has the report it was diagnosed from.
     *
     * <p>A host may therefore answer the column ahead from <strong>its own last readable reading</strong>
     * rather than reporting none, and say so through {@link TerrainSample#isAheadCarried()}. That is not
     * the rejected deferred answer: nothing is asked of another region and nothing is written by another
     * thread — it is this host's own earlier reading, bounded by the geometry that makes it still about
     * ground ahead of this vehicle. {@link TerrainSample#isAheadKnown()} is consequently false only when
     * the nearest column was refused <em>and</em> the host has nothing usable to carry, which is the
     * honest fallback and is what a host with no memory of its own — including the default below — always
     * reports.
     *
     * <p><strong>Owning thread only.</strong> Everything about the sample is undefined otherwise.
     *
     * @param sample      a buffer the caller owns and reuses. Filled on every outcome, including the
     *                    refusals — see {@link TerrainSample#unavailable()} — so a caller never reads a
     *                    previous step's terrain by accident
     * @param reachBlocks how far above and below the vehicle to look for a surface, in blocks. Derived
     *                    by the caller from the profile's own step height, so this seam holds no tuning
     * @param headingDegrees which way "ahead" is, as the server measures yaw
     * @param runBlocks   how far ahead to look, in blocks. The caller's, derived from the vehicle's speed
     *                    and the ticks a climb takes — see {@link TerrainSampling#probeRunBlocks} — so
     *                    this seam holds no tuning for it either. A host walks the columns the run covers
     *                    and reports the nearest one whose surface differs, with
     *                    {@link TerrainSample#aheadRunBlocks()} saying which that was
     * @return whether anything at all could be read. {@code false} from a host with no world, which is
     *         the default: a substitute host in a test that is not about terrain has no blocks to offer,
     *         and a vehicle with no terrain answer keeps the attitude it had rather than snapping flat
     */
    default boolean probeTerrain(
            @NotNull TerrainSample sample,
            float reachBlocks,
            float headingDegrees,
            float runBlocks
    ) {
        sample.unavailable();
        return false;
    }

    /**
     * Dispatches {@code body} every {@code periodTicks} on the thread allowed to touch the root entity.
     *
     * @param body        the control step, run on the owning thread; never concurrently with itself
     * @param retired     run instead, once, if the root entity is removed. For an entity this is the
     *                    <em>only</em> notification the platform gives that it is gone, which is what
     *                    makes it the authoritative teardown trigger. The platform documents it as
     *                    critical code: it must not remove entities, load chunks or load worlds, so the
     *                    callback a vehicle installs here does cheap bookkeeping and nothing else
     * @param periodTicks ticks between executions
     * @return the handle to cancel with, or {@code null} if the root was already gone — in which case
     *         neither callback will ever run, so the caller owns the unwind
     */
    @Nullable VehicleTask repeat(@NotNull Runnable body, @NotNull Runnable retired, long periodTicks);

    /**
     * Runs {@code work} on the thread allowed to touch the root entity, soon.
     *
     * <p>For the pieces of teardown that mutate the world — putting a rider down, releasing the visual —
     * when the teardown was triggered from somewhere else, which is the normal case for a plugin shutting
     * down.
     *
     * @return {@code false} if there is no such thread any more, meaning the root is gone and
     *         {@code work} will never run
     */
    boolean submit(@NotNull Runnable work);

    /**
     * Whether {@link #moveLocal} does anything on this host.
     *
     * <p>Fixed for the host's life, so a caller may read it once. See the class note for what a
     * {@code false} costs.
     */
    boolean supportsLocalMove();

    /**
     * Moves the root entity by a displacement, with collision, inside the owned chunks.
     *
     * <p>Collision is the point: the displacement may be only partly applied, because the entity ends up
     * where the world let it go rather than where it was asked to. That is what gives a vehicle the
     * step-up, the slab climb and the wall stop that make it feel like it is on the ground, and it is why
     * this layer writes horizontal motion and lets the entity's own physics do the falling.
     *
     * <p>Owning thread only, and only for a displacement the caller has already decided is small enough.
     *
     * @return whether the move was applied at all
     */
    boolean moveLocal(double deltaX, double deltaY, double deltaZ);

    /**
     * Hands the root entity an upward speed, leaving its horizontal movement alone.
     *
     * <h2>A velocity, not a displacement, and that is the whole safety argument</h2>
     * What this writes is the root's own pending movement, which the platform then integrates with its
     * own gravity, its own drag and its own collision-aware move — so the arc belongs to the server and
     * nothing vertical ever becomes a component of a {@code VehicleMove}. The threshold that decides
     * between an in-place write and a relocation therefore sees exactly what it saw before vehicles could
     * jump, and a terminal-velocity descent — which at 3.92 blocks a tick would be judged a teleport
     * against a four-block threshold — is never offered to it.
     *
     * <h2>Unlike the in-place move, this cannot be absent</h2>
     * {@link #moveLocal} needs a Mojang-mapped adapter and is therefore a capability a server may not
     * have; a velocity is plain Bukkit api and every server has it. It is nevertheless <strong>refused on
     * a step whose write is a relocation</strong>, including a step that is one only because the host has
     * no in-place move: the platform's asynchronous teleport hands the entity a zero velocity, so a launch
     * written across one is discarded. That refusal is the caller's and it is the same permission the rise
     * takes.
     *
     * <h2>The horizontal components are preserved rather than zeroed</h2>
     * Because this layer is not the only writer of them — a knockback is another — and replacing them
     * would assert an invariant it does not own.
     *
     * <p>And they are <strong>not</strong> spent yet, which is worth being exact about because the
     * opposite was written here and it contradicts the one platform fact the seam below this one rests
     * on. A control step runs from the entity scheduler and therefore <em>before</em> the root's own
     * tick, and {@code handleRelativeFrictionAndCalculateMovement} moves with the delta it finds — so
     * what stands in the horizontal components when this is called is precisely what the root is about to
     * be displaced by, exactly as {@link #verticalVelocityBlocksPerTick()} says of the vertical one.
     * Zeroing them would therefore delete a tick of somebody else's displacement rather than overwrite a
     * value nothing reads. What makes it cheap rather than merely correct is that a driving vehicle's own
     * horizontal delta has already decayed to nothing: this layer moves the root by a displacement and
     * never by a velocity, so the only thing in there is whatever the platform's own friction has left of
     * the last push the root was given.
     *
     * <p><strong>Owning thread only.</strong> {@code false} by default, which is the honest answer for a
     * host with no entity rather than a conservatism: a substitute cannot launch anything, and a test
     * fixture journals the call instead.
     *
     * @param blocksPerTick the upward speed to write, never negative
     * @return whether the velocity reached an entity
     */
    default boolean launchVertical(double blocksPerTick) {
        return false;
    }

    /**
     * How far the root entity's own physics is about to move it vertically, in blocks.
     *
     * <h2>Why a seat has to ask, and why the answer is a pending velocity rather than a position</h2>
     * Because this layer reads the root <strong>before</strong> the root's own tick and seats riders from
     * that reading. Folia runs the entity schedulers — which is where a control step is dispatched from —
     * and only then ticks the entities themselves ({@code MinecraftServer.tickServer}: the scheduler loop
     * opens at bytecode 286 and {@code executeTick()} is at 353, {@code tickChildren} at 479). So the
     * position {@link #readInto} reports is the position the root had at the <em>start</em> of this tick,
     * and the root is about to descend out of it while the carrier a rider is actually sitting on has
     * gravity switched off and stays exactly where this step put it.
     *
     * <p>The gap is therefore not a drift that accumulates; it is a standing offset of exactly one tick
     * of the root's own vertical movement, in the direction the root is moving: a rider on a vehicle
     * driven off a cliff <em>floats</em> above the hull by the current fall speed, and a rider on one
     * thrown upward sinks into it by the climb speed. Measured against the platform's own recurrence
     * ({@code v ← (v − 0.08) · 0.98}), that is 0.08 blocks on the first airborne tick, 0.59 after a
     * two-block drop, 0.91 after five blocks, 1.55 after twenty, and 3.92 at terminal velocity.
     *
     * <p>What makes a <em>velocity</em> the right answer is the platform's own order:
     * {@code LivingEntity.travelInAir} calls
     * {@code handleRelativeFrictionAndCalculateMovement} at bytecode 45, which performs
     * {@code move(MoverType.SELF, getDeltaMovement())} at <strong>its</strong> bytecode 22–30 — i.e. with
     * the delta <em>already stored</em> — and only afterwards subtracts gravity (122–128) and writes the
     * next delta back (260). So the value standing in the root's delta when a control step runs is
     * precisely the displacement that tick's own move is going to apply, and adding it to a seat target
     * cancels the lag exactly.
     *
     * <h2>What it is not: it is a prediction, and it is wrong once per flight</h2>
     * The platform's move is collision-aware, so the step a fall is arrested by the ground asks for more
     * descent than the root achieves, and the carrier lands that much <em>below</em> the hull for exactly
     * one tick before the next step corrects it. That is deliberate rather than clamped: knowing how far
     * the root may still fall is a block read, and this layer takes none for a seat. One tick of
     * undershoot on the landing is the price of every other tick of a flight being exact.
     *
     * <p><strong>Owning thread only.</strong> {@code 0.0D} by default, which is the identity: a host with
     * no entity has no pending movement, and a seat follow handed zero behaves exactly as it did before
     * this seam existed.
     *
     * @return the vertical displacement the root's own next physics tick will apply, in blocks per tick.
     *         Negative while falling, which is the sign the platform uses
     */
    default double verticalVelocityBlocksPerTick() {
        return 0.0D;
    }

    /**
     * Forgets how far the root entity has fallen.
     *
     * <h2>Why a vehicle in the air asks for this</h2>
     * Because the platform's own {@code Entity.move} opens an <strong>eight-block ray cast</strong>
     * whenever {@code fallDistance != 0} and the resolved displacement reaches one block
     * ({@code lengthSqr >= 1.0}) — a {@code FALLDAMAGE_RESETTING} clip whose only purpose is to notice a
     * ladder or a web on the way down. A vehicle on the ground never pays it, because its own landing
     * resets the distance every tick; a vehicle in the air pays it on every step whose displacement
     * reaches a block, and the platform's own descending move reaches one at the fifteenth tick of a fall
     * and is at {@code 15.4} of squared length by terminal velocity. One field write replaces it.
     *
     * <p>Be exact about which of the two it replaces, because the ordering decides: the control step
     * calls this <em>after</em> its own in-place move, so what it removes is the ray on the platform's
     * own vertical move later in the same tick — the frequent and expensive one. Our own move on the
     * following step still sees the one tick of distance the platform accumulated in between, so that
     * ray survives for a vehicle travelling at or above a block a tick.
     *
     * <p><strong>Owning thread only.</strong> A no-op by default: a host with no entity has no fall to
     * forget, and a substitute in a test journals the call instead.
     */
    default void clearFallDistance() {
    }

    /**
     * Sets the root entity's heading.
     *
     * <p>Separate from the movement calls because it is legal on its own: a vehicle turning on the spot
     * has no displacement to write, and a rotation is not subject to the owned-chunk rule. Owning thread
     * only.
     *
     * @param yawDegrees the heading, as the server measures yaw
     */
    void setYaw(float yawDegrees);

    /**
     * Relocates the root entity and its whole passenger tree to an absolute position, asynchronously.
     *
     * <p>The slow path, and a transaction rather than a write: the platform removes the entity from its
     * world, moves it, and re-adds it on the destination region at some later point. Between those the
     * entity is transiently in a removed state, which is why a caller must not keep moving it in the
     * meantime and why this reports completion rather than returning a boolean.
     *
     * <p>Callable from the owning thread; the platform schedules the rest itself.
     *
     * @param x           destination world x
     * @param y           destination world y
     * @param z           destination world z
     * @param yawDegrees  destination heading
     * @param whenDone    told whether the relocation succeeded, on whichever thread finished it. Must
     *                    therefore do nothing but publish a flag
     */
    void teleport(double x, double y, double z, float yawDegrees, @NotNull BooleanSink whenDone);

    /**
     * Puts every passenger of the root entity back on the ground.
     *
     * <p>Owning thread only.
     *
     * <p>There is deliberately no {@code mount} beside this one any more. A rider sits on a
     * <strong>locator</strong> of the model, through a {@link SeatCarrier} — see {@link VehicleSeats} —
     * so nothing in this layer ever makes a player a passenger of the root entity. What is left is the
     * eject, which is kept for exactly one reason: a passenger somebody <em>else</em> put on the root
     * must not be left aboard a vehicle that has stopped and reports itself empty.
     *
     * @return whether there was anybody to remove
     */
    boolean dismount();

    /**
     * Spawns an invisible carrier for one seat, at an absolute position in the root's world.
     *
     * <p>A carrier is what a rider actually rides, because a seat is a locator and nobody can ride a
     * point; see {@link SeatCarrier} for the whole argument and for why it is not a passenger of the root.
     * One is spawned when a rider sits down and removed when the seat empties, so this is called once per
     * mount rather than once per vehicle.
     *
     * <p>Owning thread only, and only for a position inside the chunks that region owns — which the
     * caller gets for free by spawning at a seat of the model standing on the root entity.
     *
     * @param entityTypeName the platform's own name for the entity type to spawn, from configuration. A
     *                       name rather than a resolved type because the configuration mapper is a pure
     *                       validator that may not name a platform class; an unrecognised name answers
     *                       {@code null} rather than throwing inside a control step
     * @param yawDegrees     the heading to spawn it with, which is the vehicle's
     * @return the carrier, or {@code null} if this host cannot spawn one — because the type name is not a
     *         type, because the spawn was refused, or because this is a host with no carrier support at
     *         all. The default is the last of those: a substitute host in a test that is not about seats
     *         has nothing to spawn entities in, and a vehicle whose carrier cannot be created reports the
     *         seat as unoccupiable rather than failing to bind
     */
    default @Nullable SeatCarrier spawnCarrier(
            @NotNull String entityTypeName,
            double x,
            double y,
            double z,
            float yawDegrees
    ) {
        return null;
    }

    /**
     * Whether the server would let {@code rider}'s client simulate this vehicle's movement.
     *
     * <p>The question {@link pandastic.studio.models.api.vehicle.Vehicle} refuses to be built without an
     * answer to. A {@code true} means every position this layer writes is a correction the client has
     * already drawn past, and the symptom is permanent rubber-banding rather than an error.
     *
     * <p>Owning thread only, because the authoritative answer reads the entity's own passenger list.
     *
     * @param rider the prospective rider
     * @return whether the client would be authoritative
     */
    boolean isClientSteered(@NotNull Player rider);

    /**
     * What {@code rider} is currently holding.
     *
     * <p>The retained value, not an event: see
     * {@link pandastic.studio.models.internal.nms.RiderInputBridge}. Readable from the region that owns
     * the player, which in the ridden case is the region that owns the root — the platform force-resyncs
     * a passenger that drifts more than a chunk from its vehicle, so the two cannot be apart.
     *
     * @param rider whose input to read
     * @return the held keys, or {@link RiderIntent#NONE} if they cannot be read
     */
    @NotNull RiderIntent intentOf(@NotNull Player rider);

    /** This root entity in one short phrase, for a log line or a failure message. */
    @NotNull String describe();

    /**
     * Where {@link #teleport} reports its outcome.
     *
     * <p>A one-method callback rather than a {@code CompletableFuture} so that nothing in this package
     * has to name the platform's completion type, and so that a substitute host can complete it
     * synchronously — which is what makes the teleport path testable at all.
     */
    @FunctionalInterface
    interface BooleanSink {

        /**
         * Reports the outcome.
         *
         * <p>Called on whichever thread finished the relocation, which is <strong>not</strong>
         * necessarily the one that started it. An implementation may therefore do nothing but publish.
         *
         * @param succeeded whether the relocation happened
         */
        void accept(boolean succeeded);
    }
}
