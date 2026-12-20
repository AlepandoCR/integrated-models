package pandastic.studio.models.api.boss;

/**
 * What becomes of a boss's summons when the boss ends.
 *
 * <p>"Ends" is every way a boss can stop being one: its pool spent, {@link Boss#defeat} called directly,
 * {@link Boss#despawn()}, its creature removed by anything at all, and the plugin disabling. There is one
 * answer for all of them, deliberately — a summon that survived a defeat but not a reload would be a
 * difference nobody could predict from the outside.
 */
public enum SummonPolicy {

    /**
     * Removed from the world, with no death.
     *
     * <p>The default, and the only one that is correct for the plugin disabling: an entity this plugin
     * created and holds a scheduled task on must not outlive this plugin's classloader, which is the same
     * argument {@code ModelRuntime.shutdown()} is {@code onDisable}'s first statement for.
     */
    DESPAWN,

    /**
     * Killed through the platform's own death path, so it drops its loot and awards its experience.
     *
     * <p>For a consumer whose adds are meant to be worth killing. Note it still applies on a <em>reload</em>
     * — a server restarting mid-fight showers the arena in whatever the adds drop — which is a consequence
     * rather than a bug and is why this is not the default.
     */
    KILL,

    /**
     * Left exactly where it is, as an ordinary creature.
     *
     * <p>The consumer's problem from that moment: this plugin stops counting it, stops watching it and will
     * never remove it. Any model bound to it is released, because a rigged model is this plugin's and cannot
     * outlive the runtime that renders it — so what is kept is the creature, not the thing that looked like
     * a monster.
     */
    KEEP
}
