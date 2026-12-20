package pandastic.studio.models.internal.boss;

import org.jetbrains.annotations.NotNull;

/**
 * The half of a pause that belongs to the AI layer rather than to this one.
 *
 * <h2>What a pause does, and where each part lives</h2>
 * Five things, and every one of them is necessary. Three are this package's and two are the seam's; the
 * implementation of the seam is {@code pandastic.studio.models.internal.ai.CreatureAiPause}, which
 * {@code ModelRuntime} wires through {@code AiRuntime.bossPauses()} on <em>every</em> server, adapter or
 * not.
 *
 * <ol>
 *   <li><strong>{@code Mob#setAware(false)}, on the creature's own thread.</strong> The structural half.
 *       With {@code aware} false the server's own creature tick runs the float goal and the jump control
 *       and <em>returns</em>, so the brain tick, both goal selectors, the path navigation, the move control
 *       and the look control are all unreachable — the boss cannot act because the code that would act is
 *       not reached, rather than because a flag was honoured. Plain platform API, one field write, no
 *       packet, which is also why it is preferred over {@code setNoAi}: that one writes a synched entity
 *       data flag and therefore costs a packet to every viewer on every pause and resume. <em>The seam's,
 *       and the only item that needs no adapter at all</em> — which is why it is first in
 *       {@code CreatureAiPause.onPaused()}, ahead of anything that can be absent.</li>
 *   <li><strong>The boss's own step returns on its first line.</strong> This package's:
 *       {@link BossStepper} reads the pause before the clock, before the roster and before anything else,
 *       so a cooldown does not advance while paused by the absence of a term rather than by a frozen
 *       clock.</li>
 *   <li><strong>Damage is ignored and still zeroed.</strong> This package's:
 *       {@link pandastic.studio.models.api.boss.DamageVerdict#IGNORED_PAUSED}, with
 *       {@code setDamage(0)} applied whatever the verdict was.</li>
 *   <li><strong>The running behaviours are stopped and the sensors are held.</strong> A behaviour's run is
 *       measured against <em>game time</em>, so one that was running when the pause began resumes believing
 *       it has been running for the whole pause and is stopped on the first tick back whatever its own
 *       continuation test says — which is why the pause has to end them on the way in, through the api's own
 *       stop path. A sensor is a repeating task on the creature's own scheduler and is outside the creature
 *       tick entirely, so {@code aware} does not touch it: a paused boss would otherwise keep running box
 *       queries and writing memories, and resume having chosen a target while frozen. <em>The seam's</em>,
 *       through {@code AiController.setSensorsPaused} and {@code stopRunningBehaviours}.</li>
 *   <li><strong>The engine's own intent driver returns on its first line.</strong> <em>The seam's</em>,
 *       through {@code AiController.setIntentPaused}. This is the half that stops the boss
 *       <strong>turning</strong>, and it is the one that cannot be made structural by making the creature
 *       unaware: the platform's {@code Entity#lookAt} writes the pitch, the yaw, the head yaw and both
 *       previous-tick values <em>directly</em> and never touches the look control, so it reaches none of
 *       the early returns item 1 produces.</li>
 * </ol>
 *
 * <p>So this seam is two callbacks on the owning thread, with the engine's own transition logic — a set of
 * named reasons, counted by key, so a second hold is not a second pause — staying here.
 *
 * <h2>The one thing a pause cannot reach, stated because it is a consumer's rule and not a gap</h2>
 * Item 5 holds <em>this plugin's</em> driver. A consumer that runs an intent driver of its own against the
 * boss's creature keeps turning it through the whole pause, and the engine cannot detect that: there is no
 * handle to register and no ownership flag to take. The prohibition is therefore stated in the imperative on
 * {@link pandastic.studio.models.api.boss.Boss} and on
 * {@link pandastic.studio.models.api.ai.AiController}, which are where a consumer reads.
 *
 * <h2>What {@link #NONE} is for, now that it is not what the runtime wires</h2>
 * It is the identity, for a test and for any caller that has no AI layer behind it. It is deliberately
 * <strong>not</strong> what a server with no server-internals adapter gets: {@code CreatureAiPause.factory}
 * answers a real pause even for a {@code null} service, because the structural half is plain platform API
 * and a fight that has to be paused is not optional. A boss bound against {@link #NONE} is held by items 2
 * and 3 alone — the step and the damage — and keeps every brain, every sensor and every driver it has, which
 * was once the whole of what a pause could mean here and now is not.
 */
public interface BossPause {

    /**
     * How a creature becomes the AI half of its own pause.
     *
     * <p>Per boss rather than server-wide, because what items 1, 4 and 5 have to reach is one creature and
     * the plan installed on it <em>right now</em> — which is why the implementation resolves that plan per
     * transition instead of capturing one. {@link Factory#NONE} is the identity; what the runtime wires is
     * {@code AiRuntime.bossPauses()}.
     */
    @FunctionalInterface
    interface Factory {

        /** The AI half for one boss. */
        @NotNull BossPause pauseFor(@NotNull BossHost host);

        /** Every boss gets {@link BossPause#NONE}. */
        @NotNull Factory NONE = host -> BossPause.NONE;
    }

    /**
     * The identity: does nothing.
     *
     * <p>A reference comparison against this is how "this boss has no AI half" is asked, which is the shape
     * this project uses instead of a predicate computed from a term list. See the class documentation for
     * what a boss bound against it still gets and what it does not.
     */
    @NotNull BossPause NONE = new BossPause() {

        @Override
        public void onPaused() {
        }

        @Override
        public void onResumed() {
        }

        @Override
        public @NotNull String toString() {
            return "BossPause.NONE";
        }
    };

    /**
     * The first hold has been taken.
     *
     * <p>Called on the creature's own thread, once per transition from unheld to held — not once per
     * reason, because a second hold is not a second pause.
     */
    void onPaused();

    /**
     * The last hold has been released.
     *
     * <p>Called on the creature's own thread, once per transition from held to unheld.
     */
    void onResumed();
}
