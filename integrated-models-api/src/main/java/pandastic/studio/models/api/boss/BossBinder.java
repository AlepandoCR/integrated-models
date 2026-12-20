package pandastic.studio.models.api.boss;

import org.bukkit.entity.Mob;
import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.binding.RiggedModel;

import java.util.Collection;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * How a consumer says "this creature is a boss with this health, scaling like this, in that arena".
 *
 * <p>The one entry point into the boss layer.
 *
 * <h2>The caller supplies the creature and the model, on purpose</h2>
 * The creature's type, its lifetime and where it is placed are the consumer's — the same contract the
 * vehicle layer states, and for the same reason: a boss despawned at shutdown should leave behind an
 * entity the next start can pick up, which is only possible if this layer never created it. The visual is
 * the consumer's for one more reason: a boss's rigged model is bound to its root through the ordinary
 * {@link pandastic.studio.models.api.binding.ModelBinder} path, which already does exactly this, so
 * reaching for a rig here would be a second way to do one thing.
 *
 * <p>What the boss layer <em>does</em> own, from the moment this returns, is the visual's lifetime:
 * {@link Boss#despawn()} despawns it. A boss's model is the boss as far as anybody looking at it is
 * concerned, and leaving a rigged model standing on a dead creature is a leak no consumer would expect.
 *
 * <h2>Why the answer is a future</h2>
 * The three writes made to the creature at bind are only legal on the thread that owns it, and the
 * platform has no thread checking for them at all — so this layer will not trust a caller to have arranged
 * it. Validation that needs no creature throws on the calling thread; everything that touches the creature
 * happens on its own. The {@code CreatureAi.install} precedent, stated in that interface's own javadoc.
 *
 * <p>Do not {@code join()} the future from the creature's own region: the task that would complete it is
 * queued behind the one waiting for it. Use {@code thenAccept}.
 *
 * <h2>What the level does, and the one thing it deliberately does not</h2>
 * The level is validated against {@code boss.yml}'s {@code maxLevel} and is then one factor in
 * {@link BossProfile#poolFor(int, int)} and one component of {@link BossState}. It is <strong>not</strong>
 * a multiplier on damage, speed, attack rate or anything else, and that is enforced by where the value is
 * read rather than by a convention: it appears on exactly those two lines. A consumer wanting a level to
 * mean more than health builds two profiles, because a server-wide reading of what a level means would
 * apply to every consumer's boss at once.
 */
public interface BossBinder {

    /**
     * Makes {@code creature} a boss.
     *
     * <p>Callable from any thread. The creature is prepared and the boss's step is dispatched on the
     * creature's own thread, and the future completes there.
     *
     * @param visual   the rigged model already bound to {@code creature}, as
     *                 {@code getModelBinder().bind(rig, creature)} returns it. Spawned or not: a boss
     *                 routes its appearance vocabulary to it either way, and despawns it with itself
     * @param profile  what this boss is. Re-validated against the live {@link #getBounds()} here as well
     *                 as at build, because a profile is built once and may be bound much later, after a
     *                 reload that tightened something
     * @param creature the creature. A {@link Mob} rather than a {@code LivingEntity} because a boss is
     *                 expected to be given a plan, and a brain is installed on a {@code Mob} and nothing
     *                 else — so the requirement is in the signature rather than in a cast a consumer has
     *                 to discover
     * @param level    the level, between 1 and {@code boss.yml}'s {@code maxLevel} inclusive
     * @return a future completing with the boss once it has been prepared on its own thread. It completes
     *         with a boss that is already despawned if the creature vanished between this call and the
     *         dispatch — a race a caller cannot avoid and cannot act on, which is why it is a value rather
     *         than a failure
     * @throws IllegalArgumentException if {@code profile} is outside the live bounds, naming the component
     *                                  and the bound, or if {@code level} is outside
     *                                  {@code [1, maxLevel]}
     */
    @NotNull CompletableFuture<Boss> bind(
            @NotNull RiggedModel visual,
            @NotNull BossProfile profile,
            @NotNull Mob creature,
            int level);

    /**
     * The ranges a profile is accepted within, as {@code boss.yml} currently says.
     *
     * <p>Read it rather than caching it: a reload replaces the bounds, and a profile built against a stale
     * set is refused at bind with a message naming a key the operator has already changed.
     *
     * @return the live bounds
     */
    @NotNull BossBounds getBounds();

    /** Every boss currently bound. A copy. */
    @NotNull Collection<Boss> live();

    /**
     * The boss bound to one creature.
     *
     * @param creatureId the creature's identity
     * @return the boss, or empty
     */
    @NotNull Optional<Boss> byCreature(@NotNull UUID creatureId);
}
