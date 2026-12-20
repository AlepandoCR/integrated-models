package pandastic.studio.models.api.boss;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

/**
 * What committing to an attack costs the boss: the recovery it is stuck in, the share of its own pool it
 * burns, and how much harder it is to hit while it recovers.
 *
 * <h2>Why these three are grouped and the wind-up is not</h2>
 * Because these three are read by two different parts of the engine and the wind-up is read by one.
 * {@link #recoveryTicks()} is the step's; {@link #recoveryVulnerability()} is the <em>damage listener's</em>,
 * which needs to know what a hit costs the boss right now and has no business knowing how long the attack
 * took to start. Handing the hit path one object rather than three loose figures is what keeps the two
 * readers from drifting. {@link BossAttack#telegraphTicks()} sits flat on the attack beside the trigger and
 * the effect, where the step reads it.
 *
 * <h2>Every component's neutral value is an identity</h2>
 * {@code 0}, {@code 0} and {@code 1}, which is {@link #FREE} — so an attack that states no cost is
 * arithmetically absent from every term it could appear in, rather than present with a coefficient standing
 * in for its absence. There is no {@code isInert()} here and there will not be one: the identity is the
 * arithmetic, which is the only shape a term list cannot rot out of.
 *
 * @param recoveryTicks          how long the boss is stuck after the effect has fired. The boss is
 *                               <em>busy</em> for the wind-up and the recovery together, so no second attack
 *                               can start inside it — which is what makes
 *                               {@link #recoveryVulnerability()} reachable at all
 * @param poolFraction           what this move costs the boss, as a share of its own sealed pool.
 *                               {@code 0} is a free attack. Charged once, on the step the effect fires, and
 *                               attributed to nobody — it is the boss spending itself, so it moves
 *                               {@code damageTaken} without touching the ledger, and a consumer's reward
 *                               split therefore does not credit anybody for it
 * @param recoveryVulnerability  how much more a hit is worth while the boss is recovering. {@code 1} is no
 *                               extra damage. The second and last factor in the conversion, and the thing
 *                               that makes a telegraph worth reading: it multiplies
 *                               {@link BossProfile#vanillaToBossDamage()} and enters the same cross-file
 *                               product {@code boss.yml} checks
 */
public record AttackCost(
        long recoveryTicks,
        float poolFraction,
        float recoveryVulnerability
) {

    /**
     * The identity: no recovery, no self-cost, no extra vulnerability.
     *
     * <p>What an attack gets when its consumer states nothing, and arithmetically absent in every term.
     */
    public static final @NotNull AttackCost FREE = new AttackCost(0L, 0F, 1F);

    public AttackCost {
        if (recoveryTicks < 0L) {
            throw new IllegalArgumentException("recoveryTicks must not be negative but was " + recoveryTicks);
        }
        if (!Float.isFinite(poolFraction) || poolFraction < 0F || poolFraction > 1F) {
            // Above one the attack would cost more than the whole pool, which is a defeat expressed as a
            // cost rather than as a defeat. A consumer wanting that calls Boss.defeat from the effect.
            throw new IllegalArgumentException("poolFraction must be a finite fraction between 0 and 1 but"
                    + " was " + poolFraction);
        }
        if (!Float.isFinite(recoveryVulnerability) || recoveryVulnerability < 1F) {
            // One, the neutral multiplier, is the floor: below it a telegraph would make the boss HARDER
            // to hurt, which inverts the whole reason the window exists. A consumer wanting a boss that
            // armours itself during an attack is describing a different mechanic and gets no coefficient
            // here standing in for it.
            throw new IllegalArgumentException("recoveryVulnerability must be finite and at least 1, the"
                    + " neutral multiplier, but was " + recoveryVulnerability);
        }
    }

    /**
     * An attack that only costs time.
     *
     * @param recoveryTicks how long the boss is stuck afterwards
     * @return the cost
     */
    @Contract(value = "_ -> new", pure = true)
    public static @NotNull AttackCost recovering(long recoveryTicks) {
        return new AttackCost(recoveryTicks, 0F, 1F);
    }

    /**
     * An attack that leaves the boss open while it recovers.
     *
     * @param recoveryTicks         how long the boss is stuck afterwards
     * @param recoveryVulnerability how much more a hit is worth during it; at least 1
     * @return the cost
     */
    @Contract(value = "_, _ -> new", pure = true)
    public static @NotNull AttackCost punishable(long recoveryTicks, float recoveryVulnerability) {
        return new AttackCost(recoveryTicks, 0F, recoveryVulnerability);
    }

    /**
     * Refuses this cost if the operator's configuration does not admit it.
     *
     * @param bounds    the live bounds
     * @param attackId  which attack this belongs to, so the message names it
     * @throws IllegalArgumentException if any component is outside them
     */
    public void requireWithin(@NotNull BossBounds bounds, @NotNull String attackId) {
        if (this.recoveryTicks > bounds.maxRecoveryTicks()) {
            throw new IllegalArgumentException("Attack '" + attackId + "' recovers for "
                    + this.recoveryTicks + " ticks, which exceeds the configured maxRecoveryTicks of "
                    + bounds.maxRecoveryTicks());
        }
        if (this.poolFraction > bounds.maxAttackPoolFractionCost()) {
            throw new IllegalArgumentException("Attack '" + attackId + "' costs itself "
                    + this.poolFraction + " of its own pool, which exceeds the configured"
                    + " maxAttackPoolFractionCost of " + bounds.maxAttackPoolFractionCost());
        }
        if (this.recoveryVulnerability > bounds.maxRecoveryVulnerability()) {
            throw new IllegalArgumentException("Attack '" + attackId + "' makes the boss worth "
                    + this.recoveryVulnerability + " times as much while recovering, which exceeds the"
                    + " configured maxRecoveryVulnerability of " + bounds.maxRecoveryVulnerability());
        }
    }
}
