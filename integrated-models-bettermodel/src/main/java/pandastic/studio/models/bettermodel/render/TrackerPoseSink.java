package pandastic.studio.models.bettermodel.render;

import kr.toxicity.model.api.bone.RenderedBone;
import kr.toxicity.model.api.data.renderer.ModelRenderer;
import kr.toxicity.model.api.data.renderer.RenderPipeline;
import kr.toxicity.model.api.entity.BaseEntity;
import kr.toxicity.model.api.nms.AnimationBundler;
import kr.toxicity.model.api.nms.DisplayTransformer;
import kr.toxicity.model.api.nms.ModelDisplay;
import kr.toxicity.model.api.nms.PlayerChannelHandler;
import kr.toxicity.model.api.tracker.EntityTracker;
import kr.toxicity.model.api.tracker.Tracker;
import kr.toxicity.model.api.util.function.BonePredicate;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import pandastic.studio.models.api.pose.Pose;
import pandastic.studio.models.api.render.EmissionCadence;
import pandastic.studio.models.api.render.PoseSink;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.bettermodel.model.BetterModelSkeletons;
import pandastic.studio.models.internal.render.AnimatedRotationSource;
import pandastic.studio.models.internal.render.AnimatedRotations;
import pandastic.studio.models.api.rig.AnimationOwnership;
import pandastic.studio.models.internal.render.BodyRoll;
import pandastic.studio.models.internal.render.BoneDirtyTracker;
import pandastic.studio.models.internal.render.ModelSkeleton;
import pandastic.studio.models.internal.render.PendingEmissionSink;
import pandastic.studio.models.internal.render.RenderSettings;
import pandastic.studio.models.internal.render.RenderSettingsSource;
import pandastic.studio.models.internal.render.RigBindPose;
import pandastic.studio.models.internal.sim.BoneHolds;
import pandastic.studio.models.internal.sim.ViewerBoneHolds;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Writes a {@link Pose} onto a live BetterModel tracker: the renderer half of the {@link PoseSink} seam.
 *
 * <h2>Where the packets come from</h2>
 * A bone's display transform is written through a {@code DisplayTransformer}, the same call BetterModel
 * makes at the end of its own pipeline. It takes an <strong>absolute</strong> transform and composes
 * with nothing, which is exactly why {@link RigBindPose} has to do the hierarchy walk before we get
 * here.
 *
 * <p>The transforms go into the bundler of a {@code Tracker#frame} handler, which the renderer runs
 * every 25 ms on its own worker pool and flushes at the end of the same callback. That is the only place
 * a valid bundler exists, and a pose can arrive from anywhere, so {@link #accept} stages the computed
 * transforms and the frame handler drains them. Two consequences worth knowing:
 *
 * <ul>
 *   <li>Emission timing is quantised to the renderer's 25 ms frame, so a 20 Hz cadence lands with up to
 *       half a client tick of jitter. {@code EmissionCadence#withJitterTolerance()} exists for exactly
 *       this and is worth turning on here.</li>
 *   <li>Several poses arriving between two frames collapse into one emission. That is correct rather
 *       than lossy: a display consumes its pending-update flags once per client tick, so the discarded
 *       intermediate poses were never going to be rendered.</li>
 * </ul>
 *
 * <h2>Four things that look like the right API and are not</h2>
 * <ol>
 *   <li><strong>{@code RenderedBone#addPositionModifier} and {@code add*RotModifier} are not usable
 *       here, and this is not an oversight.</strong> They are additive and unremovable — each call grows
 *       a {@code Function#andThen} chain with no clear or set — they are only invoked while an animation
 *       is actively advancing keyframes, and they are sampled at the keyframe rate, roughly 6.7 Hz with
 *       the default {@code lerp-frame-time}, rather than at the tick rate. A pose written through them
 *       would be stuttery, would double every time the model was re-posed and would stop entirely when
 *       the model stopped animating. Do not "fix" this class into using them.</li>
 *   <li><strong>Bone lookup goes through a predicate on purpose.</strong> {@code Tracker#bone(BoneName)}
 *       matches the <em>raw</em> identifier, case-sensitively, so it breaks the moment a rigger adds a
 *       behavioural tag prefix in Blockbench. {@code BonePredicate#name} compares the tag-stripped bare
 *       name with {@code equalsIgnoreCase}, which is precisely the matching contract {@link Rig}
 *       documents. Passing the predicate explicitly also removes the overload-resolution trap: a
 *       {@code BonePredicate.Builder} is itself a {@code Predicate<RenderedBone>}, so a bare string and
 *       a built predicate reach different overloads with different semantics.</li>
 *   <li><strong>{@code createTransformer()} is called once per bone, at bind time.</strong> Each call
 *       allocates fresh dirty-tracking state, so calling it per frame both leaks and defeats the
 *       deduplication the transformer exists to provide.</li>
 *   <li><strong>Hitboxes do not follow a pose written this way.</strong> BetterModel derives hitbox
 *       position from the interpolated {@code BoneMovement} pair that only its own animation pass
 *       writes, and that state is not reachable from the api jar. A posed bone moves visually and its
 *       hitbox stays where the animation left it. This is a known limitation of the binding, not
 *       something to work around from out here — secondary motion on decorative bones is the use case,
 *       and decorative bones do not carry hitboxes.</li>
 * </ol>
 *
 * <h2>It shares the display with the renderer's animation pass</h2>
 * Our transformer is a second writer to the same display, with its own dirty-tracking state that knows
 * nothing about what BetterModel's own transformer last sent. For a bone the renderer is not animating
 * — the only kind a physics rig should name — we are the sole writer and this is exact.
 *
 * <p>For a bone one of the model's own clips <em>does</em> drive, the two writers used to disagree
 * outright: the renderer sent {@code bind ∘ animation} every frame a keyframe advanced and this class
 * sent {@code bind ∘ pose}, composed against {@link RigBindPose}'s <strong>static</strong> rest pose, so
 * the display alternated between the two in the rhythm of the emission rate. That is the whole reason
 * movement looked clean on {@code krampus} — the one model in this repository that ships no animations at
 * all — and dirty on every model that ships five to eight clips keyframing essentially every bone with
 * geometry.
 *
 * <p>What happens now is {@linkplain AnimationOwnership configuration}, read with the rest of the
 * snapshot once per emission:
 *
 * <ul>
 *   <li>{@link AnimationOwnership#RENDERER} — the default. An {@code animation-owned} bone is passed to
 *       the dirty tracker, so its children still resolve correctly, and then <em>not staged</em>. One
 *       writer per bone, no race, and the authored clip plays exactly as the rigger made it.</li>
 *   <li>{@link AnimationOwnership#COMPOSE} — {@link TrackerAnimatedRotations} reads the clip's live local
 *       rotation and {@link RigBindPose#compose(Pose, AnimatedRotations)} folds it in underneath the
 *       pose, so our packet carries {@code bind ∘ animation ∘ pose}. The two writers now agree about
 *       the animation and differ only by our own secondary motion, which is what this plugin is for.</li>
 *   <li>{@link AnimationOwnership#OVERRIDE} — the old behaviour, by name, for a rig tuned against it.</li>
 * </ul>
 *
 * <p>Two consequences of {@code COMPOSE} worth knowing before choosing it. The composed animation is the
 * value sampled when {@link #accept} ran, so it is up to one renderer frame stale by the time the drain
 * sends it — bounded at 25 ms and invisible next to the interpolation window, but not zero. And a
 * simulation that reaches rest stops calling {@code accept} at all, which is <em>correct</em> here rather
 * than a freeze: with our pose settled to zero our packet and the renderer's are the same transform, so
 * going silent simply leaves the bone to the writer that is still sending it every frame.
 *
 * <h2>It also carries the whole-model roll, because nothing else can</h2>
 * The renderer's own whole-model rotation is {@code record ModelRotation(float x, float y)} — a pitch and
 * a yaw, applied to each bone display's own orientation outside its transformation. A bank angle has no
 * field to travel in there. The transforms this class sends are quaternions, so the roll is folded into
 * them: {@link BodyRoll} pre-multiplies every staged bone's rotation and rotates its position about the
 * model origin, which is a rigid rotation of the assembled model and therefore moves no bone off its
 * pivot. The pitch and the yaw keep going through {@code tracker.rotation(...)} and the two compose into
 * {@code R_yaw · R_pitch · R_roll}, the order an aircraft attitude is defined in.
 *
 * <p>It is a <em>third</em> term on the same bones the renderer's clips and this plugin's pose already
 * write, and it conflicts with neither: it enters as a left factor on the finished absolute transform, so
 * the pose, the physics and a composed clip are all rolled together rather than any of them being
 * replaced. A {@linkplain BodyRoll#isLevel() level} roll is skipped outright, so a model nobody banks is
 * transformed exactly as it was before the roll existed.
 *
 * <p>One consequence is worth stating because it is visible and it has no fix at this layer: the roll
 * reaches exactly the bones <strong>this sink writes</strong>. A bone the rig does not declare, and a bone
 * declared {@code animation-owned} under {@link AnimationOwnership#RENDERER}, is written by the renderer,
 * which has no roll to write — so it stays level while the rest of the model banks. A rig meant to be
 * banked should declare every bone it wants carried, and a banked model whose clips keyframe structural
 * bones wants {@link AnimationOwnership#COMPOSE} rather than the default.
 *
 * <p>A second consequence, narrower and with its fix outside this class: a roll reaches the client on an
 * <strong>emission step</strong>, because {@link #accept} is the only thing that stages anything and the
 * simulation decides when to call it. A simulation that has gone fully to rest stops calling it, so a rig
 * that declares no physics bone <em>and</em> runs no gait is permanently at rest and its roll stops
 * updating after the settling emission. A vehicle that is banking is turning or sliding, so any rig with
 * either layer on it is awake exactly when the bank is moving; the gap is a rig with neither. Closing it
 * means teaching the simulation's rest gate that the sink has a pending attitude, which is the right place
 * for it — the drain cannot do it, because the drain runs on the renderer's 25 ms frame and re-sending a
 * rig from there would emit above the 20 Hz the client can consume.
 *
 * <h2>It can also send one bone to one viewer, and that costs a bone its place in the global bundle</h2>
 * A per-viewer bone hold — a shopkeeper's head turned toward each player individually — needs forty
 * answers for one bone of one model, which the {@link Pose} cannot carry. So those angles arrive
 * separately, as a {@link ViewerBoneHolds} published through {@link #viewerHolds(ViewerBoneHolds)}, and
 * are composed on top of the finished pose once per holding viewer.
 *
 * <p>The decision that shapes everything else here is that a bone any viewer holds <strong>leaves the
 * renderer's server-wide bundle entirely</strong>, for every viewer, along with everything parented under
 * it. That is forced rather than chosen, and the evidence is in {@code Tracker#tick}: every registered
 * frame handler runs first and {@code BundlerSet#send} runs <em>after</em> all of them, so a per-viewer
 * packet this class sends from its own handler is always followed, in the same frame, by the server-wide
 * packet carrying the server-wide transform for the same display field. It would be overwritten every
 * frame, in the rhythm of the frame rate — the identical defect {@link AnimationOwnership} exists to
 * resolve between this plugin and the renderer's animation pass, and the identical answer: one writer per
 * bone, per viewer.
 *
 * <p>Which has three consequences worth knowing before a consumer reaches for it.
 *
 * <ul>
 *   <li>While a hold is in force, the owned subtree is delivered <em>per viewer</em>, including to
 *       viewers holding nothing — who receive exactly the transform they would have received, through
 *       their own packet. That is why the per-viewer emission has a {@linkplain
 *       RenderSettings#viewerCadence() rate of its own}: it is the only thing here whose cost scales
 *       with the number of people looking.</li>
 *   <li>Each viewer gets their own {@code DisplayTransformer} per bone and their own
 *       {@link BoneDirtyTracker}, so a subtree that is not moving <em>for that viewer</em> costs that
 *       viewer nothing after the first pass. This is BetterModel's own pattern for per-player animation,
 *       where {@code RenderedBone.BoneStateHandler} likewise creates one transformer per player over the
 *       same display.</li>
 *   <li>Its own per-player animation machinery is deliberately <strong>not</strong> used, and that is
 *       not a preference. Registering a per-player bone state makes {@code BundlerSet#globalSend} skip
 *       that player's view bundler outright — {@code if (!perPlayerViewBundler.containsKey(p.uuid()))} —
 *       so this plugin's entire pose would stop reaching the one player it was trying to say something
 *       extra to.</li>
 * </ul>
 *
 * <p>No physics is suspended for a per-viewer hold: the solver state is one per model, so suspending a
 * bone because one of forty viewers holds it would stop that bone for the other thirty-nine. It is
 * enforced by the absence of the parameter — {@link BoneHolds#addTo(Pose)} takes no state — rather than
 * by a flag. See its javadoc for the full argument.
 *
 * <h2>Threading</h2>
 * {@link #accept} may run on any thread and the frame handler runs on a renderer worker, so the staging
 * buffer is guarded by a lock. It is held for the length of one drain, which touches only moving bones;
 * the only contender is this model's own simulation. Nothing here reads an entity, a world or a block,
 * so none of it is region-bound.
 *
 * <p>{@code accept} itself has a <strong>single owner</strong>, inherited from the pose it reads: a
 * {@link Pose} belongs to one simulation and is not thread-safe, so two threads posing the same model
 * would already be a defect upstream. The lock exists to separate the simulation from the renderer's
 * worker, not to serialise concurrent callers.
 *
 * <h2>Settings are read once per emission, never per value</h2>
 * {@link #accept} takes exactly one {@link RenderSettings} snapshot from its
 * {@link RenderSettingsSource} and uses it for the whole pass. Reading the source again inside the
 * per-bone loop would let a reload land between two bones of one chain and judge a parent and its child
 * against different thresholds, which can admit the parent and reject the child — the one outcome the
 * ancestor propagation exists to make impossible. A changed epsilon rebuilds the dirty tracker before
 * the pass rather than during it; see {@link #retune}.
 */
public final class TrackerPoseSink implements PoseSink, PendingEmissionSink {

    /**
     * Components of a quaternion.
     *
     * <p><strong>A structural fact about the maths, not a tunable.</strong> A rotation in three
     * dimensions is four numbers — {@code (x, y, z, w)} — and the staging buffer is strided by it so a
     * bone's rotation occupies one contiguous run. Changing it would not configure anything; it would
     * mean this class was no longer handling quaternions.
     */
    private static final int QUATERNION_COMPONENTS = 4;

    /**
     * Components of a 3-vector.
     *
     * <p><strong>Structural, for the same reason as {@link #QUATERNION_COMPONENTS}.</strong> Positions
     * and scales are {@code (x, y, z)} because the world is three-dimensional, and the stride exists to
     * index that layout rather than to express a preference.
     */
    private static final int VECTOR_COMPONENTS = 3;

    private final @NotNull Rig rig;
    private final @NotNull RigBindPose bindPose;
    private final @NotNull RenderSettingsSource settings;
    private final DisplayTransformer[] transformers;

    /**
     * Where the clip's current contribution is read from, and the buffer it is read into.
     *
     * <p>Both are inert for a rig that declares no {@code animation-owned} bone: the source is
     * {@link AnimatedRotationSource#NONE} and the overlay is {@link AnimatedRotations#NONE}, whose
     * {@code hasDelta} answers {@code false} for every index. Which is what keeps a decorative rig — and
     * every rig of a model with no clips in it — on exactly the arithmetic it ran before this existed.
     */
    private final @NotNull AnimatedRotationSource animationSource;
    private final @NotNull AnimatedRotations animated;
    /** BetterModel applies this after the model transform; keep the same player passenger offset. */
    private final @NotNull Vector3f defaultPosition;

    /**
     * Guarded by {@link #lock}, and the only mutable collaborator here.
     *
     * <p>Not final because a configuration reload that moves the dirty epsilon has to be answered with
     * a tracker built for the new threshold: the epsilon is fixed per tracker precisely so one pass
     * cannot mix two of them. Replaced under the lock, between passes, never inside one.
     */
    private @NotNull BoneDirtyTracker dirty;

    /** Display scales, constant after binding, so the drain never has to touch the bind pose. */
    private final float[] scales;

    /**
     * A uniform multiplier applied on top of {@link #scales}, so a model can be rescaled after it
     * was bound.
     *
     * <h2>The defect this exists to fix</h2>
     * {@link #scales} is captured once at bind time, and this sink writes an <strong>absolute</strong>
     * scale into every {@code transform(...)}. So it is a second writer to the same displays as the
     * renderer's own pass, and the one with a frozen value: a caller that changed the tracker's
     * {@code ModelScaler} saw the renderer apply it and saw this sink write the bind-time scale back
     * on the very next emission. The scale never stuck, and it only failed while a rig was bound -
     * which is why it presented as "scale does not work while disguised", a disguise being a rigged
     * model.
     *
     * <h2>Why a plain float and not the tracker's scaler</h2>
     * Because {@code ModelScaler.entity()} resolves an entity attribute, and reading an entity from
     * the emission path is the one thing this sink must not do - the note on {@code modelScaleOf}
     * says so and it is still true. A volatile float carries the same information with no entity in
     * it: the setter is called from whichever thread owns the caller, the drain does one volatile
     * read per pass, and the two never have to agree about anything else. The same
     * publish-an-immutable-value discipline the rest of this plugin's off-tick work uses.
     */
    private volatile float uniformScale = 1F;

    /**
     * The whole-model roll, published by whichever thread decided it.
     *
     * <h2>Why the roll is here and the pitch and the yaw are not</h2>
     * Because the renderer cannot carry it. Its whole-model rotation is
     * {@code record ModelRotation(float x, float y)} — a pitch and a yaw, in the two rotation bytes an
     * entity's orientation travels in — and it is applied to each bone display's <em>own</em> orientation,
     * outside the transformation. There is no third component, so a bank angle written there is computed
     * and dropped. The transforms this class sends are quaternions, which do carry roll, so the roll
     * comes through here and the pitch and the yaw keep going through {@code tracker.rotation(...)}. The
     * two compose rather than compete: see {@link BodyRoll} for why the result is
     * {@code R_yaw · R_pitch · R_roll} and why that is the right order.
     *
     * <p>Volatile and immutable, for exactly the reason {@link #uniformScale} is a volatile float: the
     * angle is decided on the thread that owns the model's entity and read on the renderer's worker, and
     * reading an entity from the emission path is the one thing this sink must not do. A value published
     * whole carries the same information with no entity in it.
     */
    private volatile @NotNull BodyRoll bodyRoll = BodyRoll.LEVEL;

    /**
     * The displays themselves, kept beside {@link #transformers} so a per-viewer stage can create one
     * transformer of its own per bone.
     *
     * <p>A second transformer over the same display is exactly what BetterModel does for a per-player
     * animation, and it is the per-viewer dedup: a transformer carries the last transform <em>it</em>
     * sent, so one per viewer is what makes "this viewer's head has not moved" answerable at all.
     * Entries are {@code null} for a bone with no display, matching {@link #transformers}.
     */
    private final ModelDisplay[] displays;

    /**
     * Per-viewer bone holds, published by whichever thread the consumer called on.
     *
     * <p>Volatile and immutable, for the reason {@link #bodyRoll} is: the value is decided on a thread
     * that may be anywhere and read on the emission path, which may not take a consumer's lock. Read
     * <strong>once</strong> per pass, like the settings and the roll, so one pass cannot stage half a
     * rig against one set of angles and half against another.
     */
    private volatile @NotNull ViewerBoneHolds viewerHolds = ViewerBoneHolds.NONE;

    /**
     * The holds {@link #viewerOwned} was computed from, compared by <strong>identity</strong>. Guarded by
     * {@link #lock}.
     *
     * <p>{@link ViewerBoneHolds} guarantees that an unchanged hold answers the same instance, which is
     * what makes this comparison a complete change detector and what keeps a controller pushing forty
     * players' current angles every tick from costing anything. A difference means the owned set may
     * have moved, so every dirty baseline — the global one and every viewer's — is forgotten: a bone
     * that just stopped being owned has to re-enter the server-wide bundle, and nothing else would ever
     * mark it dirty.
     */
    private @NotNull ViewerBoneHolds stagedViewerHolds = ViewerBoneHolds.NONE;

    /** One per bone: whether some viewer owns it this pass. Guarded by {@link #lock}. */
    private final boolean[] viewerOwned;

    /** Whether {@link #viewerOwned} holds anything at all, so the common case is one boolean read. */
    private boolean viewerOwnedAny;

    /**
     * One entry per viewer the renderer currently reports, created by the drain and filled by
     * {@link #accept}. Guarded by {@link #lock}, and empty whenever nothing is owned.
     *
     * <p>Created by the <em>drain</em> because that is the only side that may ask who can see the model:
     * {@code RenderPipeline#forEachViewedPlayer} applies a view filter that reads entity locations, and
     * {@link #accept} runs off the server tick where reading an entity is undefined. The drain also
     * drops any entry whose viewer it no longer sees, which is what forgets a player who quit, changed
     * world, walked out of range or was culled — with no listener anywhere.
     */
    private final @NotNull Map<UUID, ViewerStage> viewerStages = new HashMap<>();

    /** Scratch for a holding viewer's pose. Allocated at bind time; see the no-allocation note. */
    private final @NotNull Pose viewerPose;

    /** Passes taken, and therefore the per-viewer cadence's phase. Guarded by {@link #lock}. */
    private long viewerStepIndex;

    /**
     * The per-viewer cadence the phase was counted against, compared by identity so a reload restarts
     * the phase rather than leaving it measured in an interval that no longer exists. Guarded by
     * {@link #lock}; {@code null} until the first pass.
     */
    private @Nullable EmissionCadence stagedViewerCadence;

    /**
     * Whether some viewer has a stage that has never been filled, so a pass is owed to them.
     *
     * <h2>The defect this field exists for, which has the same shape as {@code holdsDirty}'s</h2>
     * A stage is created by the drain and filled by {@link #accept}, so the <em>first</em> pass after a
     * hold begins stages nothing per viewer — there were no stages yet when it ran. By the time the
     * drain has made them, the simulation has already seen its holds agree with what the sink staged
     * from, the model is at rest, and no further pass would ever be made: the heads would never turn.
     *
     * <p>It is also what serves a viewer who arrives <em>while</em> a hold is steady. The owned bones
     * have left the server-wide bundle, so the transform the renderer re-sends such a viewer on spawn is
     * the one from before the hold began. Only a pass of ours can correct it, and nothing else would ask
     * for one.
     *
     * <p>So this joins the roll and the changed holds as a third pending-packet-without-motion term, and
     * is reported through the same {@link #hasPendingEmission()}. Guarded by {@link #lock}.
     */
    private boolean viewerStagesPending;

    /** Reused by the drain: who the renderer says can see the model, and their channels. */
    private final @NotNull Set<UUID> seenViewers = new HashSet<>();
    private final @NotNull List<PlayerChannelHandler> seenChannels = new ArrayList<>();

    /**
     * {@link #collectViewer} as one instance, so the drain does not allocate a capturing lambda on
     * every renderer frame of every model using the feature.
     */
    private final @NotNull java.util.function.Consumer<PlayerChannelHandler> collector =
            this::collectViewer;

    private final @NotNull ReentrantLock lock = new ReentrantLock();
    private final float[] stagedRotation;
    private final float[] stagedPosition;
    private final boolean[] staged;
    private boolean hasStaged;
    private int stagedDuration;

    /**
     * The roll the staged transforms were computed against, like {@link #stagedDuration} is the window
     * they were computed for. Guarded by {@link #lock}.
     *
     * <p>The drain reads <em>this</em> rather than {@link #bodyRoll} on purpose. A roll that arrived
     * between {@link #accept} and the renderer's next frame would otherwise be applied to a set of bones
     * chosen without knowing about it — and the choice is the part that matters, because a roll moves
     * every bone's absolute transform while moving no bone's own angles. Pairing the value with the
     * staging decision makes the packet describe one attitude, and the newer roll is picked up by the
     * next {@code accept}, which will re-stage the whole rig for it.
     */
    private @NotNull BodyRoll stagedBodyRoll = BodyRoll.LEVEL;

    private long emittedTransforms;

    /** Scratch for {@link #accept}, reached only under the lock. */
    private final Quaternionf rotationIn = new Quaternionf();
    private final Vector3f positionIn = new Vector3f();

    /**
     * Scratch for the drain.
     *
     * <p>Reusing these across bones is safe because the renderer's own call site proves the transformer
     * copies: BetterModel passes its per-bone {@code positionCache}, {@code scaleCache} and the live
     * {@code BoneMovement#rotation} into the same method and mutates all three the next frame. The
     * {@code DisplayTransformer} implementations themselves live in the version-specific NMS modules and
     * are not in the api jar, so that inference is the strongest evidence available at compile time.
     */
    private final Quaternionf rotationOut = new Quaternionf();
    private final Vector3f positionOut = new Vector3f();
    private final Vector3f scaleOut = new Vector3f();

    private volatile boolean active = true;

    private TrackerPoseSink(
            @NotNull Rig rig,
            @NotNull RigBindPose bindPose,
            DisplayTransformer[] transformers,
            ModelDisplay[] displays,
            @NotNull AnimatedRotationSource animationSource,
            @NotNull RenderSettingsSource settings,
            @NotNull RenderSettings initial,
            @NotNull Vector3f defaultPosition,
            @NotNull BaseEntity sourceEntity,
            int headBone
    ) {
        final int bones = rig.boneCount();
        this.rig = rig;
        this.bindPose = bindPose;
        this.settings = settings;
        this.defaultPosition = new Vector3f(defaultPosition);
        this.dirty = BoneDirtyTracker.of(rig, initial);
        this.transformers = transformers;
        this.displays = displays;
        this.viewerOwned = new boolean[bones];
        this.viewerPose = new Pose(bones);
        this.animationSource = animationSource;
        this.animated = AnimatedRotations.of(rig);
        this.scales = new float[bones * VECTOR_COMPONENTS];
        this.stagedRotation = new float[bones * QUATERNION_COMPONENTS];
        this.stagedPosition = new float[bones * VECTOR_COMPONENTS];
        this.staged = new boolean[bones];

        final Vector3f scale = new Vector3f();
        for (int bone = 0; bone < bones; bone++) {
            bindPose.scale(bone, scale);
            this.scales[bone * VECTOR_COMPONENTS] = scale.x;
            this.scales[bone * VECTOR_COMPONENTS + 1] = scale.y;
            this.scales[bone * VECTOR_COMPONENTS + 2] = scale.z;
        }
    }

    /**
     * Resolves every bone of {@code rig} against {@code tracker} and starts emitting into its frames.
     *
     * <p>Fails with the complete list of problems rather than the first one: a rigger fixing a renamed
     * bone wants to see every name at once, not to restart the server per bone.
     *
     * <p>Takes a <em>source</em> rather than a snapshot because a sink outlives any one configuration:
     * it is registered with the renderer's frame handler for the tracker's whole lifetime, and
     * BetterModel offers no way to remove a frame handler, so rebinding a model to pick up a reloaded
     * epsilon would mean leaking the old handler. One snapshot is taken here, for the bind-time
     * diagnostics; every emission takes its own.
     *
     * @param settings where the sink reads the dirty epsilon from, once per emission
     * @throws IllegalStateException if the tracker renders a different model than the rig names, or any
     *                               bone is missing, ambiguous, or a simulated bone has no display
     */
    public static @NotNull TrackerPoseSink bind(
            @NotNull Rig rig,
            @NotNull Tracker tracker,
            @NotNull RenderSettingsSource settings
    ) {
        final RenderSettings initial = settings.current();
        final ModelRenderer renderer = tracker.getPipeline().getParent();
        if (!renderer.name().equals(rig.getModelId())) {
            throw new IllegalStateException(
                    "Rig '" + rig.getName() + "' is written against model '" + rig.getModelId()
                            + "' but this tracker renders '" + renderer.name()
                            + "'. Binding it would drive whichever bones happen to share a name.");
        }

        // Resolve the geometry first: its failure message carries the model's bone list, which is what
        // a rigger actually needs when a name stopped matching. Read from the live tracker's own
        // renderer rather than looked up by id, because this is the model that is actually bound.
        final RigBindPose bindPose = ModelSkeleton
                .of(renderer.name(), BetterModelSkeletons.bonesOf(renderer))
                .bindPose(rig, modelScaleOf(tracker, rig), initial);

        final int bones = rig.boneCount();
        final DisplayTransformer[] transformers = new DisplayTransformer[bones];
        // Kept so a per-viewer stage can create a transformer of its own per bone; see the field.
        final ModelDisplay[] displays = new ModelDisplay[bones];
        final List<String> unresolved = new ArrayList<>();
        final List<String> withoutDisplay = new ArrayList<>();

        for (int bone = 0; bone < bones; bone++) {
            final String name = rig.bone(bone).name();
            final RenderedBone rendered = tracker.bone(BonePredicate.name(name));
            if (rendered == null) {
                unresolved.add(name);
                continue;
            }
            final ModelDisplay display = rendered.getDisplay();
            if (display == null) {
                if (rig.bone(bone).hasPhysics()) {
                    withoutDisplay.add(name);
                }
                continue;
            }
            // Once per bone, for the lifetime of the binding. See trap 3 in the class javadoc.
            transformers[bone] = display.createTransformer();
            displays[bone] = display;
        }

        if (!unresolved.isEmpty() || !withoutDisplay.isEmpty()) {
            throw new IllegalStateException(
                    "Rig '" + rig.getName() + "' cannot bind to a live '" + rig.getModelId()
                            + "' tracker: " + unresolved.size() + " bone(s) did not resolve "
                            + unresolved + " and " + withoutDisplay.size()
                            + " bone(s) have no display to drive " + withoutDisplay
                            + ".");
        }

        if (!(tracker instanceof EntityTracker entityTracker)) {
            throw new IllegalArgumentException("A rig pose sink requires an entity tracker");
        }
        final TrackerPoseSink sink =
                new TrackerPoseSink(
                        rig, bindPose, transformers, displays,
                        // Resolved here rather than lazily: it reads the same bones the loop above just
                        // resolved, so a name that has gone stale is already a bind failure by now.
                        TrackerAnimatedRotations.of(rig, tracker),
                        settings, initial,
                        entityTracker.sourceEntity().passengerPosition(new Vector3f()).mul(-1F),
                        entityTracker.sourceEntity(), rig.indexOf("head").orElse(-1));
        tracker.frame((liveTracker, bundlerSet) -> {
            // Do not stop BetterModel's built-in walk animation here. It is the fallback for entity
            // rigs whose limb names cannot be derived into custom locomotion. A custom sink that did
            // stage a pose runs afterward and overwrites the same bones; the sink is therefore the
            // final writer, while a rig without derived locomotion still receives entity walking.
            sink.drain(liveTracker, bundlerSet);
        });
        return sink;
    }

    /**
     * The tracker's model scale multiplier, read off a resolved bone.
     *
     * <p>{@code hitBoxScale()} is misleadingly named: it returns the bone's scale supplier, which is the
     * same {@code mul} the renderer applies to a display's position and scale. It is read once, so a
     * model rescaled after binding needs a rebind — the alternative is reading an entity attribute on
     * the emission path, which is the one thing a sink must not do.
     */
    private static float modelScaleOf(@NotNull Tracker tracker, @NotNull Rig rig) {
        for (int bone = 0; bone < rig.boneCount(); bone++) {
            final RenderedBone rendered = tracker.bone(BonePredicate.name(rig.bone(bone).name()));
            if (rendered != null) {
                final float scale = rendered.hitBoxScale();
                return scale > 0F && Float.isFinite(scale) ? scale : 1F;
            }
        }
        return 1F;
    }

    @Override
    public void accept(@NotNull Rig rig, @NotNull Pose pose, int interpolationTicks) {
        if (rig != this.rig) {
            throw new IllegalArgumentException(
                    "This sink is bound to rig '" + this.rig.getName() + "' but was handed '"
                            + rig.getName() + "'; its bind data is derived from the rig it was bound to");
        }
        if (!this.active) {
            return;
        }

        // One read, before the pass. Everything below judges every bone against this snapshot.
        final RenderSettings settings = this.settings.current();
        // The rig's own answer wins over the server-wide one, and a rig that declared nothing follows
        // configuration. Resolved per pass rather than captured at bind time precisely so the second
        // half of that keeps working: a rig with no declaration has to follow a reload.
        final AnimationOwnership ownership = this.rig.animationOwnershipOr(settings.animationOwnership());

        // One read, for the same reason the settings get one: a pass that read it twice could roll half
        // the model by one angle and half by another. It is read here rather than in the drain so that
        // the value and the staging decision below are made against the same attitude.
        final BodyRoll bodyRoll = this.bodyRoll;

        // One read, same discipline again: the owned set and the angles staged into it have to come
        // from the same value, or a bone could be owned by a hold whose angle this pass never saw.
        final ViewerBoneHolds viewerHolds = this.viewerHolds;

        // Sampled and composed outside the lock, which is where the composition always was: the bind
        // pose and the overlay belong to this pass alone, and the source reaches into the renderer's own
        // per-bone lock — holding ours across that would couple two lock orders for nothing.
        final boolean composing =
                ownership == AnimationOwnership.COMPOSE && !this.animated.isEmpty();
        if (composing) {
            // Cleared by the caller, filled by the source, exactly as AnimatedRotationSource documents:
            // a bone the source could not read must come back as "no delta" rather than as last pass's.
            this.animated.clear();
            this.animationSource.sample(this.animated);
            this.bindPose.compose(pose, this.animated);
        } else {
            this.bindPose.compose(pose);
        }

        this.lock.lock();
        try {
            retune(settings);
            // A whole-model roll changes every bone's absolute transform without changing any bone's own
            // angles, and the dirty tracker judges a bone by its own angles. So a roll arriving on its own
            // — which is the normal case, a vehicle banking while its pose holds still — would be computed
            // and never put on the wire. Forgetting every baseline re-emits the rig once at the new
            // attitude, which is what the tracker's own note says a reset is for: the client's idea of the
            // model is no longer what the baselines describe.
            if (bodyRoll.isVisiblyDifferentFrom(this.stagedBodyRoll, settings.dirtyEpsilonRadians())) {
                forgetBaselines();
                this.stagedBodyRoll = bodyRoll;
            }
            // Identity, exactly as the simulation compares its own holds: an unchanged value is the same
            // instance, so this is false on every pass of a model whose per-viewer holds are steady.
            if (viewerHolds != this.stagedViewerHolds) {
                this.viewerOwnedAny = viewerHolds.ownedBones(this.rig, this.viewerOwned);
                this.stagedViewerHolds = viewerHolds;
                // A bone that has just STOPPED being owned must re-enter the server-wide bundle, and
                // nothing else will ever mark it dirty: its own angles did not change, only who is
                // allowed to send them. The same reset the roll takes, for the same reason.
                forgetBaselines();
            }
            final boolean viewerStep = viewerEmissionStep(settings);
            for (int bone = 0; bone < this.staged.length; bone++) {
                // The dirty tracker judges a bone's own local rotation, so under COMPOSE it has to see
                // the animation as well: a bone whose clip is moving while our pose holds still has a
                // changed absolute transform, and judging the pose alone would freeze it at whatever the
                // clip was doing when the pose last moved. The branch costs nothing when nothing is
                // animating, because hasDelta is false for a delta of exact zeroes — so the no-clip case
                // evaluates the identical expression it always did.
                final float pitch;
                final float yaw;
                final float roll;
                if (composing && this.animated.hasDelta(bone)) {
                    pitch = pose.pitch(bone) + this.animated.pitch(bone);
                    yaw = pose.yaw(bone) + this.animated.yaw(bone);
                    roll = pose.roll(bone) + this.animated.roll(bone);
                } else {
                    pitch = pose.pitch(bone);
                    yaw = pose.yaw(bone);
                    roll = pose.roll(bone);
                }

                // Must be called for every bone, in order: the tracker resolves "my parent moved, so my
                // absolute transform changed even though my own angles did not" in this one pass. That
                // includes a bone we are about to decline to stage — its rig children are still ours to
                // write, and they moved.
                if (!this.dirty.admit(bone, pitch, yaw, roll)) {
                    continue;
                }

                if (ownership == AnimationOwnership.RENDERER && this.animated.isOwned(bone)) {
                    // Computed and discarded, deliberately and unconditionally. See AnimationOwnership
                    // for why this is not gated on whether a clip is currently playing: a bone handed
                    // back and forth between two writers whenever a clip ends is the same race in slower
                    // motion.
                    continue;
                }

                if (this.viewerOwned[bone]) {
                    // Some viewer is holding this bone or an ancestor of it, so it travels per viewer
                    // and must not travel in the renderer's server-wide bundle as well: that bundle is
                    // flushed after every frame handler has run, so it would overwrite the per-viewer
                    // packet inside the same frame, every frame. Admitted above, because its children's
                    // absolute transforms still depend on it and the propagation runs in this one pass.
                    // The flag is cleared rather than merely not set, so a transform staged on an
                    // earlier pass — while the bone was still unowned — cannot be drained now.
                    this.staged[bone] = false;
                    continue;
                }

                this.bindPose.rotation(bone, this.rotationIn);
                this.bindPose.position(bone, this.positionIn);

                final int quaternionSlot = bone * QUATERNION_COMPONENTS;
                this.stagedRotation[quaternionSlot] = this.rotationIn.x;
                this.stagedRotation[quaternionSlot + 1] = this.rotationIn.y;
                this.stagedRotation[quaternionSlot + 2] = this.rotationIn.z;
                this.stagedRotation[quaternionSlot + 3] = this.rotationIn.w;

                final int vectorSlot = bone * VECTOR_COMPONENTS;
                this.stagedPosition[vectorSlot] = this.positionIn.x;
                this.stagedPosition[vectorSlot + 1] = this.positionIn.y;
                this.stagedPosition[vectorSlot + 2] = this.positionIn.z;

                this.staged[bone] = true;
                this.hasStaged = true;
            }
            // The window belongs to the newest pose: an older one's transforms have not been sent yet,
            // so they will tween over the interval the newest emission actually spans.
            this.stagedDuration = interpolationTicks;

            // Last, and only on a per-viewer emission step. The owned bones were skipped above, so
            // nothing has been staged for them yet; this is where each viewer's copy is produced. The
            // global composition in the bind pose is still intact at this point, which is what lets the
            // viewers holding nothing be served without recomposing anything.
            if (this.viewerOwnedAny && viewerStep && !this.viewerStages.isEmpty()) {
                stageViewers(viewerHolds, pose, composing, ownership, bodyRoll,
                        settings.viewerCadence().interpolationTicks());
                // Cleared only once a pass has actually written every live stage, which is why it is
                // here rather than beside the staged-holds assignment above: on a per-viewer cadence
                // slower than the pose cadence, the passes in between stage nothing and owe the same
                // packet still.
                this.viewerStagesPending = false;
            }
        } finally {
            this.lock.unlock();
        }
    }

    /**
     * Forgets every dirty baseline there is: the global one and every viewer's.
     *
     * <p>Called under {@link #lock} by the two things that change a bone's absolute transform without
     * changing its own angles — a whole-model roll, and a bone changing hands between the server-wide
     * bundle and the per-viewer one. Both are invisible to a tracker that judges a bone by its own
     * angles, and a reset is what the tracker's own documentation says to do when the client's idea of
     * the model is no longer what the baselines describe.
     */
    private void forgetBaselines() {
        this.dirty.reset();
        for (final ViewerStage stage : this.viewerStages.values()) {
            stage.dirty.reset();
        }
    }

    /**
     * Whether this pass is a per-viewer emission step, advancing the phase.
     *
     * <p>Counted in <em>passes</em> rather than in simulation steps, which is why the cadence is built
     * against the pose emission rate: this method is reached once per pose emission and nowhere else, so
     * a pass is the unit its interval is expressed in. {@code ConfigMapper} has already refused a
     * per-viewer rate that does not divide the pose rate, so the interval is a whole number of passes
     * and the window it sends covers it.
     *
     * <p>The phase restarts when the cadence's identity changes, which is a reload: a phase measured in
     * an interval that no longer exists would delay the first update after the change by up to the old
     * interval. Identity rather than equality for the reason every settings comparison here uses it —
     * the snapshot memoises, so the same configuration is the same instance.
     */
    private boolean viewerEmissionStep(@NotNull RenderSettings settings) {
        final EmissionCadence cadence = settings.viewerCadence();
        if (cadence != this.stagedViewerCadence) {
            this.stagedViewerCadence = cadence;
            this.viewerStepIndex = 0L;
        }
        return cadence.shouldEmit(this.viewerStepIndex++);
    }

    /**
     * Stages the owned subtree once per live viewer, under {@link #lock}.
     *
     * <h2>Two loops, and the order between them is the optimisation</h2>
     * The viewers holding nothing come first, while the bind pose still carries the composition the
     * global pass left in it — so they are served with no recomposition at all, which is the whole cost
     * of the common case (a crowd round a shopkeeper only one of whom is being looked at). Each holding
     * viewer then gets a pose of their own and one recomposition, and the bind pose is left describing
     * whichever of them went last. Nothing reads it after this point in the pass; the next pass
     * recomposes from scratch.
     *
     * <p>Every viewer gets their own {@code admit} walk over the whole rig even when they are holding
     * nothing, because dirty tracking is per viewer and has to be: a viewer who has just arrived has no
     * baseline and needs the subtree, and a viewer whose head has not moved needs no packet. The walk is
     * a float comparison per bone.
     */
    private void stageViewers(
            @NotNull ViewerBoneHolds holds,
            @NotNull Pose pose,
            boolean composing,
            @NotNull AnimationOwnership ownership,
            @NotNull BodyRoll bodyRoll,
            int interpolationTicks
    ) {
        for (final Map.Entry<UUID, ViewerStage> entry : this.viewerStages.entrySet()) {
            if (holds.countFor(entry.getKey()) == 0) {
                stageInto(entry.getValue(), pose, composing, ownership, bodyRoll, interpolationTicks);
            }
        }
        for (int viewer = 0; viewer < holds.viewerCount(); viewer++) {
            final ViewerStage stage = this.viewerStages.get(holds.viewerAt(viewer));
            if (stage == null) {
                // Holding a bone of a model they cannot currently see. Nothing to send and nothing to
                // keep: the drain creates a stage the moment the renderer reports them again, and the
                // first pass after that delivers their angle.
                continue;
            }
            this.viewerPose.copyFrom(pose);
            // ADDS, and takes no PhysicsState: a per-viewer hold composes over the simulated pose
            // rather than replacing any of it, and suspends nothing. See BoneHolds#addTo.
            holds.holdsAt(viewer).addTo(this.viewerPose);
            if (composing) {
                this.bindPose.compose(this.viewerPose, this.animated);
            } else {
                this.bindPose.compose(this.viewerPose);
            }
            stageInto(stage, this.viewerPose, composing, ownership, bodyRoll, interpolationTicks);
        }
    }

    /**
     * Copies the owned bones of whatever the bind pose currently holds into one viewer's buffers.
     *
     * <p>The per-bone rules are the global pass's, bone for bone, with one addition: a bone that is
     * <em>not</em> owned is skipped, because it is travelling in the server-wide bundle and sending it
     * here as well would be the two-writer race with the roles swapped. {@code admit} is still called
     * for it, in order, because the ancestor propagation that decides an owned bone's children runs in
     * this single pass.
     */
    private void stageInto(
            @NotNull ViewerStage stage,
            @NotNull Pose pose,
            boolean composing,
            @NotNull AnimationOwnership ownership,
            @NotNull BodyRoll bodyRoll,
            int interpolationTicks
    ) {
        for (int bone = 0; bone < this.viewerOwned.length; bone++) {
            final float pitch;
            final float yaw;
            final float roll;
            if (composing && this.animated.hasDelta(bone)) {
                pitch = pose.pitch(bone) + this.animated.pitch(bone);
                yaw = pose.yaw(bone) + this.animated.yaw(bone);
                roll = pose.roll(bone) + this.animated.roll(bone);
            } else {
                pitch = pose.pitch(bone);
                yaw = pose.yaw(bone);
                roll = pose.roll(bone);
            }
            if (!stage.dirty.admit(bone, pitch, yaw, roll)) {
                continue;
            }
            if (!this.viewerOwned[bone]) {
                continue;
            }
            if (ownership == AnimationOwnership.RENDERER && this.animated.isOwned(bone)) {
                continue;
            }
            if (this.displays[bone] == null) {
                // A grouping node with no geometry. Its children are still ours, and they were reached
                // by the propagation above.
                continue;
            }

            this.bindPose.rotation(bone, this.rotationIn);
            this.bindPose.position(bone, this.positionIn);

            final int quaternionSlot = bone * QUATERNION_COMPONENTS;
            stage.rotation[quaternionSlot] = this.rotationIn.x;
            stage.rotation[quaternionSlot + 1] = this.rotationIn.y;
            stage.rotation[quaternionSlot + 2] = this.rotationIn.z;
            stage.rotation[quaternionSlot + 3] = this.rotationIn.w;

            final int vectorSlot = bone * VECTOR_COMPONENTS;
            stage.position[vectorSlot] = this.positionIn.x;
            stage.position[vectorSlot + 1] = this.positionIn.y;
            stage.position[vectorSlot + 2] = this.positionIn.z;

            stage.staged[bone] = true;
            stage.hasStaged = true;
        }
        stage.duration = interpolationTicks;
        stage.roll = bodyRoll;
    }

    private static float wrapDegrees(float degrees) {
        float wrapped = degrees % 360F;
        if (wrapped >= 180F) {
            wrapped -= 360F;
        } else if (wrapped < -180F) {
            wrapped += 360F;
        }
        return wrapped;
    }

    /**
     * Rebuilds the dirty tracker if {@code settings} moved the epsilon. Called under {@link #lock},
     * before a pass, never inside one.
     *
     * <p>Rebuilding rather than mutating costs the rig one full re-emission, and that is the behaviour
     * worth having: every baseline in the old tracker records a decision made against the old
     * threshold, so keeping them would leave bones that the new, tighter threshold would have emitted
     * sitting at a stale transform until they happened to move again. One extra emission per reload is
     * nothing; a chain frozen a fraction short of where the physics put it is the kind of thing nobody
     * can reproduce.
     */
    private void retune(@NotNull RenderSettings settings) {
        if (settings.dirtyEpsilonRadians() == this.dirty.epsilonRadians()) {
            return;
        }
        this.dirty = BoneDirtyTracker.of(this.rig, settings);
    }

    /**
     * Stops emitting.
     *
     * <p>BetterModel offers no way to remove a frame handler once registered, so the handler outlives
     * this call and gates on a flag instead. Cheap, and the tracker's own lifetime bounds it.
     */
    public void detach() {
        this.active = false;
        // The per-viewer state is the only thing here that grows with the number of people looking, and
        // a detached sink's frame handler never runs again — so nothing else would ever drop it. Each
        // stage holds one DisplayTransformer per bone, which the renderer created for us.
        this.lock.lock();
        try {
            this.viewerStages.clear();
            this.viewerOwnedAny = false;
            this.viewerStagesPending = false;
        } finally {
            this.lock.unlock();
        }
    }

    /** Whether this sink is still emitting. */
    public boolean isActive() {
        return this.active;
    }

    /**
     * How many bone transforms have gone on the wire since binding.
     *
     * <p>Worth having: against the number of emissions times the bone count it is a direct readout of
     * what the dirty tracking is saving, and a rig that never settles shows up as a number that climbs
     * at full bone count forever.
     */
    public long emittedTransforms() {
        this.lock.lock();
        try {
            return this.emittedTransforms;
        } finally {
            this.lock.unlock();
        }
    }

    /**
     * Sets the uniform multiplier applied to every bone's display scale.
     *
     * <p>Takes effect on the next emission. Safe from any thread: it is one volatile write and it
     * touches no entity, no tracker and no world.
     *
     * @param scale the multiplier; must be finite and greater than zero
     */
    public void uniformScale(float scale) {
        if (!Float.isFinite(scale) || scale <= 0F) {
            throw new IllegalArgumentException("scale must be finite and greater than zero");
        }
        this.uniformScale = scale;
    }

    /** The uniform multiplier currently applied on top of the bind-time scales. */
    public float uniformScale() {
        return this.uniformScale;
    }

    /**
     * Sets the whole-model roll, in degrees, positive with the model's right side down.
     *
     * <p>Takes effect on the next emission, and provokes a full re-emission of the rig when it changes by
     * more than the configured dirty epsilon — see {@link #accept} for why a roll cannot ride on the
     * per-bone dirty check. Safe from any thread: it is one volatile write of an immutable value and it
     * touches no entity, no tracker and no world.
     *
     * @param rollDegrees the roll in degrees; must be finite. Zero levels the model and restores exactly
     *                    the transforms this sink sent before a roll was ever set
     * @throws IllegalArgumentException if {@code rollDegrees} is not finite
     */
    public void bodyRoll(float rollDegrees) {
        this.bodyRoll = BodyRoll.ofDegrees(rollDegrees);
    }

    /** The whole-model roll currently in force, in degrees. */
    public float bodyRollDegrees() {
        return this.bodyRoll.degrees();
    }

    /**
     * Publishes the per-viewer bone holds in force for this model.
     *
     * <p>One volatile write of an immutable value, so it is safe from any thread and touches no entity,
     * no tracker and no world. Takes effect on the next per-viewer emission step, and provokes one
     * through {@link #hasPendingEmission()} if the model's own simulation has gone to rest — which it
     * will have, because a per-viewer hold is most useful on exactly the kind of model that stands
     * still.
     *
     * <p>Publishing the <em>same instance</em> costs nothing at all: the pass compares it by identity
     * against what it last staged from, which is what makes a controller pushing every player's current
     * angle every tick free. {@link ViewerBoneHolds} is what guarantees the instance is the same for an
     * unchanged angle.
     *
     * @param holds every viewer's held bones, as one value
     */
    public void viewerHolds(@NotNull ViewerBoneHolds holds) {
        this.viewerHolds = holds;
    }

    /** What is currently held, per viewer. The value this sink is emitting from. */
    public @NotNull ViewerBoneHolds viewerHolds() {
        return this.viewerHolds;
    }

    /** How many viewers this sink is currently keeping per-viewer render state for. A diagnostic. */
    public int viewerStageCount() {
        this.lock.lock();
        try {
            return this.viewerStages.size();
        } finally {
            this.lock.unlock();
        }
    }

    /**
     * {@inheritDoc}
     *
     * <p>Which for this sink is exactly one question: has a roll arrived that the staged transforms were
     * not computed for. It is the same comparison {@link #accept} makes before it forgets every baseline,
     * asked one step earlier so that a model whose pose has settled still gets the pass that would make
     * the comparison true. Without it the lean of a vehicle on a straight line stops wherever the last
     * emission left it — the drift's settle-out is the case that found this, because it runs on at the
     * ordinary blend for tens of ticks after a sled's own springs have gone quiet.
     *
     * <p>Under the lock because {@code stagedBodyRoll} is the drain's as well as the step's, and this is
     * asked at most once per emission interval per model, on a lock the step already takes on every
     * emission. Self-clearing by construction: the pass it provokes stages the newer roll, after which
     * the two agree and this answers {@code false} again.
     */
    @Override
    public boolean hasPendingEmission() {
        if (!this.active) {
            return false;
        }
        final BodyRoll current = this.bodyRoll;
        final ViewerBoneHolds holds = this.viewerHolds;
        final float epsilon = this.settings.current().dirtyEpsilonRadians();
        this.lock.lock();
        try {
            // A changed per-viewer hold is the same shape of thing as a pending roll and is asked here
            // for the same reason: it is a packet owed to a client that no layer above can see, because
            // a held angle is an angle standing still rather than motion. Without it a shopkeeper — a
            // model with no gait and settled springs, which is exactly the shape this feature is for —
            // would never be asked to emit again and its heads would never turn. Identity, so a
            // controller pushing unchanged angles does not keep a resting model awake.
            return holds != this.stagedViewerHolds
                    || this.viewerStagesPending
                    || current.isVisiblyDifferentFrom(this.stagedBodyRoll, epsilon);
        } finally {
            this.lock.unlock();
        }
    }

    /** The {@code Tracker#frame} handler: turns whatever is staged into display transforms. */
    private void drain(@NotNull Tracker tracker, @NotNull Tracker.BundlerSet bundlerSet) {
        if (!this.active) {
            return;
        }
        this.lock.lock();
        try {
            // Before the early return, because a per-viewer packet is owed on a pass that staged nothing
            // globally — which is the normal case once a bone has been handed over to the viewers.
            drainViewers(tracker);
            if (!this.hasStaged) {
                return;
            }
            // Fetched inside the callback, never cached: the set replaces its bundler after every flush,
            // so a retained reference would build packets into something already sent.
            final AnimationBundler bundler = bundlerSet.getViewBundler();
            final int duration = this.stagedDuration;
            // One read for the whole pass, like the settings snapshot: a pass that read it per bone
            // could straddle a change and scale half the model.
            final float scale = this.uniformScale;
            // Paired with the staging decision rather than read fresh; see the field.
            final BodyRoll roll = this.stagedBodyRoll;

            for (int bone = 0; bone < this.staged.length; bone++) {
                if (!this.staged[bone]) {
                    continue;
                }
                this.staged[bone] = false;
                if (this.transformers[bone] == null) {
                    continue;
                }

                final int quaternionSlot = bone * QUATERNION_COMPONENTS;
                this.rotationOut.set(
                        this.stagedRotation[quaternionSlot],
                        this.stagedRotation[quaternionSlot + 1],
                        this.stagedRotation[quaternionSlot + 2],
                        this.stagedRotation[quaternionSlot + 3]);

                final int vectorSlot = bone * VECTOR_COMPONENTS;
                this.positionOut.set(
                        this.stagedPosition[vectorSlot],
                        this.stagedPosition[vectorSlot + 1],
                        this.stagedPosition[vectorSlot + 2]);
                this.positionOut.add(this.defaultPosition);
                this.scaleOut.set(
                        this.scales[vectorSlot] * scale,
                        this.scales[vectorSlot + 1] * scale,
                        this.scales[vectorSlot + 2] * scale);

                // Last, and after the default position has been added, because the roll shares its pivot
                // with the renderer's own pitch and yaw: those rotate the display's whole translation
                // about the entity's position, this constant offset included. A level roll returns
                // without touching either argument, so a model nobody is banking is transformed by
                // exactly the arithmetic above and nothing more.
                roll.apply(this.positionOut, this.rotationOut);

                this.transformers[bone].transform(
                        duration, this.positionOut, this.scaleOut, this.rotationOut, bundler);
                this.emittedTransforms++;
            }
            this.hasStaged = false;
        } finally {
            this.lock.unlock();
        }
    }

    /**
     * Reconciles the per-viewer stages against who can actually see the model, and sends each one.
     *
     * <h2>This is the only place the viewer set is read, and it has to be here</h2>
     * {@code forEachViewedPlayer} applies the pipeline's view filter, which for a sight-traced tracker
     * reads entity locations — so it is legal on the renderer's own frame worker, where BetterModel
     * calls it itself, and undefined from {@link #accept}, which runs off the server tick. Which is why
     * a stage is <strong>created here and filled there</strong>: the two sides know different halves.
     *
     * <h2>What forgets a viewer</h2>
     * A stage whose viewer the renderer no longer reports is dropped, which covers a player who quit,
     * changed world, walked out of range, or was culled by the per-viewer view pass — four different
     * events, no listener, one rule. A viewer who comes back gets a fresh stage with no dirty baseline
     * and therefore receives the whole owned subtree on the next pass, which is what makes coming back
     * correct rather than merely cheap. The authoritative per-viewer hold is <em>not</em> dropped here:
     * "cannot see it right now" and "is gone" are different, and only the second is a reason to forget
     * what a consumer asked for.
     *
     * <h2>One bundler per viewer per frame, and it is not reused</h2>
     * {@code pipeline.createAnimationBundler()} is the renderer's own factory and the same call its
     * {@code BundlerSet} makes; a bundler is discarded after a flush there too, so a retained one would
     * build packets into something already sent. The cost is bounded by the per-viewer cadence, which is
     * the only reason that rate exists.
     *
     * <h2>What the lock is held across, and why that is the same bound it always was</h2>
     * This runs inside the drain's lock, so the work here is work this model's simulation may wait for —
     * and unlike the global drain it scales with the audience. The bound is <em>changed</em> owned bones
     * per viewer, because each stage's own dirty tracker has already decided: a crowd watching a model
     * whose owned subtree is not moving for them costs one skipped buffer each. The send itself is the
     * same {@code channel.write} BetterModel performs from this very thread one call later, so nothing
     * blocking has been added to a path that was not already doing it.
     */
    private void drainViewers(@NotNull Tracker tracker) {
        if (!this.viewerOwnedAny) {
            // Nothing is owned, so nothing is owed per viewer and no stage should survive. Costs one
            // boolean read on every frame of every model that does not use the feature.
            if (!this.viewerStages.isEmpty()) {
                this.viewerStages.clear();
                this.viewerStagesPending = false;
            }
            return;
        }

        final RenderPipeline pipeline = tracker.getPipeline();
        this.seenViewers.clear();
        this.seenChannels.clear();
        pipeline.forEachViewedPlayer(this.collector);
        this.viewerStages.keySet().retainAll(this.seenViewers);

        final int bones = this.viewerOwned.length;
        // One read for the whole pass, like the global drain's: a pass that read it per viewer could
        // straddle a change and scale one player's view of the model differently from another's.
        final float scale = this.uniformScale;
        for (final PlayerChannelHandler channel : this.seenChannels) {
            final ViewerStage stage = this.viewerStages.get(channel.uuid());
            if (stage == null) {
                // Newly visible. The pass after this one fills it, with no baseline, so the viewer
                // receives the owned subtree in full rather than inheriting somebody else's history —
                // and the flag is what asks for that pass, since nothing is moving.
                this.viewerStages.put(channel.uuid(), new ViewerStage(bones, this.dirty.epsilonRadians(),
                        this.rig, this.displays));
                this.viewerStagesPending = true;
                continue;
            }
            if (!stage.hasStaged) {
                continue;
            }
            final AnimationBundler bundler = pipeline.createAnimationBundler();
            for (int bone = 0; bone < bones; bone++) {
                if (!stage.staged[bone]) {
                    continue;
                }
                stage.staged[bone] = false;
                final DisplayTransformer transformer = stage.transformers[bone];
                if (transformer == null) {
                    continue;
                }

                final int quaternionSlot = bone * QUATERNION_COMPONENTS;
                this.rotationOut.set(
                        stage.rotation[quaternionSlot],
                        stage.rotation[quaternionSlot + 1],
                        stage.rotation[quaternionSlot + 2],
                        stage.rotation[quaternionSlot + 3]);

                final int vectorSlot = bone * VECTOR_COMPONENTS;
                this.positionOut.set(
                        stage.position[vectorSlot],
                        stage.position[vectorSlot + 1],
                        stage.position[vectorSlot + 2]);
                this.positionOut.add(this.defaultPosition);
                this.scaleOut.set(
                        this.scales[vectorSlot] * scale,
                        this.scales[vectorSlot + 1] * scale,
                        this.scales[vectorSlot + 2] * scale);

                // Paired with this stage's own staging decision, exactly as the global roll is: a bone
                // chosen without knowing about an attitude must not be sent with it.
                stage.roll.apply(this.positionOut, this.rotationOut);

                transformer.transform(
                        stage.duration, this.positionOut, this.scaleOut, this.rotationOut, bundler);
                this.emittedTransforms++;
            }
            stage.hasStaged = false;
            if (bundler.isNotEmpty()) {
                bundler.send(channel);
            }
        }
    }

    /** {@link #collector}'s body: one viewer the renderer reports as able to see the model. */
    private void collectViewer(@NotNull PlayerChannelHandler channel) {
        this.seenViewers.add(channel.uuid());
        this.seenChannels.add(channel);
    }

    /**
     * One viewer's half of the emission: their own transformers, their own dirty baselines, and the
     * transforms staged for them.
     *
     * <p>A transformer per bone rather than a shared one, and that is the point of the whole type: a
     * {@code DisplayTransformer} remembers the last transform <em>it</em> sent, so one per viewer is what
     * makes "this viewer's view of this bone has not changed" a question with an answer. BetterModel's
     * own per-player animation state does exactly this, over the same displays.
     *
     * <p>Its {@link BoneDirtyTracker} is built against the epsilon in force when the stage was created
     * and is replaced by {@link #forgetBaselines()} only by being reset — a stage never outlives a
     * retune far enough to matter, because the epsilon changing resets the global tracker and this one
     * together, and a reset tracker re-emits everything at the new threshold.
     */
    private static final class ViewerStage {

        private final DisplayTransformer[] transformers;
        private final @NotNull BoneDirtyTracker dirty;
        private final float[] rotation;
        private final float[] position;
        private final boolean[] staged;
        private boolean hasStaged;
        private int duration;
        private @NotNull BodyRoll roll = BodyRoll.LEVEL;

        private ViewerStage(
                int bones,
                float epsilonRadians,
                @NotNull Rig rig,
                ModelDisplay[] displays
        ) {
            this.transformers = new DisplayTransformer[bones];
            for (int bone = 0; bone < bones; bone++) {
                if (displays[bone] != null) {
                    this.transformers[bone] = displays[bone].createTransformer();
                }
            }
            this.dirty = BoneDirtyTracker.of(rig, epsilonRadians);
            this.rotation = new float[bones * QUATERNION_COMPONENTS];
            this.position = new float[bones * VECTOR_COMPONENTS];
            this.staged = new boolean[bones];
        }
    }
}
