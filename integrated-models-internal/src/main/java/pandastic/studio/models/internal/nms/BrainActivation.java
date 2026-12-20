package pandastic.studio.models.internal.nms;

import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.ai.AiActivity;
import pandastic.studio.models.api.ai.AiPlan;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * Which activity slots a freshly installed brain has to end up with <em>active</em>.
 *
 * <h2>Why this is a class rather than two lines inside the adapter</h2>
 * Because getting it wrong produced the longest-lived silent failure this layer has had, and because the
 * two lines it replaces cannot be tested: they live below the NMS seam, where a unit test cannot reach
 * them — the server's classes need a bootstrapped registry, which is why
 * {@code integrated-models-nms} declares the Mojang-mapped server {@code testCompileOnly}. The
 * <em>decision</em> needs no server at all: it is a union of two sets a plan already carries. Lifting it
 * here is what makes the rule assertable, and {@code BrainActivationTest} is the assertion.
 *
 * <h2>The rule, and the server fact behind each half</h2>
 * A brain runs the behaviours of its active activity <strong>plus</strong> the behaviours of every
 * activity in its core set — {@code Brain#startEachNonRunningBehavior} walks
 * {@code availableBehaviorsByPriority} and offers a behaviour exactly when
 * {@code activeActivities.contains(itsActivity)}, and it consults {@code activityRequirements} nowhere.
 * So the set that decides what a creature can do is {@code activeActivities}, and the set it has to
 * equal after an install is:
 *
 * <pre>{@code plan.getCoreActivities() ∪ { plan.getDefaultActivity() }}</pre>
 *
 * <p>That is exactly what the server's own {@code Brain#setActiveActivity} computes — {@code clear()},
 * {@code addAll(coreActivities)}, {@code add(activity)} — and the reason it is written out here is that
 * the one public call that reaches it cannot be relied upon to run; see below.
 *
 * <h2>The defect this exists to stop recurring, in the order it happened</h2>
 * On 26.3 the {@code Brain} constructor <em>ends</em> with, verbatim:
 *
 * <pre>{@code
 * this.setCoreActivities(ImmutableSet.of(Activity.CORE));
 * this.useDefaultActivity();                  // defaultActivity is Activity.IDLE, set by the field
 * }</pre>
 *
 * so every brain the provider builds arrives with {@code activeActivities == {CORE, IDLE}} already.
 * {@code setCoreActivities} is a bare field write. {@code useDefaultActivity()} is
 * {@code setActiveActivity(defaultActivity)}, whose entire body is guarded by
 * {@code if (!isActive(activity))}. So an installer that sets the plan's core activities and then calls
 * {@code useDefaultActivity()} — which is what this adapter did, and what was correct before 26.3 moved
 * those two lines out of each species' {@code initBrain} and into the constructor — gets <em>nothing</em>
 * whenever the plan's default activity is {@code IDLE}: the guard short-circuits, the plan's core
 * activities are never folded into {@code activeActivities}, and the brain spends its whole life running
 * {@code IDLE} and vanilla's {@code CORE}.
 *
 * <p>Two things made that invisible for as long as it lasted:
 * <ul>
 *   <li><strong>It is harmless for a plan that follows vanilla's convention.</strong> Vanilla's core set
 *       <em>is</em> {@code {Activity.CORE}} and its default <em>is</em> {@code IDLE} — which is precisely
 *       what the constructor pre-installed — so a plan whose only core activity is
 *       {@link AiActivity#CORE} works by coincidence. {@link AiPlan.Builder#coreActivity} documents that
 *       as the convention, so the configuration most plans use is the one the bug cannot reach.</li>
 *   <li><strong>It is harmless for a plan whose default is not {@code IDLE}.</strong> The guard then
 *       fails, the body runs, and the core activities are folded in correctly. So the one arrangement
 *       {@link AiPlan.Builder#defaultActivity} tells a plan author to use is the one arrangement that
 *       breaks.</li>
 * </ul>
 *
 * <p>What it looked like from a chair: a herd of shot-at deer whose {@code FIGHT} slot held a charge
 * behaviour, whose analysis behaviour decided to charge, whose {@code custom_attack_target} memory was
 * written and readable — and whose charge behaviour was never once offered a start test, because
 * {@code FIGHT} was not in {@code activeActivities}. The animals turned toward the shot and went back to
 * grazing. Nothing was logged, because nothing failed.
 *
 * <h2>What proves it is working</h2>
 * {@code Brain#getActiveActivities()} after an install. It must contain every activity this method
 * answers and nothing else; {@code FoliaBrainBridge} asserts that at install time rather than trusting
 * it, so a future server that stops letting the set be written refuses the install with a sentence
 * instead of silently reinstating the defect. On a live server the observable is one tier up: a
 * behaviour in a core slot reaching its {@code start} callback at all.
 */
public final class BrainActivation {

    private BrainActivation() {
        throw new AssertionError("No instances.");
    }

    /**
     * The slots a brain built for {@code plan} has to end up with active.
     *
     * <p>Every member is a slot the plan actually filled: {@link AiPlan.Builder#build()} refuses a core
     * activity with no slot and refuses a default with no slot, so this cannot ask an installer to
     * activate an empty activity — which would leave a creature pointed at something with no behaviours
     * in it, the failure that looks exactly like conditions that are never met.
     *
     * <p>An {@link EnumSet}, so iteration order is {@link AiActivity}'s own declaration order and is the
     * same on two installs of one plan. {@link AiPlan#getCoreActivities()} is a {@code Set.copyOf} and
     * guarantees no order of its own, so without this a diagnostic naming the set could read differently
     * run to run — a difference that costs somebody an hour to dismiss. Nothing depends on the order
     * today; the installer writes a set.
     *
     * @param plan the plan being installed
     * @return the activities to activate; immutable, never empty, and never larger than the plan's
     *         filled slots
     */
    public static @NotNull Set<AiActivity> activitiesToActivate(@NotNull AiPlan plan) {
        Objects.requireNonNull(plan, "plan");
        final Set<AiActivity> active = EnumSet.noneOf(AiActivity.class);
        active.addAll(plan.getCoreActivities());
        // Last, and it cannot collide with a core activity: the builder refuses a plan that makes one
        // activity both, because an activity in both is being asked to be its own fallback.
        active.add(plan.getDefaultActivity());
        return Collections.unmodifiableSet(active);
    }
}
