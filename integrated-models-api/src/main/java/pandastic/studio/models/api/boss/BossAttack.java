package pandastic.studio.models.api.boss;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * One move a boss can make: what makes it want to start, how long it winds up for, what it looks like, what
 * it does, how often, and what it costs.
 *
 * <h2>A value, not a subclass</h2>
 * The owner's six parts in one immutable, validated record, built against {@link BossBounds} and
 * re-validated at bind through {@link #requireWithin} — the {@code AiPlan} precedent, for the same reason: a
 * profile is built once and may be bound much later, after a reload that tightened something.
 *
 * <h2>One attack at a time, and it is an early return rather than a check on each attack</h2>
 * A boss is <strong>busy</strong> for {@link #busyTicks()} — the wind-up and the recovery together — and the
 * step that would consider starting an attack returns before it looks at any of them. So a second attack is
 * <em>unreachable</em> rather than refused, which is what stops a future contributor adding a channelled
 * move that forgets to mark the boss busy. Covering only the wind-up would additionally make
 * {@link AttackCost#recoveryVulnerability()} unreachable in practice, because the next attack would start
 * the instant the first one landed.
 *
 * <h2>Every duration here is a countdown, not a deadline</h2>
 * The wind-up, the recovery and the cooldown are all measured in <em>steps the boss actually took</em>
 * rather than against the world clock. That is what makes {@code Boss.pause} mean what it says: the step
 * returns on its first line, so nothing is decremented, so a telegraph is suspended and a cooldown does not
 * advance — by the absence of a term rather than by a clock somebody has to remember to freeze. Measured
 * against game time instead, a six-hundred-tick dialog would silently consume a telegraph, fire no effect,
 * and leave the boss idle with its cooldown spent: the same asymmetry a behaviour's run already has against
 * game time, which the AI pause has to end running behaviours to escape.
 *
 * <h2>What is deliberately not here</h2>
 * An <em>interruptible</em> flag. There is nothing in this layer that can interrupt a wind-up: a pause
 * suspends it rather than cancelling it (above), and a phase change explicitly does not interrupt a running
 * attack, because a telegraph that was shown has to be honoured or a player who dodged it is punished for
 * reading it correctly. A flag saying whether something that cannot happen may happen would be read by
 * nothing, which this project treats as a defect rather than as harmless. The feature it would belong to —
 * a charge that aborts when its trigger stops being armed — needs the trigger re-evaluated on every step of
 * the wind-up, which is a cost {@code maxAttacksPerPhase} bounds for the selection pass and not for this
 * one, and it is named here rather than half-built.
 *
 * @param id             what this attack is called. Published in {@link BossState#activeAttackId()} and used
 *                       as the key its cooldown is remembered under, which is why
 *                       {@link BossProfile} requires it to be unique across <em>every</em> phase rather than
 *                       within one
 * @param trigger        whether it wants to start now
 * @param telegraphTicks how long the boss winds up before the effect fires. {@code 0} is an instant attack,
 *                       which starts and fires on the same step — legal, and the honest way to say "no
 *                       telegraph" rather than a one-tick one
 * @param animationName  the clip played when the wind-up begins, or {@link #NO_ANIMATION}. Resolved through
 *                       the boss's own {@link AnimationCue}, and checked at bind against the model: a name
 *                       neither vocabulary knows is refused there rather than discovered as a boss that
 *                       silently never animates
 * @param effect         what it does when the wind-up has elapsed
 * @param cooldownTicks  how long between two <em>starts</em> of this attack. Armed when the attack starts,
 *                       not when it finishes — so a cooldown shorter than {@link #busyTicks()} makes the
 *                       attack available the instant it ends, which for the first attack in a phase means
 *                       nothing below it ever gets a turn. Legal, because that is exactly what a
 *                       single-attack phase wants, and stated because it is not obvious
 * @param cost           what committing to it costs the boss
 */
public record BossAttack(
        @NotNull String id,
        @NotNull AttackTrigger trigger,
        long telegraphTicks,
        @NotNull String animationName,
        @NotNull AttackEffect effect,
        long cooldownTicks,
        @NotNull AttackCost cost
) {

    /**
     * What {@link #animationName()} says when an attack shows nothing.
     *
     * <p>The empty string rather than {@code null}, so the engine's one animation call site asks "is this
     * blank" instead of carrying a nullable through the step, and so a record component that is always
     * present cannot be the thing somebody forgot to check.
     */
    public static final @NotNull String NO_ANIMATION = "";

    public BossAttack {
        Objects.requireNonNull(trigger, "trigger");
        Objects.requireNonNull(animationName, "animationName");
        Objects.requireNonNull(effect, "effect");
        Objects.requireNonNull(cost, "cost");
        Objects.requireNonNull(id, "id");
        if (id.isBlank()) {
            throw new IllegalArgumentException("An attack needs a non-blank id: it is published in the"
                    + " boss's state and is the key its cooldown is remembered under");
        }
        if (telegraphTicks < 0L) {
            throw new IllegalArgumentException(
                    "telegraphTicks must not be negative but was " + telegraphTicks);
        }
        if (cooldownTicks < 0L) {
            throw new IllegalArgumentException(
                    "cooldownTicks must not be negative but was " + cooldownTicks);
        }
    }

    /**
     * An attack with no telegraph, no cost and no cooldown beyond the operator's floor.
     *
     * <p>For a consumer assembling a profile in Java who wants the shortest honest statement of a move.
     *
     * @param id            what it is called
     * @param trigger       whether it wants to start
     * @param effect        what it does
     * @param cooldownTicks how long between two starts
     * @return the attack
     */
    @Contract(value = "_, _, _, _ -> new", pure = true)
    public static @NotNull BossAttack of(
            @NotNull String id,
            @NotNull AttackTrigger trigger,
            @NotNull AttackEffect effect,
            long cooldownTicks
    ) {
        return new BossAttack(id, trigger, 0L, NO_ANIMATION, effect, cooldownTicks, AttackCost.FREE);
    }

    /**
     * How long the boss is unable to act once this attack starts: the wind-up plus the recovery.
     *
     * <p>Derived rather than stored, so it cannot disagree with its two parts, and read by the one site that
     * marks the boss busy — the {@code BossProfile.poolFor} rule, where a method exists precisely so two
     * readers cannot differ.
     *
     * @return the busy duration, in ticks
     */
    public long busyTicks() {
        return this.telegraphTicks + this.cost.recoveryTicks();
    }

    /** Whether this attack shows anything when it winds up. */
    public boolean hasAnimation() {
        return !this.animationName.isBlank();
    }

    /**
     * Refuses this attack if the operator's configuration does not admit it.
     *
     * <p>Walks into the cost, the projectile and the summon as well, because a ceiling a consumer can slip
     * past by nesting a value is a ceiling that bounds nothing. The projectile and the summon are only
     * reachable through {@link AttackEffect#launch} and {@link AttackEffect#summon}, which are lambdas this
     * record cannot see into — so a consumer who assembled those by hand gets their figures checked when the
     * engine spawns them instead, against the same bounds and with the same message. The two checks are
     * deliberately both present: this one names the key at build, and the engine's one is the only thing a
     * hand-written effect passes through.
     *
     * @param bounds the live bounds
     * @throws IllegalArgumentException if any figure is outside them
     */
    public void requireWithin(@NotNull BossBounds bounds) {
        Objects.requireNonNull(bounds, "bounds");
        if (this.telegraphTicks > bounds.maxTelegraphTicks()) {
            throw new IllegalArgumentException("Attack '" + this.id + "' winds up for "
                    + this.telegraphTicks + " ticks, which exceeds the configured maxTelegraphTicks of "
                    + bounds.maxTelegraphTicks());
        }
        if (this.cooldownTicks < bounds.minAttackCooldownTicks()
                || this.cooldownTicks > bounds.maxAttackCooldownTicks()) {
            throw new IllegalArgumentException("Attack '" + this.id + "' has a cooldown of "
                    + this.cooldownTicks + " ticks, which is outside the configured ["
                    + bounds.minAttackCooldownTicks() + ", " + bounds.maxAttackCooldownTicks()
                    + "] of minAttackCooldownTicks/maxAttackCooldownTicks");
        }
        this.cost.requireWithin(bounds, this.id);
    }
}
