package pandastic.studio.models.api.boss;

import org.bukkit.entity.EntityType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.ai.AiPlan;
import pandastic.studio.models.api.ai.CreatureAi;
import pandastic.studio.models.api.rig.Rig;

import java.util.Objects;

/**
 * Creatures a boss calls in.
 *
 * <h2>A summon is a creature with its own {@link AiPlan}, and that is the whole point</h2>
 * It is why this is built on the AI layer rather than beside it: the engine does not invent a second
 * behaviour system, and a pack of adds is a plan a consumer already knows how to write.
 *
 * <h2>A summon cannot summon, and {@code maxSummonDepth} is a key that does not exist</h2>
 * By proof rather than by omission, which is the only kind of absence this project accepts. This record
 * carries no attack list and no phases, so a summon has no way to reach {@link AttackEffect#summon} at all
 * — the recursion is <strong>unrepresentable</strong> rather than bounded, and there is no depth counter
 * anywhere to get wrong. A summon that needs attacks <em>is</em> a second boss, which the consumer binds
 * through {@link BossBinder} like the first one.
 *
 * <h2>No adapter is a degraded summon, not a refused boss</h2>
 * {@link CreatureAi} is an {@code Optional} on this plugin's own door, so on a server with no server-internals
 * adapter a summon carrying a plan spawns <strong>without</strong> one and the engine reports it once
 * through the throttled fault sink. That is the AI layer's own documented stance — do not refuse to enable
 * over a missing adapter — applied one layer up. The alternative, refusing the summon, turns a cosmetic
 * degradation into a boss whose attacks silently do nothing.
 *
 * <h2>How far a boss may reach, and why that key is load-bearing</h2>
 * {@link #spreadBlocks()} is bounded by {@code boss.yml}'s {@code maxSummonSpreadBlocks}, which defaults to
 * one chunk — the unit a region owns. A summon placed outside the boss's own chunk is spawned through the
 * region scheduler for <em>its</em> location, never inline, and that hop is correct because this layer says
 * so rather than because the platform checks: on plain Paper the entity-add thread check is literally "am I
 * a tick thread" and <em>ignores the chunk coordinates</em>, while on Folia it resolves real region
 * ownership. So a wrong-region spawn passes silently on the server in front of us and throws on the one an
 * operator migrates to, which is the worst ordering available.
 *
 * <h2>Where they are placed</h2>
 * Evenly spaced on a ring of {@link #spreadBlocks()} around the boss, at the boss's own height, and
 * <strong>not scattered at random</strong>: a wave's shape is then reproducible, a test of the region hop is
 * not flaky, and an operator looking at a summoning boss sees something that reads as deliberate. A consumer
 * wanting a scatter calls {@link AttackContext#summon} several times with a count of one.
 *
 * @param rig         the model to put on them, or {@code null} for a creature with no model of this
 *                    plugin's — a plain zombie, which is a perfectly ordinary add and costs nothing to
 *                    render
 * @param type        what to spawn. Must be spawnable and, if {@code plan} is given, must be a species
 *                    {@link CreatureAi#supports} accepts; the engine cannot check the second half without
 *                    an adapter, so a plan on an unsupported species degrades to no plan and is reported
 * @param plan        what they should do, or {@code null} for whatever the species does by itself
 * @param count       how many, at least one and at most {@code boss.yml}'s {@code maxLiveSummonsPerBoss}
 * @param spreadBlocks how far from the boss to place them, on a ring. {@code 0} places them all on the
 *                    boss's own position, which is legal and is what a consumer wanting a single add on top
 *                    of the boss asks for
 * @param onBossEnd   what becomes of them when the boss ends
 */
public record BossSummon(
        @Nullable Rig rig,
        @NotNull EntityType type,
        @Nullable AiPlan plan,
        int count,
        double spreadBlocks,
        @NotNull SummonPolicy onBossEnd
) {

    public BossSummon {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(onBossEnd, "onBossEnd");
        if (count < 1) {
            throw new IllegalArgumentException("A summon's count must be at least 1 but was " + count
                    + "; a consumer meaning 'none' leaves the effect out");
        }
        if (!Double.isFinite(spreadBlocks) || spreadBlocks < 0.0D) {
            throw new IllegalArgumentException(
                    "spreadBlocks must be finite and not negative but was " + spreadBlocks);
        }
    }

    /**
     * Refuses this summon if the operator's configuration does not admit it.
     *
     * <p>Both halves are checked at bind as well as at build, because a profile is built once and may be
     * bound much later, after a reload that tightened something — and because the spread is the one
     * coefficient in this whole layer whose violation is a <em>region</em> fault rather than a balance one.
     *
     * @param bounds   the live bounds
     * @param attackId which attack summons it, so the message names it
     * @throws IllegalArgumentException if the count or the spread is outside them
     */
    public void requireWithin(@NotNull BossBounds bounds, @NotNull String attackId) {
        Objects.requireNonNull(bounds, "bounds");
        if (this.count > bounds.maxLiveSummonsPerBoss()) {
            throw new IllegalArgumentException("Attack '" + attackId + "' summons " + this.count
                    + " creatures at once, which exceeds the configured maxLiveSummonsPerBoss of "
                    + bounds.maxLiveSummonsPerBoss());
        }
        if (this.spreadBlocks > bounds.maxSummonSpreadBlocks()) {
            throw new IllegalArgumentException("Attack '" + attackId + "' places summons "
                    + this.spreadBlocks + " blocks away, which exceeds the configured"
                    + " maxSummonSpreadBlocks of " + bounds.maxSummonSpreadBlocks()
                    + ". That key is a correctness bound rather than a balance one: it is what keeps a"
                    + " boss's reach inside the region arithmetic the spawn is dispatched by");
        }
    }
}
