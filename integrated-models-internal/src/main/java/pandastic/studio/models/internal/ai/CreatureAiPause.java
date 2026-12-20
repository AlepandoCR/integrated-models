package pandastic.studio.models.internal.ai;

import org.bukkit.entity.Mob;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.internal.boss.BossHost;
import pandastic.studio.models.internal.boss.BossPause;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * The AI half of a hold on one creature: the four things that stop it acting, and the order they happen in.
 *
 * <h2>The chain, and why the first link is the one that matters</h2>
 * Making a creature <strong>unaware</strong> is not a flag every behaviour has to honour. The server's own
 * creature tick reads that field, runs the float goal and the jump control, and <em>returns</em> — so the
 * brain tick, both goal selectors, the path navigation, the move control and the look control all sit past
 * an early return and are simply not reached. Nothing in a plan has to check anything, a behaviour added
 * next year is held by construction, and it works on a server with no adapter at all, which matters
 * because the AI layer is optional and a fight that has to be paused is not.
 *
 * <p>It is also one plain field write with no packet, which is why it is preferred over the other lever
 * that would work: the no-AI flag is synched entity data, so it would cost a packet to every viewer on
 * every pause and every resume, and it is a flag a third plugin or a command may be reading for its own
 * reasons.
 *
 * <p>What being unaware does <em>not</em> reach is anything outside the creature's own tick, and there are
 * two such things, both this plugin's own repeating tasks on the creature's own scheduler: the plan's
 * sensors and the engine's intent driver. They are held through {@link PlanPause}. And one thing inside the
 * tick survives it in a subtler way — a behaviour that was already running, whose run is measured against
 * the world's game time, so it would resume believing it had been running for the whole hold. That is the
 * fourth item, and it is an action rather than a state.
 *
 * <h2>Why the plan is resolved per transition rather than captured</h2>
 * Because a plan is installed on the creature's own thread, possibly after this object exists, possibly
 * replaced later by a second install. Capturing a controller at construction would hold the wrong one, or
 * none, and the symptom would be a creature whose sensors keep running during a dialog with nothing to
 * point at. Resolving it per transition is one map lookup on a transition that happens when a human opens
 * or closes something.
 *
 * <p>The one case it does not cover, named rather than discovered: a plan installed <em>during</em> a hold
 * does not inherit it. The structural half still applies — the creature is unaware whatever happens to its
 * brain afterwards — and what is missed is the <em>new</em> controller's two flags, which were never set
 * because the transition had already happened: its sensors run and, if its owner starts the engine's intent
 * driver, that driver is not held either. Both are corrected by the next transition.
 *
 * <p>It <strong>is</strong> reachable, and this paragraph used to say it was not. The claim was "nothing
 * installs a plan on a boss at all", which is true of this engine and irrelevant: {@code CreatureAi} is
 * published, so a consumer can install a plan on a boss's creature at any moment, including while a dialog
 * is open. What closes it is an {@code isPaused()} read at install time, which needs the boss layer's hold
 * set to be reachable from this one — a seam that does not exist and is not worth inventing for a window
 * that opens only when a consumer installs a plan during its own cutscene.
 *
 * <h2>Thread rules, and the one tick they cost</h2>
 * {@link #onPaused()} and {@link #onResumed()} are owning-thread only, which the seam guarantees: the boss
 * layer dispatches both through the creature's own scheduler precisely because every write here is to a
 * live creature. Nothing in this class may be called from anywhere else.
 *
 * <p>Dispatched, therefore <strong>late</strong>, and by up to one tick. The halves of a hold that are a
 * read of the hold set — this layer's own step returning on its first line, and a hit being judged
 * {@code IGNORED_PAUSED} — are in force the instant the caller's {@code pause} returns, because they read
 * the published set rather than anything here. The halves in this class are in force on the creature's next
 * tick. So a creature can run one more sensor period and one more intent pass after a hold is taken, and
 * can run one fewer after it is released. That is not worth closing: the alternative is performing a write
 * to a live creature from whichever thread opened a dialog, which is the one thing the platform will not
 * stop and will not report.
 */
public final class CreatureAiPause implements BossPause {

    private final @NotNull BossHost host;
    private final @NotNull Supplier<PlanPause> plans;

    /**
     * Whether this object has actually taken the hold.
     *
     * <p>Owning-thread only. It exists because the two callbacks are dispatched rather than called, so a
     * hold taken against a creature whose scheduler had already stopped accepting work never reached
     * {@link #onPaused()} while the matching release can still reach {@link #onResumed()}. Without the
     * latch that release would write awareness the pause never read, and a creature a consumer had
     * deliberately spawned unaware would silently wake up.
     */
    private boolean held;

    /**
     * What the creature's awareness was before the hold, put back by the release.
     *
     * <p>Restored rather than forced true, because a consumer may have spawned the creature unaware on
     * purpose — a decorative mob, or one driven entirely by its own plugin's code. Forcing it true would
     * make a hold a one-way change to something this layer does not own.
     *
     * <p>Owning-thread only, and only meaningful while {@link #held}.
     */
    private boolean awareBeforeHold;

    /**
     * @param host  the creature and the thread allowed to touch it
     * @param plans how to find the plan installed on it right now, or {@link PlanPause#NONE}
     */
    public CreatureAiPause(@NotNull BossHost host, @NotNull Supplier<PlanPause> plans) {
        this.host = Objects.requireNonNull(host, "host");
        this.plans = Objects.requireNonNull(plans, "plans");
    }

    /**
     * The factory the runtime wires, over whatever the AI layer turned out to be.
     *
     * <p>A {@code null} service is a supported state and not a degraded one <em>for this purpose</em>: a
     * server with no adapter has no plans, so the only half of a hold that could apply is the structural
     * one, and that half is plain platform API. Which is the reason the structural half is first in
     * {@link #onPaused()} — it must not be behind anything that can be absent.
     *
     * @param ai the AI service, or {@code null} on a server with no adapter
     * @return the factory, one hold per creature
     */
    public static @NotNull BossPause.Factory factory(@Nullable CreatureAiImpl ai) {
        if (ai == null) {
            return host -> new CreatureAiPause(host, () -> PlanPause.NONE);
        }
        return host -> new CreatureAiPause(host, () -> {
            final AiControllerImpl controller = ai.installationFor(host.creatureId());
            return controller == null ? PlanPause.NONE : controller;
        });
    }

    /**
     * Takes the hold.
     *
     * <p>Order, and each position is a decision:
     *
     * <ol>
     *   <li><strong>Awareness first.</strong> It is the half that works with no adapter and no plan, so it
     *       must not sit behind anything that can be absent or that can throw.</li>
     *   <li><strong>Both flags next</strong>, so that nothing dispatched between here and the end of this
     *       method does any driving. They are flags rather than cancellations because a hold is temporary
     *       and a cancelled repeating task cannot be restarted.</li>
     *   <li><strong>The running behaviours last.</strong> It is the only item that runs a consumer's own
     *       code — a stop callback — so it goes after everything that has to be true regardless of what
     *       that code does.</li>
     * </ol>
     */
    @Override
    public void onPaused() {
        if (this.held) {
            return;
        }
        final Mob creature = this.host.mob();
        this.awareBeforeHold = creature.isAware();
        this.held = true;
        creature.setAware(false);

        final PlanPause plan = this.plans.get();
        plan.setIntentPaused(true);
        plan.setSensorsPaused(true);
        plan.stopRunningBehaviours();
    }

    /**
     * Releases the hold, in the reverse order.
     *
     * <p>Awareness goes back <strong>last</strong>, so there is no tick on which the creature's own brain
     * is being asked things while this plugin's tasks are still held. Nothing is restarted: the brain's
     * next tick starts whichever behaviours want to start, which is the only correct resume — restarting
     * them here would be this layer choosing the activity instead of letting the brain choose it.
     *
     * <p>A release with no matching hold does nothing at all; see {@link #held}.
     */
    @Override
    public void onResumed() {
        if (!this.held) {
            return;
        }
        this.held = false;

        final PlanPause plan = this.plans.get();
        plan.setSensorsPaused(false);
        plan.setIntentPaused(false);

        this.host.mob().setAware(this.awareBeforeHold);
    }

    /** Whether this object currently holds its creature. Owning-thread only; for tests and diagnostics. */
    public boolean isHolding() {
        return this.held;
    }

    @Override
    public @NotNull String toString() {
        return "CreatureAiPause[" + this.host.describe() + ", holding=" + this.held + "]";
    }
}
