package pandastic.studio.models.api.boss;

/**
 * What the engine decided about one hit on a boss.
 *
 * <h2>Why this is an enum and not a boolean</h2>
 * Because the overwhelmingly common support question about a bossfight is "why does hitting it do
 * nothing", and every answer below looks identical from the outside: the hurt flash plays, the sound
 * plays, the knockback happens, and the pool does not move. A boolean would make all five refusals one
 * refusal. Every verdict reaches
 * {@link BossListener#onHit(Boss, HitAttribution, DamageVerdict)}, including the ignored ones, because a
 * verdict only visible in a log is a verdict nobody sees.
 *
 * <h2>What every one of them has in common</h2>
 * The platform's own damage is zeroed <strong>whatever the verdict is</strong> — see
 * {@link Boss} — so none of these is a hit that moved the creature's vanilla health. The verdict decides
 * only whether the boss's own pool moved.
 */
public enum DamageVerdict {

    /**
     * A player caused it, the fight is engaged, the boss is not paused, that player's cooldown has
     * elapsed, and that player is in the arena. The only verdict that costs the boss anything.
     */
    ACCEPTED,

    /**
     * Nothing that was a player caused it.
     *
     * <p>This single verdict is what excludes fall damage, cactus contact, drowning, lava, suffocation,
     * the void, fire ticks, cramming, flying into a wall and every custom damage type a data pack can
     * add — because the one property all of them share is that they have no causing entity. There is
     * deliberately <strong>no damage-cause allow-list anywhere in this layer</strong>: a list is a term
     * list assembled from a plausible argument, which rots the moment a term is added, and this project
     * has paid for that shape four times already.
     *
     * <p>It also covers a hit from another mob, which is the right reading: a skeleton that shot the
     * boss did not earn anybody a share of the kill.
     */
    IGNORED_UNATTRIBUTED,

    /**
     * The boss is {@linkplain Boss#isPaused() paused}.
     *
     * <p>The alternative — accepting damage while the players read an explanation — is a boss that loses
     * a quarter of its pool to a dialog nobody closed.
     */
    IGNORED_PAUSED,

    /**
     * {@link Boss#engage()} has not been called.
     *
     * <p>A boss standing in its arena before the fight starts. Distinct from
     * {@link #IGNORED_OUTSIDE_ARENA} because the fix is the consumer's rather than the player's.
     */
    IGNORED_NOT_ENGAGED,

    /**
     * That attacker hit within {@code hitCooldownTicks} of their own previous accepted hit.
     *
     * <p>Per attacker and not per boss, which is the whole point: ten players hitting a boss on the same
     * tick are ten accepted hits. Vanilla's own window is shared by construction, which is what makes a
     * group fight read as a solo fight, and no value of it could have fixed that.
     */
    IGNORED_COOLDOWN,

    /**
     * The attacker is not inside the boss's {@link ArenaShape} — a sniper on a hill outside it.
     *
     * <p>Also what a player whose position has not been sampled yet reads as, for the first couple of
     * ticks after they join. Inside the grace window that cannot matter; afterwards two ticks of lag is
     * indistinguishable from network jitter.
     */
    IGNORED_OUTSIDE_ARENA;

    /** Whether this verdict cost the boss part of its pool. */
    public boolean isAccepted() {
        return this == ACCEPTED;
    }
}
