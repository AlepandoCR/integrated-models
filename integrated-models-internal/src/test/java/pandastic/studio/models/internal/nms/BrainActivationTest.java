package pandastic.studio.models.internal.nms;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import pandastic.studio.models.api.ai.AiActivity;
import pandastic.studio.models.api.ai.AiActivityPlan;
import pandastic.studio.models.api.ai.AiBehaviour;
import pandastic.studio.models.api.ai.AiBounds;
import pandastic.studio.models.api.ai.AiContext;
import pandastic.studio.models.api.ai.AiMemory;
import pandastic.studio.models.api.ai.AiMemoryStatus;
import pandastic.studio.models.api.ai.AiPlan;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Which activity slots an install has to leave active.
 *
 * <h2>Why this suite exists, and what it could not have caught</h2>
 * The defect it pins shipped and ran on a live server for the whole of the AI layer's life. The brain
 * installer set the plan's core activities on the brain and then called the server's own
 * {@code useDefaultActivity()} to activate things, and on 26.3 that call is a no-op for any plan whose
 * default activity is {@code IDLE} — which is the arrangement {@code AiPlan.Builder#defaultActivity}
 * tells every plan to use. {@link BrainActivation} carries the full derivation; the short version is
 * that the {@code Brain} constructor has already activated {@code IDLE} by the time an installer gets
 * the brain, and {@code setActiveActivity}'s whole body sits behind {@code if (!isActive(activity))}.
 *
 * <p>This suite cannot see that guard — it is in the server, below a seam no unit test can link
 * against. What it can do is pin the <em>answer</em> the installer is now required to produce, so the
 * rule "the core activities and the default, all of them, every time" is written down somewhere a
 * change has to pass through. The other half of the proof is in {@code FoliaBrainBridge.activate},
 * which asks the brain {@code isActive} for every activity in this set and refuses the install if even
 * one says no.
 *
 * <p>The behaviour fixture is local rather than {@code AiFixtures}' — that one is package-private to
 * {@code internal.ai}, and a shared fixture is not worth widening a visibility for four lines.
 */
class BrainActivationTest {

    /**
     * Small, odd, and nothing like the shipped defaults, for {@code AiFixtures}' stated reason: bounds
     * taken from {@code ai.yml} would let a bound test pass because the plan is small rather than
     * because anything read the bounds.
     */
    private static final AiBounds BOUNDS = new AiBounds(5, 2, 7, 2, 2L, 40L, 11.0D, 500L, 8);

    private static final AiMemory<Boolean> CHARGING = AiMemory.defined("charging", Boolean.class);
    private static final AiMemory<Boolean> FLEEING = AiMemory.defined("fleeing", Boolean.class);

    @Test
    void aPlanWhoseDefaultIsIdleStillActivatesEveryCoreActivity() {
        // The regression, named after the symptom rather than the mechanism: with the old installer the
        // brain's active set was {CORE, IDLE} and FIGHT's charge behaviour was never offered a start
        // test, which read on the server as deer that look at the shot and go back to grazing.
        assertEquals(
                Set.of(AiActivity.FIGHT, AiActivity.PANIC, AiActivity.IDLE),
                BrainActivation.activitiesToActivate(deerShaped()));
    }

    @Test
    void vanillasOwnCoreSlotIsNotSmuggledIn() {
        // The brain arrives with Activity.CORE active because its constructor put it there. A plan that
        // never filled that slot must not be asked to keep it: an installer that added CORE "because
        // the server had it" would be reinstating a vanilla default inside a brain that is supposed to
        // hold nothing but this plan.
        final Set<AiActivity> activities = BrainActivation.activitiesToActivate(deerShaped());

        assertFalse(activities.contains(AiActivity.CORE),
                () -> "CORE must not be activated by a plan that does not declare it: " + activities);
    }

    @Test
    void aPlanWithNoCoreActivitiesActivatesOnlyItsDefault() {
        final AiPlan plan = AiPlan.builder("grazer", BOUNDS)
                .activity(AiActivityPlan.builder(AiActivity.IDLE)
                        .behaviour(0, behaviour("wander"))
                        .build())
                .defaultActivity(AiActivity.IDLE)
                .build();

        assertEquals(Set.of(AiActivity.IDLE), BrainActivation.activitiesToActivate(plan));
    }

    @Test
    void theConventionalArrangementIsUnchanged() {
        // CORE as the one core activity and IDLE as the default is what AiPlan.Builder#coreActivity
        // calls conventional, and it is the one arrangement the old installer got right — by
        // coincidence, because it is exactly what the Brain constructor pre-installs. Pinned so a
        // future simplification cannot notice the coincidence and go back to relying on it.
        final AiPlan plan = AiPlan.builder("villager-ish", BOUNDS)
                .activity(AiActivityPlan.builder(AiActivity.CORE)
                        .behaviour(0, behaviour("breathe"))
                        .build())
                .activity(AiActivityPlan.builder(AiActivity.IDLE)
                        .behaviour(0, behaviour("wander"))
                        .build())
                .coreActivity(AiActivity.CORE)
                .defaultActivity(AiActivity.IDLE)
                .build();

        assertEquals(Set.of(AiActivity.CORE, AiActivity.IDLE),
                BrainActivation.activitiesToActivate(plan));
    }

    @Test
    void everyActivatedSlotIsOneThePlanFilled() {
        // An installer pointed at an empty activity produces a creature that stands still and looks
        // exactly like one whose conditions are never met, which is a failure AiPlan.Builder already
        // refuses at build time. This asserts the two guarantees line up, because this method is what
        // turns them into the list an installer acts on.
        final AiPlan plan = deerShaped();

        assertAll(BrainActivation.activitiesToActivate(plan).stream()
                .map(activity -> (Executable) () -> assertNotNull(plan.activity(activity),
                        () -> activity + " is activated but the plan fills no such slot"))
                .toList());
    }

    @Test
    void theAnswerCannotBeEditedByItsCaller() {
        // The installer hands this straight into a loop that writes the brain's own live set. A caller
        // able to add to it would be able to activate an activity the plan never filled, one layer
        // further away from where that is refused.
        final Set<AiActivity> activities = BrainActivation.activitiesToActivate(deerShaped());

        assertThrows(UnsupportedOperationException.class, () -> activities.add(AiActivity.RAID));
    }

    @Test
    void theOrderIsTheEnumsOwnAndNotThePlansSets() {
        // Nothing depends on the order today; a diagnostic naming the set will, and two installs of one
        // plan reading differently is the kind of difference that costs an hour to dismiss. The plan's
        // own core set is a Set.copyOf and promises nothing, so the order has to come from somewhere
        // else — here an EnumSet, which iterates in AiActivity's declaration order.
        assertEquals(
                List.of(AiActivity.IDLE, AiActivity.PANIC, AiActivity.FIGHT),
                List.copyOf(BrainActivation.activitiesToActivate(deerShaped())));
    }

    /**
     * The exact shape the defect was found in: {@code IDLE} as the default, with two core slots whose
     * conditions are false at install time.
     *
     * <p>Both halves matter. {@code IDLE} is what makes the server's guard short-circuit, and conditions
     * that cannot hold yet are what make every other public activation call unusable — so a plan of this
     * shape has no route into the brain's active set except a written one.
     */
    private static AiPlan deerShaped() {
        return AiPlan.builder("deer-ai", BOUNDS)
                .activity(AiActivityPlan.builder(AiActivity.IDLE)
                        .behaviour(1, behaviour("analyse"))
                        .behaviour(5, behaviour("wander"))
                        .requires(CHARGING, AiMemoryStatus.VALUE_ABSENT)
                        .requires(FLEEING, AiMemoryStatus.VALUE_ABSENT)
                        .build())
                .activity(AiActivityPlan.builder(AiActivity.FIGHT)
                        .behaviour(0, behaviour("charge"))
                        .requires(CHARGING, AiMemoryStatus.VALUE_PRESENT)
                        .erasesOnStop(CHARGING)
                        .build())
                .activity(AiActivityPlan.builder(AiActivity.PANIC)
                        .behaviour(0, behaviour("flee"))
                        .requires(FLEEING, AiMemoryStatus.VALUE_PRESENT)
                        .erasesOnStop(FLEEING)
                        .build())
                .coreActivity(AiActivity.FIGHT)
                .coreActivity(AiActivity.PANIC)
                .defaultActivity(AiActivity.IDLE)
                .build();
    }

    /** A behaviour that does nothing, declares nothing and can always start. */
    private static AiBehaviour behaviour(String name) {
        return new AiBehaviour() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public boolean canStart(AiContext context) {
                return true;
            }

            @Override
            public void tick(AiContext context, long ticksRunning) {
                // Intentionally empty: this fixture exists to be planned with, not to run.
            }
        };
    }
}
