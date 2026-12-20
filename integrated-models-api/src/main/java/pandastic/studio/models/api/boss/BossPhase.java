package pandastic.studio.models.api.boss;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * One band of a boss's fight: the attacks available in it and what it looks like while it is idle.
 *
 * <h2>No hysteresis key, and that is a proof rather than an omission</h2>
 * {@link BossState#damageTaken()} only ever increases — there is no healing anywhere in this layer, which is
 * load-bearing precisely here — and {@link BossState#totalPool()} is sealed once and then never written
 * again. So {@link BossState#remainingFraction()} only decreases, so <strong>each boundary is crossed at
 * most once in a fight</strong> and there is nothing to debounce. An attack's own
 * {@link AttackCost#poolFraction()} is charged as damage taken, so it moves the fraction the same way and
 * cannot reverse it either.
 *
 * <p>A healing boss would break all of that, which is the second reason there is no healing: the first is
 * that a recomputed pool would have to decide what happens to the remaining and every answer is wrong.
 *
 * <h2>Entering a phase is the one thing that happens, and leaving one is not</h2>
 * Crossing a boundary stops the outgoing idle clip, starts the incoming one and reports
 * {@link BossListener#onPhase}. It deliberately does <strong>not</strong> interrupt a running attack: the
 * attack's own recovery finishes first, because a telegraph that was shown has to be honoured or a player
 * who dodged it is punished for reading it correctly.
 *
 * @param id                      what this phase is called. Published in {@link BossState#phaseId()}
 * @param entersAtOrBelowFraction the remaining fraction at or below which this phase is the active one. The
 *                                first phase is exactly {@code 1}, and the list is strictly descending, so
 *                                the active phase is the <em>last</em> one whose threshold is at or above
 *                                the boss's remaining fraction
 * @param attacks                 what the boss may do in it, in declaration order — which is also priority
 *                                order, because the step starts the first one whose cooldown has elapsed and
 *                                whose trigger is armed. A phase with none is legal and is how a consumer
 *                                says "this boss stands still and takes it"
 * @param idleAnimation           the clip looped while the boss is not winding up or recovering, or
 *                                {@link BossAttack#NO_ANIMATION}. Looped rather than played once, which is
 *                                the one place this layer plays a looping clip and the reason it does not go
 *                                through {@link AnimationCue}: a cue is for a one-shot that the engine's own
 *                                clock times, and an idle has no clock
 */
public record BossPhase(
        @NotNull String id,
        float entersAtOrBelowFraction,
        @NotNull List<BossAttack> attacks,
        @NotNull String idleAnimation
) {

    /** The threshold the first phase must declare: a boss at full health is in its first phase. */
    public static final float FULL = 1F;

    public BossPhase {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(idleAnimation, "idleAnimation");
        attacks = List.copyOf(Objects.requireNonNull(attacks, "attacks"));
        if (id.isBlank()) {
            throw new IllegalArgumentException("A phase needs a non-blank id: it is published in the boss's"
                    + " state and is what onPhase names");
        }
        if (!Float.isFinite(entersAtOrBelowFraction)
                || entersAtOrBelowFraction <= 0F
                || entersAtOrBelowFraction > FULL) {
            // Zero would be a phase entered only by a boss that is already dead, and above one a phase
            // entered by a boss with more health than it has.
            throw new IllegalArgumentException("entersAtOrBelowFraction must be in (0, 1] but was "
                    + entersAtOrBelowFraction);
        }
        final Set<String> seen = new HashSet<>(attacks.size());
        for (final BossAttack attack : attacks) {
            if (!seen.add(attack.id())) {
                throw new IllegalArgumentException("Phase '" + id + "' declares two attacks called '"
                        + attack.id() + "'. An attack's id is the key its cooldown is remembered under, so"
                        + " two of them would share one cooldown and the second would appear never to be"
                        + " ready");
            }
        }
    }

    /**
     * A phase with no idle clip.
     *
     * @param id                      what it is called
     * @param entersAtOrBelowFraction the remaining fraction at or below which it is active
     * @param attacks                 what the boss may do in it
     * @return the phase
     */
    @Contract(value = "_, _, _ -> new", pure = true)
    public static @NotNull BossPhase of(
            @NotNull String id,
            float entersAtOrBelowFraction,
            @NotNull List<BossAttack> attacks
    ) {
        return new BossPhase(id, entersAtOrBelowFraction, attacks, BossAttack.NO_ANIMATION);
    }

    /** Whether this phase shows anything while the boss is idle. */
    public boolean hasIdleAnimation() {
        return !this.idleAnimation.isBlank();
    }

    /**
     * Refuses this phase if the operator's configuration does not admit it.
     *
     * @param bounds the live bounds
     * @throws IllegalArgumentException if it holds too many attacks, or if any of them is outside the bounds
     */
    public void requireWithin(@NotNull BossBounds bounds) {
        Objects.requireNonNull(bounds, "bounds");
        if (this.attacks.size() > bounds.maxAttacksPerPhase()) {
            throw new IllegalArgumentException("Phase '" + this.id + "' declares " + this.attacks.size()
                    + " attacks, which exceeds the configured maxAttacksPerPhase of "
                    + bounds.maxAttacksPerPhase() + ". Every attack in the active phase is a trigger"
                    + " evaluation per boss per step, so that key is the direct multiplier on the"
                    + " per-step cost");
        }
        for (final BossAttack attack : this.attacks) {
            attack.requireWithin(bounds);
        }
    }
}
