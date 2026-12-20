package pandastic.studio.models.internal.sim;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.animation.BlendMode;
import pandastic.studio.models.api.animation.PoseAnimation;
import pandastic.studio.models.api.locomotion.GaitProfile;
import pandastic.studio.models.api.locomotion.GaitRole;
import pandastic.studio.models.api.locomotion.GaitState;
import pandastic.studio.models.api.locomotion.LocomotionBinding;
import pandastic.studio.models.api.locomotion.LocomotionSolver;
import pandastic.studio.models.api.physics.PhysicsDriver;
import pandastic.studio.models.api.physics.PhysicsSolver;
import pandastic.studio.models.api.physics.PhysicsState;
import pandastic.studio.models.api.pose.Pose;
import pandastic.studio.models.api.rig.PhysicsKind;
import pandastic.studio.models.api.rig.PhysicsProfile;
import pandastic.studio.models.api.rig.Rig;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Where the animation stage sits in one simulation step, and what that position buys.
 *
 * <h2>Three orderings and one gate, each of which fails silently</h2>
 * The stage's arithmetic is pinned by {@code AnimationStageTest}; what only becomes observable once the
 * stage is composed with the rest of the step is its <em>position</em>:
 *
 * <ul>
 *   <li><strong>after locomotion</strong>, because locomotion writes absolute values — put the animation
 *       first and every bone the gait drives has its authored angle erased, and the only symptom is "the
 *       attack does nothing on the limbs that matter";</li>
 *   <li><strong>before the solver</strong>, because the solver reads a bone's ancestors' pose rotations,
 *       which is how an animated shoulder swings the sleeve hanging off it;</li>
 *   <li><strong>with the physics still live</strong>, which is the opposite of what a bone hold does and is
 *       the feature's stated reason for existing;</li>
 *   <li>and the rest gate's third term, without which a playing animation is computed every step and
 *       emitted on none of them.</li>
 * </ul>
 *
 * <p>None of the four throws when it is wrong, which is why each has an assertion of its own here.
 */
class ModelSimulationAnimationTest {

    private static final int SIMULATION_HZ = 60;
    private static final long PERIOD_NANOS = 1_000_000_000L / SIMULATION_HZ;

    /** 60 Hz against 20 Hz: one emission every third step, which is what the counts below assume. */
    private static final int STEPS_PER_EMISSION = 3;

    private static final int TORSO = 0;
    private static final int HAIR = 1;
    private static final int HAND = 2;

    /** What the fake gait writes to the torso's pitch. Absolute, as locomotion is defined to be. */
    private static final float GAIT_PITCH = 1F;

    /** And to the hand's, which is the bone no animation here names. */
    private static final float GAIT_HAND_PITCH = 0.5F;

    private final FakeClock clock = new FakeClock();
    private final RecordingPoseSink sink = new RecordingPoseSink();
    private final DriverHolder driver = new DriverHolder();
    private final BoneHoldHolder holds = new BoneHoldHolder();
    private final AnimationHolder animations =
            new AnimationHolder(() -> AnimationFixtures.BOUNDS.maxConcurrentAnimations());

    private static Rig rig() {
        return SimFixtures.rig("walker", "model")
                .root("torso")
                .bone("hair", "torso", PhysicsProfile
                        .builder(PhysicsKind.PENDULUM, SimFixtures.PROFILE_BOUNDS,
                                SimFixtures.PROFILE_DEFAULTS)
                        .build())
                .bone("hand", "torso", null)
                .build();
    }

    private static LocomotionBinding binding(Rig rig) {
        return LocomotionBinding.builder(rig, SimFixtures.BINDING_BOUNDS)
                .bone(GaitRole.TORSO, "torso")
                .build();
    }

    private ModelSimulation simulation(PhysicsSolver solver) {
        return simulation(solver, null);
    }

    private ModelSimulation simulation(PhysicsSolver solver, LocomotionStage locomotion) {
        return new ModelSimulation(rig(), SimFixtures.source(solver), this.sink, this.driver,
                locomotion, this.holds, this.animations);
    }

    private LocomotionStage gait(Rig rig) {
        return new LocomotionStage(new FixedGait(), binding(rig), SimFixtures.GAIT_PROFILE);
    }

    private void tick(ModelSimulation simulation, int times) {
        for (int iteration = 0; iteration < times; iteration++) {
            this.clock.advanceNanos(PERIOD_NANOS);
            simulation.step(this.clock.nanoTime());
        }
    }

    /** A thirty-degree replace on the torso, held long enough to outlast any step count here. */
    private static PoseAnimation replaceTorso() {
        return AnimationFixtures.pose("gesture", "walker")
                .duration(200)
                .track(AnimationFixtures.rotate("torso", BlendMode.REPLACE,
                        AnimationFixtures.at(0, 30F, 0F, 0F)))
                .build();
    }

    /** A thirty-degree overlay on the torso, same shape. */
    private static PoseAnimation addTorso() {
        return AnimationFixtures.pose("overlay", "walker")
                .duration(200)
                .track(AnimationFixtures.rotate("torso", BlendMode.ADD,
                        AnimationFixtures.at(0, 30F, 0F, 0F)))
                .build();
    }

    // ------------------------------------------------------------------ the orderings

    @Test
    void aReplaceTrackTakesItsBoneFromTheGaitAndLeavesTheGaitsOtherBonesAlone() {
        final Rig rig = rig();
        final ModelSimulation simulation = simulation(new WatchingSolver(), gait(rig));
        this.animations.play(replaceTorso());

        tick(simulation, STEPS_PER_EMISSION);

        final Pose emitted = this.sink.last().pose();
        assertAll(
                () -> assertEquals(Math.toRadians(30D), emitted.pitch(TORSO), 1.0E-5D,
                        "the animation runs AFTER locomotion, so a replace erases the gait's absolute write"
                                + " — which is the instruction a boss attack needs and is unrepresentable"
                                + " from anywhere else in the step"),
                () -> assertEquals(GAIT_HAND_PITCH, emitted.pitch(HAND), 1.0E-6F,
                        "and only on its own bone: the limb the gait also drives keeps walking"));
    }

    @Test
    void anAddTrackRidesOnTopOfTheGait() {
        final Rig rig = rig();
        final ModelSimulation simulation = simulation(new WatchingSolver(), gait(rig));
        this.animations.play(addTorso());

        tick(simulation, STEPS_PER_EMISSION);

        assertEquals(GAIT_PITCH + Math.toRadians(30D), this.sink.last().pose().pitch(TORSO), 1.0E-5D,
                "an overlay sums onto the gait rather than replacing it, which is why 'add' is the default:"
                        + " its mistake reads as an offset rather than as a stride that stopped");
    }

    /**
     * The solver sees the animated angle, which is the whole of <em>"mantendrían la reacción física del rig
     * al ambiente"</em>.
     *
     * <p>Asserted at the instant {@code solve} is called rather than on the emitted pose, because those two
     * are the same number whichever order the layers ran in. The solver reads a bone's ancestors' pose
     * rotations to decide how far it was carried, so this is literally the assertion that an animated
     * shoulder swings its sleeve.
     */
    @Test
    void theSolverIsHandedAPoseThatAlreadyCarriesTheAnimation() {
        final WatchingSolver solver = new WatchingSolver();
        final ModelSimulation simulation = simulation(solver);
        this.animations.play(addTorso());

        tick(simulation, 1);

        assertEquals(Math.toRadians(30D), solver.lastSeenTorsoPitch, 1.0E-5D,
                "put the animation after the solve and the authored motion becomes a layer the physics"
                        + " never sees: a boss could swing its arm without its sleeve moving");
    }

    /**
     * An animated bone's physics is <strong>not</strong> suspended, and a held one's is.
     *
     * <p>Both halves in one test, because the rule is a contrast rather than a property: a hold is a hand
     * gripping a control and an animation is the model moving itself. The enforcement is structural — the
     * stage's apply method takes no {@link PhysicsState} — and this is what would fail if somebody widened
     * that signature and used it.
     */
    @Test
    void anAnimatedBonesPhysicsStaysLiveWhereAHeldBonesIsSuspended() {
        final WatchingSolver solver = new WatchingSolver();
        final ModelSimulation simulation = simulation(solver);
        this.animations.play(AnimationFixtures.pose("hair", "walker")
                .duration(200)
                .track(AnimationFixtures.rotate("hair", BlendMode.ADD,
                        AnimationFixtures.at(0, 20F, 0F, 0F)))
                .build());

        tick(simulation, 2);
        final List<Integer> afterAnimating = List.copyOf(solver.suspended());

        this.holds.hold(HAIR, 20F, 0F, 0F);
        tick(simulation, 1);

        assertAll(
                () -> assertEquals(List.of(), afterAnimating,
                        "an animation is the model moving itself, and the swing is exactly what the sleeve,"
                                + " the beard and the skirts should react to"),
                () -> assertEquals(List.of(HAIR), solver.suspended(),
                        "while a hold on the same bone does suspend it, which is the owner's ruling about"
                                + " what a hand on a control means"));
    }

    // ------------------------------------------------------------------ the rest gate

    @Test
    void aPlayingAnimationKeepsAModelWhosePhysicsHasSettledEmitting() {
        final ScriptedSolver solver = new ScriptedSolver();
        solver.restAfter(0);
        final ModelSimulation simulation = simulation(solver);

        tick(simulation, 3 * STEPS_PER_EMISSION);
        final int whileResting = this.sink.count();

        this.animations.play(addTorso());
        tick(simulation, 3 * STEPS_PER_EMISSION);

        assertAll(
                () -> assertEquals(1, whileResting,
                        "a settled model emits its settling pose once and then goes quiet"),
                () -> assertTrue(this.sink.count() > whileResting + 1,
                        "and a playing animation re-arms it: without the third term on the rest"
                                + " conjunction the animation would be computed every step and emitted on"
                                + " none of them, which is the holdsDirty defect one layer over"));
    }

    @Test
    void theStepThatDiscoversRestAfterAnAnimationEndsStillEmits() {
        final ScriptedSolver solver = new ScriptedSolver();
        solver.restAfter(0);
        final ModelSimulation simulation = simulation(solver);
        // Twelve ticks at 60 Hz is four ticks of animation, so a five-tick one-shot ends inside the window
        // below and the stage settles while the physics already has.
        this.animations.play(AnimationFixtures.sweep("flick", "walker", "torso", 2, 40F));

        tick(simulation, 30);
        final int afterItEnded = this.sink.count();
        tick(simulation, 30);

        assertAll(
                () -> assertTrue(this.animations.playing().isEmpty(), "the one-shot has ended"),
                () -> assertEquals(afterItEnded, this.sink.count(),
                        "and the model is silent again: the settling emission went out on the step that"
                                + " discovered rest, which is machinery that was already there — the"
                                + " animation having made atRest false is what cleared restEmitted, so this"
                                + " layer needs no pending-emission term of its own"));
    }

    // ------------------------------------------------------------------ the seam

    /**
     * The instructions are drained <strong>once</strong> per step.
     *
     * <p>Arranged by having the solver start an animation from inside the step, which is the only way to
     * land a publication between the drain and the stage. A second read would apply it in the step it
     * arrived in, so the pose and the physics would disagree about the same bone — the hazard the driver
     * sample and the bone holds already avoid, one seam across.
     */
    @Test
    void theRequestsAreDrainedExactlyOncePerStep() {
        final WatchingSolver solver = new WatchingSolver();
        solver.onFirstSolve(() -> this.animations.play(addTorso()));
        final ModelSimulation simulation = simulation(solver);

        tick(simulation, 1);
        final boolean liveInTheSameStep = simulation.animation().isLive("overlay");
        tick(simulation, 1);

        assertAll(
                () -> assertFalse(liveInTheSameStep,
                        "a play published after this step's drain is not seen by this step"),
                () -> assertTrue(simulation.animation().isLive("overlay"),
                        "and is seen by the next one"),
                () -> assertEquals(Set.of("overlay"), this.animations.playing()));
    }

    @Test
    void anAnimationPlayedBeforeTheFirstStepIsInForceOnIt() {
        this.animations.play(addTorso());
        final WatchingSolver solver = new WatchingSolver();
        final ModelSimulation simulation = simulation(solver);

        tick(simulation, 1);

        assertAll(
                () -> assertTrue(simulation.animation().isLive("overlay"),
                        "the holder belongs to the MODEL rather than to its simulation, so an animation"
                                + " played before a deferred spawn is already playing on the first step"),
                () -> assertEquals(Math.toRadians(30D), solver.lastSeenTorsoPitch, 1.0E-5D,
                        "and it is in the pose the very first solve is handed"));
    }

    @Test
    void aReloadKeepsThePlayingAnimationRatherThanRestartingIt() {
        final WatchingSolver solver = new WatchingSolver();
        final ModelSimulation simulation = simulation(solver);
        this.animations.play(AnimationFixtures.sweep("sweep", "walker", "torso", 60, 60F));
        tick(simulation, 60);
        final float halfWay = solver.lastSeenTorsoPitch;

        // Two steps, not one: a reset also drops the measured timestamp, so the step after it measures zero
        // elapsed time by design and advances no phase at all.
        simulation.reset();
        tick(simulation, 2);

        assertAll(
                () -> assertTrue(halfWay > Math.toRadians(15D) && halfWay < Math.toRadians(21D),
                        "sixty 60 Hz steps is about twenty ticks of a sixty-tick sweep, so about twenty"
                                + " degrees in: " + Math.toDegrees(halfWay)),
                () -> assertTrue(solver.lastSeenTorsoPitch > halfWay,
                        "and a reset carries on from there rather than rewinding: a gait is derived state a"
                                + " reload invalidates, an animation is a consumer's standing instruction,"
                                + " so rewinding would restart a boss's attack every time an operator saved"
                                + " a file"));
    }

    @Test
    void aSimulationWithNoAnimationHolderStepsExactlyAsItAlwaysDid() {
        final ScriptedSolver without = new ScriptedSolver();
        final RecordingPoseSink plainSink = new RecordingPoseSink();
        final ModelSimulation plain = new ModelSimulation(rig(), SimFixtures.source(without), plainSink,
                new DriverHolder(), null, new BoneHoldHolder());
        final ModelSimulation withHolder = simulation(new ScriptedSolver());

        final FakeClock other = new FakeClock();
        for (int step = 0; step < 12; step++) {
            other.advanceNanos(PERIOD_NANOS);
            plain.step(other.nanoTime());
        }
        tick(withHolder, 12);

        assertAll(
                () -> assertEquals(plainSink.count(), this.sink.count(),
                        "a model nobody is animating emits the same number of times"),
                () -> assertEquals(plainSink.last().pose().pitch(TORSO),
                        this.sink.last().pose().pitch(TORSO),
                        "and the very same pose, to the bit: not one float is written for it"));
    }

    /** Writes the gait's absolute angles and never settles, so the ordering is always observable. */
    private static final class FixedGait implements LocomotionSolver {

        @Override
        public @NotNull GaitState createState(@NotNull LocomotionBinding binding) {
            return new FixedState();
        }

        @Override
        public void solve(
                @NotNull LocomotionBinding binding,
                @NotNull GaitProfile profile,
                @NotNull GaitState state,
                @NotNull Pose pose,
                float deltaSeconds,
                @NotNull PhysicsDriver driver
        ) {
            pose.set(TORSO, GAIT_PITCH, 0F, 0F);
            pose.set(HAND, GAIT_HAND_PITCH, 0F, 0F);
        }

        @Override
        public float movementDeadband() {
            return 0F;
        }

        private static final class FixedState implements GaitState {

            @Override
            public void reset() {
            }

            @Override
            public float phase() {
                return 0F;
            }

            @Override
            public float amplitude() {
                return 1F;
            }

            @Override
            public float airborneBlend() {
                return 0F;
            }

            @Override
            public float sneakBlend() {
                return 0F;
            }

            @Override
            public float elapsedSeconds() {
                return 0F;
            }

            @Override
            public boolean isAirborne() {
                return false;
            }

            @Override
            public void setAirborne(boolean airborne) {
            }

            @Override
            public boolean isSneaking() {
                return false;
            }

            @Override
            public void setSneaking(boolean sneaking) {
            }

            @Override
            public boolean isSettled() {
                return false;
            }
        }
    }

    /**
     * A solver that reports what the pose looked like when it was called, and which bones were suspended.
     *
     * <p>It writes nothing, which is what makes the pose it was handed readable as "everything the layers
     * above decided" rather than as "that plus whatever the physics added".
     */
    private static final class WatchingSolver implements PhysicsSolver {

        private final SuspendingState state = new SuspendingState();

        private float lastSeenTorsoPitch;
        private Runnable onFirstSolve;
        private int solves;

        void onFirstSolve(Runnable work) {
            this.onFirstSolve = work;
        }

        List<Integer> suspended() {
            return this.state.suspended;
        }

        @Override
        public @NotNull PhysicsState createState(@NotNull Rig rig) {
            return this.state;
        }

        @Override
        public int substepRateHz() {
            return SIMULATION_HZ;
        }

        @Override
        public int maxSubsteps() {
            return 4;
        }

        @Override
        public void solve(
                @NotNull Rig rig,
                @NotNull PhysicsState state,
                @NotNull Pose pose,
                float deltaSeconds,
                @NotNull PhysicsDriver driver
        ) {
            this.lastSeenTorsoPitch = pose.pitch(TORSO);
            if (this.solves++ == 0 && this.onFirstSolve != null) {
                this.onFirstSolve.run();
            }
        }

        private static final class SuspendingState implements PhysicsState {

            private final List<Integer> suspended = new ArrayList<>();

            @Override
            public void reset() {
                this.suspended.clear();
            }

            @Override
            public boolean isAtRest() {
                return false;
            }

            @Override
            public boolean suspend(int boneIndex) {
                if (!this.suspended.contains(boneIndex)) {
                    this.suspended.add(boneIndex);
                }
                return true;
            }
        }
    }
}
