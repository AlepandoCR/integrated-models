package pandastic.studio.models.internal.boss;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.ai.AiPoint;
import pandastic.studio.models.api.binding.ModelBinder;
import pandastic.studio.models.api.binding.RiggedModel;
import pandastic.studio.models.api.boss.ArenaShape;
import pandastic.studio.models.api.boss.AttackEffect;
import pandastic.studio.models.api.boss.BossBounds;
import pandastic.studio.models.api.boss.BossProjectile;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Everything one boss has in flight, in both forms, and what ends each of them.
 *
 * <h2>The two forms are separate maps because they are separate bills</h2>
 * A {@link BossProjectile.Vanilla} is an entry and nothing else: the server integrates its arc, its collision
 * and its hit, and the only thing this layer holds is the effect to run and the instant the slot frees up. A
 * {@link BossProjectile.Modelled} is an entry <em>plus</em> a repeating task on its carrier's own entity
 * scheduler <em>plus</em> a rendered model. {@code boss.yml} gives the two ceilings an order of magnitude
 * apart for exactly that reason, and collapsing them is how an operator ends up paying modelled prices for
 * arrows.
 *
 * <h2>The lifetime means two different things, and that is not an inconsistency</h2>
 * A modelled projectile's lifetime <strong>ends the entity</strong>, because this plugin created a carrier
 * the server will never clean up and because an entity-scheduler task does not run while its entity is not
 * ticking — so a carrier that lands in an unloaded chunk stops checking its own lifetime, which is why it is
 * also non-persistent.
 *
 * <p>A vanilla projectile's lifetime <strong>ends only the slot</strong>. The server owns the entity and
 * despawns its own projectiles; removing it from here would mean touching an entity that is by then several
 * regions away, which is the one thing this layer refuses to do anywhere. So the sweep stops counting it and
 * stops holding its effect, and the arrow goes wherever arrows go.
 *
 * <h2>Threads</h2>
 * Three of them touch this object and each is confined to its own operations.
 *
 * <ul>
 *   <li>The <strong>boss's</strong> thread launches, sweeps the vanilla slots and releases everything.</li>
 *   <li>A <strong>carrier's</strong> thread runs that carrier's own flight step and ends it.</li>
 *   <li>Whichever region fired a <strong>{@code ProjectileHitEvent}</strong> looks a vanilla slot up.</li>
 * </ul>
 *
 * Hence the concurrent maps. What never happens on any of them is the consumer's own {@code onHit}: that is
 * handed back through {@link Impact}, which hops to the boss's thread — because an effect may launch another
 * projectile, summon a wave or read the boss's state, none of which is defined anywhere else.
 */
final class BossProjectiles implements BossStepWorker {

    /**
     * How a projectile that reached something gets its effect run on the boss's own thread.
     *
     * <p>A seam rather than a direct call into {@link BossImpl}, so every decision in this class is
     * exercisable with no boss and no server: a test supplies a recorder and reads what was reached.
     */
    @FunctionalInterface
    interface Impact {

        /**
         * Runs one projectile's effect.
         *
         * @param onHit  the consumer's effect
         * @param victim who was struck, or {@code null} for a projectile that hit a block or nothing
         * @param at     where it landed
         */
        void reached(@NotNull AttackEffect onHit, @Nullable UUID victim, @NotNull AiPoint at);
    }

    /** One platform projectile's slot: the effect to run, and when it stops counting. */
    private record VanillaSlot(@NotNull AttackEffect onHit, long expiresAtGameTime) {
    }

    /**
     * One modelled projectile in flight.
     *
     * <p>Every field except {@link #task} is written once; {@link #remainingTicks} and {@link #ended} are
     * owned by the carrier's own thread, which is the only thread that runs the flight step.
     */
    private static final class Flight {

        private final @NotNull BossMinion carrier;
        private final @NotNull BossProjectile.Modelled projectile;
        private final @NotNull AiPoint velocity;
        private final @Nullable RiggedModel visual;
        private @Nullable BossTask task;
        private long remainingTicks;
        private boolean ended;

        private Flight(
                @NotNull BossMinion carrier,
                @NotNull BossProjectile.Modelled projectile,
                @NotNull AiPoint velocity,
                @Nullable RiggedModel visual
        ) {
            this.carrier = carrier;
            this.projectile = projectile;
            this.velocity = velocity;
            this.visual = visual;
            this.remainingTicks = projectile.maxLifetimeTicks();
        }
    }

    private final @NotNull BossHost host;
    private final @NotNull ArenaRoster roster;
    private final @NotNull Supplier<ArenaShape> arena;
    private final @NotNull BossFaults faults;
    private final @Nullable ModelBinder binder;
    private final @NotNull Impact impact;

    private final @NotNull Map<UUID, VanillaSlot> vanilla = new ConcurrentHashMap<>();
    private final @NotNull Map<UUID, Flight> modelled = new ConcurrentHashMap<>();

    /** Set once the boss has ended. Checked by a flight step, which may be queued behind the release. */
    private volatile boolean released;

    /**
     * @param host     the boss's creature and the thread that may launch from it
     * @param roster   who is in the arena, for a modelled projectile's own hit test
     * @param arena    where the fight is, read per call because a profile's arena is fixed but this class
     *                 must not hold a profile it does not own
     * @param faults   where a consumer body or a failed bind is reported
     * @param binder   how a model is put on a carrier, or {@code null} on a runtime with no renderer — in
     *                 which case a modelled projectile is refused rather than flown invisibly
     * @param impact   how an effect reaches the boss's own thread
     */
    BossProjectiles(
            @NotNull BossHost host,
            @NotNull ArenaRoster roster,
            @NotNull Supplier<ArenaShape> arena,
            @NotNull BossFaults faults,
            @Nullable ModelBinder binder,
            @NotNull Impact impact
    ) {
        this.host = Objects.requireNonNull(host, "host");
        this.roster = Objects.requireNonNull(roster, "roster");
        this.arena = Objects.requireNonNull(arena, "arena");
        this.faults = Objects.requireNonNull(faults, "faults");
        this.binder = binder;
        this.impact = Objects.requireNonNull(impact, "impact");
    }

    /**
     * Launches one projectile from the boss towards {@code target}.
     *
     * <p>Owning-thread only, and legal inline rather than dispatched: a projectile is created <em>at the
     * boss</em>, so the boss's own thread owns that chunk by construction. Nothing here hops, and nothing
     * here may be allowed to start hopping without the region argument being re-made.
     *
     * @param projectile what to launch
     * @param target     where to aim, which is a combatant's eye. A launch with nobody to aim at is refused
     *                   rather than fired at the horizon: a projectile with no target is a projectile fired
     *                   at nothing, and a boss with an empty arena is not fighting
     * @param gameTime   now, read once by the step
     * @param current    the configuration this step read once, so the ceilings, the bounds and the flight
     *                   period cannot come from two reload generations. Note the period is captured by the
     *                   flight: the task is dispatched at it, so the arithmetic and the schedule agree for
     *                   that projectile's whole life even if the key changes mid-flight
     * @return whether it was launched
     */
    boolean launch(
            @NotNull BossProjectile projectile,
            @Nullable AiPoint target,
            long gameTime,
            @NotNull BossSettings current
    ) {
        Objects.requireNonNull(projectile, "projectile");
        Objects.requireNonNull(current, "current");
        if (this.released || target == null) {
            return false;
        }
        final BossBounds bounds = current.bounds();
        try {
            // Checked here as well as at build, because the two forms are reachable through an
            // AttackEffect a consumer assembled by hand, which BossAttack.requireWithin cannot see into.
            projectile.requireWithin(bounds, "an engine-owned projectile");
        } catch (final IllegalArgumentException refused) {
            this.faults.failed(BossFaults.PROJECTILE, this.host.describe(), refused);
            return false;
        }

        final AiPoint from = this.host.position();
        final AiPoint velocity = aimFrom(from, target, projectile.speedBlocksPerTick());
        return switch (projectile) {
            case BossProjectile.Vanilla form -> launchVanilla(form, velocity, gameTime, bounds);
            case BossProjectile.Modelled form -> launchModelled(form, from, velocity, bounds, current);
        };
    }

    /** The platform form: one entry, no task, and the server owns everything else. */
    private boolean launchVanilla(
            @NotNull BossProjectile.Vanilla form,
            @NotNull AiPoint velocity,
            long gameTime,
            @NotNull BossBounds bounds
    ) {
        if (this.vanilla.size() >= bounds.maxLiveVanillaProjectilesPerBoss()) {
            return false;
        }
        final UUID launched = this.host.launchProjectile(form.type(), velocity);
        if (launched == null) {
            return false;
        }
        this.vanilla.put(launched, new VanillaSlot(form.onHit(),
                gameTime + form.maxLifetimeTicks()));
        return true;
    }

    /** The modelled form: a carrier, a model, and a repeating task this layer owns. */
    private boolean launchModelled(
            @NotNull BossProjectile.Modelled form,
            @NotNull AiPoint from,
            @NotNull AiPoint velocity,
            @NotNull BossBounds bounds,
            @NotNull BossSettings current
    ) {
        if (this.modelled.size() >= bounds.maxLiveModelledProjectilesPerBoss() || this.binder == null) {
            // No renderer means no model, and a modelled projectile with no model is an invisible one: a
            // consumer would see the damage and never the thing that dealt it. Refused rather than flown.
            return false;
        }
        final BossMinion carrier = this.host.spawnCarrier(form.carrierType(), from);
        if (carrier == null) {
            return false;
        }

        final RiggedModel visual;
        try {
            visual = this.binder.bind(form.rig(), carrier.entity());
            visual.spawn();
        } catch (final RuntimeException failure) {
            // A rig whose bone names stopped matching its model is a content error, and the binding layer
            // raises it with every unresolved name in the message. The carrier goes with it, so a broken rig
            // costs a log line rather than an invisible armour stand flying across the arena for ever.
            carrier.despawn();
            this.faults.failed(BossFaults.PROJECTILE, this.host.describe(), failure);
            return false;
        }

        final Flight flight = new Flight(carrier, form, velocity, visual);
        this.modelled.put(carrier.entityId(), flight);
        final long period = current.stepPeriodTicks();
        final BossTask task = carrier.repeat(() -> fly(flight, period), () -> retired(flight), period);
        if (task == null) {
            // The carrier went between the spawn and the dispatch. Neither callback will ever run, so this
            // layer owns the unwind.
            end(flight);
            return false;
        }
        flight.task = task;
        return true;
    }

    /**
     * One step of one modelled projectile's flight, on the carrier's own thread.
     *
     * <p>Three things can end it and they are checked in this order: the boss has gone, it reached somebody,
     * its lifetime ran out. The hit test comes before the lifetime so a projectile that connects on its last
     * step still connects.
     */
    private void fly(@NotNull Flight flight, long stepTicks) {
        if (this.released || flight.ended) {
            end(flight);
            return;
        }
        if (!flight.carrier.isAlive()) {
            end(flight);
            return;
        }

        final AiPoint at = flight.carrier.position();
        final AiPoint next = new AiPoint(
                at.x() + flight.velocity.x() * stepTicks,
                at.y() + flight.velocity.y() * stepTicks,
                at.z() + flight.velocity.z() * stepTicks);
        flight.carrier.moveTo(next);
        flight.remainingTicks -= stepTicks;

        final UUID victim = this.roster.nearestWithin(this.arena.get(), next,
                flight.projectile.hitRadiusBlocks());
        if (victim != null) {
            end(flight);
            // Handed to the boss's own thread: an effect may launch another projectile, summon a wave or
            // read the boss's state, none of which is defined on a carrier's region.
            this.impact.reached(flight.projectile.onHit(), victim, next);
            return;
        }
        if (flight.remainingTicks <= 0L) {
            // Deliberately no effect: an expiry did not reach anybody, and firing onHit anyway would make
            // every missed shot land thirty seconds later.
            end(flight);
        }
    }

    /** The platform's one notification that a carrier is gone. Critical code: bookkeeping only. */
    private void retired(@NotNull Flight flight) {
        forget(flight);
    }

    /**
     * Ends one flight, on the carrier's own thread.
     *
     * <p>Order: the task first, then the model, then the entity. The task goes first because a step that ran
     * after the model had gone would be moving a carrier nobody can see; the entity goes last because
     * removing it fires the retired callback, which would otherwise find a flight that still thinks it is
     * flying.
     */
    private void end(@NotNull Flight flight) {
        if (forget(flight)) {
            flight.carrier.despawn();
        }
    }

    /**
     * Drops everything this layer holds for one flight, without touching the entity.
     *
     * <p>Separate from {@link #end} because there are two situations in which the entity must <em>not</em> be
     * touched and the bookkeeping must still happen: the platform has already retired it, or no thread may
     * touch it any more, which means it has gone. Both of those used to fall through to a second release of
     * the same model — the latch below is what makes every path idempotent, and a test drives the ordering
     * that found it.
     *
     * @return whether this call was the one that ended the flight
     */
    private boolean forget(@NotNull Flight flight) {
        if (flight.ended) {
            return false;
        }
        flight.ended = true;
        this.modelled.remove(flight.carrier.entityId(), flight);
        final BossTask task = flight.task;
        if (task != null) {
            task.cancel();
        }
        if (flight.visual != null) {
            flight.visual.despawn();
        }
        return true;
    }

    /**
     * Runs a platform projectile's own hit, from whichever region fired the event.
     *
     * <p>The slot is removed <strong>before</strong> the effect is handed on, so a projectile that somehow
     * produced two hit events runs its effect once. The engine's own doctrine, one level down from
     * "the event is zeroed before the pool is charged".
     *
     * @param projectileId which projectile hit
     * @param victim       the player it hit, or {@code null} for a block
     * @param at           where it landed
     * @return whether this projectile was one of this boss's
     */
    boolean platformHit(@NotNull UUID projectileId, @Nullable UUID victim, @NotNull AiPoint at) {
        Objects.requireNonNull(projectileId, "projectileId");
        Objects.requireNonNull(at, "at");
        final VanillaSlot slot = this.vanilla.remove(projectileId);
        if (slot == null) {
            return false;
        }
        if (slot.onHit() != AttackEffect.NONE) {
            this.impact.reached(slot.onHit(), victim, at);
        }
        return true;
    }

    /**
     * Frees the slot of every platform projectile whose lifetime has run out.
     *
     * <p>On the boss's own step, which is what keeps this free for a boss with nothing in flight: an empty
     * map is one size check. It does not touch a single entity — see the class documentation for why a
     * vanilla lifetime ends the slot and not the arrow.
     *
     * @param gameTime now, read once by the step
     * @return how many slots were freed
     */
    int sweep(long gameTime) {
        if (this.vanilla.isEmpty()) {
            return 0;
        }
        int freed = 0;
        for (final Map.Entry<UUID, VanillaSlot> entry : this.vanilla.entrySet()) {
            if (gameTime >= entry.getValue().expiresAtGameTime()
                    && this.vanilla.remove(entry.getKey(), entry.getValue())) {
                freed++;
            }
        }
        return freed;
    }

    /**
     * Whether a step has anything to do here.
     *
     * <p>Read by the boss's step so an idle fight stays an early return. A boss with nothing in flight pays
     * two emptiness checks.
     */
    @Override
    public boolean hasWork() {
        return !this.vanilla.isEmpty();
    }

    /**
     * {@inheritDoc}
     *
     * <p>The sweep, and nothing the configuration says: a vanilla slot's lifetime was fixed when it was
     * taken, so this worker reads the game time and leaves the snapshot alone.
     */
    @Override
    public void step(long gameTime, @NotNull BossSettings settings) {
        sweep(gameTime);
    }

    /**
     * Whether {@code projectileId} is one of this boss's platform projectiles.
     *
     * <p>One concurrent-map read, asked by the hit listener before it commits to anything. Deliberately not
     * asked of the modelled map: a carrier is furniture and fires no hit event, so a modelled projectile that
     * somehow produced one is not this layer's to interpret.
     */
    boolean owns(@NotNull UUID projectileId) {
        return this.vanilla.containsKey(projectileId);
    }

    /** How many platform projectiles are counted against this boss. */
    int liveVanilla() {
        return this.vanilla.size();
    }

    /** How many modelled projectiles are in flight. */
    int liveModelled() {
        return this.modelled.size();
    }

    /**
     * Ends everything, from whichever thread ended the boss.
     *
     * <p>Each carrier's removal is submitted to <strong>that carrier's</strong> scheduler and never to the
     * boss's: the platform checks the thread on the removal path too, and a projectile that crossed a region
     * boundary is not the boss's to remove. On plain Paper that check ignores the chunk coordinates, so the
     * wrong answer here passes silently on the server in front of us and throws on Folia.
     *
     * <p>Idempotent. The vanilla slots are dropped rather than removed, because the server owns those
     * entities.
     *
     * @return how many modelled projectiles were ended
     */
    int releaseAll() {
        this.released = true;
        this.vanilla.clear();
        final List<Flight> ending = new ArrayList<>(this.modelled.values());
        for (final Flight flight : ending) {
            if (!flight.carrier.submit(() -> end(flight))) {
                // No thread may touch it any more, which means it has gone: the registry entry is all that
                // is left and the retired callback may never have run. forget() and not end(), because
                // despawning something nothing may touch is the cross-region write this whole layer is
                // shaped to avoid.
                forget(flight);
            }
        }
        return ending.size();
    }

    /**
     * The velocity that carries a projectile from {@code from} towards {@code target} at {@code speed}.
     *
     * <p>A straight line, deliberately: the modelled form is flown by this layer and goes exactly where it
     * was aimed, and the vanilla form is handed this as its initial velocity after which the server's own
     * gravity and drag take over — so a heavy platform projectile will drop below the line and a weightless
     * one will not, which is a property of the type the consumer chose rather than of this arithmetic.
     *
     * <p>A zero-length aim — a target standing exactly on the boss — answers a zero velocity, which for the
     * platform form is a projectile dropped at the boss's feet and for the modelled form is a carrier that
     * sits still until it hits the target it is already touching. Both are the honest reading of being aimed
     * at nowhere, and neither is NaN, which is what dividing by the length without the guard would produce.
     */
    private static @NotNull AiPoint aimFrom(
            @NotNull AiPoint from,
            @NotNull AiPoint target,
            double speed
    ) {
        final double dx = target.x() - from.x();
        final double dy = target.y() - from.y();
        final double dz = target.z() - from.z();
        final double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (length <= 0.0D) {
            return AiPoint.ORIGIN;
        }
        final double scale = speed / length;
        return new AiPoint(dx * scale, dy * scale, dz * scale);
    }

    @Override
    public @NotNull String toString() {
        return "BossProjectiles[" + this.vanilla.size() + " vanilla, " + this.modelled.size()
                + " modelled" + (this.released ? ", released" : "") + ']';
    }
}
