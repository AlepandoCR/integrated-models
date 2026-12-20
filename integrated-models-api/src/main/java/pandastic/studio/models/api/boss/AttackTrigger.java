package pandastic.studio.models.api.boss;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Objects;

/**
 * Whether an attack wants to start now.
 *
 * <h2>A pure test, called once per step per attack in the active phase</h2>
 * Which is what makes {@code boss.yml}'s {@code maxAttacksPerPhase} the direct multiplier on a boss's
 * per-step cost, and why a body doing anything expensive is multiplied by the attack count and then by the
 * boss count. Read {@link AttackContext}; decide; return.
 *
 * <p>A body that throws is counted, throttled and eventually stopped through {@code boss.yml}'s fault keys,
 * and a trigger that threw is treated as <strong>not armed</strong> for that step — the safe direction,
 * because the alternative is a broken trigger firing an attack every tick for ever.
 *
 * <h2>The factories compare squared distances</h2>
 * {@link Combatant} stores the squared distance for exactly this reason: a radius is squared once at
 * construction and nothing takes a root per player per step.
 */
@FunctionalInterface
public interface AttackTrigger {

    /**
     * Whether this attack wants to start.
     *
     * @param context this step's own figures
     * @return whether to start it, subject to the attack's cooldown and to nothing else being in progress
     */
    boolean armed(@NotNull AttackContext context);

    /**
     * Always armed: the attack starts whenever its cooldown has elapsed and the boss is idle.
     *
     * <p>Not compared by identity anywhere — a fresh {@code context -> true} means exactly the same thing —
     * because there is nothing to shortcut: a trigger is a call, and the identity would save one virtual
     * dispatch.
     */
    @NotNull AttackTrigger ALWAYS = context -> true;

    /** Never armed. For an attack a consumer wants declared and switched off without deleting it. */
    @NotNull AttackTrigger NEVER = context -> false;

    /**
     * Armed while the nearest player in the arena is within {@code blocks} of the boss.
     *
     * <p>A melee reach. An empty arena is <strong>not</strong> within anything, so this is never armed for
     * a boss nobody is fighting.
     *
     * @param blocks the reach, finite and not negative
     * @return the trigger
     */
    @Contract(value = "_ -> new", pure = true)
    static @NotNull AttackTrigger nearestWithin(double blocks) {
        final double squared = squareOf(blocks, "nearestWithin");
        return context -> context.nearestCombatant()
                .filter(nearest -> nearest.distanceSquaredBlocks() <= squared)
                .isPresent();
    }

    /**
     * Armed while the nearest player in the arena is further than {@code blocks} from the boss.
     *
     * <p>A ranged attack's complement — and note it is deliberately <em>not</em> the negation of
     * {@link #nearestWithin(double)}: an empty arena arms neither, because a boss with nobody in its arena
     * should not be firing at the horizon.
     *
     * @param blocks the distance beyond which it arms, finite and not negative
     * @return the trigger
     */
    @Contract(value = "_ -> new", pure = true)
    static @NotNull AttackTrigger nearestBeyond(double blocks) {
        final double squared = squareOf(blocks, "nearestBeyond");
        return context -> context.nearestCombatant()
                .filter(nearest -> nearest.distanceSquaredBlocks() > squared)
                .isPresent();
    }

    /**
     * Armed while at least {@code count} players are in the arena.
     *
     * <p>A crowd-control move's trigger.
     *
     * @param count how many, at least one
     * @return the trigger
     */
    @Contract(value = "_ -> new", pure = true)
    static @NotNull AttackTrigger combatantsAtLeast(int count) {
        if (count < 1) {
            throw new IllegalArgumentException("combatantsAtLeast needs at least one player but was "
                    + count + "; a trigger that arms for an empty arena is AttackTrigger.ALWAYS");
        }
        return context -> context.combatants().size() >= count;
    }

    /**
     * Armed once the boss's remaining pool is at or below {@code remainingFraction}.
     *
     * <p>A desperation move. Note this needs no hysteresis and cannot flicker, and that is a proof rather
     * than an omission: {@code damageTaken} only increases and {@code totalPool} is sealed, so the remaining
     * fraction only decreases and this predicate, once true, stays true for the rest of the fight. The same
     * monotonicity is what makes a {@link BossPhase} boundary crossable at most once.
     *
     * <p>Answers {@code false} while the pool is unsealed, because an unsealed pool publishes a remaining
     * fraction of exactly one and the total is still being decided.
     *
     * @param remainingFraction the threshold, in {@code (0, 1]}
     * @return the trigger
     */
    @Contract(value = "_ -> new", pure = true)
    static @NotNull AttackTrigger belowFraction(float remainingFraction) {
        if (!Float.isFinite(remainingFraction) || remainingFraction <= 0F || remainingFraction > 1F) {
            throw new IllegalArgumentException("belowFraction needs a threshold in (0, 1] but was "
                    + remainingFraction);
        }
        return context -> context.state().poolSealed()
                && context.state().remainingFraction() <= remainingFraction;
    }

    /**
     * Armed while every one of {@code triggers} is.
     *
     * <p>Short-circuits, so an expensive body placed last is only reached when the cheap ones agree.
     *
     * @param triggers the conjunction, at least one
     * @return the trigger
     */
    @Contract(pure = true)
    static @NotNull AttackTrigger allOf(@NotNull AttackTrigger... triggers) {
        final List<AttackTrigger> all = copyOf(triggers, "allOf");
        return context -> {
            for (final AttackTrigger trigger : all) {
                if (!trigger.armed(context)) {
                    return false;
                }
            }
            return true;
        };
    }

    /**
     * Armed while any one of {@code triggers} is.
     *
     * @param triggers the disjunction, at least one
     * @return the trigger
     */
    @Contract(pure = true)
    static @NotNull AttackTrigger anyOf(@NotNull AttackTrigger... triggers) {
        final List<AttackTrigger> any = copyOf(triggers, "anyOf");
        return context -> {
            for (final AttackTrigger trigger : any) {
                if (trigger.armed(context)) {
                    return true;
                }
            }
            return false;
        };
    }

    private static double squareOf(double blocks, @NotNull String name) {
        if (!Double.isFinite(blocks) || blocks < 0.0D) {
            throw new IllegalArgumentException(name + " needs a finite, non-negative distance but was "
                    + blocks);
        }
        return blocks * blocks;
    }

    private static @NotNull List<AttackTrigger> copyOf(
            @NotNull AttackTrigger @NotNull [] triggers,
            @NotNull String name
    ) {
        Objects.requireNonNull(triggers, "triggers");
        if (triggers.length == 0) {
            // An empty allOf is vacuously true and an empty anyOf is vacuously false, so the two would
            // disagree about the same absence of information. Refusing both is the only reading that
            // cannot surprise somebody who assembled a list programmatically and got nothing in it.
            throw new IllegalArgumentException(name + " needs at least one trigger; an empty one would be"
                    + " vacuously true for allOf and vacuously false for anyOf, which is two answers to one"
                    + " question. Use AttackTrigger.ALWAYS or AttackTrigger.NEVER to say which you mean");
        }
        return List.of(triggers);
    }
}
