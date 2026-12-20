package pandastic.studio.models.internal.boss;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.ai.AiPoint;
import pandastic.studio.models.api.boss.AttackContext;
import pandastic.studio.models.api.boss.Boss;
import pandastic.studio.models.api.boss.BossProjectile;
import pandastic.studio.models.api.boss.BossState;
import pandastic.studio.models.api.boss.BossSummon;
import pandastic.studio.models.api.boss.Combatant;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The one {@link AttackContext}: this step's figures, and the operations routed back to the boss.
 *
 * <h2>Every figure was read once, before any consumer body ran</h2>
 * The state, the clock, the position and the combatant list are all arguments. A trigger asking twice gets
 * the same answer and an effect asking after a trigger did gets the same answer, which is what makes the
 * step's "the roster is read once" guarantee reach a consumer rather than stopping at the engine's own code.
 *
 * <h2>One type for both kinds of context</h2>
 * The step builds one with no {@link #victim()}; a projectile's impact builds one with the player it struck
 * and the point it landed on. A second type would mean a second effect vocabulary, and the whole value of one
 * is that an impact can launch another projectile or summon a wave without a consumer learning anything new.
 *
 * <h2>Threads</h2>
 * Built on the thread that owns the boss's creature and valid for one call. The operations below are all
 * owning-thread operations, which is why this is never handed to anything that could keep it — and why
 * {@link AttackContext}'s own documentation says so where a consumer reads it.
 */
record StepAttackContext(
        @NotNull BossImpl owner,
        @NotNull BossState state,
        long gameTime,
        @NotNull AiPoint position,
        @NotNull List<Combatant> combatants,
        @Nullable UUID victimId,
        @NotNull BossSettings settings
) implements AttackContext {

    StepAttackContext {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(position, "position");
        Objects.requireNonNull(settings, "settings");
        combatants = List.copyOf(Objects.requireNonNull(combatants, "combatants"));
    }

    @Override
    public @NotNull Boss boss() {
        return this.owner;
    }

    @Override
    public @NotNull AiPoint position() {
        return this.position;
    }

    @Override
    public @NotNull List<Combatant> combatants() {
        return this.combatants;
    }

    @Override
    public @NotNull Optional<Combatant> nearestCombatant() {
        // The list is sorted nearest first by the roster, so this is an index rather than a second walk.
        return this.combatants.isEmpty() ? Optional.empty() : Optional.of(this.combatants.getFirst());
    }

    @Override
    public @NotNull Optional<UUID> victim() {
        return Optional.ofNullable(this.victimId);
    }

    @Override
    public boolean playAnimation(@NotNull String animationName) {
        return this.owner.cueAnimation(animationName);
    }

    @Override
    public boolean launch(@NotNull BossProjectile projectile) {
        Objects.requireNonNull(projectile, "projectile");
        return this.owner.launchFrom(this, projectile);
    }

    @Override
    public int summon(@NotNull BossSummon summon) {
        Objects.requireNonNull(summon, "summon");
        return this.owner.admitSummon(this, summon);
    }

    @Override
    public boolean strike(@NotNull UUID target, double amount) {
        Objects.requireNonNull(target, "target");
        return this.owner.strikeTarget(target, amount);
    }
}
