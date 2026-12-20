package pandastic.studio.models.internal.sim;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import pandastic.studio.models.api.animation.BlendMode;
import pandastic.studio.models.api.animation.Easing;
import pandastic.studio.models.api.animation.Keyframe;
import pandastic.studio.models.api.animation.PoseAnimation;
import pandastic.studio.models.api.animation.PoseAnimationBounds;
import pandastic.studio.models.api.animation.PoseChannel;
import pandastic.studio.models.api.animation.PoseTrack;
import pandastic.studio.models.api.physics.PhysicsDriver;
import pandastic.studio.models.api.pose.Pose;
import pandastic.studio.models.api.render.PoseSink;
import pandastic.studio.models.api.rig.PhysicsKind;
import pandastic.studio.models.api.rig.PhysicsProfile;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.internal.perf.AllocationProbe;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What one simulation step allocates, and what it costs as the rig grows.
 *
 * <h2>Why "nothing" is the figure worth defending</h2>
 * The step is the one piece of this plugin that runs at the substep rate — three times a tick at the
 * shipped 60 Hz — for every bound model on the server, from a single off-tick task. One object per step
 * per model is therefore the most-multiplied allocation the design could contain, and the whole layer was
 * built to avoid it: the pose is a flat {@code float[]}, the solver's state is six parallel arrays and a
 * scratch triple, the driver arrives as a value a region thread already built, and the emission borrows
 * the pose rather than copying it.
 *
 * <p>All of that is true today and nothing in the suite noticed if it stopped being: a {@code Vector3f}
 * per bone, a {@code List} of dirty bones, a settings source that stopped memoising, an
 * {@code Optional} in the at-rest test — each is a correct-looking change whose only symptom is
 * garbage-collector pressure proportional to the model count. Hence a measured ceiling rather than a
 * comment.
 *
 * <h2>And why the figure is held at four rig sizes</h2>
 * Because the failure mode that matters is not a constant object per step but a <em>per-bone</em> one,
 * and a measurement at one bone count cannot tell the two apart. Measured at 1, 8, 20 and 32 simulated
 * bones — the shipped {@code krampus} rig declares 20 — the figure is flat zero, so the ceiling is
 * asserted against the widest rig as well as the narrowest.
 */
@EnabledIf(value = "allocationCountingAvailable",
        disabledReason = "this JVM exposes no per-thread allocation counter")
class SimulationStepAllocationTest {

    /** Enough iterations that one object every few hundred steps would still show in the average. */
    private static final int ITERATIONS = 200_000;

    /** Enough executions that the measured window is JIT-compiled steady state. See the probe. */
    private static final int WARMUP = 50_000;

    private static final long PERIOD_NANOS = 1_000_000_000L / SimFixtures.SIMULATION_HZ;

    /**
     * Less than one object.
     *
     * <p>Not zero, because the probe reports an average over a window and a single unlucky
     * deoptimisation inside it would put a few bytes on a path that allocates nothing. Sixteen bytes is
     * below the smallest object this JVM can produce, so anything that allocates even one object every
     * step — or every other step — is over it, which is the regression being guarded.
     */
    private static final double LESS_THAN_ONE_OBJECT = 16D;

    /** The shipped animation ceilings; nothing measured here reads them to decide how a bone moves. */
    private static final PoseAnimationBounds ANIMATION_BOUNDS = new PoseAnimationBounds(64, 128, 8, 8);

    static boolean allocationCountingAvailable() {
        return AllocationProbe.isSupported();
    }

    @Test
    void aSteppingSimulationAllocatesNothingAtOneBone() {
        assertFlat(1);
    }

    @Test
    void aSteppingSimulationAllocatesNothingAtEightBones() {
        assertFlat(8);
    }

    @Test
    void aSteppingSimulationAllocatesNothingAtTheSizeOfAShippedRig() {
        // krampus declares twenty simulated bones, which is the largest thing this plugin ships.
        assertFlat(20);
    }

    /**
     * The cost must not grow with the bone count.
     *
     * <p>The one assertion a single-size measurement cannot make. A per-bone allocation — the obvious
     * regression, since every intermediate in the solver is a candidate for being wrapped in an object —
     * would show here as a figure that scales and nowhere else.
     */
    @Test
    void theCostDoesNotGrowWithTheBoneCount() {
        final double narrow = measure(1);
        final double wide = measure(32);
        assertTrue(wide < LESS_THAN_ONE_OBJECT,
                "a 32-bone rig allocated " + wide + " B/step; something in the solver is allocating"
                        + " per bone");
        assertTrue(wide - narrow < LESS_THAN_ONE_OBJECT,
                "stepping 32 bones allocated " + (wide - narrow) + " B/step more than stepping one,"
                        + " so the cost is per bone rather than per step");
    }

    /**
     * And the emission borrows the pose rather than copying it.
     *
     * <p>Stated as an identity assertion beside the byte count, because it is the one claim that holds
     * whatever the JIT decides: a sink that received two different poses would be receiving copies, which
     * is a {@code boneCount * 3} float array per emission per model.
     */
    @Test
    void everyEmissionBorrowsTheSamePoseBuffer() {
        final BorrowedPoseSink sink = new BorrowedPoseSink();
        final ModelSimulation simulation = new ModelSimulation(
                chain(8), SimFixtures.source(SimFixtures.realSolver()), sink);
        simulation.driver().publish(new PhysicsDriver(0.2F, 0.05F, 0F, 0.03F));

        long now = 0L;
        for (int step = 0; step < 60; step++) {
            now += PERIOD_NANOS;
            simulation.step(now);
        }

        assertTrue(sink.accepted > 1, "the model should have emitted more than once");
        assertEquals(1, sink.distinct.size(),
                "every emission must borrow one reused pose, not a copy per emission");
    }

    /**
     * And a model with every bone held costs no more per step than one with none.
     *
     * <p>A hold reads one published reference and then walks two parallel arrays, writing the pose and
     * suspending each bone — no iterator, no boxing, no value rebuilt per step. The regression this
     * guards is the obvious implementation: a {@code Map<String, float[]>} of holds, resolved by name
     * every step, which would allocate per held bone on the hottest path in the plugin.
     */
    @Test
    void aSimulationHoldingEveryBoneAllocatesNothingEither() {
        final BoneHoldHolder holds = new BoneHoldHolder();
        final double bytes = measure(20, holds, simulation -> {
            for (int bone = 0; bone <= 20; bone++) {
                holds.hold(bone, 1F, 2F, 3F);
            }
        });
        assertTrue(bytes < LESS_THAN_ONE_OBJECT,
                "stepping a rig with twenty-one held bones allocated " + bytes
                        + " B; applying a hold is on the same contractually allocation-free path");
    }

    /**
     * And a model with animations playing costs no more per step than one with none.
     *
     * <p>Three things in the animation stage are shaped by this figure and would otherwise be written the
     * obvious way: a track's bone index is resolved against the rig <strong>once, when the animation
     * starts</strong>, rather than per step through {@code Rig.indexOf}, which normalises a string; the
     * accumulators are flat arrays cleared by a generation stamp rather than by a fill; and every walk over
     * a list is indexed, because an iterator is an object. The regression this guards is the natural
     * implementation — a {@code Map<String, float[]>} of contributions assembled per step — which would
     * allocate per animated bone on the hottest path in the plugin.
     *
     * <p>Driven with three live animations rather than one, both blend modes, and a stepped channel into
     * {@link BoneStateSink#DISCARDING} so the transition resolution runs too. The sink is the discarding one
     * rather than {@code null} on purpose: {@code null} skips that pass entirely, which would measure the
     * wrong thing.
     */
    @Test
    void aSimulationPlayingAnimationsAllocatesNothingEither() {
        final AnimationHolder animations = new AnimationHolder(() -> 8);
        final double bytes = measure(20, new BoneHoldHolder(), animations, simulation -> {
            animations.play(loopingRotation("lean", "body", BlendMode.ADD, 7F));
            animations.play(loopingRotation("strike", "bone5", BlendMode.REPLACE, 40F));
            animations.play(loopingGlow("lamp", "bone9"));
        });
        assertTrue(bytes < LESS_THAN_ONE_OBJECT,
                "stepping a rig with three animations playing allocated " + bytes
                        + " B; the stage is on the same contractually allocation-free path as the solver");
    }

    /** A loop that never retires, so every measured step runs the whole stage. */
    private static PoseAnimation loopingRotation(String name, String bone, BlendMode blend, float degrees) {
        return PoseAnimation.builder(name, "measured", ANIMATION_BOUNDS)
                .loop(true)
                .track(new PoseTrack(bone, blend, Map.of(PoseChannel.ROTATE, List.of(
                        new Keyframe.Vector(0, Easing.LINEAR, 0F, 0F, 0F),
                        new Keyframe.Vector(20, Easing.EASE_IN_OUT, degrees, 0F, 0F)))))
                .build();
    }

    /** The same for a stepped channel, which is the pass a rotation-only fixture would never reach. */
    private static PoseAnimation loopingGlow(String name, String bone) {
        return PoseAnimation.builder(name, "measured", ANIMATION_BOUNDS)
                .loop(true)
                .track(new PoseTrack(bone, BlendMode.ADD, Map.of(PoseChannel.GLOW, List.of(
                        new Keyframe.Flag(0, true),
                        new Keyframe.Flag(20, false)))))
                .build();
    }

    private static void assertFlat(int bones) {
        final double bytes = measure(bones);
        assertTrue(bytes < LESS_THAN_ONE_OBJECT,
                "a simulation step over " + bones + " simulated bones allocated " + bytes
                        + " B; the off-tick step is contractually allocation-free");
    }

    /** Bytes one step allocates for a rig with {@code bones} simulated bones hanging off a root. */
    private static double measure(int bones) {
        return measure(bones, new BoneHoldHolder(), simulation -> {
        });
    }

    /** {@link #measure(int)}, with a hold holder and whatever a test wants published into it first. */
    private static double measure(
            int bones,
            BoneHoldHolder holds,
            Consumer<ModelSimulation> prepare
    ) {
        return measure(bones, holds, null, prepare);
    }

    /** {@link #measure(int, BoneHoldHolder, Consumer)}, with an animation holder as well. */
    private static double measure(
            int bones,
            BoneHoldHolder holds,
            @Nullable AnimationHolder animations,
            Consumer<ModelSimulation> prepare
    ) {
        final Rig rig = chain(bones);
        final ModelSimulation simulation = new ModelSimulation(
                rig, SimFixtures.source(SimFixtures.realSolver()), new CountingSink(),
                new DriverHolder(), null, holds, animations, BoneStateSink.DISCARDING);
        prepare.accept(simulation);
        // A moving owner, so nothing settles and the whole path — the wind term, every substep, the
        // at-rest test and the emission — runs on every measured step. A resting model would measure the
        // early return instead.
        simulation.driver().publish(new PhysicsDriver(0.2F, 0.05F, 0F, 0.03F));

        final long[] now = {0L};
        final Runnable step = () -> {
            now[0] += PERIOD_NANOS;
            simulation.step(now[0]);
        };
        return AllocationProbe.bytesPerIteration(WARMUP, ITERATIONS, step);
    }

    /**
     * A root with {@code springs} simulated bones below it, alternating the two physics kinds.
     *
     * <p>A chain rather than a star, because a chain is what makes the solver's ancestor walk do work:
     * bone <em>n</em> inherits every rotation above it, so the per-axis driver sum is the deepest it can
     * be and nothing in the loop is skipped.
     */
    private static Rig chain(int springs) {
        final Rig.Builder builder = SimFixtures.rig("measured", "model").root("body");
        String parent = "body";
        for (int bone = 0; bone < springs; bone++) {
            final String name = "bone" + bone;
            builder.bone(name, parent, PhysicsProfile
                    .builder(bone % 2 == 0 ? PhysicsKind.SPRING : PhysicsKind.DRAG,
                            SimFixtures.PROFILE_BOUNDS, SimFixtures.PROFILE_DEFAULTS)
                    .mass(1F)
                    .damping(0.1F)
                    .wind(0.5F)
                    .reach(0F, -1F, 0F)
                    .build());
            parent = name;
        }
        return builder.build();
    }

    /** Counts emissions and allocates nothing, so the figure is the step's and not the sink's. */
    private static final class CountingSink implements PoseSink {

        private long accepted;

        @Override
        public void accept(Rig rig, Pose pose, int interpolationTicks) {
            this.accepted++;
        }
    }

    /** Remembers which pose instances it was handed, by identity. */
    private static final class BorrowedPoseSink implements PoseSink {

        private final Set<Pose> distinct =
                Collections.newSetFromMap(new IdentityHashMap<>());

        private long accepted;

        @Override
        public void accept(Rig rig, Pose pose, int interpolationTicks) {
            this.accepted++;
            this.distinct.add(pose);
        }
    }
}
