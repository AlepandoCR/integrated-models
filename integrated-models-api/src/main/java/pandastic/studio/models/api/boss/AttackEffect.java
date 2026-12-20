package pandastic.studio.models.api.boss;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Objects;

/**
 * What an attack does when its wind-up has elapsed.
 *
 * <h2>Fired once, on the one step the wind-up runs out</h2>
 * Never during the wind-up and never during the recovery. A body runs on the thread that owns the boss's
 * creature, inside the boss's own step, and has exactly the containment problem a behaviour body has: one
 * that throws throws every time that attack fires. It is counted, throttled and eventually stopped through
 * {@code boss.yml}'s fault keys, and the attack's recovery still runs — a boss whose consumer is not being
 * told things rather than a frozen one.
 *
 * <h2>The two the engine ships are the two a consumer cannot write</h2>
 * {@link #launch(BossProjectile)} and {@link #summon(BossSummon)} create entities, which is the one
 * operation in this area whose correctness depends on a region rather than on a decision — and on the server
 * in front of us the platform's own thread check for it <em>ignores the chunk coordinates entirely</em>, so
 * a wrong-region spawn passes silently here and throws on Folia. Everything else an attack could do, a
 * consumer writes as a lambda.
 */
@FunctionalInterface
public interface AttackEffect {

    /**
     * Runs the attack.
     *
     * @param context this step's own figures, valid for this call only
     */
    void apply(@NotNull AttackContext context);

    /**
     * The identity: does nothing.
     *
     * <p>A reference comparison against this is how "this attack does nothing" is asked, which is the shape
     * this project uses instead of a predicate computed from a term list. An attack with it is still a
     * telegraph, a recovery and an animation, which is a perfectly good move for a boss that only ever
     * needed to pose.
     */
    @NotNull AttackEffect NONE = new AttackEffect() {

        @Override
        public void apply(@NotNull AttackContext context) {
        }

        @Override
        public @NotNull String toString() {
            return "AttackEffect.NONE";
        }
    };

    /**
     * Launches one projectile.
     *
     * @param projectile what to launch
     * @return the effect
     */
    @Contract(value = "_ -> new", pure = true)
    static @NotNull AttackEffect launch(@NotNull BossProjectile projectile) {
        Objects.requireNonNull(projectile, "projectile");
        return context -> context.launch(projectile);
    }

    /**
     * Summons one wave.
     *
     * @param summon what to summon
     * @return the effect
     */
    @Contract(value = "_ -> new", pure = true)
    static @NotNull AttackEffect summon(@NotNull BossSummon summon) {
        Objects.requireNonNull(summon, "summon");
        return context -> context.summon(summon);
    }

    /**
     * Damages everybody in the arena within {@code blocks} of the boss for {@code amount}.
     *
     * <p>The one outward-damage effect the engine ships, because it is the one a consumer would otherwise
     * write by walking {@link AttackContext#combatants()} and calling {@code Player#damage} — which is the
     * region defect this whole context exists to make inexpressible. Each strike goes through
     * {@link AttackContext#strike(java.util.UUID, double)}, so a player in another region is refused rather
     * than written to.
     *
     * @param blocks how far it reaches, finite and not negative
     * @param amount how much, in the platform's own damage units
     * @return the effect
     */
    @Contract(value = "_, _ -> new", pure = true)
    static @NotNull AttackEffect strikeWithin(double blocks, double amount) {
        if (!Double.isFinite(blocks) || blocks < 0.0D) {
            throw new IllegalArgumentException("strikeWithin needs a finite, non-negative reach but was "
                    + blocks);
        }
        if (!Double.isFinite(amount) || amount < 0.0D) {
            throw new IllegalArgumentException("strikeWithin needs a finite, non-negative amount but was "
                    + amount);
        }
        final double squared = blocks * blocks;
        return context -> {
            for (final Combatant combatant : context.combatants()) {
                if (combatant.distanceSquaredBlocks() > squared) {
                    // The list is sorted nearest first, so the first one out of reach ends the walk.
                    break;
                }
                context.strike(combatant.playerId(), amount);
            }
        };
    }

    /**
     * Runs several effects, in order.
     *
     * <p>Every one of them runs even if an earlier one did nothing, because "launch a projectile and summon
     * two adds" is one move rather than a fallback chain. A body that throws is still contained by the
     * engine, which means the <em>remaining</em> effects in the chain do not run — stated here rather than
     * discovered, because a consumer relying on the second half of a chain after a throwing first half is
     * relying on something this layer does not promise.
     *
     * @param effects the chain, at least one
     * @return the effect
     */
    @Contract(pure = true)
    static @NotNull AttackEffect allOf(@NotNull AttackEffect... effects) {
        Objects.requireNonNull(effects, "effects");
        if (effects.length == 0) {
            throw new IllegalArgumentException("allOf needs at least one effect; use AttackEffect.NONE to"
                    + " say an attack does nothing");
        }
        final List<AttackEffect> all = List.of(effects);
        return context -> {
            for (final AttackEffect effect : all) {
                effect.apply(context);
            }
        };
    }
}
