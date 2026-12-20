package pandastic.studio.models.internal.sim;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.pose.Pose;
import pandastic.studio.models.api.render.PoseSink;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.internal.render.PendingEmissionSink;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A sink holding an attitude of its own, against the emission gate.
 *
 * <h2>The defect</h2>
 * The rest gate is correct only while everything a packet could carry comes from the pose. A whole-model
 * roll does not: a vehicle's control step publishes it onto the sink, which folds it into the transforms
 * inside the pass — so a model whose two simulated layers have settled computes the new attitude and
 * never sends it. The lean freezes part-way and stays frozen.
 *
 * <p>Not hypothetical for the feature that produced it. A drift leaves at the <em>ordinary</em> blend, so
 * the roll is still travelling for tens of ticks after the steering stops, while a sled's own springs go
 * quiet as soon as its speed saturates and its heading stops changing — the exact combination the gate
 * reads as "nothing to say".
 *
 * <p>The rig here is the smallest one that reproduces it: one structural bone, no physics, no clip, so
 * both layers of the rest test are settled from the first step. That is the same reason
 * {@link ModelSimulationHoldTest} uses a throttle pedal.
 */
class ModelSimulationAttitudeTest {

    private static final int SIMULATION_HZ = 60;
    private static final long PERIOD_NANOS = 1_000_000_000L / SIMULATION_HZ;

    /** 60 Hz against 20 Hz: one emission every third step. */
    private static final int STEPS_PER_EMISSION = 3;

    private final FakeClock clock = new FakeClock();

    private static Rig plank() {
        return SimFixtures.rig("plank", "plank").root("body").bone("deck", "body", null).build();
    }

    private ModelSimulation simulation(PoseSink sink) {
        return new ModelSimulation(plank(), SimulationSettingsSource.fixed(
                SimFixtures.settings(SimFixtures.realSolver(), SIMULATION_HZ, 20)), sink);
    }

    private void tick(ModelSimulation simulation, int times) {
        for (int iteration = 0; iteration < times; iteration++) {
            this.clock.advanceNanos(PERIOD_NANOS);
            simulation.step(this.clock.nanoTime());
        }
    }

    @Test
    void aSinkHoldingAnAttitudeGetsThePassItNeedsAndThenGoesQuiet() {
        final AttitudeSink sink = new AttitudeSink();
        final ModelSimulation simulation = simulation(sink);

        tick(simulation, 12);
        final int settled = sink.count;
        assertAll(
                () -> assertEquals(1, settled, "a settled rig emits once and then nothing"),
                () -> assertTrue(simulation.isAtRest()));

        // A roll arrives. Nothing about the pose has changed, so nothing above the sink can see it.
        sink.pending = true;
        tick(simulation, STEPS_PER_EMISSION);
        assertEquals(settled + 1, sink.count,
                "the attitude has to wake the gate, or the lean freezes where the last pass left it");

        // The pass took it, so the next steps are quiet again: this is a pending packet, not motion, and
        // it must not re-arm the settling emission into a stream.
        sink.pending = false;
        tick(simulation, 30);
        assertAll(
                () -> assertEquals(settled + 1, sink.count,
                        "an attitude that has been staged costs nothing afterwards"),
                () -> assertTrue(simulation.isAtRest(),
                        "and the model is still at rest; an angle standing still is not movement"));
    }

    @Test
    void aSinkThatCannotHoldOneIsGatedExactlyAsItAlwaysWas() {
        // The capability is asked for rather than declared, so the common case — every test double, and
        // any backend with no attitude of its own — must reach the gate it always had.
        final RecordingPoseSink plain = new RecordingPoseSink();
        final ModelSimulation simulation = simulation(plain);

        tick(simulation, 60);

        assertEquals(1, plain.count(), "one settling emission and silence");
    }

    /** A sink whose pending answer a test sets by hand. */
    private static final class AttitudeSink implements PoseSink, PendingEmissionSink {

        private int count;
        private boolean pending;

        @Override
        public void accept(@NotNull Rig rig, @NotNull Pose pose, int interpolationTicks) {
            this.count++;
        }

        @Override
        public boolean hasPendingEmission() {
            return this.pending;
        }
    }
}
