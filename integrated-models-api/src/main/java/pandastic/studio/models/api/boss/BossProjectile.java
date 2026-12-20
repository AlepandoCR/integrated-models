package pandastic.studio.models.api.boss;

import org.bukkit.entity.EntityType;
import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.rig.Rig;

import java.util.Objects;

/**
 * Something a boss throws.
 *
 * <h2>Both forms exist because they do not cost the same, and pretending they do is the whole point</h2>
 * A {@link Vanilla} is a real platform projectile: it is spawned, given a velocity, stamped with the boss's
 * identity and <em>forgotten</em>. The server integrates the arc, the collision and the hit; one listener
 * reads the stamp and runs the effect. This plugin holds a count, not a task.
 *
 * <p>A {@link Modelled} is a rigged model on a carrier the server has no opinion about, so this plugin owns
 * the flight: one repeating task on the carrier's own entity scheduler moves it, tests it against the arena
 * roster and ends it. That is a per-projectile bill, which is why {@code boss.yml} gives the two forms
 * separate ceilings an order of magnitude apart — <strong>the asymmetry is the whole reason there are two
 * keys</strong>, and collapsing them is how an operator ends up paying modelled prices for arrows.
 *
 * <h2>The lifetime means two different things, and that is the second asymmetry</h2>
 * For a {@link Modelled} it ends the <em>entity</em>: this plugin created a carrier the server will never
 * clean up on its own, and an entity-scheduler task does not run while its entity is not ticking, so a
 * carrier that lands in an unloaded chunk stops checking its own lifetime — which is exactly why it is also
 * spawned non-persistent.
 *
 * <p>For a {@link Vanilla} it ends only the <em>slot</em>: the server owns the entity and despawns its own
 * projectiles, so all this layer does at the lifetime is stop counting it against the ceiling. Removing it
 * would mean touching an entity that may by then be several regions away, which is the one thing this layer
 * refuses to do anywhere.
 *
 * <h2>Sealed, and why the two records are the whole of it</h2>
 * Unlike {@link ArenaShape}, every form here is something the <em>engine</em> has to know how to fly. A
 * third implementation supplied from outside would be a projectile nothing could spawn, so the permitted
 * list is nameable and is named.
 */
public sealed interface BossProjectile {

    /**
     * How fast it travels, in blocks per tick.
     *
     * <p>On the interface rather than on each record so the engine's own bounds check has one reader.
     *
     * @return the speed, always finite and positive
     */
    double speedBlocksPerTick();

    /**
     * What happens when it reaches somebody.
     *
     * <p>Run with an {@link AttackContext} whose {@link AttackContext#victim()} names whoever was struck,
     * which is the one kind of context that has one. A projectile that hit a block rather than a player runs
     * it with an empty victim, so "it landed" and "it landed on somebody" are distinguishable.
     *
     * @return the effect, {@link AttackEffect#NONE} for a projectile whose only job is the platform's own
     *         damage
     */
    @NotNull AttackEffect onHit();

    /**
     * How long it may live, in ticks.
     *
     * @return the lifetime, at least one
     */
    long maxLifetimeTicks();

    /**
     * Refuses this projectile if the operator's configuration does not admit it.
     *
     * @param bounds   the live bounds
     * @param attackId which attack launches it, so the message names it
     * @throws IllegalArgumentException if the lifetime exceeds {@code maxProjectileLifetimeTicks}
     */
    default void requireWithin(@NotNull BossBounds bounds, @NotNull String attackId) {
        Objects.requireNonNull(bounds, "bounds");
        if (maxLifetimeTicks() > bounds.maxProjectileLifetimeTicks()) {
            throw new IllegalArgumentException("Attack '" + attackId + "' launches a projectile that may"
                    + " live " + maxLifetimeTicks() + " ticks, which exceeds the configured"
                    + " maxProjectileLifetimeTicks of " + bounds.maxProjectileLifetimeTicks());
        }
    }

    /**
     * A real platform projectile. Costs this plugin no scheduled task.
     *
     * @param type              what to spawn. Must be spawnable; an arrow, a fireball, a snowball, a
     *                          wither skull. A type that is not a projectile at all is legal and will
     *                          simply never produce a hit event, which is a consumer's choice rather than
     *                          something this layer can check without a server
     * @param speedBlocksPerTick how fast to throw it, as the magnitude of the velocity given at launch.
     *                          After that the server owns the arc, so a type with gravity will drop
     * @param onHit             what to run when the server reports it hit something
     * @param maxLifetimeTicks  how long it counts against this boss's vanilla-projectile ceiling. See the
     *                          interface documentation for why this does not end the entity
     */
    record Vanilla(
            @NotNull EntityType type,
            double speedBlocksPerTick,
            @NotNull AttackEffect onHit,
            long maxLifetimeTicks
    ) implements BossProjectile {

        public Vanilla {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(onHit, "onHit");
            requireSpeed(speedBlocksPerTick);
            requireLifetime(maxLifetimeTicks);
        }
    }

    /**
     * A rigged model on a carrier this plugin flies itself.
     *
     * <h2>Why this plugin moves it rather than handing the server a velocity</h2>
     * Because a carrier is furniture — no gravity, no AI, no collision — and what the server's own movement
     * does to a weightless entity's velocity is a question nothing in this repository can answer without a
     * running server. Writing the position every step means a modelled projectile flies the straight line
     * the attack described, and the move used is the one that is defined across a region boundary, which a
     * projectile crossing one needs.
     *
     * @param rig               the model to fly. {@code Rig.modelOnly("fireball")} is the ordinary case: a
     *                          projectile travels in a straight line, so it has no bones anybody drives and
     *                          needs no rig file. A fuller rig is accepted and its secondary motion will
     *                          run, which costs what any rigged model costs
     * @param carrierType       what the model is bound to. Spawned invisible, weightless, silent,
     *                          invulnerable and non-persistent; an armour stand is the designed-for case
     * @param speedBlocksPerTick how far it moves each step. Bounded against {@code simulation.yml}'s own
     *                          plausible-movement figures by the binding layer, not here
     * @param hitRadiusBlocks   how close to a player in the arena counts as a hit. The engine's own test,
     *                          because a carrier has no collision box worth speaking of
     * @param onHit             what to run when it reaches somebody. Deliberately <em>not</em> run when it
     *                          expires: an expiry did not reach anybody, and firing the effect anyway would
     *                          make every missed shot land after thirty seconds
     * @param maxLifetimeTicks  how long it may live. This one really does end the entity
     */
    record Modelled(
            @NotNull Rig rig,
            @NotNull EntityType carrierType,
            double speedBlocksPerTick,
            double hitRadiusBlocks,
            @NotNull AttackEffect onHit,
            long maxLifetimeTicks
    ) implements BossProjectile {

        public Modelled {
            Objects.requireNonNull(rig, "rig");
            Objects.requireNonNull(carrierType, "carrierType");
            Objects.requireNonNull(onHit, "onHit");
            requireSpeed(speedBlocksPerTick);
            requireLifetime(maxLifetimeTicks);
            if (!Double.isFinite(hitRadiusBlocks) || hitRadiusBlocks <= 0.0D) {
                // Zero would be a projectile that can only hit a player standing on exactly its own
                // coordinates, which is a projectile that never hits anything.
                throw new IllegalArgumentException("hitRadiusBlocks must be finite and positive but was "
                        + hitRadiusBlocks);
            }
        }
    }

    private static void requireSpeed(double speedBlocksPerTick) {
        if (!Double.isFinite(speedBlocksPerTick) || speedBlocksPerTick <= 0.0D) {
            throw new IllegalArgumentException("speedBlocksPerTick must be finite and positive but was "
                    + speedBlocksPerTick + "; a projectile that does not move is not a projectile");
        }
    }

    private static void requireLifetime(long maxLifetimeTicks) {
        if (maxLifetimeTicks < 1L) {
            throw new IllegalArgumentException("maxLifetimeTicks must be at least 1 but was "
                    + maxLifetimeTicks);
        }
    }
}
