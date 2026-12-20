package pandastic.studio.models.internal.ai;

import org.jetbrains.annotations.NotNull;

/**
 * The three things a hold does to an installed plan, and nothing else.
 *
 * <h2>Why three operations and not one</h2>
 * Because they are three independent halves of one guarantee, and collapsing them into a single
 * {@code setPaused(boolean)} would make it impossible to say which one a future change dropped. Each has
 * its own test and each test fails for exactly one removal; a single flag would make two of those tests
 * fail together for either removal, which is the difference between a test that names a defect and a test
 * that reports that something is wrong.
 *
 * <p>They are also genuinely different in kind. Two are <em>states</em> that a resume puts back, and one
 * is a one-shot <em>action</em> with no inverse — nothing restarts a behaviour on release, because the
 * brain's own next tick is what chooses which one should be running and this layer must not choose for it.
 *
 * <h2>Why a seam of its own rather than the controller's own type</h2>
 * The only implementation is {@link AiControllerImpl}, and the only caller is the half of a hold that
 * belongs to whatever owns the creature. Naming the three as an interface is what lets that caller be
 * tested against a two-line recorder, in a package that cannot reach this one's test fixtures — and it is
 * what lets {@link #NONE} exist, which is the honest answer for a creature with no plan installed and for
 * a server with no adapter at all. Both of those are supported states rather than failures: a creature
 * still has to be holdable when the AI layer is absent, because the thing holding it is a dialog somebody
 * is reading.
 */
public interface PlanPause {

    /**
     * There is no plan: every operation does nothing.
     *
     * <p>A reference comparison against this is how "this creature has no AI half" is asked, which is the
     * shape this project uses instead of a predicate computed from a term list.
     */
    @NotNull PlanPause NONE = new PlanPause() {

        @Override
        public void setSensorsPaused(boolean paused) {
        }

        @Override
        public void setIntentPaused(boolean paused) {
        }

        @Override
        public void stopRunningBehaviours() {
        }

        @Override
        public @NotNull String toString() {
            return "PlanPause.NONE";
        }
    };

    /**
     * Holds or releases the plan's sensors, which run outside the creature's own tick.
     *
     * <p>Safe from any thread; see {@link pandastic.studio.models.api.ai.AiController#setSensorsPaused}.
     *
     * @param paused whether the sensors are held
     */
    void setSensorsPaused(boolean paused);

    /**
     * Holds or releases the engine's own intent driver, which also runs outside the creature's own tick
     * and is the only thing that can turn a creature the server has stopped asking anything.
     *
     * <p>Safe from any thread; see {@link IntentDriver}.
     *
     * @param paused whether the driver is held
     */
    void setIntentPaused(boolean paused);

    /**
     * Fires the stop callback of every behaviour the plan currently has running.
     *
     * <p>Owning-thread only, and with no inverse; see
     * {@link pandastic.studio.models.internal.nms.BrainInstallation#stopRunningBehaviours()} for why a
     * hold has to do this on the way in rather than leaving the behaviours to notice.
     */
    void stopRunningBehaviours();
}
