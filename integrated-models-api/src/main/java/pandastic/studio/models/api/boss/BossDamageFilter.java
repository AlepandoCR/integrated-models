package pandastic.studio.models.api.boss;

import org.jetbrains.annotations.NotNull;

/**
 * The consumer's chance to refuse a hit the engine accepted.
 *
 * <h2>It may only narrow, and that is enforced rather than requested</h2>
 * A filter may turn {@link DamageVerdict#ACCEPTED} into any {@code IGNORED_*}, and it may not turn an
 * {@code IGNORED_*} into anything at all — the engine substitutes its own verdict back if one tries. The
 * reason is not tidiness: re-admitting a hit would let a consumer accept the very damage the engine's
 * attribution rule exists to exclude, and this layer's whole claim is that a boss cannot be worn down by
 * a cactus. A filter that could widen would make that claim false and nothing would say so.
 *
 * <p>Which is also why an armour model, a resistance band and an elemental table are deliberately absent
 * from {@link BossProfile}: every one of them is a second multiplier that would have to enter the
 * cross-file product {@code boss.yml} checks, and a consumer that wants one writes it here, where it is
 * visible and where it can only reduce.
 *
 * <h2>Threads, and what a body may do</h2>
 * Called from inside the damage event, on the region thread that owns the boss, exactly once per hit and
 * only for a hit the engine was going to accept. A body must not block, must not touch another region's
 * entities, and must not call back into the boss — it is a <em>test</em>, and the engine has not yet
 * zeroed the event when it runs.
 *
 * <p>A body that throws is reported through {@code boss.yml}'s fault keys and the hit keeps the engine's
 * own verdict, because a broken filter must not be able to make a boss invulnerable.
 */
@FunctionalInterface
public interface BossDamageFilter {

    /**
     * The identity: accepts whatever the engine decided.
     *
     * <p>A reference comparison against this is how "this boss has no filter" is asked, which is the
     * shape this project uses instead of an {@code isInert()} predicate computed from a term list.
     */
    @NotNull BossDamageFilter NONE = (hit, engineVerdict) -> engineVerdict;

    /**
     * Narrows one hit's verdict.
     *
     * @param hit           who landed it and what it was worth. {@link HitAttribution#bossDamage()} is
     *                      the converted figure the pool is about to lose, so a filter can decide on the
     *                      size of the hit rather than only on its source
     * @param engineVerdict what the engine decided, which is always {@link DamageVerdict#ACCEPTED} —
     *                      passed in rather than assumed so that a body can return it unchanged without
     *                      naming a constant, and so a future verdict the engine learns to ask about
     *                      does not change this signature
     * @return the verdict to use: {@code engineVerdict}, or any {@code IGNORED_*}
     */
    @NotNull DamageVerdict filter(@NotNull HitAttribution hit, @NotNull DamageVerdict engineVerdict);
}
