package pandastic.studio.models.internal.binding;

import org.bukkit.entity.Entity;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.binding.BindingOptions;
import pandastic.studio.models.api.binding.ModelBinder;
import pandastic.studio.models.api.model.ModelManager;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.internal.animation.PoseAnimationSource;
import pandastic.studio.models.internal.render.ModelSkeleton;
import pandastic.studio.models.internal.spi.ModelRenderBackends;
import pandastic.studio.models.internal.sim.ClipSettingsSource;
import pandastic.studio.models.internal.sim.SimulationLoop;
import pandastic.studio.models.internal.sim.SimulationSettingsSource;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Builds rigged models, and keeps a list of the ones that are still bound.
 *
 * <p>Two responsibilities that sound separable and are not. Something has to be able to tear every live
 * model down at shutdown, because an entity-scheduled repeating task is <strong>never</strong> cancelled
 * for a plugin on disable — unlike a main-scheduler task, which the platform sweeps. A sampler nobody
 * cancelled keeps running after the plugin's classloader is closed and fails on the first lazy class
 * load after that, during shutdown, pointing nowhere near the model that leaked it. The only place that
 * can hold that list without inventing a second registry is the thing that handed the models out.
 *
 * <p>Membership is exactly "bound and not yet stopped": a model removes itself from the set as the last
 * step of its teardown, whether that teardown came from here, from a caller, or from the platform
 * noticing the entity is gone. Which is also why a handle is single use — a model that could spawn again
 * after stopping would have left the set and have no way back into it.
 *
 * <h2>What it validates, and when</h2>
 * {@link #bind} runs the offline check and nothing else. It touches no entity, creates no tracker and
 * schedules nothing, so it is safe from any thread and cheap enough to call speculatively. Everything
 * with a thread rule attached to it happens in
 * {@link pandastic.studio.models.api.binding.RiggedModel#spawn()}.
 *
 * <h2>No platform object in here</h2>
 * The entity in {@link #bind(Rig, Entity)} is handed straight to an {@link AnchorFactory} and never
 * touched. Everything with a scheduler or a world behind it lives on the far side of that seam, which is
 * what makes this class — the one that owns the shutdown path — something a test can construct.
 *
 * <h2>Four overloads, one of them real</h2>
 * Entity or anchor, with options or without; the anchor-and-options form is the only one with a body.
 * The options themselves are not interpreted here — this class neither reads nor validates them, it
 * hands them to the model, which is where the one thing they currently say has an effect. Collapsing the
 * defaults into {@link BindingOptions#defaults()} at the two entry points rather than passing nulls
 * around is what keeps "nothing stated" a value the rest of the layer can treat uniformly.
 */
public final class ModelBinderImpl implements ModelBinder {

    private final @NotNull AnchorFactory anchors;
    private final @NotNull SimulationLoop loop;
    private final @NotNull SimulationSettingsSource simulationSettings;
    private final @NotNull BindingSettingsSource bindingSettings;
    private final @NotNull RigBindValidator validator;
    private final @NotNull LocomotionStageSource locomotion;

    /**
     * Where the clip thresholds come from, or {@code null} to leave every model's own clips alone.
     *
     * <p>Nullable for the reason {@link RiggedModelImpl}'s field is: there is no safe default set of
     * thresholds to invent here, so absent means the feature is off rather than guessed.
     */
    private final @Nullable ClipSettingsSource clipSettings;

    /**
     * Handed to every model this binder builds; see {@link PoseAnimationSource}.
     *
     * <p>Not nullable, unlike {@link #clipSettings}, and the difference is real: a server with no
     * animations has a complete and correct answer — the empty library — whereas there is no safe set of
     * clip thresholds to invent, so that one has to be able to say "the feature is off".
     */
    private final @NotNull PoseAnimationSource animations;

    /**
     * Every model handed out and not yet torn down.
     *
     * <p>A concurrent set because models are bound from whichever thread owns their anchor and remove
     * themselves from whichever thread noticed they were finished — frequently a region thread for one
     * and the main thread for the other, at the same moment.
     */
    private final @NotNull Set<RiggedModelImpl> bound = ConcurrentHashMap.newKeySet();

    /**
     * The published registry, which this binder is one of the three things that fill.
     *
     * <p>Not a second copy of {@link #bound}: that set is this layer's own shutdown list and holds the
     * impl type it has to call {@code reload()} on, while the registry is every kind of model at the api
     * type a consumer sees. Both are maintained by the same two statements — one on bind, one in the
     * teardown callback — so neither can drift from the other.
     */
    private final @NotNull ModelManager registry;

    /**
     * @param anchors            how an entity becomes something this layer may read
     * @param loop               the single off-tick task every bound model's simulation is stepped from
     * @param simulationSettings where the solver, the cadence and the teleport thresholds come from
     * @param bindingSettings    where the sampler's period comes from
     * @param validator          the offline check {@link #bind} runs; see {@link RigBindValidator}
     * @param locomotion         the walk cycle for a rig, or {@link LocomotionStageSource#NONE}
     * @param registry           where every model this binder hands out is published
     */
    public ModelBinderImpl(
            @NotNull AnchorFactory anchors,
            @NotNull SimulationLoop loop,
            @NotNull SimulationSettingsSource simulationSettings,
            @NotNull BindingSettingsSource bindingSettings,
            @NotNull RigBindValidator validator,
            @NotNull LocomotionStageSource locomotion,
            @NotNull ModelManager registry
    ) {
        this(anchors, loop, simulationSettings, bindingSettings, validator, locomotion, null,
                registry);
    }

    /**
     * @param anchors            how an entity becomes something this layer may read
     * @param loop               the single off-tick task every bound model's simulation is stepped from
     * @param simulationSettings where the solver, the cadence and the teleport thresholds come from
     * @param bindingSettings    where the sampler's period comes from
     * @param validator          the offline check {@link #bind} runs; see {@link RigBindValidator}
     * @param locomotion         the walk cycle for a rig, or {@link LocomotionStageSource#NONE}
     * @param clipSettings       where the clip thresholds and blend times come from, or {@code null} to
     *                           leave every model's own clips alone
     * @param registry           where every model this binder hands out is published
     */
    public ModelBinderImpl(
            @NotNull AnchorFactory anchors,
            @NotNull SimulationLoop loop,
            @NotNull SimulationSettingsSource simulationSettings,
            @NotNull BindingSettingsSource bindingSettings,
            @NotNull RigBindValidator validator,
            @NotNull LocomotionStageSource locomotion,
            @Nullable ClipSettingsSource clipSettings,
            @NotNull ModelManager registry
    ) {
        this(anchors, loop, simulationSettings, bindingSettings, validator, locomotion, clipSettings,
                PoseAnimationSource.NONE, registry);
    }

    /**
     * @param anchors            how an entity becomes something this layer may read
     * @param loop               the single off-tick task every bound model's simulation is stepped from
     * @param simulationSettings where the solver, the cadence and the teleport thresholds come from
     * @param bindingSettings    where the sampler's period comes from
     * @param validator          the offline check {@link #bind} runs; see {@link RigBindValidator}
     * @param locomotion         the walk cycle for a rig, or {@link LocomotionStageSource#NONE}
     * @param clipSettings       where the clip thresholds and blend times come from, or {@code null} to
     *                           leave every model's own clips alone
     * @param animations         where every model this binder builds reads the loaded pose animations
     *                           from. {@link PoseAnimationSource#NONE} is the complete "this server has
     *                           none" answer, and is what a test gets
     * @param registry           where every model this binder hands out is published
     */
    public ModelBinderImpl(
            @NotNull AnchorFactory anchors,
            @NotNull SimulationLoop loop,
            @NotNull SimulationSettingsSource simulationSettings,
            @NotNull BindingSettingsSource bindingSettings,
            @NotNull RigBindValidator validator,
            @NotNull LocomotionStageSource locomotion,
            @Nullable ClipSettingsSource clipSettings,
            @NotNull PoseAnimationSource animations,
            @NotNull ModelManager registry
    ) {
        this.clipSettings = clipSettings;
        this.animations = Objects.requireNonNull(animations, "animations");
        this.anchors = Objects.requireNonNull(anchors, "anchors");
        this.loop = Objects.requireNonNull(loop, "loop");
        this.simulationSettings = Objects.requireNonNull(simulationSettings, "simulationSettings");
        this.bindingSettings = Objects.requireNonNull(bindingSettings, "bindingSettings");
        this.validator = Objects.requireNonNull(validator, "validator");
        this.locomotion = Objects.requireNonNull(locomotion, "locomotion");
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    @Override
    public @NotNull RiggedModelImpl bind(@NotNull String modelId, @NotNull Entity entity) {
        // Names the active renderer rather than a renderer: the engine no longer knows which backend
        // is installed, so a message hardcoding one would start lying the first time a second backend
        // ships. Same reasoning as ModelRenderBackend#requireDefinition, which this mirrors.
        final ModelSkeleton skeleton = ModelSkeleton.of(modelId).orElseThrow(
                () -> new IllegalStateException(
                        "Cannot bind model-only asset '" + modelId + "': the model library ("
                                + ModelRenderBackends.require().rendererName() + ") has not loaded it."));
        if (skeleton.boneNames().isEmpty()) {
            throw new IllegalStateException(
                    "Cannot bind model-only asset '" + modelId + "': it declares no bones.");
        }
        return bind(Rig.modelOnly(modelId, skeleton.boneNames().get(0)), entity,
                BindingOptions.defaults());
    }

    @Override
    public @NotNull RiggedModelImpl bind(@NotNull Rig rig, @NotNull Entity entity) {
        return bind(rig, entity, BindingOptions.defaults());
    }

    @Override
    public @NotNull RiggedModelImpl bind(
            @NotNull Rig rig,
            @NotNull Entity entity,
            @NotNull BindingOptions options
    ) {
        Objects.requireNonNull(entity, "entity");
        return bind(rig, this.anchors.anchorFor(entity), options);
    }

    /**
     * Binds {@code rig} to an arbitrary anchor on the server's own configuration.
     *
     * <p>The form a model anchored to something other than an entity will use. Not part of the published
     * API, because a {@link ModelAnchor} is this plugin's own contract about which thread may read what.
     *
     * @throws IllegalStateException if the rig cannot bind to its model, naming every bone that failed
     */
    public @NotNull RiggedModelImpl bind(@NotNull Rig rig, @NotNull ModelAnchor anchor) {
        return bind(rig, anchor, BindingOptions.defaults());
    }

    /**
     * Binds {@code rig} to an arbitrary anchor, with whatever {@code options} states about it.
     *
     * <p>The form every other one is written in terms of, so the offline check and the registration
     * happen in exactly one place however a caller got here.
     *
     * @throws IllegalStateException if the rig cannot bind to its model, naming every bone that failed
     */
    public @NotNull RiggedModelImpl bind(
            @NotNull Rig rig,
            @NotNull ModelAnchor anchor,
            @NotNull BindingOptions options
    ) {
        Objects.requireNonNull(rig, "rig");
        Objects.requireNonNull(anchor, "anchor");
        Objects.requireNonNull(options, "options");

        // Before anything exists. A rig whose bone names no longer match its model is a content error,
        // and the person who can fix it is reading the log — so it has to fail here, with every broken
        // name in one message, rather than as a model that spawns and then does not move.
        this.validator.requireBindable(rig);

        final RiggedModelImpl model = new RiggedModelImpl(
                rig, anchor, this.loop, this.simulationSettings, this.bindingSettings, this.locomotion,
                this.clipSettings, this.animations, options, this::unregister);
        this.bound.add(model);
        // Published here rather than on spawn: a bound handle is a model this plugin is responsible for
        // tearing down whether or not it ever reaches the world, and the registry's contract is
        // "handed out and not yet despawned".
        this.registry.addModel(model);
        return model;
    }

    /**
     * Forgets {@code model}, from both this layer's shutdown list and the published registry.
     *
     * <p>Handed to every model as its {@code onStopped} callback, so it runs exactly once per model, on
     * whichever thread noticed the model was finished — which is why both collections behind it are
     * concurrent.
     */
    private void unregister(@NotNull RiggedModelImpl model) {
        this.bound.remove(model);
        this.registry.removeModel(model);
    }

    /** Every model currently bound, as a snapshot. */
    public @NotNull Collection<RiggedModelImpl> boundModels() {
        return List.copyOf(this.bound);
    }

    /** How many models are bound. */
    public int size() {
        return this.bound.size();
    }

    /**
     * Despawns every bound model, and must be called on plugin disable.
     *
     * <p>Iterates a snapshot rather than the live set: each model removes itself as the last step of its
     * own teardown, and mutating the set under its own iterator is the kind of thing that works until
     * the day it does not.
     *
     * <p>One model failing to tear down must not cost the rest theirs, so each is isolated. There is
     * nowhere useful to report it to either: this runs during disable, where the plugin's own logger may
     * already be shutting down, and the thing that matters is that every remaining sampler gets
     * cancelled.
     *
     * @return how many models were torn down
     */
    public int despawnAll() {
        int despawned = 0;
        for (final RiggedModelImpl model : List.copyOf(this.bound)) {
            try {
                model.despawn();
            } catch (final RuntimeException | Error ignored) {
                // Deliberately swallowed; see above.
            }
            // Belt and braces, and only on this path: a teardown that threw before reaching its own
            // onStopped callback would otherwise leave the registry naming a model that is gone, and
            // this is the one caller that has no later chance to notice.
            this.registry.removeModel(model);
            despawned++;
        }
        this.bound.clear();
        return despawned;
    }

    /**
     * Re-dispatches every bound model's sampler whose configured period has moved.
     *
     * <p>The binding layer's half of a configuration reload, and explicit for the same reason
     * {@link SimulationLoop#reload()} is: a repeating task's rate belongs to the platform, so changing
     * it means cancelling and dispatching again, which a task cannot do to itself.
     *
     * @return how many samplers were re-dispatched
     */
    public int reload() {
        int redispatched = 0;
        for (final RiggedModelImpl model : List.copyOf(this.bound)) {
            if (model.reload()) {
                redispatched++;
            }
        }
        return redispatched;
    }
}
