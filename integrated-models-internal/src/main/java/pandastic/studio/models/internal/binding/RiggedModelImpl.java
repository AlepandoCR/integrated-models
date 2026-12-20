package pandastic.studio.models.internal.binding;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import pandastic.studio.models.api.binding.BindingOptions;
import pandastic.studio.models.api.binding.RiggedModel;
import pandastic.studio.models.api.locomotion.GaitState;
import pandastic.studio.models.api.model.Model;
import pandastic.studio.models.api.physics.PhysicsDriver;
import pandastic.studio.models.api.animation.PoseAnimation;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.internal.animation.PoseAnimationSource;
import pandastic.studio.models.internal.render.RollableModel;
import pandastic.studio.models.internal.sim.AnimationHolder;
import pandastic.studio.models.internal.sim.BoneHoldHolder;
import pandastic.studio.models.internal.sim.BoneStateSink;
import pandastic.studio.models.internal.sim.ViewerBoneHoldHolder;
import pandastic.studio.models.internal.sim.ClipSettingsSource;
import pandastic.studio.models.internal.sim.ClipStage;
import pandastic.studio.models.internal.sim.DriverHolder;
import pandastic.studio.models.internal.sim.DriverSampler;
import pandastic.studio.models.internal.sim.LocomotionStage;
import pandastic.studio.models.internal.sim.ModelSimulation;
import pandastic.studio.models.internal.sim.SimulationLoop;
import pandastic.studio.models.internal.sim.SimulationSettingsSource;
import pandastic.studio.models.internal.view.CullableModel;
import pandastic.studio.models.internal.view.ModelViewport;
import pandastic.studio.models.internal.view.ModelViewportSink;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * A rig, the thing it is attached to, and everything needed to make the two move together.
 *
 * <p>This is the type every other layer in this plugin was built for and the one that connects them: it
 * owns the {@link ModelAnchor}, the {@link RenderBinding} that turns poses into packets, the
 * {@link ModelSimulation} that produces them, the {@link DriverHolder} the two communicate through, and
 * the per-tick task that fills it. Before this class existed every one of those worked and none of them
 * were reachable.
 *
 * <h2>The region-safety argument, in full</h2>
 * Two threads touch a bound model and they touch disjoint things.
 *
 * <p>The <strong>owning region thread</strong> runs the sampler. It is the only thread that reads the
 * anchor, and it does so once per period, into a buffer it owns. What leaves that read is an immutable
 * {@link pandastic.studio.models.api.physics.PhysicsDriver} stored into a volatile field, plus two
 * booleans written into the gait's state. That single reference store is what carries the
 * happens-before edge: a reader that sees the new driver sees all four of its components, and sees them
 * from the same sample.
 *
 * <p>The <strong>simulation thread</strong> steps the physics. It reads that volatile field once per
 * step and touches no anchor, no entity, no world and no block — which is not a convention but a
 * property of the types involved: a {@link ModelSimulation} is reachable only from a
 * {@link pandastic.studio.models.api.rig.Rig}, a {@link pandastic.studio.models.api.pose.Pose} and a
 * {@link pandastic.studio.models.api.render.PoseSink}, none of which can name a platform type.
 *
 * <p>The two rates are deliberately unrelated. The sampler runs on ticks because that is how often its
 * input changes; the simulation runs at its own configured rate because that is what its integrator's
 * stability requires. Coupling them would mean either sampling an unchanged position sixty times a
 * second or integrating a spring at twenty.
 *
 * <h2>Spawn order</h2>
 * <ol>
 *   <li><strong>Open the rendering.</strong> Every rig bone is resolved to a cached display transformer
 *       and the whole list of failures is reported at once. First because it is the step most likely to
 *       fail and the cheapest to unwind — nothing is registered and nothing is scheduled yet.</li>
 *   <li><strong>Reset the driver and the sampler.</strong> A position delta measured across a bind
 *       describes nothing physical, and the sampler's first reading after a reset is deliberately
 *       {@code STILL} rather than a difference against a remembered position from another binding.</li>
 *   <li><strong>Build the simulation</strong> around the sink from step 1. This is where a rig whose
 *       tuning the current calibration cannot integrate is refused, which is wanted here rather than
 *       sixteen milliseconds later inside the loop's catch-all.</li>
 *   <li><strong>Register with the loop.</strong> From this instant the model is being stepped, which is
 *       safe: the sink is live, the tracker is open, and a step with no sample yet simulates a
 *       motionless owner and emits the rest pose — which is exactly what a model that has just appeared
 *       should look like.</li>
 *   <li><strong>Schedule the sampler.</strong> Last, because it is the only thing that can tear the
 *       model down from another thread, and it must not be able to do that to state that does not exist
 *       yet.</li>
 * </ol>
 *
 * <p>Any step failing unwinds the ones before it in reverse. A half-spawned model is worse than a failed
 * one: it leaves a tracker in the world that nothing will ever close.
 *
 * <h2>Teardown order</h2>
 * The rule is <em>stop everything that can drive the model, then release what it was driving</em>.
 *
 * <ol>
 *   <li><strong>Unregister from the loop.</strong> Stops the stepper, which is the only thing that
 *       reaches the sink.</li>
 *   <li><strong>Cancel the sampler.</strong> Stops the publisher.</li>
 *   <li><strong>Detach the sink.</strong> Now nothing can write a transform, including an emission that
 *       was already in flight when step 1 ran — the loop's {@code unregister} does not wait for an
 *       iteration to finish, so this is what covers that window rather than hoping it is narrow.</li>
 *   <li><strong>Release the tracker</strong>, on a thread allowed to mutate the world. Last, so no live
 *       driver can ever observe a closed tracker.</li>
 * </ol>
 *
 * <h2>Stopping exactly once, from whichever side notices first</h2>
 * Three things can decide a model is finished and they can decide it simultaneously: the platform's
 * retired callback, the sampler finding its anchor invalid, and a caller — usually the plugin shutting
 * down. All three go through one monitor and one latch, so the teardown body runs once and the rest
 * return immediately.
 *
 * <p>The retired path is the one exception to the ordering above, and it is the platform's rule rather
 * than ours: a retired callback runs in critical code that may not remove entities, and releasing a
 * tracker removes whatever entities the renderer created for hitboxes. It is also unschedulable, because
 * the anchor's scheduler is precisely what has just retired. So that path performs steps 1 to 3 and
 * leaves the release to the renderer, which closes its own registry from its own entity-removal hook.
 *
 * <h2>Single use</h2>
 * A model spawns once and stops once; a stopped handle refuses to spawn again. The alternative is a
 * state machine that has to decide what a second spawn does with a sink whose per-bone transformers were
 * cached against a tracker that no longer exists, and every answer to that is a binding that looks live
 * and writes nowhere.
 *
 * <h2>What a binding may differ about</h2>
 * One thing, so far: the teleport filter its sampler measures movement against. It is fixed for the
 * handle's life because it is wired into the sampler at construction, and it is wired in as a
 * <em>source</em> rather than as a value so that a binding which stated nothing keeps following the
 * live configuration; see {@link DriverBoundsOverride}. Everything else — the solver, the cadence, the
 * sample period — stays server-wide, and the simulation is deliberately handed the unmodified
 * configuration: {@code driverBounds} is the only thing in that snapshot the sampler reads and the only
 * thing a binding can change, so nothing else sees a derived view of its settings.
 *
 * <h2>Why it is also a {@link CullableModel}</h2>
 * Because this is where the per-step cost of a bound model lives, and the view layer is the only thing
 * that knows whether anybody is benefiting from it. The sampler publishes the position the culler decides
 * from — it is read on the owning region thread anyway, so the culler gets it for free and never touches
 * the entity itself — and the culler drives {@link #setSimulated(boolean)}, which takes an unseen model's
 * simulation off the loop. See {@link #viewportSink()} for the one thing this does <em>not</em> do.
 *
 * <h2>Why it is also a {@link RollableModel}</h2>
 * Because a rigged model is the only shape of model that <em>can</em> roll. The renderer's whole-model
 * rotation carries a pitch and a yaw and has no third component, so a roll reaches the client only folded
 * into the per-bone transforms a bound rig's pose sink writes — which is to say, only here. A caller holds
 * the published {@link RiggedModel} interface, so the capability is asked for rather than declared on
 * every model; see {@link RollableModel} for why that is the honest shape.
 */
public final class RiggedModelImpl
        implements RiggedModel, CullableModel, RollableModel, BoneStateSink {

    /**
     * Published by the owning region thread, read by the simulation thread. The seam, and the only
     * object both threads touch.
     */
    private final @NotNull DriverHolder driver = new DriverHolder();

    /** Who the view layer has decided currently holds this model. The same type the culler drives. */
    private final @NotNull ModelViewport viewport = new ModelViewport();

    /**
     * What a consumer is holding, published to the simulation thread and read there once per step.
     *
     * <h2>Why this one does not go through {@link #control}</h2>
     * Every other appearance call does, because every other one reaches the renderer, and the renderer
     * may only be touched from the thread that owns the anchor. A hold reaches the <em>pose</em>: it is
     * one immutable value the off-tick simulation picks up, and it touches no entity, no tracker and no
     * world. Routing it through the anchor's scheduler would add a hop, a latency and a dropped call on
     * a retired anchor in exchange for nothing.
     *
     * <p>A field on the model rather than on the simulation, like {@link #driver}, so a hold set between
     * binding and {@link #spawn()} is in force on the first step and a hold survives the state rebuild a
     * calibration reload causes.
     */
    private final @NotNull BoneHoldHolder holds = new BoneHoldHolder();

    /**
     * What a consumer is holding <em>for one viewer at a time</em>, published to the render layer.
     *
     * <p>{@link #holds}'s sibling, and it does not go through {@link #control} either — same argument,
     * one volatile write of an immutable value, no entity and no tracker touched. What differs is where
     * it is read: a per-model hold is read by the off-tick simulation out of this holder, while a
     * per-viewer hold is read by the <em>emission</em> pass, which is the only layer that can address
     * one connection. So the value has to be pushed down to the binding after every change, and once
     * more immediately after a bind — see {@link #publishViewerHolds()} for why both are needed.
     */
    private final @NotNull ViewerBoneHoldHolder viewerHolds = new ViewerBoneHoldHolder();

    /**
     * What a consumer has asked this model to play, published to the simulation thread and drained there
     * once per step.
     *
     * <p>{@link #holds}' third sibling and owned by the model for its stated reason: the holder outlives
     * every simulation this handle builds, so an animation played between binding and {@link #spawn()} is
     * in force on the first step and survives the state rebuild a calibration reload causes.
     *
     * <p>Created for <strong>every</strong> model, including one bound while nothing was loaded, because
     * the library is hot-reloadable: a model bound before an operator wrote an animation must be able to
     * play it after {@code /imreload}. It costs a resting model nothing — the drain returns the same
     * instance it returned last step and the stage's accumulators are not allocated until something plays,
     * which is what keeps {@code SimulationStepAllocationTest}'s figure where it is.
     */
    private final @NotNull AnimationHolder animations;

    /** Where the loaded animations and the concurrency ceiling are read from, on every {@code play}. */
    private final @NotNull PoseAnimationSource animationSource;

    private final @NotNull Rig rig;
    private final @NotNull UUID uniqueIdentifier = UUID.randomUUID();
    private final @NotNull ModelAnchor anchor;
    private final @NotNull SimulationLoop loop;
    private final @NotNull SimulationSettingsSource simulationSettings;
    private final @NotNull BindingSettingsSource bindingSettings;
    private final @NotNull LocomotionStageSource locomotion;

    /**
     * Where the clip thresholds come from, or {@code null} for a binding that drives no clips.
     *
     * <p>Nullable rather than a {@code NONE} source, and that is not the same shortcut
     * {@link LocomotionStageSource#NONE} takes: there is no safe default {@link ClipSettingsSource} to
     * answer with, because every value in it is configuration and inventing one here would be exactly
     * the hardcoded tunable the project rule forbids. Absent therefore means "this binding does not
     * drive clips", which is a feature being off rather than a value being guessed.
     */
    private final @Nullable ClipSettingsSource clipSettings;

    /** What this binding stated about itself; {@link BindingOptions#defaults()} if it stated nothing. */
    private final @NotNull BindingOptions options;

    /** Told once, when this model has finished tearing down. See {@link ModelBinderImpl}. */
    private final @NotNull Consumer<RiggedModelImpl> onStopped;

    /**
     * Reused every sample, and confined to the owning region thread.
     *
     * <p>Along with {@link #driverSampler}, this is why the sampling path allocates nothing but the one
     * driver it publishes.
     */
    private final @NotNull AnchorSample sample = new AnchorSample();

    /**
     * Differences successive samples, and remembers the previous one.
     *
     * <p>Region-confined, like {@link #sample}, which is why it is reset in {@link #spawn()} — on the
     * owning thread — and never in the teardown, which can run anywhere.
     *
     * <p>Built over {@link DriverBoundsOverride#sourceFor} rather than over the server-wide source
     * directly. That is the one place this binding's own teleport filter, if it stated one, enters the
     * pipeline — and when it stated none the two are the same object.
     */
    private final @NotNull DriverSampler driverSampler;
    private long attackSequence;
    private boolean attackSeeded;

    /**
     * Read by the sampler on the region thread with no lock, so volatile rather than monitor-guarded.
     *
     * <p>Set before the sampler is scheduled and cleared as part of the teardown, which makes it the
     * sampler's own gate: a body that lands after the model stopped finds null and does nothing.
     */
    private volatile @Nullable ModelSimulation simulation;

    /**
     * The model's own clips, driven from the sampled speed, or {@code null} if it has none.
     *
     * <p>Lives beside {@link #simulation} rather than inside it, and is advanced from
     * {@link #sampleOnce()}, because selecting a clip is <strong>region work</strong>: it reaches the
     * renderer through the live binding, which the simulation thread may not touch. The two are
     * nevertheless driven from the same driver sample, read once — see {@link #sampleOnce()}.
     *
     * <p>Volatile for the same reason {@link #simulation} is: the sampler reads it on a region thread
     * with no lock, and a body that lands after the model stopped must find null and do nothing.
     */
    private volatile @Nullable ClipStage clips;

    private volatile boolean alive;

    /**
     * Where the culler believes this model is, published by the sampler on the owning region thread.
     *
     * <h2>Why four fields and not one immutable value</h2>
     * Because the sampling path is contractually allocation-free apart from the one driver it publishes,
     * and a record per sample would break that for every bound model on the server. The cost is that a
     * reader can in principle see a coordinate from one sample beside a coordinate from the next.
     *
     * <p>Which is harmless here, and provably so rather than by luck: two consecutive samples are one
     * sampling interval apart, so a torn position is wrong by at most the distance the anchor moved in
     * that interval — which is exactly the quantity {@code view.yml}'s {@code exitMarginBlocks} is proven
     * against. A culling decision is a comparison against a range with a hysteresis band wider than that
     * by construction, so a tear cannot flip one. The only visibly odd case is a tear across a world
     * change, which produces one pass decided from a position in the wrong world and is repaired by the
     * next pass a tenth of a second later.
     *
     * <p>{@link #cullWorldId} is the gate on all three: it stays {@link #UNKNOWN_WORLD} until the first
     * publication, which is what keeps a model that has not been read yet out of the culler's reach
     * entirely rather than placing it at the origin.
     */
    private volatile @NotNull UUID cullWorldId = UNKNOWN_WORLD;

    private volatile double cullX;
    private volatile double cullY;
    private volatile double cullZ;

    /** The single-use latch. Guarded by {@code this}; see "Stopping exactly once". */
    private boolean stopped;

    /** Guarded by {@code this}: only the lifecycle methods touch these. */
    private @Nullable RenderBinding rendering;
    private @Nullable SimulationLoop.Registration registration;
    private @Nullable AnchorTask samplerTask;

    /**
     * The period the live sampler was dispatched at, which is what {@link #reload()} compares against.
     * A repeating task's rate belongs to the platform, so the configured period and the scheduled one
     * can differ — between a reload and the call that acts on it.
     */
    private long scheduledPeriodTicks;

    /**
     * {@link #scheduledPeriodTicks} in seconds, which is the unit the clip layer's hold timer counts in.
     *
     * <p>Volatile and separate rather than derived in the sampler, because {@link #scheduledPeriodTicks}
     * is guarded by {@code this} and {@link #sampleOnce()} deliberately holds no monitor — reading a
     * {@code long} field without one is a torn read, which here would mean a hold timer counting in the
     * wrong unit for one sample.
     */
    private volatile float samplePeriodSeconds;

    /**
     * Server ticks in a second.
     *
     * <p><strong>A protocol fact, not a tunable.</strong> The anchor sampler is dispatched in ticks
     * because that is the only unit a platform scheduler accepts, and the clip layer's hold is in
     * seconds because that is what an operator can reason about; this is the fixed relationship between
     * them.
     */
    private static final float TICKS_PER_SECOND = 20F;

    /**
     * Stands for "no region thread has published this model's world yet".
     *
     * <p><strong>A sentinel, not a tunable.</strong> The nil UUID is not a world identifier any server
     * can produce, so it cannot collide with a real one, and a model still carrying it answers
     * {@link #isCullable()} with {@code false} — which keeps it out of the view layer entirely instead of
     * being compared against a position nobody read. The alternative, a nullable accessor, would put a
     * null check on the hot path of every (model, viewer) pair in every pass to describe a state that
     * lasts one tick.
     */
    private static final @NotNull UUID UNKNOWN_WORLD = new UUID(0L, 0L);

    /**
     * A model that differs about nothing, driven entirely by the server's configuration.
     *
     * @param anchor             where this model is, and the only thing allowed to read it
     * @param loop               the single off-tick task every simulation is stepped from
     * @param simulationSettings where the solver, cadence and teleport thresholds come from
     * @param bindingSettings    where the sampler's period comes from
     * @param locomotion         the walk cycle for this rig, or one that answers null
     * @param onStopped          told once when this model has torn down, whether it ever spawned or not
     */
    public RiggedModelImpl(
            @NotNull Rig rig,
            @NotNull ModelAnchor anchor,
            @NotNull SimulationLoop loop,
            @NotNull SimulationSettingsSource simulationSettings,
            @NotNull BindingSettingsSource bindingSettings,
            @NotNull LocomotionStageSource locomotion,
            @NotNull Consumer<RiggedModelImpl> onStopped
    ) {
        this(rig, anchor, loop, simulationSettings, bindingSettings, locomotion,
                BindingOptions.defaults(), onStopped);
    }

    /**
     * A model that differs about nothing and drives its own clips.
     *
     * @param clipSettings where the clip thresholds and blend times come from, or {@code null} to leave
     *                     the model's own clips alone
     */
    public RiggedModelImpl(
            @NotNull Rig rig,
            @NotNull ModelAnchor anchor,
            @NotNull SimulationLoop loop,
            @NotNull SimulationSettingsSource simulationSettings,
            @NotNull BindingSettingsSource bindingSettings,
            @NotNull LocomotionStageSource locomotion,
            @Nullable ClipSettingsSource clipSettings,
            @NotNull Consumer<RiggedModelImpl> onStopped
    ) {
        this(rig, anchor, loop, simulationSettings, bindingSettings, locomotion, clipSettings,
                BindingOptions.defaults(), onStopped);
    }

    /**
     * @param anchor             where this model is, and the only thing allowed to read it
     * @param loop               the single off-tick task every simulation is stepped from
     * @param simulationSettings where the solver, cadence and teleport thresholds come from
     * @param bindingSettings    where the sampler's period comes from
     * @param locomotion         the walk cycle for this rig, or one that answers null
     * @param options            what this binding differs about, or {@link BindingOptions#defaults()}
     * @param onStopped          told once when this model has torn down, whether it ever spawned or not
     */
    public RiggedModelImpl(
            @NotNull Rig rig,
            @NotNull ModelAnchor anchor,
            @NotNull SimulationLoop loop,
            @NotNull SimulationSettingsSource simulationSettings,
            @NotNull BindingSettingsSource bindingSettings,
            @NotNull LocomotionStageSource locomotion,
            @NotNull BindingOptions options,
            @NotNull Consumer<RiggedModelImpl> onStopped
    ) {
        this(rig, anchor, loop, simulationSettings, bindingSettings, locomotion, null, options,
                onStopped);
    }

    /**
     * @param anchor             where this model is, and the only thing allowed to read it
     * @param loop               the single off-tick task every simulation is stepped from
     * @param simulationSettings where the solver, cadence and teleport thresholds come from
     * @param bindingSettings    where the sampler's period comes from
     * @param locomotion         the walk cycle for this rig, or one that answers null
     * @param clipSettings       where the clip thresholds and blend times come from, or {@code null} to
     *                           leave the model's own clips alone. A rig that names no clips is
     *                           unaffected either way
     * @param options            what this binding differs about, or {@link BindingOptions#defaults()}
     * @param onStopped          told once when this model has torn down, whether it ever spawned or not
     */
    public RiggedModelImpl(
            @NotNull Rig rig,
            @NotNull ModelAnchor anchor,
            @NotNull SimulationLoop loop,
            @NotNull SimulationSettingsSource simulationSettings,
            @NotNull BindingSettingsSource bindingSettings,
            @NotNull LocomotionStageSource locomotion,
            @Nullable ClipSettingsSource clipSettings,
            @NotNull BindingOptions options,
            @NotNull Consumer<RiggedModelImpl> onStopped
    ) {
        this(rig, anchor, loop, simulationSettings, bindingSettings, locomotion, clipSettings,
                PoseAnimationSource.NONE, options, onStopped);
    }

    /**
     * @param anchor             where this model is, and the only thing allowed to read it
     * @param loop               the single off-tick task every simulation is stepped from
     * @param simulationSettings where the solver, cadence and teleport thresholds come from
     * @param bindingSettings    where the sampler's period comes from
     * @param locomotion         the walk cycle for this rig, or one that answers null
     * @param clipSettings       where the clip thresholds and blend times come from, or {@code null} to
     *                           leave the model's own clips alone. A rig that names no clips is
     *                           unaffected either way
     * @param animations         where the loaded pose animations and the per-model concurrency ceiling
     *                           are read from. {@link PoseAnimationSource#NONE} is the complete "this
     *                           server has none" answer: every {@code playPoseAnimation} is then refused
     *                           by the library lookup, before the ceiling is ever consulted
     * @param options            what this binding differs about, or {@link BindingOptions#defaults()}
     * @param onStopped          told once when this model has torn down, whether it ever spawned or not
     */
    public RiggedModelImpl(
            @NotNull Rig rig,
            @NotNull ModelAnchor anchor,
            @NotNull SimulationLoop loop,
            @NotNull SimulationSettingsSource simulationSettings,
            @NotNull BindingSettingsSource bindingSettings,
            @NotNull LocomotionStageSource locomotion,
            @Nullable ClipSettingsSource clipSettings,
            @NotNull PoseAnimationSource animations,
            @NotNull BindingOptions options,
            @NotNull Consumer<RiggedModelImpl> onStopped
    ) {
        this.clipSettings = clipSettings;
        this.animationSource = Objects.requireNonNull(animations, "animations");
        this.animations = new AnimationHolder(this.animationSource::maxConcurrentAnimations);
        this.rig = Objects.requireNonNull(rig, "rig");
        this.anchor = Objects.requireNonNull(anchor, "anchor");
        this.loop = Objects.requireNonNull(loop, "loop");
        this.simulationSettings = Objects.requireNonNull(simulationSettings, "simulationSettings");
        this.bindingSettings = Objects.requireNonNull(bindingSettings, "bindingSettings");
        this.locomotion = Objects.requireNonNull(locomotion, "locomotion");
        this.options = Objects.requireNonNull(options, "options");
        this.onStopped = Objects.requireNonNull(onStopped, "onStopped");
        this.driverSampler =
                new DriverSampler(DriverBoundsOverride.sourceFor(this.simulationSettings, options));
    }

    @Override
    public @NotNull Rig getRig() {
        return this.rig;
    }

    @Override
    public @NotNull UUID getUniqueIdentifier() {
        return this.uniqueIdentifier;
    }

    @Override
    public @NotNull Optional<Entity> getEntity() {
        return this.anchor instanceof EntityAnchor entityAnchor
                ? Optional.of(entityAnchor.entity())
                : Optional.empty();
    }

    /**
     * {@inheritDoc}
     *
     * <p>Implements the root's {@code isSpawned()}, which is what {@code isAlive()} delegates to — the
     * two are one state under two names; see {@link pandastic.studio.models.api.model.Model#isAlive()}.
     */
    @Override
    public boolean isSpawned() {
        return this.alive;
    }

    private synchronized void control(@NotNull Runnable work) {
        if (!this.alive || this.rendering == null) {
            return;
        }
        if (this.anchor.isOwnedByCurrentThread()) {
            work.run();
            return;
        }
        this.anchor.submit(work);
    }

    private synchronized boolean controlResult(@NotNull java.util.function.BooleanSupplier work) {
        if (!this.alive || this.rendering == null) {
            return false;
        }
        if (this.anchor.isOwnedByCurrentThread()) {
            return work.getAsBoolean();
        }
        return this.anchor.submit(() -> work.getAsBoolean());
    }

    @Override
    public void setScale(float scale) {
        control(() -> {
            if (this.rendering != null) this.rendering.setScale(scale);
        });
    }

    @Override
    public void setRotation(float pitchDegrees, float yawDegrees) {
        control(() -> {
            if (this.rendering != null) this.rendering.setRotation(pitchDegrees, yawDegrees);
        });
    }

    /**
     * {@inheritDoc}
     *
     * <p>Validated here rather than only at the far end, so a caller that passes a {@code NaN} is told
     * about it on its own thread instead of having the failure surface inside a deferred control call it
     * is no longer watching.
     */
    @Override
    public void setBodyRoll(float rollDegrees) {
        if (!Float.isFinite(rollDegrees)) {
            throw new IllegalArgumentException("Body roll must be finite, got " + rollDegrees);
        }
        control(() -> {
            if (this.rendering != null) this.rendering.setBodyRoll(rollDegrees);
        });
    }

    @Override
    public void setTint(int rgb) {
        control(() -> {
            if (this.rendering != null) this.rendering.setTint(rgb);
        });
    }

    @Override
    public void clearTint() {
        control(() -> {
            if (this.rendering != null) this.rendering.clearTint();
        });
    }

    @Override
    public void setGlow(boolean glow) {
        control(() -> {
            if (this.rendering != null) this.rendering.setGlow(glow);
        });
    }

    @Override
    public void setGlowColor(int rgb) {
        control(() -> {
            if (this.rendering != null) this.rendering.setGlowColor(rgb);
        });
    }

    @Override
    public void setGlint(boolean glint) {
        control(() -> {
            if (this.rendering != null) this.rendering.setGlint(glint);
        });
    }

    @Override
    public void setBrightness(int blockLight, int skyLight) {
        control(() -> {
            if (this.rendering != null) this.rendering.setBrightness(blockLight, skyLight);
        });
    }

    @Override
    public void setViewRange(float blocks) {
        control(() -> {
            if (this.rendering != null) this.rendering.setViewRange(blocks);
        });
    }

    @Override
    public void setVisible(boolean visible) {
        control(() -> {
            if (this.rendering != null) this.rendering.setVisible(visible);
        });
    }

    @Override
    public void setBoneVisible(@NotNull String boneName, boolean visible) {
        control(() -> {
            if (this.rendering != null) this.rendering.setBoneVisible(boneName, visible);
        });
    }

    @Override
    public void setBoneTint(@NotNull String boneName, int rgb) {
        control(() -> {
            if (this.rendering != null) this.rendering.setBoneTint(boneName, rgb);
        });
    }

    @Override
    public void clearBoneTint(@NotNull String boneName) {
        control(() -> {
            if (this.rendering != null) this.rendering.clearBoneTint(boneName);
        });
    }

    @Override
    public void setBoneGlow(@NotNull String boneName, boolean glow) {
        control(() -> {
            if (this.rendering != null) this.rendering.setBoneGlow(boneName, glow);
        });
    }

    /**
     * {@inheritDoc}
     *
     * <p>Validated here rather than only at the far end, for the same reason
     * {@link #setBodyRoll(float)} is: a caller passing a {@code NaN} is told about it on its own thread
     * instead of having a bone quietly vanish three layers away.
     *
     * <p>Refused once this handle has stopped, because a hold published into a holder nothing reads
     * would be a method that accepts a value and discards it — and answering {@code true} to that is the
     * defect this whole seam exists to remove. Honoured before {@link #spawn()}, where it is not: the
     * holder outlives the simulation, so the angle is already in force on the first step.
     */
    @Override
    public boolean holdBoneRotation(
            @NotNull String boneName,
            float pitchDegrees,
            float yawDegrees,
            float rollDegrees
    ) {
        // Model's, not RiggedModel's: a static interface method is not inherited by a subinterface.
        Model.requireFiniteRotation(boneName, pitchDegrees, yawDegrees, rollDegrees);
        final int bone = holdable(boneName);
        if (bone < 0) {
            return false;
        }
        this.holds.hold(bone, pitchDegrees, yawDegrees, rollDegrees);
        return true;
    }

    /**
     * {@inheritDoc}
     *
     * <p>Not gated on whether this handle has stopped, unlike the hold. Letting go has to work from
     * anywhere at any time, and a hold that was in force on a model that has since stopped is still a
     * hold the caller is entitled to drop.
     */
    @Override
    public boolean releaseBoneRotation(@NotNull String boneName) {
        final int bone = this.rig.indexOf(boneName).orElse(-1);
        return bone >= 0 && this.holds.release(bone);
    }

    @Override
    public int releaseAllBoneRotations() {
        return this.holds.releaseAll();
    }

    @Override
    public boolean isBoneRotationHeld(@NotNull String boneName) {
        final int bone = this.rig.indexOf(boneName).orElse(-1);
        return bone >= 0 && this.holds.isHeld(bone);
    }

    /**
     * {@inheritDoc}
     *
     * <p>Refused once this handle has stopped, and honoured before {@link #spawn()}, exactly as the
     * per-model hold is and for the same two reasons: a value published into something nothing reads is
     * a method that accepts an angle and discards it, while the holder outlives the binding so an angle
     * set before a deferred spawn is in force on the first emission.
     */
    @Override
    public boolean holdBoneRotation(
            @NotNull Player viewer,
            @NotNull String boneName,
            float pitchDegrees,
            float yawDegrees,
            float rollDegrees
    ) {
        Model.requireFiniteRotation(boneName, pitchDegrees, yawDegrees, rollDegrees);
        final int bone = holdable(boneName);
        if (bone < 0) {
            return false;
        }
        // Published even when nothing changed, because "nothing changed" is answered by identity inside
        // the holder: an unchanged angle leaves the same instance in place, and pushing that same
        // instance down is what the render layer's own identity comparison then sees as no change.
        if (this.viewerHolds.hold(viewer.getUniqueId(), bone, pitchDegrees, yawDegrees, rollDegrees)) {
            publishViewerHolds();
        }
        return true;
    }

    /**
     * {@inheritDoc}
     *
     * <p>Not gated on whether this handle has stopped, like the per-model release: letting go has to
     * work from anywhere at any time.
     */
    @Override
    public boolean releaseBoneRotation(@NotNull Player viewer, @NotNull String boneName) {
        final int bone = this.rig.indexOf(boneName).orElse(-1);
        if (bone < 0 || !this.viewerHolds.release(viewer.getUniqueId(), bone)) {
            return false;
        }
        publishViewerHolds();
        return true;
    }

    @Override
    public int releaseAllBoneRotations(@NotNull Player viewer) {
        final int released = this.viewerHolds.forget(viewer.getUniqueId());
        if (released > 0) {
            publishViewerHolds();
        }
        return released;
    }

    @Override
    public boolean isBoneRotationHeld(@NotNull Player viewer, @NotNull String boneName) {
        final int bone = this.rig.indexOf(boneName).orElse(-1);
        return bone >= 0 && this.viewerHolds.isHeld(viewer.getUniqueId(), bone);
    }

    /**
     * Pushes the per-viewer holds down to the render binding.
     *
     * <p>Called after every change and once more right after a bind. Both are necessary and for
     * different reasons: the render layer keeps the value in a volatile of its own rather than reading
     * this holder, so a change made after binding has to be pushed; and a binding created <em>after</em>
     * holds were already set starts out knowing nothing, so the post-bind push is what makes a hold set
     * before a deferred {@code spawn()} take effect.
     *
     * <p>Deliberately not routed through {@link #control}: it is one volatile write of an immutable
     * value and touches no entity, no tracker and no world, so a hop onto the anchor's thread would buy
     * latency and a dropped call on a retired anchor in exchange for nothing. Reads {@code rendering}
     * under the monitor the control path uses, so it cannot see a half-assigned binding.
     */
    private synchronized void publishViewerHolds() {
        if (this.rendering != null) {
            this.rendering.viewerHolds(this.viewerHolds.current());
        }
    }

    /**
     * The pose index of {@code boneName}, or {@code -1} if this model cannot hold it.
     *
     * <p>Two ways to be unable to: the rig declares no such bone, or this handle has stopped. Neither
     * throws — a consumer holding the same bone on every model it owns should not have to ask each one
     * what it is; see {@link pandastic.studio.models.api.model.Model#holdBoneRotation}.
     */
    private int holdable(@NotNull String boneName) {
        if (isStopped()) {
            return -1;
        }
        return this.rig.indexOf(boneName).orElse(-1);
    }

    @Override
    public synchronized @NotNull java.util.Set<String> getAnimationNames() {
        return this.alive && this.rendering != null
                ? this.rendering.animationNames()
                : java.util.Collections.emptySet();
    }

    @Override
    public boolean playAnimation(@NotNull String animationName) {
        return controlResult(() ->
                this.rendering != null && this.rendering.playAnimation(animationName, true));
    }

    @Override
    public boolean playAnimationOnce(@NotNull String animationName) {
        return controlResult(() ->
                this.rendering != null && this.rendering.playAnimation(animationName, false));
    }

    @Override
    public boolean stopAnimation(@NotNull String animationName) {
        return controlResult(() ->
                this.rendering != null && this.rendering.stopAnimation(animationName));
    }

    @Override
    public boolean replaceAnimation(@NotNull String targetAnimation, @NotNull String newAnimation) {
        return controlResult(() ->
                this.rendering != null
                        && this.rendering.replaceAnimation(targetAnimation, newAnimation));
    }

    // ------------------------------------------------------------------ pose animations
    //
    // The other animation vocabulary, and the one this plugin owns. Everything above names a clip inside
    // somebody else's .bbmodel and is played by the renderer; everything below names an animations/*.yml
    // file and is written into the same Pose the gait, the holds and the physics write. Deliberately not
    // routed through control(..): a play is one compare-and-set of an immutable value, touching no entity,
    // no tracker and no world, so a hop onto the anchor's thread would buy latency and a dropped call on a
    // retired anchor in exchange for nothing. The per-viewer hold's own argument.

    /**
     * {@inheritDoc}
     *
     * <p>Answers {@link PoseAnimation#UNKNOWN_LENGTH_TICKS} for a name nothing is loaded under, and the
     * file's own duration for a name that is — <strong>whether or not this handle has spawned</strong>.
     * That is not an accident of where the field lives: a duration is a fact about a file the server read,
     * not about a renderer handle, so a caller validating a profile against a model it has only just bound
     * gets a real answer rather than an empty one. {@code BossRuntime.requireAnimationsExist} is the caller
     * that needs it.
     */
    @Override
    public int poseAnimationLengthTicks(@NotNull String name) {
        return this.animationSource.library().lengthTicks(name);
    }

    /**
     * {@inheritDoc}
     *
     * <p>A fact about a file, like the length, and answerable before {@link #spawn()} for the same reason.
     */
    @Override
    public boolean isPoseAnimationLooping(@NotNull String name) {
        return this.animationSource.library().isLooping(name);
    }

    @Override
    public boolean playPoseAnimation(@NotNull String name) {
        final PoseAnimation animation = playable(name);
        return animation != null && this.animations.play(animation);
    }

    @Override
    public boolean playPoseAnimation(@NotNull String name, int priority) {
        final PoseAnimation animation = playable(name);
        return animation != null && this.animations.play(animation, priority);
    }

    /**
     * The animation {@code name} denotes, or {@code null} if this model cannot play it.
     *
     * <p>Two ways to be unable to, and they are {@link #holdable(String)}'s two: nothing is loaded under
     * the name, or this handle has stopped. Refused once stopped because publishing into a holder nothing
     * will ever read is a method that accepts an instruction and discards it — and answering {@code true}
     * to that is the defect the whole seam exists to remove. Honoured <em>before</em> {@link #spawn()},
     * where it is not: the holder outlives the simulation, so the animation is already playing on the
     * first step.
     */
    private @Nullable PoseAnimation playable(@NotNull String name) {
        if (isStopped()) {
            return null;
        }
        return this.animationSource.library().get(name).orElse(null);
    }

    @Override
    public boolean stopPoseAnimation(@NotNull String name) {
        return this.animations.stop(name);
    }

    @Override
    public int stopAllPoseAnimations() {
        return this.animations.stopAll();
    }

    @Override
    public boolean isPoseAnimationPlaying(@NotNull String name) {
        return this.animations.isPlaying(name);
    }

    @Override
    public @NotNull java.util.Set<String> playingPoseAnimations() {
        return this.animations.playing();
    }

    @Override
    public boolean hide(@NotNull Player player) {
        return controlResult(() ->
                this.rendering != null && this.rendering.hide(player));
    }

    @Override
    public boolean show(@NotNull Player player) {
        return controlResult(() ->
                this.rendering != null && this.rendering.show(player));
    }

    /**
     * {@inheritDoc}
     *
     * <p>See the class documentation for the order and for why each step is where it is.
     *
     * @throws IllegalStateException if called off the anchor's owning thread, if this handle has already
     *                               stopped, or if the rig cannot be bound to the live model
     */
    @Override
    public synchronized boolean spawn() {
        if (this.stopped) {
            throw new IllegalStateException(
                    "Rig '" + this.rig.getName() + "' on " + this.anchor.describe()
                            + " has already been despawned. A handle is single use — bind again rather"
                            + " than reviving one, because its cached bone transformers belong to a"
                            + " tracker that no longer exists.");
        }
        if (this.alive) {
            return false;
        }
        if (!this.anchor.isOwnedByCurrentThread()) {
            // Guarded here because the platform will not guard it. Creating a tracker reads the
            // anchor's position, and reading a position from a thread that does not own the anchor is
            // undefined rather than merely racy — it fails silently, with a torn coordinate.
            throw new IllegalStateException(
                    "Rig '" + this.rig.getName() + "' cannot be spawned on " + this.anchor.describe()
                            + " from this thread: spawning reads the anchor's position, which is only"
                            + " defined on the thread that owns it. Schedule the spawn on that thread.");
        }
        if (!this.anchor.isAlive()) {
            // A race the caller cannot avoid: the anchor can go between binding and spawning. Not an
            // exception, because there is nothing the caller did wrong and nothing it could have done.
            return false;
        }

        // Seeds the culler's position from the owning thread, which is where we already are. Without it
        // a model is outside the view layer's reach until its first sample, so for one sampling interval
        // it is held by nobody — and a model held by nobody is a model whose simulation is suspended. The
        // symptom would be every model visibly catching up a tenth of a second after it spawned.
        if (this.anchor.readInto(this.sample)) {
            publishCullPosition();
        }

        final long periodTicks = this.bindingSettings.current().samplePeriodTicks();
        final RenderBinding opened = this.anchor.render(this.rig);

        SimulationLoop.Registration registered = null;
        boolean committed = false;
        try {
            // A delta measured across a bind describes nothing physical, so the first sample of the new
            // binding has to be a first sample rather than a difference against the old one.
            this.driver.reset();
            this.driverSampler.reset();
            this.attackSeeded = false;

            // Built before the simulation, because whether it exists decides whether the simulation
            // gets a synthesised gait at all. Built here and not in the constructor because it needs the
            // live binding to play through, and because a handle that never spawned must never have
            // touched a renderer. Answers null for a rig that names no clips — krampus, and every rig
            // written before the section existed — which is what leaves those models on exactly the
            // path they were on.
            final ClipStage clipStage = this.clipSettings == null
                    ? null
                    : ClipStage.of(this.rig, this.clipSettings, new BindingClipPlayer(opened));

            // A model drives its own clips OR a synthesised gait, never both. The clips are
            // hand-authored by whoever built the model and the walk cycle's cosmetic constants were
            // chosen rather than measured, so where there is a choice the clip wins — and running the
            // two together would be two walk cycles at once on the same bones, in different phases.
            // Physics is unaffected: it adds secondary motion on top of either.
            //
            // The animation holder and this model itself go in beside the hold holder. The holder is this
            // model's own, so an animation played before this spawn is already live on the first step; and
            // `this` is the stepped channels' sink because RiggedModelImpl's own setBoneGlow and
            // setBoneVisible are exactly BoneStateSink's two operations and already perform the hop onto
            // the owner's thread through control(..), which is the dispatch that interface requires of an
            // implementation and declines to perform itself.
            final ModelSimulation built = new ModelSimulation(
                    this.rig, this.simulationSettings, opened.sink(), this.driver,
                    clipStage != null ? null : this.locomotion.stageFor(this.rig),
                    this.holds, this.animations, this);

            // Visible to the sampler from here on, which is why both are set before anything is
            // scheduled.
            this.simulation = built;
            this.clips = clipStage;
            registered = this.loop.register(built);

            final AnchorTask scheduled =
                    this.anchor.schedule(this::sampleOnce, this::onAnchorRetired, periodTicks);
            if (scheduled == null) {
                // The anchor retired between the check above and this call. Neither callback will ever
                // run, so nothing would ever tear this down; the unwind below is the only exit.
                return false;
            }

            this.rendering = opened;
            // After the field, so the push below finds it. A per-viewer hold set between binding and
            // this spawn is otherwise lost: unlike the per-model holder, which the simulation reads by
            // reference, the render layer keeps its own copy.
            opened.viewerHolds(this.viewerHolds.current());
            this.registration = registered;
            this.samplerTask = scheduled;
            this.scheduledPeriodTicks = periodTicks;
            this.samplePeriodSeconds = periodTicks / TICKS_PER_SECOND;
            this.alive = true;
            committed = true;
            return true;
        } finally {
            // One unwind for both ways out: a step that threw, and an anchor that retired mid-spawn.
            // The flag rather than a catch, so no failure path can be added later without passing
            // through here.
            if (!committed) {
                unwind(registered, opened);
            }
        }
    }

    /**
     * Undoes a failed {@link #spawn()} in the reverse of the order that built it.
     *
     * <p>A tracker left open by a spawn that threw is a model standing in the world that nothing holds a
     * reference to, so nothing will ever close it. That is the one outcome worth writing an unwind for.
     */
    private void unwind(
            @Nullable SimulationLoop.Registration registered,
            @NotNull RenderBinding opened
    ) {
        if (registered != null) {
            registered.unregister();
        }
        this.simulation = null;
        this.clips = null;
        opened.detach();
        // On the owning thread by construction: spawn() refused to run anywhere else.
        opened.close();
    }

    @Override
    public void despawn() {
        stop(false);
    }

    /**
     * The platform telling us the anchor is gone — the authoritative notification, and the only one for
     * an entity that was removed rather than merely killed.
     */
    private void onAnchorRetired() {
        stop(true);
    }

    /**
     * The one teardown, reached from every direction and run once.
     *
     * @param anchorRetired whether this is the platform's retired callback, which may not release the
     *                      tracker; see "Stopping exactly once" in the class documentation
     */
    private synchronized void stop(boolean anchorRetired) {
        if (this.stopped) {
            return;
        }
        this.stopped = true;
        this.alive = false;

        // 1. The stepper. Done first because it is the only thing that reaches the sink.
        final SimulationLoop.Registration registered = this.registration;
        this.registration = null;
        if (registered != null) {
            registered.unregister();
        }

        // 2. The publisher. Its body only writes this model's own driver and gait state, so a body
        //    already in flight is harmless; cancelling here simply stops any further ones.
        final AnchorTask scheduled = this.samplerTask;
        this.samplerTask = null;
        if (scheduled != null) {
            scheduled.cancel();
        }

        // The sampler's own gate, and the reason an in-flight body does nothing. Not the sampler's
        // remembered position, though: that is region-confined state and this method is not, so it is
        // reset by the next spawn — on the owning thread — instead of from here.
        this.simulation = null;
        // Dropped rather than stopped. Stopping a clip is region work that reaches the tracker, and
        // this method runs from three directions including the platform's retired callback; the
        // detach-then-release below is what takes the model off the client, which ends the clip with it.
        this.clips = null;
        this.driver.reset();
        // Published as stopped rather than left standing. Nothing will ever drain these instructions —
        // the stepper came off the loop above — but AnimationRequests answers from the projection, so a
        // despawned model reports an empty playingPoseAnimations() and denies isPoseAnimationPlaying,
        // which is the only answer consistent with isSpawned() being false. The alternative is a handle
        // that is gone still claiming to be mid-swing.
        this.animations.stopAll();

        // 3. and 4. Stop writing, then release.
        final RenderBinding opened = this.rendering;
        this.rendering = null;
        if (opened != null) {
            opened.detach();
            release(opened, anchorRetired);
        }

        // Bookkeeping rather than packets: the tracker's own release despawned every display. Clearing
        // it keeps the view layer from believing a viewer still holds a model that is gone, which for a
        // handle the binder has not dropped yet would be one pass of decisions about nothing.
        this.viewport.clear();

        this.onStopped.accept(this);
    }

    /**
     * Releases {@code opened} on a thread allowed to mutate the world, or leaves it to the renderer.
     *
     * <p>Three cases, and the awkward one is real. On the owning thread — which is where the sampler's
     * own teardown and a well-behaved caller both run — the close happens inline. Off it, the close is
     * handed to the anchor's scheduler. From a retired callback it cannot be done at all: the platform
     * documents that callback as critical code which may not remove entities, closing a tracker removes
     * whatever hitbox entities the renderer created for it, and there is no thread left to defer to
     * because the scheduler that would have run the deferred work is the one that just retired.
     *
     * <p>In both of the cases where we decline, the renderer has already closed or is about to close its
     * own registry from its entity-removal hook, and its close is latched — so declining costs nothing
     * and doing it anyway would mean removing entities from the wrong thread.
     */
    private void release(@NotNull RenderBinding opened, boolean anchorRetired) {
        if (anchorRetired) {
            return;
        }
        if (this.anchor.isOwnedByCurrentThread()) {
            opened.close();
            return;
        }
        this.anchor.submit(opened::close);
    }

    /**
     * One sample: read the anchor, publish the movement, hand over the stance.
     *
     * <p>Runs on the owning region thread, once per configured period, and allocates nothing but the one
     * immutable driver it publishes — the buffer and the differencer are both fields, reused.
     *
     * <p>Order inside it is not arbitrary. The anchor is read <strong>once</strong>, into one buffer,
     * and both the movement and the stance come out of that one reading. Reading twice would let the
     * tick move the entity between the two and have the gait's stance disagree with its speed, which is
     * the same hazard the simulation's one-driver-sample-per-step rule covers, one layer earlier.
     */
    private void sampleOnce() {
        final ModelSimulation running = this.simulation;
        if (running == null) {
            return;
        }
        if (!this.anchor.readInto(this.sample)) {
            // The other side of the exactly-once guarantee: an entity that is dead but whose scheduler
            // has not retired yet is noticed here rather than never. Safe to tear down from inside the
            // body — this is an ordinary repeating task, not the platform's critical retired callback.
            stop(false);
            return;
        }

        // From the same single reading, before anything else consumes it. This is the only place the
        // view layer's position comes from, and publishing it here rather than letting the culler ask is
        // the entire reason a culling pass may run off the tick.
        publishCullPosition();

        final PhysicsDriver sampled = this.driverSampler.sample(
                this.sample.x(), this.sample.y(), this.sample.z(), this.sample.yawDegrees());
        // One driver per sample, named so that everything downstream of here reads the same one. The
        // clip selection below is the second reader, and reading the holder back instead would let it
        // disagree with the simulation about how fast the owner is within a single tick.
        final PhysicsDriver published =
                sampled == PhysicsDriver.STILL && this.sample.hasMovementFallback()
                        ? new PhysicsDriver(
                                this.sample.fallbackForward(), this.sample.fallbackSide(), 0F, 0F)
                        : sampled;
        this.driver.publish(published);
        this.driver.publishHeadOrientation(
                (float) Math.toRadians(DriverSampler.wrapDegrees(
                        this.sample.yawDegrees() - this.sample.headYawDegrees())),
                (float) Math.toRadians(this.sample.pitchDegrees()));

        final boolean attackChanged;
        if (!this.attackSeeded) {
            this.attackSequence = this.sample.attackSequence();
            this.attackSeeded = true;
            attackChanged = false;
        } else if (this.sample.attackSequence() != this.attackSequence) {
            this.attackSequence = this.sample.attackSequence();
            attackChanged = true;
        } else {
            attackChanged = false;
        }

        // The model's own clips, from the same sample. Horizontal speed only: a falling model is not
        // running, and the vertical component would put it into its run clip on every drop.
        final ClipStage clipStage = this.clips;
        if (clipStage != null) {
            clipStage.advance(
                    (float) Math.hypot(published.forwardSpeed(), published.sideSpeed()),
                    this.samplePeriodSeconds);
        }

        final LocomotionStage gait = running.locomotion();
        if (gait != null) {
            if (attackChanged) {
                gait.state().triggerAttack();
            }
            // Booleans across the same boundary the driver already crosses, and for the same reason:
            // these are things only a region thread can know and the simulation must not go looking
            // for. The gait eases toward them rather than snapping, which is why they are state and not
            // arguments.
            final GaitState state = gait.state();
            state.setSneaking(this.sample.sneaking());
            state.setAirborne(this.sample.airborne());
        }
    }

    /**
     * Re-dispatches the sampler if configuration moved its period.
     *
     * <p>Explicit rather than detected per sample, for the same reason
     * {@link SimulationLoop#reload()} is: a repeating task's rate belongs to the platform, so the only
     * way to change it is to cancel and dispatch again, which a task cannot do to itself from inside its
     * own body. Reading the period per sample would also put an allocation on the sampling path, since a
     * live settings source builds its value per call.
     *
     * <p>Cancels before dispatching, never the other way round: two live samplers would both difference
     * against the same remembered position and publish half-intervals.
     *
     * @return whether the sampler was re-dispatched
     */
    public synchronized boolean reload() {
        if (!this.alive) {
            return false;
        }
        final long periodTicks = this.bindingSettings.current().samplePeriodTicks();
        if (periodTicks == this.scheduledPeriodTicks) {
            return false;
        }

        final AnchorTask previous = this.samplerTask;
        this.samplerTask = null;
        if (previous != null) {
            previous.cancel();
        }

        final AnchorTask scheduled =
                this.anchor.schedule(this::sampleOnce, this::onAnchorRetired, periodTicks);
        if (scheduled == null) {
            // The anchor retired while we were re-dispatching, and we have just cancelled the only task
            // that would have told us. Nothing else will, so stop here.
            stop(false);
            return false;
        }
        this.samplerTask = scheduled;
        this.scheduledPeriodTicks = periodTicks;
        this.samplePeriodSeconds = periodTicks / TICKS_PER_SECOND;
        return true;
    }

    /** Where this model is. */
    public @NotNull ModelAnchor anchor() {
        return this.anchor;
    }

    /**
     * What this binding stated about itself, which is fixed for its life.
     *
     * <p>What it stated, not what it resolved to: an absent override is still absent here, because the
     * value it defaults to belongs to the live configuration and changes under it.
     */
    public @NotNull BindingOptions options() {
        return this.options;
    }

    /** This model's physics, or {@code null} if it is not spawned. */
    public @Nullable ModelSimulation simulation() {
        return this.simulation;
    }

    /**
     * Where the region thread publishes the anchor's movement.
     *
     * <p>The same holder {@link #simulation()} reads, by construction: the simulation is built around
     * this one rather than allocating its own, which is what makes the sampler and the solver two ends
     * of one seam instead of two unrelated objects that happen to agree.
     */
    public @NotNull DriverHolder driver() {
        return this.driver;
    }

    /**
     * Where a consumer's held bone rotations are published.
     *
     * <p>The same holder {@link #simulation()} reads, by construction — and the one that outlives it, so
     * this is also where a hold set before the model spawned is waiting.
     */
    public @NotNull BoneHoldHolder holds() {
        return this.holds;
    }

    /** Whether this handle has torn down and can no longer spawn. */
    public synchronized boolean isStopped() {
        return this.stopped;
    }

    // ------------------------------------------------------------------ culling

    @Override
    public @NotNull UUID modelId() {
        return this.uniqueIdentifier;
    }

    @Override
    public @NotNull UUID worldId() {
        return this.cullWorldId;
    }

    @Override
    public double cullX() {
        return this.cullX;
    }

    /**
     * {@inheritDoc}
     *
     * <p>The anchor's own y, which for an entity is its feet rather than the model's visual centre. The
     * bind pose that would know better lives behind the renderer seam and the entity's height is not
     * something this layer may read off the tick, so a tall model is kept on screen by
     * {@link #cullRadius()}'s configured default instead of by a height nobody measured — exactly as a
     * decoration is.
     */
    @Override
    public double cullY() {
        return this.cullY;
    }

    @Override
    public double cullZ() {
        return this.cullZ;
    }

    @Override
    public @NotNull ModelViewport viewport() {
        return this.viewport;
    }

    /**
     * {@inheritDoc}
     *
     * <h2>Deliberately no packets, and this is the one asymmetry with a decoration</h2>
     * A decoration's bones hang off a standalone tracker that only this plugin's viewer list populates,
     * so taking it away from a viewer is ours to do and is a real saving in bandwidth. An entity-backed
     * model's bones hang off the entity, and the server already decides who is told about that entity:
     * a player beyond its tracking range is not sent its bone updates by the renderer either, because
     * they are not tracking the thing the bones belong to.
     *
     * <p>So what this culler adds for a bound model is not the packets, it is
     * {@link #setSimulated(boolean)} — and spawning and despawning bone displays per viewer on top of the
     * renderer's own entity-tracker viewer management would be two authorities fighting over the same
     * set, which is the flapping the hysteresis exists to prevent rather than a saving.
     *
     * <p>The consequence is stated rather than hidden: a player who still has a suspended model's bones
     * sees them stop moving. That is only ever a player the decision has already placed outside the view
     * bowtie, which the view layer's own argument says no camera mode can see — see
     * {@link pandastic.studio.models.internal.view.ViewSettings}. If that argument ever stops being good
     * enough, the fix is a per-viewer hide on the render seam, not a change here.
     */
    @Override
    public @NotNull ModelViewportSink viewportSink() {
        return ModelViewportSink.NONE;
    }

    /**
     * {@inheritDoc}
     *
     * <p>Alive, and with a position some region thread has actually published. A model between bind and
     * its first read has no position to judge, and treating the unpublished one as the origin would put
     * every freshly bound model at {@code 0, 0, 0} in a world nobody is in.
     */
    @Override
    public boolean isCullable() {
        return this.alive && !UNKNOWN_WORLD.equals(this.cullWorldId);
    }

    /**
     * {@inheritDoc}
     *
     * <p>One volatile write through the loop membership. What it skips, per step, is the whole of
     * {@code ModelSimulation.step}: the pose reset, the gait or clip-driven base pose, the spring
     * integration over every bone at the configured substep rate, the at-rest test and the emission.
     *
     * <p>What it does <strong>not</strong> skip is this model's own sampler, and that is not an
     * oversight. The sampler is what publishes the position the culling decision is made from, so
     * stopping it would freeze the decision at whatever it last was; it is also the second of the two
     * ways a binding learns its anchor is gone. A bound model therefore keeps paying one anchor read per
     * configured period while nobody can see it, and loses everything downstream of that read.
     */
    @Override
    public boolean setSimulated(boolean simulated) {
        final SimulationLoop.Registration registered;
        synchronized (this) {
            registered = this.registration;
        }
        return registered != null && registered.setStepping(simulated);
    }

    @Override
    public boolean isSimulated() {
        final SimulationLoop.Registration registered;
        synchronized (this) {
            registered = this.registration;
        }
        return registered != null && registered.isStepping();
    }

    /**
     * Publishes {@link #sample}'s position as what the culler may read.
     *
     * <p><strong>Only ever called from the owning region thread</strong>, immediately after a successful
     * {@link ModelAnchor#readInto}, which is the one place the position is defined. The world is read
     * through the anchor's entity on that same thread and written <em>last</em>, so a reader that has
     * seen a world has seen at least one complete position for it.
     *
     * <p>A model on a non-entity anchor publishes no world and is consequently never culled. That is the
     * correct answer rather than a hole: nothing in production builds one yet, and a position with no
     * world cannot be compared against a viewer's at all.
     */
    private void publishCullPosition() {
        this.cullX = this.sample.x();
        this.cullY = this.sample.y();
        this.cullZ = this.sample.z();
        this.cullWorldId = this.anchor instanceof EntityAnchor entityAnchor
                ? entityAnchor.entity().getWorld().getUID()
                : UNKNOWN_WORLD;
    }

    /** The period the live sampler was dispatched at, or the last one if it is not running. */
    public synchronized long scheduledPeriodTicks() {
        return this.scheduledPeriodTicks;
    }

    @Override
    public @NotNull String toString() {
        return "RiggedModel[" + this.rig.getName() + " on " + this.anchor.describe()
                + ", alive=" + this.alive + "]";
    }
}
