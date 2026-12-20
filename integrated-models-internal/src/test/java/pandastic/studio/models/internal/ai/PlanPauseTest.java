package pandastic.studio.models.internal.ai;

import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.ai.AiController;
import pandastic.studio.models.api.ai.AiPlan;
import pandastic.studio.models.api.ai.AiSensor;
import pandastic.studio.models.internal.nms.AiFaultSink;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Holding an installed plan: the sensors, the running behaviours, and what a hold deliberately is not.
 *
 * <h2>The two halves that are outside the creature's own tick</h2>
 * Everything a plan does <em>inside</em> the creature's tick is held by one field write somewhere else —
 * the creature stops being asked anything at all. What that write does not reach is this plugin's own
 * repeating tasks on the creature's own scheduler, and there are two: the plan's sensors and the engine's
 * intent driver. A creature held every other way would keep running box queries and writing memories, and
 * would resume having chosen a target while it was frozen.
 *
 * <h2>And the one thing that is inside the tick and survives anyway</h2>
 * A behaviour's run is measured against the world's game time rather than against a counter this plugin
 * advances, so a behaviour that was running when the hold began resumes believing it has been running for
 * the whole hold and is stopped on the first tick back whatever its own continuation test says. The hold
 * ends them on the way in instead, through the api's own stop path — which is the only place a behaviour
 * can rely on being told it is finished.
 */
class PlanPauseTest {

    private final FakeAiHost host = new FakeAiHost();
    private final FakeBrainBridge brains = new FakeBrainBridge();
    private final List<String> reports = new ArrayList<>();
    private final List<String> senses = new ArrayList<>();

    private final ThrottledFaultSink faults = new ThrottledFaultSink(
            (message, failure) -> this.reports.add(message),
            AiSettingsSource.fixed(new AiSettings(AiFixtures.BOUNDS, 0L, 3)),
            () -> 0L);

    /** A sensor that records every time its body is actually called. */
    private AiSensor counting() {
        return new AiSensor() {

            @Override
            public String name() {
                return "look";
            }

            @Override
            public Set<pandastic.studio.models.api.ai.AiMemory<?>> writtenMemories() {
                return Set.of();
            }

            @Override
            public void sense(pandastic.studio.models.api.ai.AiContext context) {
                PlanPauseTest.this.senses.add("sensed");
            }
        };
    }

    /** An installed controller over the substitute host and bridge. */
    private AiControllerImpl installed() {
        final AiPlan plan = AiFixtures.minimal("guard").sensor(counting(), 2L).build();
        final CreatureAiImpl service = new CreatureAiImpl(this.brains,
                AiSettingsSource.fixed(new AiSettings(AiFixtures.BOUNDS, 0L, 3)),
                this.faults,
                mob -> this.host);
        final CompletableFuture<AiController> installing = service.install(plan, this.host.mob());
        this.host.drainSubmitted();
        return (AiControllerImpl) installing.join();
    }

    @Test
    void aHeldPlanRunsNoSensorBodies() {
        final AiControllerImpl controller = installed();

        this.host.tickSensor(0);
        final int sensesBeforeTheHold = this.senses.size();

        controller.setSensorsPaused(true);
        for (int period = 0; period < 11; period++) {
            this.host.tickSensor(0);
        }
        final int sensesDuringTheHold = this.senses.size();

        controller.setSensorsPaused(false);
        this.host.tickSensor(0);

        assertAll(
                () -> assertEquals(1, sensesBeforeTheHold),
                () -> assertEquals(1, sensesDuringTheHold,
                        "eleven periods of a held sensor ran its body not once"),
                () -> assertEquals(2, this.senses.size(),
                        "and the release runs it again, once, next period — nothing is caught up, because"
                                + " a sensor publishes what it can see now rather than a history")
        );
    }

    @Test
    void aHeldPlanIsStillInstalledAndStillHoldsItsTasks() {
        // A hold is not an uninstall. An uninstall rebuilds the species' own brain, so a hold that
        // uninstalled would be a brain rebuild per dialog — and a resume would have to install again,
        // which a controller is documented not to support.
        final AiControllerImpl controller = installed();

        controller.setSensorsPaused(true);

        assertAll(
                () -> assertTrue(controller.isInstalled()),
                () -> assertTrue(controller.areSensorsPaused()),
                () -> assertEquals(1, controller.liveSensorCount()),
                () -> assertEquals(1L, this.host.liveTaskCount(), "the task stays scheduled"),
                () -> assertEquals(0, this.brains.installations.getFirst().uninstalls)
        );
    }

    @Test
    void holdingTheSensorsIsNotAFailureAndIsNotASuccessEither() {
        // The fault sink counts bodies that threw, consecutively. A held body neither ran nor failed, so
        // telling the sink either thing would make a hold reset — or spend — a budget that is about
        // something else entirely.
        final AiControllerImpl controller = installed();
        controller.setSensorsPaused(true);

        for (int period = 0; period < 5; period++) {
            this.host.tickSensor(0);
        }

        assertTrue(this.reports.isEmpty());
    }

    @Test
    void aHoldEndsTheRunningBehavioursAndDoesNotReplaceTheBrain() {
        final AiControllerImpl controller = installed();

        controller.stopRunningBehaviours();
        controller.stopRunningBehaviours();

        assertAll(
                () -> assertEquals(2, this.brains.installations.getFirst().behaviourStops,
                        "idempotence is the installation's, not this layer's: a second call finds nothing"
                                + " running and the seam says so"),
                () -> assertEquals(0, this.brains.installations.getFirst().uninstalls),
                () -> assertTrue(controller.isInstalled())
        );
    }

    @Test
    void anUninstalledPlanStopsNothingRatherThanThrowing() {
        // The common race for a hold: the dialog closes after the fight has already ended. A thrown
        // exception there would escape into a scheduler, where it is swallowed and repeats.
        final AiControllerImpl controller = installed();
        final FakeBrainBridge.FakeInstallation installation = this.brains.installations.getFirst();
        controller.uninstall();
        this.host.drainSubmitted();

        controller.stopRunningBehaviours();

        assertEquals(0, installation.behaviourStops);
    }

    @Test
    void theIntentHoldIsASecondFlagAndNotTheSensorsOne() {
        // Two flags rather than one, because they are two of the four halves of a hold and a single flag
        // would make two tests fail together for either removal — the difference between a test that names
        // a defect and a test that reports that something is wrong.
        final AiControllerImpl controller = installed();

        controller.setSensorsPaused(true);

        assertAll(
                () -> assertTrue(controller.areSensorsPaused()),
                () -> assertFalse(controller.isIntentPaused())
        );

        controller.setSensorsPaused(false);
        controller.setIntentPaused(true);

        assertAll(
                () -> assertFalse(controller.areSensorsPaused()),
                () -> assertTrue(controller.isIntentPaused())
        );
    }

    @Test
    void aHoldTakenBeforeTheDriverStartsIsStillInForceWhenItDoes() {
        // Why the flags live on the controller rather than on the things they gate. The driver is started
        // later than the install — by whatever decided it owns the creature's movement — so a hold taken in
        // between would otherwise be lost, and the symptom is a boss that turns during the one dialog it
        // was explicitly held for.
        final AiControllerImpl controller = installed();
        controller.setIntentPaused(true);

        assertTrue(controller.driveIntent());
        final int scheduled = this.host.scheduled.size();
        this.host.scheduled.getLast().body().run();

        assertAll(
                () -> assertEquals(2, scheduled, "one sensor and one driver"),
                () -> assertTrue(this.host.looks.isEmpty(),
                        "the driver started held, so its first pass wrote nothing"),
                () -> assertTrue(this.host.moves.isEmpty())
        );
    }

    @Test
    void theDriverIsNotStartedByInstallingAPlan() {
        // Deliberately, and this is the one assertion standing between this layer and the defect it exists
        // to prevent. Every consumer has so far been told to write its own intent driver, and they did; a
        // driver started implicitly here would make this the second writer of one rotation with no rule for
        // which wins, and nothing in this layer can detect that.
        final AiControllerImpl controller = installed();

        assertAll(
                () -> assertFalse(controller.isIntentDriven()),
                () -> assertEquals(1, this.host.scheduled.size(), "the sensor and nothing else")
        );
    }

    @Test
    void theDriverDiesWithTheInstallation() {
        // Before the sensors, because it is the only thing in a controller that writes to the creature
        // itself rather than to its memories.
        final AiControllerImpl controller = installed();
        assertTrue(controller.driveIntent());
        assertTrue(controller.isIntentDriven());

        controller.uninstall();
        this.host.drainSubmitted();

        assertAll(
                () -> assertFalse(controller.isIntentDriven()),
                () -> assertEquals(0L, this.host.liveTaskCount(),
                        "nothing of ours is left scheduled on the creature"),
                () -> assertFalse(controller.driveIntent(), "and it cannot be started again")
        );
    }
}
