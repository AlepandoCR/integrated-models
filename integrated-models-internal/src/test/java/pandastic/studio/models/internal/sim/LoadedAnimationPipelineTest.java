package pandastic.studio.models.internal.sim;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.animation.PoseAnimation;
import pandastic.studio.models.api.physics.PhysicsDriver;
import pandastic.studio.models.api.physics.PhysicsSolver;
import pandastic.studio.models.api.physics.PhysicsState;
import pandastic.studio.models.api.pose.Pose;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.internal.animation.AnimationLoadSettings;
import pandastic.studio.models.internal.animation.PoseAnimationLibrary;
import pandastic.studio.models.internal.animation.PoseAnimationLoadResult;
import pandastic.studio.models.internal.animation.PoseAnimationLoader;
import pandastic.studio.models.internal.animation.PoseAnimationSource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The whole pose-animation pipeline, from a YAML document to a pose and a renderer state change, with no
 * link of it substituted.
 *
 * <h2>Why this suite exists beside the three that already cover its parts</h2>
 * {@code PoseAnimationLoaderTest} proves a document becomes a {@link PoseAnimation};
 * {@code AnimationStageTest} proves a stage samples one correctly; {@code ModelSimulationAnimationTest}
 * proves where the stage sits in a step. Every one of them is about a <em>part</em>, and the whole was
 * unreachable for a build with all three green: both production construction sites built their
 * {@link ModelSimulation} through the constructor that takes no {@link AnimationHolder}, so {@code animations}
 * and {@code animation} were null for every model on the server, the stage was never instantiated, and the
 * only {@link BoneStateSink} in existence was {@link BoneStateSink#DISCARDING}. Nothing failed. The layer
 * simply was not there.
 *
 * <p>So what is asserted here is the <strong>composition</strong>, with the real loader, the real library, a
 * source of {@code ModelRuntime}'s own shape, the holder a model builds from it, the real
 * {@link ModelSimulation} and a sink that records. A test that built a {@code PoseAnimation} by hand would
 * skip the loader; one that drove an {@code AnimationStage} directly would skip the thing that was actually
 * missing.
 *
 * <h2>What the production path is, link by link</h2>
 * {@code ModelRuntime.loadAnimations()} reads {@code animations/*.yml} into a
 * {@link PoseAnimationLibrary}, publishes it behind {@link PoseAnimationSource}, and hands that source to
 * both binders. {@code RiggedModelImpl} and {@code DecorationImpl} each build one
 * {@link AnimationHolder} over {@code source::maxConcurrentAnimations}, resolve a {@code play} against
 * {@code source.library()}, and pass the holder and <em>themselves</em> — both are {@link BoneStateSink},
 * because their own {@code setBoneGlow} and {@code setBoneVisible} are exactly its two operations and
 * already hop onto the owner's thread — into the simulation. This suite stands in for the two model classes
 * and for nothing else.
 */
@DisplayName("the loaded pose-animation pipeline, end to end")
class LoadedAnimationPipelineTest {

    private static final int SIMULATION_HZ = 60;
    private static final long PERIOD_NANOS = 1_000_000_000L / SIMULATION_HZ;

    /** 60 Hz simulated against 20 Hz emitted, which is what the step counts below assume. */
    private static final int STEPS_PER_TICK = 3;

    private static final int TORSO = 0;
    private static final int ARM = 1;

    /**
     * The document, written as an operator would write it rather than as a fixture.
     *
     * <p>Two channels on purpose, because they leave by different doors: {@code rotate} travels in the
     * {@link Pose} and reaches the client through the emission path, and {@code glow} is a renderer state
     * change that leaves through {@link BoneStateSink}. A file exercising one of them would leave half the
     * wiring unproven, and the stepped half is the one that had no production implementation at all.
     *
     * <p>The arm's peak is <strong>held</strong> from t=10 to t=14 rather than being a corner, which is a
     * property of the test and not of the format: the first step of a simulation measures zero elapsed time
     * by design, and the pose that is asserted is the one the last <em>emission</em> step produced, so the
     * phase a figure is read at is only known to within a tick or so. A corner would make the assertion a
     * statement about the step count; a plateau makes it a statement about the value.
     */
    private static final String DOCUMENT = """
            name: slam
            rig: walker
            model: walker
            duration: 20
            loop: false
            priority: 20
            blend-in-ticks: 0
            blend-out-ticks: 0
            tracks:
              arm:
                blend: replace
                rotate:
                  - { t: 0,  pitch: 0 }
                  - { t: 10, pitch: 60 }
                  - { t: 14, pitch: 60 }
                  - { t: 20, pitch: 0 }
              torso:
                glow:
                  - { t: 0,  value: false }
                  - { t: 5,  value: true }
                  - { t: 15, value: false }
            """;

    private final FakeClock clock = new FakeClock();
    private final RecordingPoseSink sink = new RecordingPoseSink();
    private final AnimationFixtures.RecordingBoneStates boneStates =
            new AnimationFixtures.RecordingBoneStates();

    /** The rig the document names, with one bone carrying physics so the layering question is real. */
    private static @NotNull Rig rig() {
        return SimFixtures.rig("walker", "walker")
                .root("torso")
                .bone("arm", "torso", null)
                .build();
    }

    /**
     * The library one document becomes, through the production loader.
     *
     * <p>{@code loadText} rather than a file, because what this suite is about is the chain below the
     * parser and a temporary directory would add a filesystem to it without adding a link. The settings are
     * a real {@link AnimationLoadSettings}, so the ceilings and the inherited ramps are the ones
     * {@code animation.yml} describes.
     */
    private static @NotNull PoseAnimationLibrary library() {
        final PoseAnimationLoadResult read = PoseAnimationLoader.loadText("slam.yml", DOCUMENT,
                new AnimationLoadSettings(AnimationFixtures.BOUNDS, 3, 4));
        assertTrue(read.isSuccess(), () -> "the document did not load: " + read.diagnostics());
        final PoseAnimation animation = read.animationOrThrow();
        return new PoseAnimationLibrary(Map.of(animation.getName(), animation));
    }

    /** A source of {@code ModelRuntime.animationSource}'s shape over one loaded library. */
    private static @NotNull PoseAnimationSource source(@NotNull PoseAnimationLibrary library) {
        return new PoseAnimationSource() {

            @Override
            public @NotNull PoseAnimationLibrary library() {
                return library;
            }

            @Override
            public int maxConcurrentAnimations() {
                return AnimationFixtures.BOUNDS.maxConcurrentAnimations();
            }
        };
    }

    /**
     * The holder a model builds, and the {@code play} a model performs.
     *
     * <p>Both are {@code RiggedModelImpl}'s own two lines: the ceiling is read through the source on every
     * play, and the name is resolved against the library rather than being trusted.
     */
    private static @NotNull AnimationHolder holderPlaying(
            @NotNull PoseAnimationSource animations,
            @NotNull String name
    ) {
        final AnimationHolder holder = new AnimationHolder(animations::maxConcurrentAnimations);
        final PoseAnimation playable = animations.library().get(name).orElse(null);
        assertTrue(playable != null, () -> "nothing is loaded under '" + name + '\'');
        assertTrue(holder.play(playable), "the play was refused by the concurrency ceiling");
        return holder;
    }

    private @NotNull ModelSimulation simulation(
            @NotNull Rig rig,
            @NotNull AnimationHolder animations,
            @NotNull PhysicsSolver solver
    ) {
        return new ModelSimulation(rig, SimFixtures.source(solver), this.sink, new DriverHolder(),
                null, new BoneHoldHolder(), animations, this.boneStates);
    }

    private void tick(@NotNull ModelSimulation simulation, int ticks) {
        for (int step = 0; step < ticks * STEPS_PER_TICK; step++) {
            this.clock.advanceNanos(PERIOD_NANOS);
            simulation.step(this.clock.nanoTime());
        }
    }

    @Test
    @DisplayName("a document loaded from YAML moves a bone in the pose a real simulation emits")
    void aLoadedDocumentMovesTheEmittedPose() {
        final Rig rig = rig();
        final AnimationHolder animations = holderPlaying(source(library()), "slam");
        final ModelSimulation simulation = simulation(rig, animations, new ScriptedSolver());

        // Inside the document's own held peak, reached through the loader's easing and the stage's
        // sampling rather than through anything this test computed.
        tick(simulation, 12);

        assertAll(
                () -> assertTrue(this.sink.count() > 0,
                        "a playing animation keeps a model emitting, which is the rest gate's third term"),
                () -> assertEquals(Math.toRadians(60D), this.sink.last().pose().pitch(ARM), 1.0E-4D,
                        "the authored sixty degrees reached the pose the sink was handed. Every link is"
                                + " the production one: the loader parsed it, the library held it, the"
                                + " holder published it and the simulation's own stage applied it"),
                () -> assertEquals(0F, this.sink.last().pose().pitch(TORSO), 1.0E-6F,
                        "and only on the bone the document names"));
    }

    @Test
    @DisplayName("and its stepped channel reaches the production bone-state sink, once per transition")
    void aLoadedSteppedChannelReachesTheSink() {
        final AnimationHolder animations = holderPlaying(source(library()), "slam");
        final ModelSimulation simulation = simulation(rig(), animations, new ScriptedSolver());

        // Past the document's second transition at t=15 but inside its twenty-tick duration, so what is
        // recorded is the two transitions it declares and not a retirement release on top of them.
        tick(simulation, 17);

        assertAll(
                () -> assertEquals(
                        List.of("glow(torso,false)", "glow(torso,true)", "glow(torso,false)"),
                        this.boneStates.calls(),
                        "one update per transition and never interpolated: there is no mix of glowing and"
                                + " not glowing, which is why the stepped channels leave through a sink"
                                + " rather than in the pose. Three and not two, because the document's own"
                                + " `value: false` at t=0 is an assertion rather than a no-op — the stage"
                                + " cannot read what the renderer currently has, so a file that says a bone"
                                + " starts unlit is a file that says so to the renderer"),
                () -> assertTrue(this.sink.count() > 0, "while the continuous channel kept emitting"));
    }

    @Test
    @DisplayName("a model whose source has nothing loaded plays nothing, and that is the refusal path")
    void anEmptySourceRefusesThePlay() {
        // PoseAnimationSource.NONE is what a model bound by a binder that was handed no library carries, and
        // it is the state every model on the server was in for a build. The refusal is the library's, one
        // call before the ceiling: a model that cannot resolve a name never reaches the concurrency
        // question, which is why NONE's ceiling of zero is unreachable rather than chosen.
        final PoseAnimationSource empty = PoseAnimationSource.NONE;

        assertAll(
                () -> assertFalse(empty.library().contains("slam")),
                () -> assertEquals(PoseAnimation.UNKNOWN_LENGTH_TICKS, empty.library().lengthTicks("slam"),
                        "which is the answer BossRuntime's bind-time check reads"),
                () -> assertEquals(0, empty.maxConcurrentAnimations()));
    }

    @Test
    @DisplayName("the library answers the two questions a boss profile is refused by, before any spawn")
    void theLibraryAnswersTheBindTimeQuestions() {
        // The readers RiggedModelImpl routes poseAnimationLengthTicks and isPoseAnimationLooping to. They
        // are facts about a file this server read rather than about a renderer handle, which is exactly why
        // a boss may be bound against a visual that has not spawned.
        final PoseAnimationLibrary library = library();

        assertAll(
                () -> assertEquals(20, library.lengthTicks("slam"), "the document's declared duration"),
                () -> assertEquals(20, library.lengthTicks("SLAM"), "matched ignoring case"),
                () -> assertFalse(library.isLooping("slam"), "an attack is a one-shot"),
                () -> assertEquals(PoseAnimation.UNKNOWN_LENGTH_TICKS, library.lengthTicks("slaam"),
                        "and a typo answers the sentinel, which is what refuses it by name"));
    }

    /** A solver that writes nothing and settles at once, so every figure asserted is the stage's own. */
    private static final class ScriptedSolver implements PhysicsSolver {

        private final PhysicsState state = new SettledState();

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
        }

        private static final class SettledState implements PhysicsState {

            @Override
            public void reset() {
            }

            @Override
            public boolean isAtRest() {
                return true;
            }
        }
    }
}
