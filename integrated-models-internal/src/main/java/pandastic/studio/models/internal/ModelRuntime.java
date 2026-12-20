package pandastic.studio.models.internal;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.ai.CreatureAi;
import pandastic.studio.models.api.input.PlayerInputController;
import pandastic.studio.models.api.model.ModelManager;
import pandastic.studio.models.api.render.EmissionCadence;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.api.vehicle.FlightBounds;
import pandastic.studio.models.api.vehicle.VehicleBounds;
import pandastic.studio.models.internal.ai.AiRuntime;
import pandastic.studio.models.internal.ai.AiSettings;
import pandastic.studio.models.internal.ai.AiSettingsSource;
import pandastic.studio.models.internal.animation.PoseAnimationDiagnostic;
import pandastic.studio.models.internal.animation.PoseAnimationLibrary;
import pandastic.studio.models.internal.animation.PoseAnimationLoader;
import pandastic.studio.models.internal.animation.PoseAnimationSource;
import pandastic.studio.models.internal.binding.AnchorFactory;
import pandastic.studio.models.internal.binding.AttackTracker;
import pandastic.studio.models.internal.binding.DerivedLocomotionStageSource;
import pandastic.studio.models.internal.binding.LocomotionStageSource;
import pandastic.studio.models.internal.binding.ModelBinderImpl;
import pandastic.studio.models.internal.binding.RigBindValidator;
import pandastic.studio.models.internal.boss.ArenaRoster;
import pandastic.studio.models.internal.boss.BossFaults;
import pandastic.studio.models.internal.boss.BossHostFactory;
import pandastic.studio.models.internal.boss.BossRuntime;
import pandastic.studio.models.internal.config.ConfigMapper;
import pandastic.studio.models.internal.config.ConfigReloadResult;
import pandastic.studio.models.internal.config.ConfigService;
import pandastic.studio.models.internal.config.ConfigSnapshot;
import pandastic.studio.models.internal.decoration.DecorationAnchorFactory;
import pandastic.studio.models.internal.decoration.DecorationBinderImpl;
import pandastic.studio.models.internal.decoration.DecorationDriverLoop;
import pandastic.studio.models.internal.decoration.DecorationSettings;
import pandastic.studio.models.internal.decoration.DecorationSettingsSource;
import pandastic.studio.models.internal.input.InputFaultSink;
import pandastic.studio.models.internal.input.InputRuntime;
import pandastic.studio.models.internal.nms.MovementBridge;
import pandastic.studio.models.internal.nms.NmsBridge;
import pandastic.studio.models.internal.nms.NmsBridgeLookup;
import pandastic.studio.models.internal.nms.NmsBridgeResolution;
import pandastic.studio.models.internal.nms.RiderInputBridge;
import pandastic.studio.models.internal.physics.AngularPhysicsSolver;
import pandastic.studio.models.internal.render.RenderSettings;
import pandastic.studio.models.internal.render.RenderSettingsSource;
import pandastic.studio.models.internal.rig.RigDiagnostic;
import pandastic.studio.models.internal.rig.RigLoadResult;
import pandastic.studio.models.internal.rig.RigLoadSettings;
import pandastic.studio.models.internal.rig.RigLoader;
import pandastic.studio.models.internal.model.ModelManagerImpl;
import pandastic.studio.models.internal.rig.ModelBoneSource;
import pandastic.studio.models.internal.rig.RigFactory;
import pandastic.studio.models.internal.sim.AsyncSimulationScheduler;
import pandastic.studio.models.internal.sim.ComponentSimulationLogger;
import pandastic.studio.models.internal.sim.SimulationClock;
import pandastic.studio.models.internal.sim.SimulationLogger;
import pandastic.studio.models.internal.sim.SimulationLoop;
import pandastic.studio.models.internal.sim.SimulationScheduler;
import pandastic.studio.models.internal.sim.SimulationSettings;
import pandastic.studio.models.internal.sim.SimulationSettingsSource;
import pandastic.studio.models.internal.vehicle.RiderInputSource;
import pandastic.studio.models.internal.vehicle.SeatChartSink;
import pandastic.studio.models.internal.vehicle.VehicleBinderImpl;
import pandastic.studio.models.internal.vehicle.VehicleHostFactory;
import pandastic.studio.models.internal.vehicle.VehicleHudRegistryImpl;
import pandastic.studio.models.internal.vehicle.VehicleSettings;
import pandastic.studio.models.internal.binding.ViewerHoldListener;
import pandastic.studio.models.internal.vehicle.VehicleBoardingListener;
import pandastic.studio.models.internal.vehicle.VehicleSettingsSource;
import pandastic.studio.models.internal.vehicle.VehicleVisualFactory;
import pandastic.studio.models.internal.view.ViewLoop;
// The view layer's own value type, not internal.config.ViewSettings — which declares view.yml's keys and
// is deliberately named the same. This module never names the declaration; what it reads is the snapshot.
import pandastic.studio.models.internal.view.ViewSettings;
import pandastic.studio.models.internal.view.ViewSettingsSource;
import pandastic.studio.models.internal.view.ViewerIndex;
import pandastic.studio.models.internal.view.ViewerPublisher;
import pandastic.studio.models.internal.view.ViewerSampler;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Everything the plugin owns at runtime, assembled in one place: the configuration, the rigs read from
 * disk, the two off-tick loops, the three binders a consumer reaches through the API, and the AI layer.
 *
 * <h2>Why this is not spread across the plugin class</h2>
 * The ordering constraints here are real and most of them fail silently. Configuration has to be live
 * before a solver exists, because a solver is built <em>from</em> the calibration. Rigs have to be read
 * against the configured bounds, because a clamp target has to be the same object the rig builder later
 * validates against. The model binder has to exist before the vehicle binder, because a vehicle's
 * visual is a model bound through it. And the loops have to be the <em>last</em> thing started and the
 * <em>first</em> thing stopped. Keeping that in one type makes the order reviewable rather than
 * distributed across two lifecycle methods.
 *
 * <h2>Shutdown ordering is not a tidiness concern</h2>
 * {@link #shutdown()} is the one method here that cannot be got wrong quietly, and the plugin calls it
 * as the first statement of {@code onDisable}. A plugin's classloader is closed <em>before</em> the
 * platform runs its own task cancellation, and region- and entity-scheduled repeating tasks are
 * <strong>never</strong> swept for a plugin at all — unlike main-scheduler tasks. So a task still
 * holding these classes fails on the first lazy class load after that close, during shutdown, with a
 * stack trace that points nowhere near the model that leaked it. Every mandatory hook is named in that
 * method's own documentation, with the argument for where it sits.
 *
 * <h2>One snapshot read per question, and the same value until it moves</h2>
 * The settings seams below are built once, in the constructor, and each hands out <em>the same</em>
 * value object for as long as the configuration behind it is unchanged. That is a correctness
 * requirement rather than an optimisation for at least one of them; see {@link #simulationSettings()}
 * for what happens when it is not met, and {@link SnapshotCache} for the mechanism they share.
 * Consumers are contractually required to read a source once per step rather than per value, which is
 * what stops a step straddling a reload and mixing two generations of configuration.
 */
final class ModelRuntime {

    /**
     * Where {@code animations/*.yml} is read from.
     *
     * <p>Beside {@code rigs/} rather than inside it, because the two are authored by different people:
     * a rig names bones of somebody else's {@code .bbmodel}, an animation moves them over time, and a
     * model pack may ship either without the other.
     */
    private static final String ANIMATION_DIRECTORY = "animations";

    /** Directory under the plugin's data folder that rig files are read from. */
    private static final String RIG_DIRECTORY = "rigs";

    /** Extension a rig file must carry to be picked up. */
    private static final String RIG_EXTENSION = ".yml";

    /**
     * The movement seam for a server with no NMS adapter.
     *
     * <p>Every method of {@link MovementBridge} is a declining default, so an empty implementation is
     * the complete "there is no adapter" answer rather than a stub with holes in it: it reports no
     * support for an in-place move, which routes every vehicle step through the platform's asynchronous
     * teleport, and it reports no root as client-steered, which leaves
     * {@code ClientSteeredRoots}' own type check as the authority. A vehicle therefore works on a
     * server with no adapter — it just pays a teleport per step — which is why this is a constant here
     * instead of a reason to refuse to build the layer.
     */
    private static final @NotNull MovementBridge DECLINING_MOVEMENT = new MovementBridge() {
    };

    /**
     * The rider input seam for a server with no NMS adapter.
     *
     * <p>{@link RiderInputBridge}'s own default reads {@code Player#getCurrentInput()}, which is
     * platform API rather than NMS, so this is a fully working implementation and not a degraded one.
     * The adapter exists to let a future version read the input earlier in the tick, not to make it
     * readable at all.
     */
    private static final @NotNull RiderInputBridge DECLINING_INPUT = new RiderInputBridge() {
    };

    private final @NotNull ComponentLogger logger;
    private final @NotNull ConfigService configs;
    private final @NotNull Path dataFolder;

    private final @NotNull RenderSettingsSource renderSettings;
    private final @NotNull SimulationSettingsSource simulationSettings;
    private final @NotNull DecorationSettingsSource decorationSettings;
    private final @NotNull VehicleSettingsSource vehicleSettings;

    /**
     * The published registry of every model, decoration and vehicle this plugin has in the world.
     *
     * <p>Owned here rather than by the plugin class, which is where it used to live, because its contents
     * are exactly the three binders' live handles: a registry whose lifetime was longer than theirs could
     * outlive a shutdown still naming models that are gone. {@link #shutdown()} empties it by despawning
     * every handle, so the two can only disagree if something throws, and the binders cover that too.
     */
    private final @NotNull ModelManagerImpl modelManager = new ModelManagerImpl();

    /**
     * The published registry of every third-party rider-HUD element.
     *
     * <p>Owned here for the reason {@link #modelManager} is: its contents are other plugins' objects,
     * resolved from other plugins' classloaders, and {@link #shutdown()} has to be able to empty it. A
     * registry whose lifetime outlived this runtime would still be listing elements from plugins that are
     * themselves being unloaded — which is the hazard {@code onDisable} calls {@code shutdown()} first
     * for.
     *
     * <p>The element ceiling is read from the live snapshot per registration rather than captured, so the
     * key stays hot-reloadable; see {@link VehicleHudRegistryImpl}.
     */
    private final @NotNull VehicleHudRegistryImpl hudElements;

    private final @NotNull SimulationLoop loop;
    private final @NotNull DecorationDriverLoop drivers;

    /**
     * The per-viewer culler's loop, and the index the platform samplers fill for it.
     *
     * <p>The third off-tick loop, and the only one that <em>reduces</em> the work the other two do: its
     * pass ends by taking every model no viewer holds off the simulation loop. It is built here, after
     * the two loops it depends on knowing about and before the binders, because it reads the binders'
     * own live collections rather than keeping a registry — see
     * {@link pandastic.studio.models.internal.view.CullableModelSource}.
     */
    private final @NotNull ViewLoop view;

    private final @NotNull ViewerIndex viewers;
    private final @NotNull ViewerPublisher viewerSampler;

    private final @NotNull ModelBinderImpl models;
    private final @NotNull DecorationBinderImpl decorations;
    private final @NotNull VehicleBinderImpl vehicles;

    /**
     * The boss layer: every creature this server is fighting as a boss.
     *
     * <p>A <em>dependent</em> of the model binder, exactly as the vehicle binder is, and for the same
     * reason: a boss's visual is a {@link pandastic.studio.models.api.binding.RiggedModel} that binder
     * handed out, and so is every modelled projectile's carrier and every summon's model. That is what
     * fixes its position in {@link #shutdown()} — before the three {@code despawnAll()} calls, not after.
     *
     * <p>Held rather than created on demand because it owns three things a bind cannot re-create: the
     * per-creature registry the two listeners resolve a hit through, the shutdown latch that refuses a
     * bind once the plugin is disabling, and the fault counters. It is never absent — the boss layer
     * needs no NMS adapter, since its own health pool is this plugin's arithmetic rather than the
     * platform's attribute, and a server with no adapter loses only a summon's ability to carry a plan.
     */
    private final @NotNull BossRuntime bosses;
    private final @NotNull AiRuntime ai;

    /**
     * The input layer: where every rider's keys and actions are observed and published.
     *
     * <p>Held so that {@link #shutdown()} can stop it. That is not housekeeping: it registers a
     * Bukkit listener and, when this server has an adapter, a handler on every player's connection,
     * and a capture source left running after the classloader closes fails on its first lazy class
     * load — the same hazard the two loops carry and the reason they are stopped first.
     */
    private final @NotNull InputRuntime inputs;
    private final @NotNull RigFactory rigFactory;

    private final @NotNull Map<String, Rig> rigs = new ConcurrentHashMap<>();

    /**
     * Every pose animation loaded from {@code animations/}.
     *
     * <p>Volatile and replaced wholesale, rather than a concurrent map filled in place: a load is
     * all-or-nothing per pass, and a reader asking "how long is this animation" during a reload should
     * see the previous pass or the next one and never a half-filled registry. The same discipline the
     * configuration snapshot follows, for the same reason, and cheaper here because an animation is read
     * far less often than a snapshot.
     *
     * <p>Loaded <strong>after</strong> the rigs, and that order is load-bearing rather than tidy: the
     * rig-dependent checks — an animation naming a bone its rig does not declare, an {@code add} track on
     * a bone the gait also writes, a {@code model:} assertion that disagrees — are performed against
     * whatever rigs are loaded at the time, so a pass that ran first would skip every one of them and
     * report a clean load for files that are wrong.
     */
    private volatile @NotNull PoseAnimationLibrary animations = PoseAnimationLibrary.EMPTY;

    /**
     * The seam every bound model, decoration and vehicle visual reads {@link #animations} and
     * {@code animation.yml}'s concurrency ceiling through.
     *
     * <p>A field rather than a lambda built inline at each binder, so that all three binders demonstrably
     * read one source: a second lambda over the same two expressions would be a second answer that could
     * drift the moment either expression changed. Both reads are deliberately fresh — the library because
     * a {@code /imreload} that loaded a new animation has to reach a model bound an hour ago, and the
     * ceiling because lowering it must affect the next play rather than kill one already running.
     */
    private final @NotNull PoseAnimationSource animationSource = new PoseAnimationSource() {

        @Override
        public @NotNull PoseAnimationLibrary library() {
            return ModelRuntime.this.animations;
        }

        @Override
        public int maxConcurrentAnimations() {
            return ModelRuntime.this.configs.snapshot().animationBounds().maxConcurrentAnimations();
        }

        @Override
        public @NotNull String toString() {
            return "ModelRuntime.animationSource[" + ModelRuntime.this.animations + "]";
        }
    };

    /** Guarded by {@code this}. See {@link #shutdown()} for why a latch rather than nothing. */
    private boolean stopped;

    /**
     * Assembles the runtime against the real server.
     *
     * <p>A static factory rather than a constructor because the platform has to be reached in two
     * passes: the render seam is read out of the configuration, and three of the factories below —
     * anchors, decoration anchors and the rig validator — are built <em>from</em> that seam. A
     * constructor cannot produce a value and then use it to build its own arguments, and building the
     * render seam twice would hand the renderer and the validator two different objects describing the
     * same configuration.
     *
     * <p>Nothing is started here. A caller that decides not to enable has nothing to unwind.
     *
     * @param plugin the plugin whose data folder, schedulers and logger this runtime uses
     * @return the assembled runtime
     */
    static @NotNull ModelRuntime create(@NotNull Plugin plugin) {
        Objects.requireNonNull(plugin, "plugin");
        final ComponentLogger logger = plugin.getComponentLogger();

        // 1. Configuration, before anything that is built from a configured value. Blocking on the
        //    first load is deliberate: the plugin should not enable on defaults while a load it could
        //    have waited for completes behind it.
        final ConfigService configs = ConfigService.create(plugin);
        report(logger, configs, configs.reloadNow(), "Loaded");

        // 2. The render seam, because the three factories below are built from it.
        final RenderSettingsSource renderSettings = renderSource(configs);
        final AttackTracker attacks = new AttackTracker();
        Bukkit.getPluginManager().registerEvents(attacks, plugin);

        // 3. The NMS adapter, or the reason there is none. Resolved before the AI layer, which is the
        //    only thing that cannot be built without one, and before the vehicle hosts, which can.
        final NmsBridgeResolution nms = NmsBridgeLookup.resolve(Bukkit.getMinecraftVersion());
        final NmsBridge bridge = nms.bridge();

        // Said out loud, because the alternative is what happened on a real server: a vehicle that
        // would not climb a block, and nothing anywhere saying why. supportsLocalMove() is read in six
        // places and was logged in none, so an unresolved mapping was indistinguishable from a
        // misconfigured step height - and the two have nothing in common to try.
        //
        // The adapter's own toString() carries the answer and the reason, which is why the capability
        // is reported rather than merely its presence. A warning when it is missing, because a
        // ground vehicle silently stops climbing and the operator's step height stops meaning
        // anything; info when it is there, next to the other capability lines start() prints.
        if (bridge == null) {
            logger.warn(Component.text("In-place vehicle movement is unavailable: this server has no"
                    + " NMS adapter, so every vehicle step goes through the asynchronous teleport and"
                    + " no vehicle climbs a step, whatever its step height says. " + nms.describe(),
                    NamedTextColor.YELLOW));
        } else if (bridge.movement().supportsLocalMove()) {
            logger.info(Component.text("Vehicle movement: in-place, so steps are climbed — "
                    + bridge.movement()));
        } else {
            logger.warn(Component.text("In-place vehicle movement did not resolve on this server, so"
                    + " no vehicle climbs a step whatever its step height says — "
                    + bridge.movement(), NamedTextColor.YELLOW));
        }

        // 4. The input layer. Like the AI layer it never refuses: the movement half is platform API,
        //    so a server with no adapter still observes and publishes every rider's keys and loses only
        //    the ability to suppress one. Built before the vehicle hosts because the vehicle binder is
        //    given its controller.
        final InputRuntime inputs = InputRuntime.create(
                plugin, logger, SimulationClock.SYSTEM, configs::input, bridge);

        // 5. The AI layer. Never refuses: a server with no adapter gets a runtime whose service is
        //    empty and whose reason start() logs once.
        final AiRuntime ai = AiRuntime.create(plugin, nms, aiSource(configs),
                (message, failure) -> logger.error(Component.text(message, NamedTextColor.RED),
                        failure));

        final ModelRuntime runtime = new ModelRuntime(
                logger,
                configs,
                plugin.getDataFolder().toPath(),
                renderSettings,
                new AsyncSimulationScheduler(plugin),
                new ComponentSimulationLogger(logger),
                SimulationClock.SYSTEM,
                AnchorFactory.entities(plugin, renderSettings, attacks),
                DecorationAnchorFactory.worlds(plugin, renderSettings),
                VehicleHostFactory.entities(plugin,
                        bridge == null ? DECLINING_MOVEMENT : bridge.movement(),
                        bridge == null ? DECLINING_INPUT : bridge.riderInput()),
                // No bridge of any kind: a boss's health pool is this plugin's own arithmetic and the
                // three writes a bind makes — knockback resistance, both invulnerability windows — are
                // plain platform API, which is the whole reason this layer enables on every server.
                BossHostFactory.entities(plugin),
                RigBindValidator.renderer(renderSettings),
                // Rigs with conventional limb names receive the configured walk cycle; decorative rigs
                // still return null and retain their physics-only behaviour.
                new DerivedLocomotionStageSource(configs),
                ai,
                inputs,
                // The viewer sampler is the only platform-bound part of the view layer, so it is the
                // only part this factory has to supply. Its index belongs to the runtime, which is why
                // the sampler is built from one the constructor hands back rather than owning its own;
                // see the two-pass note above, which this is the second instance of.
                ViewerSampling.plugin(plugin, configs));

        // Right-clicking a vehicle boards it.
        //
        // Here rather than beside the AttackTracker above, because the thing it needs is the
        // vehicle binder, and that is built inside the constructor this call just ran. And here
        // rather than inside the constructor, because this class takes no Plugin on purpose -
        // that is what lets a test build a whole runtime with no server, and registering an
        // event from a constructor would end it.
        //
        // The switch is read from the live snapshot on every click rather than captured, so
        // /imreload reaches it; see the listener's own note on why that is a supplier.
        Bukkit.getPluginManager().registerEvents(
                new VehicleBoardingListener(runtime.vehicles(),
                        () -> configs.snapshot().vehicle().boardOnRightClick()),
                plugin);

        // Here for the same two reasons: it needs the registry the constructor just built, and it
        // registers an event, which a constructor this class deliberately keeps server-free may not.
        // It is the only half of a per-viewer bone hold's lifetime that an event can answer; the
        // render layer forgets a viewer it can no longer see without being told.
        Bukkit.getPluginManager().registerEvents(
                new ViewerHoldListener(runtime.modelManager()), plugin);

        // The boss layer's two listeners, here for the same two reasons again: each needs the registry
        // the constructor just built, and a constructor this class keeps server-free may not register an
        // event.
        //
        // Both are *required* rather than optional, and that is worth saying because neither is a
        // convenience. Without the damage listener a boss's own health pool is never charged and its
        // creature takes platform damage straight to its vanilla health — so the first sword hit either
        // does nothing or kills it outright, and none of boss.yml's scaling, attribution or arena
        // reasoning is reachable. Without the projectile listener a vanilla projectile a boss launched
        // never reports what it struck, so an AttackEffect's onHit is never called and the slot it
        // occupies is freed only by its lifetime elapsing.
        //
        // Registered after the runtime exists and before start(), so no boss can be bound — and
        // therefore no damage can be attributed — while either handler is absent.
        Bukkit.getPluginManager().registerEvents(runtime.bosses().listener(), plugin);
        Bukkit.getPluginManager().registerEvents(runtime.bosses().projectileListener(), plugin);

        return runtime;
    }

    /**
     * How a {@link ViewerSampler} is built once the index it publishes into exists.
     *
     * <p>A function rather than a finished object because the index is the runtime's: handing the
     * constructor a sampler that already owned one would give the culler a second, empty index and a
     * server on which nothing is ever visible. The pairing has to happen inside the constructor, and this
     * is the narrowest shape that lets the platform decide <em>which</em> publisher without deciding what
     * it publishes into.
     */
    @FunctionalInterface
    interface ViewerSampling {

        /** Builds the publisher that fills {@code index}. */
        @NotNull ViewerPublisher samplerFor(@NotNull ViewerIndex index);

        /** The real one: a repeating task per player, on that player's own scheduler. */
        static @NotNull ViewerSampling plugin(
                @NotNull Plugin plugin,
                @NotNull ConfigService configs
        ) {
            Objects.requireNonNull(plugin, "plugin");
            Objects.requireNonNull(configs, "configs");
            // configs::view satisfies the view layer's source directly and allocation-free, because the
            // snapshot stores that value whole — the same property binding() and clips() have, and the
            // reason none of the three needs the memoisation simulationSource(...) does.
            return index -> new ViewerSampler(plugin, SimulationClock.SYSTEM, configs::view, index);
        }

        /** A runtime with no platform under it. See {@link ViewerPublisher#NONE}. */
        static @NotNull ViewerSampling none() {
            return index -> ViewerPublisher.NONE;
        }
    }

    /**
     * Assembles the runtime over explicit seams.
     *
     * <p>Every parameter is something only the platform can supply, which is the whole reason the list
     * is this long: the layers themselves deal in anchors, hosts, schedulers and clocks rather than in
     * entities, worlds and {@code Plugin}, so this is the one place the two meet. It is consequently
     * also the only seam a test needs — the entire object graph below, including the order it is built
     * in and the order it is torn down in, is exercisable with no server anywhere.
     *
     * <p>The loops are built but <strong>not started</strong>; see {@link #start()}.
     *
     * @param logger            where every lifecycle message goes
     * @param configs           the live configuration. Already loaded: a caller that wants the files
     *                          read has called {@link ConfigService#reloadNow()} first, because
     *                          reporting the outcome needs a logger and that is the caller's
     * @param dataFolder        the plugin's data folder, under which {@code rigs/} is read
     * @param renderSettings    where the render layer reads its settings, and what the anchor factories
     *                          and the validator were built from
     * @param scheduler         where both off-tick repeating tasks come from
     * @param simulationLogger  where a simulation or control step that threw is reported
     * @param clock             the monotonic clock the ambient field's phase and every vehicle step are
     *                          measured against
     * @param anchors           how an entity becomes something the binding layer may read
     * @param decorationAnchors how a world becomes something a decoration may stand in
     * @param hosts             how an entity becomes something the vehicle layer may drive
     * @param bossHosts         how a creature becomes something the boss layer may step. Separate from
     *                          {@code hosts} because the two answer different questions about different
     *                          entities: a vehicle host owns a root's movement, a boss host owns a
     *                          creature's step, its knockback resistance and its kill
     * @param validator         the offline rig check every binder runs before it hands out a handle
     * @param locomotion        the walk cycle for a rig, or {@link LocomotionStageSource#NONE}
     * @param ai                the AI layer, or the reason there is none
     * @param inputs            the input layer, where every rider's keys are observed
     * @param viewerSampling    how players become entries in the view index. The one platform-bound part
     *                          of the view layer; {@link ViewerSampling#none()} for a runtime with no
     *                          server under it, which culls against an empty index and therefore treats
     *                          every model as unseen
     */
    ModelRuntime(
            @NotNull ComponentLogger logger,
            @NotNull ConfigService configs,
            @NotNull Path dataFolder,
            @NotNull RenderSettingsSource renderSettings,
            @NotNull SimulationScheduler scheduler,
            @NotNull SimulationLogger simulationLogger,
            @NotNull SimulationClock clock,
            @NotNull AnchorFactory anchors,
            @NotNull DecorationAnchorFactory decorationAnchors,
            @NotNull VehicleHostFactory hosts,
            @NotNull BossHostFactory bossHosts,
            @NotNull RigBindValidator validator,
            @NotNull LocomotionStageSource locomotion,
            @NotNull AiRuntime ai,
            @NotNull InputRuntime inputs,
            @NotNull ViewerSampling viewerSampling
    ) {
        this.logger = Objects.requireNonNull(logger, "logger");
        this.configs = Objects.requireNonNull(configs, "configs");
        this.dataFolder = Objects.requireNonNull(dataFolder, "dataFolder");
        this.renderSettings = Objects.requireNonNull(renderSettings, "renderSettings");
        this.ai = Objects.requireNonNull(ai, "ai");
        this.inputs = Objects.requireNonNull(inputs, "inputs");

        // The remaining seams are pure functions of the configuration, so they are built here rather
        // than demanded of a caller. Each is memoised against the live snapshot; see SnapshotCache.
        this.simulationSettings = simulationSource(configs);
        this.decorationSettings = decorationSource(configs);
        this.vehicleSettings = vehicleSource(configs);

        // 1. The two off-tick loops, before anything that registers with them. Both are server-wide and
        //    both are stopped first on the way out.
        this.loop = new SimulationLoop(scheduler, simulationLogger, this.simulationSettings);
        this.drivers = new DecorationDriverLoop(
                scheduler, clock, this.decorationSettings, this.simulationSettings);

        //    The third loop, and the index it decides from. configs::view satisfies the view layer's
        //    source directly and allocation-free, because the snapshot stores that value whole.
        this.viewers = new ViewerIndex();
        this.viewerSampler = Objects.requireNonNull(
                Objects.requireNonNull(viewerSampling, "viewerSampling").samplerFor(this.viewers),
                "viewerSampling.samplerFor");
        final ViewSettingsSource viewSettings = configs::view;
        this.view = new ViewLoop(scheduler, clock, simulationLogger, viewSettings, this.viewers);

        // 2. The binders. The model binder comes before the vehicle binder and that is not cosmetic: a
        //    vehicle's visual is a model bound through VehicleVisualFactory.binding(ModelBinder), so the
        //    vehicle layer is built *on* the binding layer and cannot be constructed before it. It is
        //    also why the two are torn down in the opposite order; see shutdown().
        // configs::clips satisfies the clip layer's source directly and allocation-free, because the
        // snapshot stores that value whole — the same property view() and binding() have, and the
        // reason none of the three needs the memoisation simulationSource(...) does.
        // The animation source goes to both binders, which is what makes a loaded animations/*.yml
        // reachable from a model at all: without it every model carries PoseAnimationSource.NONE and
        // playPoseAnimation is refused by the library lookup on every name. A vehicle's visual is a model
        // this binder hands out, so it inherits the same source and needs no third wiring site.
        this.models = new ModelBinderImpl(anchors, this.loop, this.simulationSettings,
                configs::binding, validator, locomotion, configs::clips, this.animationSource,
                this.modelManager);
        this.decorations = new DecorationBinderImpl(decorationAnchors, this.loop, this.drivers,
                this.simulationSettings, validator, this.animationSource, this.modelManager);
        // The seat chart goes to the component logger rather than through the simulation logger: it is
        // an operator-facing report about a rig, not a diagnostic about a step that threw, and its
        // colour is how it says which seats nobody can sit on.
        // The input layer is handed in rather than defaulted: VehicleBinderImpl's shorter constructor
        // falls back to RiderInputSource.fromHost, which carries the seven movement flags and nothing
        // else. That fallback is honest for a server with no input layer, but this one has one, and a
        // vehicle built on the fallback can never see an action input or answer a combination — so the
        // whole published input api would be unreachable from the one place that most wants it.
        // The consumer's VehicleController is handed the input layer's own fault policy, built from
        // input.yml's two fault keys. A controller is consumer code reacting to rider input from inside
        // a scheduled body, which is exactly the situation those keys describe, so it is contained,
        // throttled and eventually detached by one policy rather than by a second one that could drift.
        // A second *instance* of that policy is correct: the counters are keyed by what failed, and a
        // controller and an input binding are never the same thing.
        // The element ceiling is a supplier over the live snapshot rather than a figure read now: a
        // registration is rare and hot-reloadable, so asking per registration is both cheap and the only
        // way hud.maxElements can take effect without a restart.
        this.hudElements = new VehicleHudRegistryImpl(
                () -> configs.snapshot().vehicle().hud().maxElements());
        this.vehicles = new VehicleBinderImpl(hosts, VehicleVisualFactory.binding(this.models),
                this.vehicleSettings, clock, simulationLogger,
                SeatChartSink.component(logger), this.modelManager,
                RiderInputSource.of(this.inputs.controller()),
                InputFaultSink.throttled(configs::input, clock,
                        (message, failure) -> logger.error(
                                Component.text(message, NamedTextColor.RED), failure)),
                this.hudElements);

        // 3. The boss layer, after the binders because it is built on two of them and on the view index.
        //
        //    The roster reads the *existing* per-viewer position index rather than scanning a world: who
        //    is in an arena is a question the view layer already answers every sampleIntervalTicks, so a
        //    second scan would be a second answer that could disagree with the one the culler uses — and
        //    it would be a world read from the boss's own off-region step, which is not legal.
        //
        //    The model binder is handed in so a modelled projectile's carrier and a summon can carry a
        //    rig; the AI service so a summon can carry a plan, which is the one capability here that a
        //    server with no adapter loses; and the registry so a boss is published beside every other
        //    model this plugin has in the world. The pause factory is the AI layer's, because a pause is
        //    four things and three of them are a brain's — see internal.ai.CreatureAiPause.
        //
        //    configs::boss satisfies the source directly and allocation-free, because the snapshot stores
        //    that value whole — the property view(), binding() and clips() have, and the reason it needs
        //    none of the memoisation simulationSource(...) does.
        this.bosses = new BossRuntime(
                Objects.requireNonNull(bossHosts, "bossHosts"),
                new ArenaRoster(this.viewers),
                configs::boss,
                new BossFaults(
                        (message, failure) -> logger.error(
                                Component.text(message, NamedTextColor.RED), failure),
                        configs::boss,
                        clock::nanoTime),
                this.ai.bossPauses(),
                this.models,
                this.ai.creatureAi().orElse(null),
                this.modelManager);

        // 4. The culler's model sources, once the binders exist. Two and not three: a vehicle's visual is
        //    a model the model binder handed out, so it is already in the first of these — and a vehicle
        //    root is a platform entity the server tracks on its own terms, which is not ours to cull.
        //    Each binder's own membership is the authority rather than a registry here; see
        //    CullableModelSource for why a second copy of it would drift.
        this.view.addSource(this.models::boundModels);
        this.view.addSource(this.decorations::boundDecorations);

        this.rigFactory = RigFactory.of(this::rigs, ModelBoneSource.renderer(), this::rigLoadSettings);
        loadRigs();
        // After the rigs, always: every rig-dependent check an animation gets is performed against what
        // is loaded at the time, so the other order reports a clean load for files that name bones no rig
        // declares.
        loadAnimations();
    }

    /**
     * Starts both off-tick loops, and says once what this server can and cannot do.
     *
     * <p>Nothing is simulated until a model, a decoration or a vehicle registers with them: starting
     * them is dispatching two empty repeating tasks, which is cheap and is what makes a later bind a
     * pure registration rather than a scheduling decision.
     *
     * <p>The order between the two does not matter — they share nothing and neither drives the other —
     * but both have to be running before the first bind, and a reader looking for the symmetry with
     * {@link #shutdown()} should find it here.
     *
     * <p>Five capability lines go out from here — the cadence, the culling,
     * {@link #sayWhatAVehicleMayJump() what a vehicle may jump},
     * {@link #sayWhatMayBeFlown() what may be flown} and what a boss may field — and each one is a figure
     * an operator checks against before believing anything else about its layer. A sixth, in-place vehicle
     * movement, is said by {@link #create(Plugin)} because it is resolved there.
     */
    void start() {
        this.loop.start();
        this.drivers.start();

        // The samplers before the pass, and that order is the one thing here that matters: a pass over
        // an empty index decides that every model is held by nobody and suspends all of them. The next
        // pass repairs it, so this is a visible stutter rather than a fault — which is exactly the kind
        // of thing that survives review by not being noticed.
        this.viewerSampler.start();
        this.view.start();

        // Says its own capability line, including the sentence naming what a server without an adapter
        // loses, so there is nothing to report about it here.
        this.inputs.start();

        final EmissionCadence cadence = this.simulationSettings.current().cadence();
        this.logger.info(Component.text("Simulating at " + this.loop.simulationHz()
                + " Hz, emitting at " + cadence.emissionHz() + " Hz with a "
                + cadence.interpolationTicks() + "-tick interpolation window"));

        final ViewSettings culling = this.configs.view();
        this.logger.info(Component.text("Culling per viewer every " + culling.sampleIntervalTicks()
                + " tick(s) within " + culling.viewRangeBlocks() + " blocks, omnidirectional inside "
                + culling.nearRadiusBlocks() + "; a model no viewer holds is not simulated"));

        sayWhatAVehicleMayJump();
        sayWhatMayBeFlown();

        // The fifth capability line, and the jump line's own argument for existing: the figure that
        // bounds a boss fight's per-step cost is the PRODUCT of a boss.yml key and an ai.yml key, so no
        // single key an operator opens says what a boss may field. The boss layer says its own sentence,
        // because the product is its arithmetic; the sensor ceiling is passed in because it is the AI
        // layer's key and reading it here is how the two files meet in one line rather than in neither.
        this.logger.info(Component.text(
                this.bosses.sayWhatABossMayField(this.configs.snapshot().aiBounds().maxSensors())));

        // Logged once, and as a warning rather than an error: the rendering pipeline does not need NMS,
        // so this is a reduced feature set rather than a fault. An operator asking why the AI service is
        // absent has no other way to find out which adapters were passed over and why.
        if (this.ai.creatureAi().isEmpty()) {
            this.logger.warn(Component.text(this.ai.unavailableReason(), NamedTextColor.YELLOW));
        }
    }

    /**
     * Says once, at enable, how far a vehicle on this server may launch itself off a ramp.
     *
     * <h2>Why a capability line and not a key an operator can read back</h2>
     * The launch is the product of <em>four</em> keys in {@code vehicle.yml} and one decision in a
     * plugin's own file, which is why no single key an operator opens says what a vehicle may do:
     * {@code terrain.maxLaunchEfficiency} is a <em>fraction</em>, and the figure that matters — the
     * upward blocks per tick, which is what the platform's own velocity ceiling is measured against — is
     * that fraction times the sine of the steepest grade a block grid expresses times the speed, the
     * boost and the heat multiplier. The same argument the in-place movement line is there for: a
     * capability nobody states is one an operator cannot tell from a misconfiguration, and the two have
     * nothing in common to try.
     *
     * <p>The figure comes from {@link ConfigMapper#worstLaunchBlocksPerTick}, which is also what
     * {@code checkLaunchAgainstUnsafeVelocity} refuses a file by, so this line and that complaint cannot
     * describe different servers. The trigonometry inside it is the published
     * {@code TerrainResponse.launchSpeedBlocksPerTick} — the same call the solver makes.
     *
     * <h2>Both halves, because either alone is misleading</h2>
     * The ceiling is what a <em>plugin's</em> profile is refused against: a consumer asking for more than
     * it does not get a weaker jump, it does not get a vehicle at all. The ground default is what a
     * vehicle whose plugin says nothing about terrain inherits, and it ships at zero — so the common
     * reading of this line is "jumping is permitted and nothing inherits it", which is exactly the state
     * an operator trying the feature on their own terrain needs to recognise.
     */
    private void sayWhatAVehicleMayJump() {
        final VehicleSettings vehicles = this.vehicleSettings.current();
        final VehicleBounds limits = vehicles.bounds();
        final float ceiling = limits.terrain().maxLaunchEfficiency();
        if (ceiling == 0F) {
            // Not a warning: an operator who set it to zero meant it, and a server that permits no
            // jumping is as valid as one that permits no drifting. What the line has to carry is the
            // consequence that is easy to be surprised by, which is that the refusal is wholesale.
            this.logger.info(Component.text("Vehicle launches: forbidden —"
                    + " terrain.maxLaunchEfficiency is 0, so a profile asking to redirect any of its"
                    + " speed upward off a ramp is refused by name and the plugin that asked does not"
                    + " spawn that vehicle at all"));
            return;
        }
        final float worst = ConfigMapper.worstLaunchBlocksPerTick(ceiling,
                limits.maxSpeedBlocksPerTick(), limits.maxBoostMultiplier(),
                limits.motor().maxSpeedMultiplier());
        final float inherited = vehicles.terrainDefaults().ground().launchEfficiency();
        this.logger.info(Component.text("Vehicle launches: at most " + worst
                + " block(s) per tick upward, which is terrain.maxLaunchEfficiency " + ceiling
                + " off the steepest grade a block grid expresses at this file's own speed, boost and"
                + " heat ceilings; a ground vehicle whose own plugin declares no terrain response "
                + (inherited == 0F
                        ? "does not jump, because terrain.groundLaunchEfficiency is 0"
                        : "redirects " + inherited + " of its speed, from"
                                + " terrain.groundLaunchEfficiency")));
    }

    /**
     * Says once, at enable, how briskly anything on this server may be flown.
     *
     * <h2>Why this one needs a line even though every figure in it is a single key</h2>
     * Not because the arithmetic is hidden — unlike the launch, each of these four ceilings means exactly
     * what it says — but because <strong>nothing inherits them</strong>, and that is the half an operator
     * who has just turned the keys up cannot see. There is no {@code flight.<kind>*} default: a
     * {@code FLYER} whose plugin declares no {@link pandastic.studio.models.api.vehicle.FlightResponse}
     * does not fly, however permissive this file is, because flight is a regime a plugin opts into rather
     * than a coefficient a kind receives. An operator who set the ceilings and saw nothing change would
     * otherwise have no way to tell that from a misconfiguration, which is the same argument the in-place
     * movement line and the jump line are both there for.
     *
     * <p>Both halves, for {@link #sayWhatAVehicleMayJump()}'s reason: the ceiling is what a plugin's
     * profile is refused against — a consumer asking for more does not get a gentler aeroplane, it does
     * not get a vehicle at all — and the sentence about inheritance is the state a reader needs to
     * recognise.
     */
    private void sayWhatMayBeFlown() {
        final FlightBounds limits = this.vehicleSettings.current().bounds().flight();
        if (limits.maxPitchRateDegreesPerTick() == 0F && limits.maxRollRateDegreesPerTick() == 0F) {
            // Not a warning, for the jump line's reason: a server that flies nothing is as valid as one
            // that forbids drifting. Both axes, because either alone leaves an aircraft that cannot be
            // flown rather than one that is not permitted — and a profile with one of them set is still
            // refused by name on whichever it asked for.
            this.logger.info(Component.text("Vehicle flight: forbidden —"
                    + " flight.maxPitchRateDegreesPerTick and flight.maxRollRateDegreesPerTick are both"
                    + " 0, so a profile carrying a FlightResponse is refused by name and the plugin that"
                    + " asked does not spawn that vehicle at all"));
            return;
        }
        this.logger.info(Component.text("Vehicle flight: at most "
                + limits.maxPitchRateDegreesPerTick() + " degree(s) of pitch and "
                + limits.maxRollRateDegreesPerTick() + " of roll per tick, a dive worth at most "
                + limits.maxSpeedCouplingBlocksPerTickSquared()
                + " block(s) per tick squared and a stall sinking at most "
                + limits.maxStallSinkBlocksPerTick()
                + "; nothing inherits any of it — a flyer whose own plugin declares no FlightResponse is"
                + " driven rather than flown, because flight is a regime a plugin opts into"));
    }

    /**
     * Stops everything this plugin scheduled, and must be the first thing {@code onDisable} does.
     *
     * <h2>The order, and the argument for each position</h2>
     * <ol>
     *   <li><strong>The simulation loop, then the decoration driver loop.</strong> Both are off-tick
     *       repeating tasks, and stopping them first is what makes every step below happen with nothing
     *       concurrently stepping a simulation or publishing a driver. Torn down in the opposite order
     *       they would be reading registries that are being emptied underneath them — not a crash,
     *       because every registration is checked inside the pass, but a pass that writes poses for
     *       models that are being released.</li>
     *   <li><strong>Bosses, then vehicles, then decorations, then models</strong> — the reverse of the
     *       order they were constructed in. A vehicle's visual is a model handed out by the model binder,
     *       so a vehicle is a dependent of it: tearing the models down first would leave every vehicle's
     *       teardown running against a visual that is already gone. That is survivable, because a
     *       despawn is idempotent, and it is still the wrong direction — a dependent goes before the
     *       thing it was built on, and then each layer only has to sweep what nobody else owns. A boss is
     *       the same shape and one step further out: its visual, every modelled projectile's carrier and
     *       every summon's model all came from that same binder, so it goes first of the four.</li>
     *   <li><strong>The AI layer last.</strong> It shares no task, no registry and no handle with the
     *       five above, so its position is not what makes the tasks safe — every one of its sensor
     *       tasks is cancelled synchronously by its own uninstall whenever that happens. It goes last so
     *       that the sequence reads in one direction, "stop stepping, remove from the world, stop
     *       deciding", and so that a behaviour body mid-flight on a region thread can only ever observe
     *       handles that are already gone. Every handle answers a call after its teardown as a no-op,
     *       which is exactly the state that is safe to be seen in.</li>
     *   <li><strong>The rigs.</strong> Pure data, so this is only release; it is last because a
     *       teardown above is still entitled to name the rig it was driving in a message.</li>
     * </ol>
     *
     * <h2>Why the latch</h2>
     * Every hook below is individually idempotent, so a second call would be harmless rather than
     * wrong. The latch is what makes it also silent and free: a double disable — or a plugin manager
     * that disables an already-disabled plugin — should not produce a second summary line claiming to
     * have torn down nothing. It is <em>not</em> a guard against the sequence failing partway: nothing
     * in it throws, because each binder isolates its own handles' failures.
     */
    synchronized void shutdown() {
        if (this.stopped) {
            return;
        }
        this.stopped = true;

        // 1. Nothing may still be stepping. The view loop with them, and before the three despawnAll()
        //    calls below: a pass in flight writes a model's viewport and its stepping flag, and a pass
        //    that landed on a handle mid-teardown would be deciding visibility for a model that is
        //    already gone. Its own per-player samplers go with it, because an entity-scheduled repeating
        //    task is never swept for a plugin and a live one fails on its first class load after the
        //    classloader closes — which is why this is here and not after the world is emptied.
        this.loop.stop();
        this.drivers.stop();
        this.view.stop();
        final int stoppedSamplers = this.viewerSampler.stop();

        // 2. The input layer, before the world rather than after it. Stopping it closes every binding,
        //    and a binding is a consumer's handler: it may touch a vehicle, and it can be dispatched
        //    from a connection thread, so leaving it live while the three despawnAll() calls below empty
        //    the world is the one ordering here that could hand a handler a half-torn-down vehicle.
        final int closedBindings = this.inputs.shutdown();

        // 3. The world, in the reverse of construction order.
        //
        //    Bosses first, and for the vehicle's own reason read one layer out: a boss's visual, every
        //    modelled projectile's carrier and every summon's model are all models the model binder
        //    handed out, so a boss is a dependent of it — and of the AI layer below, since a summon may
        //    carry a plan. Tearing the models down first would leave each boss's teardown releasing a
        //    visual that is already gone, which is survivable (a despawn is idempotent) and is still the
        //    wrong direction. It also matters that this happens before the AI layer: a boss that is
        //    paused has a brain hold taken out on it, and the release is part of its teardown.
        final int stoppedBosses = this.bosses.shutdown();
        final int stoppedVehicles = this.vehicles.despawnAll();
        final int stoppedDecorations = this.decorations.despawnAll();
        final int stoppedModels = this.models.despawnAll();

        // 4. The AI layer.
        final int uninstalled = this.ai.shutdown();

        // 5. State. The HUD registry with it, and that is not housekeeping either: every entry is another
        //    plugin's object resolved from another plugin's classloader, and a registry that outlived this
        //    runtime would be listing elements from plugins that are themselves being unloaded. A
        //    well-behaved consumer calls unregisterAll from its own onDisable, which is the api's stated
        //    obligation — this is what covers the one that does not, and the plugin-disable order that
        //    puts us first.
        final int droppedElements = this.hudElements.clear();
        this.rigs.clear();
        // Pure data, like the rigs, and released for the same reason: a teardown above is entitled to
        // name what it was playing in a message, so this is last.
        this.animations = PoseAnimationLibrary.EMPTY;

        this.logger.info(Component.text("Stopped: " + stoppedModels + " model(s), "
                + stoppedDecorations + " decoration(s), " + stoppedVehicles + " vehicle(s), "
                + stoppedBosses + " boss(es), "
                + uninstalled + " AI installation(s), " + closedBindings + " input binding(s), "
                + stoppedSamplers + " viewer sampler(s), " + droppedElements + " HUD element(s)"));
    }

    /** Whether {@link #shutdown()} has run. */
    synchronized boolean isStopped() {
        return this.stopped;
    }

    /**
     * The registry every bound model, decoration and vehicle is published in.
     *
     * <p>Part of the api, unlike the two loops below it: a consumer asking what this server has in the
     * world is asking something it cannot work out for itself, and reading this changes nothing.
     */
    @NotNull ModelManager modelManager() {
        return this.modelManager;
    }

    /**
     * Every pose animation this server loaded.
     *
     * <p>One volatile read of an immutable registry, so it is safe from any thread and from inside a
     * simulation step.
     *
     * <p>Reachable from a model, through {@link #animationSource}: both binders are handed that seam, so
     * every {@code RiggedModel}, every {@code Decoration} and — by routing to its visual — every
     * {@code Vehicle} answers the two published readers for real and plays what is loaded here. The
     * <strong>rotate</strong> channel and the two stepped ones reach the client;
     * {@code PoseChannel.SCALE} and {@code PoseChannel.TINT} are computed by nothing rather than
     * neutralised by something, which {@code AnimationStage} states and
     * {@code docs/pose-animations.md} names as later phases.
     *
     * <p>Loading is also what makes a malformed file an operator's problem at the moment they write it:
     * every file in {@code animations/} is parsed and checked against {@code animation.yml}'s four
     * ceilings, {@code render.yml}'s emission rate and the loaded rigs, and every diagnostic reaches the
     * console at enable and on {@code /imreload}.
     */
    @NotNull PoseAnimationLibrary animations() {
        return this.animations;
    }

    /**
     * The boss layer, which is both this plugin's {@code BossBinder} and the owner of the two listeners.
     *
     * <p>Part of the api, like {@link #modelManager()} and the three binders: a consumer cannot build one,
     * because binding a boss needs the arena roster the view layer maintains and the registry the damage
     * listener resolves a hit through.
     */
    @NotNull BossRuntime bosses() {
        return this.bosses;
    }

    /** The loop every simulation is driven from. */
    @NotNull SimulationLoop loop() {
        return this.loop;
    }

    /**
     * The one task every decoration's driver is published from.
     *
     * <p>Not reachable from the plugin class, unlike {@link #loop()}: a decoration registers itself
     * with this through the binder, so nothing outside this type has a reason to hold it. It is here
     * because the shutdown and reload sequences both name it, and a test asserting those has to be able
     * to see whether it is running.
     */
    @NotNull DecorationDriverLoop drivers() {
        return this.drivers;
    }

    /**
     * The per-viewer culler's loop.
     *
     * <p>Here for the reason {@link #drivers()} is — the shutdown and reload sequences name it and a test
     * asserting those has to see whether it is running — and for one more: {@link ViewLoop#lastResult()}
     * is the only place the saving this layer produces is a number. A health or statistics report asking
     * "is culling doing anything" reads it from there.
     */
    @NotNull ViewLoop view() {
        return this.view;
    }

    /** Where every viewer's sampled eye and look are published. */
    @NotNull ViewerIndex viewers() {
        return this.viewers;
    }

    /** What keeps {@link #viewers()} filled. */
    @NotNull ViewerPublisher viewerSampler() {
        return this.viewerSampler;
    }

    /** The live configuration. */
    @NotNull ConfigService configs() {
        return this.configs;
    }

    /** How a consumer puts a rig on an entity. */
    @NotNull ModelBinderImpl models() {
        return this.models;
    }

    /** How a consumer stands a rig at a location. */
    @NotNull DecorationBinderImpl decorations() {
        return this.decorations;
    }

    /** How a consumer makes an entity a vehicle. */
    @NotNull VehicleBinderImpl vehicles() {
        return this.vehicles;
    }

    /**
     * Where a plugin that did not create a vehicle puts something on its riders' HUD.
     *
     * <p>Part of the api, like {@link #modelManager()} and for the same reason: it is exactly a thing a
     * consumer cannot build for itself. Returned as the implementation type rather than the interface
     * because {@link #shutdown()} needs {@link VehicleHudRegistryImpl#clear()}, which is deliberately not
     * published — "wipe every plugin's elements" is not an operation one consumer should be able to
     * perform on another's.
     */
    @NotNull VehicleHudRegistryImpl hudElements() {
        return this.hudElements;
    }

    /** The AI service, if this server has an NMS adapter. */
    @NotNull Optional<CreatureAi> creatureAi() {
        return this.ai.creatureAi();
    }

    /**
     * Why there is no AI service, as one sentence naming the server version and every adapter that was
     * passed over; blank when there is one.
     *
     * <p>Exposed beside {@link #creatureAi()} because {@link #start()} logs it exactly once, at enable,
     * and an operator asking a week later why the AI layer is off has no other way to find out which of
     * the reasons it was. The health command reads it from here rather than re-running
     * {@link NmsBridgeLookup#resolve}, which would repeat a {@link java.util.ServiceLoader} scan per
     * invocation and could build a second adapter.
     */
    @NotNull String aiUnavailableReason() {
        return this.ai.unavailableReason();
    }

    /**
     * Where a consumer reads a player's input and binds to a combination.
     *
     * <p>Never absent, unlike {@link #creatureAi()}: the movement half is platform API, so a server
     * with no NMS adapter keeps every observation and loses only the ability to suppress an input.
     * {@code PlayerInputController#capabilities()} is how a caller finds out which, and
     * {@code unavailableReason()} is why.
     */
    @NotNull PlayerInputController inputController() {
        return this.inputs.controller();
    }

    /** Where the render layer reads its settings. */
    @NotNull RenderSettingsSource renderSettings() {
        return this.renderSettings;
    }

    /**
     * Where the simulation reads its rate, calibration, cadence and throttle.
     *
     * <h2>Why the built value is memoised against the snapshot</h2>
     * {@link pandastic.studio.models.internal.sim.ModelSimulation#step} detects a reloaded calibration
     * by comparing the solver it is handed against the one it holds <strong>by identity</strong>, and
     * rebuilds its {@link pandastic.studio.models.api.physics.PhysicsState} when they differ. That is
     * the right test — a state carries limits derived from the step size of the solver that built it, so
     * only "the very same solver" is safe to keep a state for — but it makes the <em>allocation</em>
     * pattern here part of the contract.
     *
     * <p>Building a fresh {@link AngularPhysicsSolver} on every call satisfies the declaration and
     * breaks the simulation completely, silently, and only in production: the identity guard then fires
     * on every step, so every step zeroes the physics state, clears the pose, resets the locomotion and
     * restarts the cadence phase. The reset also clears the elapsed-time baseline, so the very next
     * {@code measure} returns a zero delta — and a simulation integrating zero seconds sixty times a
     * second is a model frozen at its bind pose with its at-rest emission gate re-armed every step.
     * Nothing throws and no test of either class can see it, because the defect is the seam between
     * them.
     *
     * <p>So one solver per snapshot, cached by the snapshot's identity. A snapshot is swapped
     * atomically and only by a reload, which makes "the calibration changed" and "the instance changed"
     * the same event again — the guard fires exactly once per reload, which is what it was written for.
     *
     * @return the simulation seam, which is one object for the life of this runtime
     */
    @NotNull SimulationSettingsSource simulationSettings() {
        return this.simulationSettings;
    }

    /**
     * Where the decoration driver loop reads the ambient field and its pass rate.
     *
     * <p>Handed to that loop in the constructor, so nothing calls this in production. It exists because
     * the identity contract documented on {@link #simulationSettings()} applies to every source here,
     * and a seam nothing can observe is a seam nothing can regression-test.
     */
    @NotNull DecorationSettingsSource decorationSettings() {
        return this.decorationSettings;
    }

    /**
     * Where the vehicle layer reads its bounds, clamps and control period.
     *
     * <p>Observable for the same reason {@link #decorationSettings()} is.
     */
    @NotNull VehicleSettingsSource vehicleSettings() {
        return this.vehicleSettings;
    }

    /** Every rig currently loaded. */
    @NotNull Collection<Rig> rigs() {
        return List.copyOf(this.rigs.values());
    }

    /** The rig called {@code name}, matched the same way rigs match bone names. */
    @NotNull Optional<Rig> rig(@NotNull String name) {
        return Optional.ofNullable(this.rigs.get(Rig.normalise(name)));
    }

    /**
     * Resolves the rig a player wardrobe should use for a renderer model.
     *
     * <p>Authored rigs win over the pass-through rig derived from the renderer. Diagnostics are logged
     * here, where the runtime has the policy for operator-facing output, rather than from a player click.
     */
    @NotNull Rig rigForModel(@NotNull String modelId) {
        final RigLoadResult result = this.rigFactory.rigFor(modelId);
        final ConfigSnapshot.DiagnosticsOptions options = this.configs.snapshot().diagnostics();
        if (options.logRigDiagnostics()) {
            for (final RigDiagnostic diagnostic : result.diagnostics()) {
                if (options.shouldLog(diagnostic.severity())) {
                    this.logger.warn(Component.text(diagnostic.format(),
                            diagnostic.isError() ? NamedTextColor.RED : NamedTextColor.YELLOW));
                }
            }
        }
        return result.rigOrThrow();
    }

    /**
     * Re-reads every configuration file and every rig, and tells every layer that owns a repeating task
     * about it.
     *
     * <h2>A refused reload changes nothing</h2>
     * Not the configuration, not the rigs, and not one dispatched period. Re-reading rigs against a
     * snapshot the validator rejected, or re-dispatching a sampler at a rate no file describes, would
     * produce exactly the half-applied state the configuration layer exists to prevent — and the
     * previous snapshot is still live by identity, so there is nothing to apply.
     *
     * <h2>Why every layer has to be driven, and why the order between them does not matter</h2>
     * Four things in this plugin own a repeating task whose rate belongs to the platform: the
     * simulation loop, each bound model's anchor sampler, each vehicle's control loop, and the one
     * decoration driver loop. A repeating task cannot change its own period from inside its own body —
     * the only way is to cancel and dispatch again — so each of them has an explicit reload path, and
     * each compares its own configured period against its own dispatched one.
     *
     * <p>They touch disjoint tasks, so the order among the four is free. <strong>Completeness is
     * not.</strong> A layer left out of this method keeps dispatching at the old period forever, with
     * nothing to report and nothing to notice: an operator who halved the loop rate would see the
     * simulation follow and the samplers not, which reads as the new rate being broken.
     *
     * @return what the reload did
     */
    @NotNull ConfigReloadResult reload() {
        final ConfigReloadResult result = this.configs.reloadNow();
        report(this.logger, this.configs, result, "Reloaded");
        if (!result.applied()) {
            return result;
        }

        // Calibration may have moved, and a PhysicsState is sized and stability-checked against a step
        // size at construction. The loop rebuilds its registrations and re-dispatches itself if the
        // period changed.
        final int rebuilt = this.loop.reload();
        final int samplers = this.models.reload();
        final int controls = this.vehicles.reload();
        final boolean redispatchedDrivers = this.drivers.reload();
        // The view layer owns two of the five repeating rates: the pass and every per-player sampler.
        // Both come from the same key, so a change moves both, and leaving either out would be the
        // silent half-application this method's documentation is about.
        final boolean redispatchedView = this.view.reload();
        final int viewerSamplers = this.viewerSampler.reload();

        if (rebuilt > 0 || samplers > 0 || controls > 0 || redispatchedDrivers
                || redispatchedView || viewerSamplers > 0) {
            this.logger.info(Component.text("Re-dispatched for the new configuration: "
                    + rebuilt + " simulation(s), " + samplers + " sampler(s), "
                    + controls + " vehicle control loop(s), "
                    + viewerSamplers + " viewer sampler(s)"
                    + (redispatchedDrivers ? ", the decoration driver loop" : "")
                    + (redispatchedView ? ", the view culling loop" : "")));
        }

        this.rigs.clear();
        this.rigFactory.invalidateAll();
        loadRigs();
        // Re-read on every applied reload, and that is not merely symmetry with the rigs. Two of the
        // checks an animation is held to are read out of the configuration rather than out of the file —
        // the emission rate every segment and every rotation is judged against, and the animation-owned
        // bone policy — so a reload that moved render.yml's emissionHz changes which files are acceptable.
        // Re-reading is also the only way an operator who has just edited an animation sees it take
        // effect, which is the contract /imreload exists to keep.
        loadAnimations();
        return result;
    }

    // ------------------------------------------------------------- settings seams

    /**
     * One value built from one snapshot, published as a pair and reused while that snapshot is live.
     *
     * <h2>Why every settings seam goes through this</h2>
     * Because one of them — the simulation's — has its identity compared by its consumer, and a seam
     * that allocates per call breaks it silently and only in production. {@link #simulationSettings()}
     * documents that failure in full. The others do not compare identity today, and they go through the
     * same mechanism anyway for two reasons: a value read once per step by every vehicle, or once per
     * pass by the whole decoration layer, should not put an allocation on that path; and a seam that
     * <em>happens</em> not to be identity-sensitive is one refactor away from being one, at which point
     * the bug is reintroduced in a class that does not mention it.
     *
     * <h2>The pair is one reference, deliberately</h2>
     * Two references — a snapshot and a value — would let a reader see a new snapshot beside the old
     * value, which is precisely the mixed-generation read the single-{@code AtomicReference} design of
     * the configuration layer exists to make unrepresentable.
     *
     * <h2>Races cost one rebuild, never a disagreement</h2>
     * Two callers arriving on a fresh snapshot both build. The loser of the {@code compareAndSet} keeps
     * its own equal-valued instance for that one call and reads the winner's on the next, so the worst
     * outcome is one extra allocation rather than two generations in flight.
     *
     * @param <ValueType> the assembled value this cache publishes
     */
    private static final class SnapshotCache<ValueType> {

        private final @NotNull Function<ConfigSnapshot, ValueType> build;
        private final @NotNull AtomicReference<Entry<ValueType>> cache = new AtomicReference<>();

        SnapshotCache(@NotNull Function<ConfigSnapshot, ValueType> build) {
            this.build = build;
        }

        @NotNull ValueType of(@NotNull ConfigSnapshot snapshot) {
            final Entry<ValueType> cached = this.cache.get();
            if (cached != null && cached.snapshot() == snapshot) {
                return cached.value();
            }

            final ValueType built = this.build.apply(snapshot);
            this.cache.compareAndSet(cached, new Entry<>(snapshot, built));

            final Entry<ValueType> published = this.cache.get();
            return published != null && published.snapshot() == snapshot
                    ? published.value()
                    : built;
        }

        /** One snapshot and the value built from it, so the pair can be published as a unit. */
        private record Entry<ValueType>(
                @NotNull ConfigSnapshot snapshot,
                @NotNull ValueType value
        ) {
        }
    }

    /**
     * Where the render layer reads its dirty epsilon and its diagnostic limit.
     *
     * <p>Package-private rather than private because it is the one source {@link #create(Plugin)} has
     * to build <em>before</em> the runtime exists — the anchor factories and the rig validator are all
     * built from it — so it cannot be an instance method, and anything assembling a runtime has to use
     * this factory rather than its own lambda. Two sources describing the same configuration would hand
     * the renderer and the validator two different objects, which is the allocation-per-call hazard
     * {@link SnapshotCache} exists to remove, one level up.
     *
     * @param configs the live configuration
     * @return the seam, which answers one object per published snapshot
     */
    static @NotNull RenderSettingsSource renderSource(@NotNull ConfigService configs) {
        final SnapshotCache<RenderSettings> cache = new SnapshotCache<>(snapshot -> new RenderSettings(
                snapshot.render().boneDirtyEpsilonRadians(),
                snapshot.render().boneNamesInMessage(),
                snapshot.render().animationOwnership(),
                // Against the POSE emission rate rather than the loop rate, because a per-viewer pass
                // runs inside a pose emission and nowhere else, so that is the unit its interval is
                // counted in. ConfigMapper has already refused a pair these two rates cannot produce a
                // cadence from, so this cannot throw here — see checkViewerRateCoherence.
                EmissionCadence.of(
                        snapshot.render().emissionHz(),
                        snapshot.render().viewerEmissionHz(),
                        snapshot.cadenceBounds())));
        return () -> cache.of(configs.snapshot());
    }

    private static @NotNull SimulationSettingsSource simulationSource(@NotNull ConfigService configs) {
        final SnapshotCache<SimulationSettings> cache =
                new SnapshotCache<>(ModelRuntime::buildSimulationSettings);
        return () -> cache.of(configs.snapshot());
    }

    private static @NotNull DecorationSettingsSource decorationSource(@NotNull ConfigService configs) {
        final SnapshotCache<DecorationSettings> cache = new SnapshotCache<>(snapshot -> {
            final ConfigSnapshot.DecorationOptions field = snapshot.decoration();
            return new DecorationSettings(
                    field.driverUpdateHz(),
                    field.windBaseSpeedBlocksPerTick(),
                    field.windGustSpeedBlocksPerTick(),
                    field.windGustRateHz(),
                    field.windGustHarmonicRatio(),
                    field.windGustHarmonicWeight(),
                    field.windGustWavelengthBlocks(),
                    field.windDirectionDegrees(),
                    field.windDirectionSwayDegrees(),
                    field.windDirectionSwayRateHz(),
                    field.windVerticalFraction());
        });
        return () -> cache.of(configs.snapshot());
    }

    private static @NotNull VehicleSettingsSource vehicleSource(@NotNull ConfigService configs) {
        final SnapshotCache<VehicleSettings> cache = new SnapshotCache<>(snapshot -> {
            final ConfigSnapshot.VehicleOptions options = snapshot.vehicle();
            return new VehicleSettings(
                    snapshot.vehicleBounds(),
                    options.controlPeriodTicks(),
                    options.maxStepTicks(),
                    options.maxLocalStepBlocks(),
                    options.restSpeedBlocksPerTick(),
                    // Handed through rather than rebuilt: the snapshot stores the seat settings whole,
                    // which is what keeps this bundle's own identity stable across two reads with the
                    // configuration unchanged.
                    options.seats(),
                    options.terrainDefaults(),
                    // The same, and for the same reason. Without this argument the bundle would default
                    // to TerrainSampling.EVERY_STEP and the terrain.sample* keys would be inert: every
                    // vehicle would read the blocks under it on every control step, which is the cost
                    // those keys exist to bound.
                    options.terrainSampling(),
                    // The same again. Without this argument the bundle would default to
                    // HudSettings.SILENT and all four hud.* keys would be inert: no vehicle on the
                    // server could show a rider HUD however its consumer was configured, and nothing
                    // would say why.
                    options.hud());
        });
        return () -> cache.of(configs.snapshot());
    }

    /**
     * Where the AI layer reads its bounds and its fault policy.
     *
     * <p>Static, and built in {@link #create(Plugin)} rather than held as a field, because the
     * {@link AiRuntime} is the only consumer and it is assembled before this runtime exists. Nothing
     * else in the plugin reads it, so a field here would be an accessor nobody calls.
     */
    private static @NotNull AiSettingsSource aiSource(@NotNull ConfigService configs) {
        final SnapshotCache<AiSettings> cache = new SnapshotCache<>(snapshot -> new AiSettings(
                snapshot.aiBounds(),
                snapshot.ai().faultLogIntervalNanos(),
                snapshot.ai().faultsBeforeDisable()));
        return () -> cache.of(configs.snapshot());
    }

    /** The settings {@code snapshot} describes. Pure; the caching is {@link SnapshotCache}'s. */
    private static @NotNull SimulationSettings buildSimulationSettings(
            @NotNull ConfigSnapshot snapshot
    ) {
        final int loopRateHz = snapshot.simulation().loopRateHz();
        final EmissionCadence cadence = EmissionCadence.of(
                loopRateHz, snapshot.render().emissionHz(), snapshot.cadenceBounds());
        return new SimulationSettings(
                new AngularPhysicsSolver(snapshot.physics()),
                loopRateHz,
                snapshot.render().jitterTolerance() ? cadence.withJitterTolerance() : cadence,
                snapshot.driverBounds(),
                snapshot.simulation().errorLogIntervalNanos());
    }

    // -------------------------------------------------------------------- rigs

    /** The settings a rig file is read against, built from the live snapshot. */
    private @NotNull RigLoadSettings rigLoadSettings() {
        final ConfigSnapshot snapshot = this.configs.snapshot();
        return new RigLoadSettings(
                new AngularPhysicsSolver(snapshot.physics()),
                snapshot.rigBounds(),
                snapshot.seatBounds(),
                snapshot.profileBounds(),
                snapshot.profileDefaults(),
                snapshot.rig().stabilityMargin(),
                snapshot.rig().minReachLengthBlocks());
    }

    /**
     * Reads every {@code .yml} under {@code rigs/}.
     *
     * <p>One bad rig does not stop the others: a server with twenty rigs and one typo should load
     * nineteen and name the one that failed, rather than start with none and a stack trace.
     */
    private void loadRigs() {
        final Path directory = this.dataFolder.resolve(RIG_DIRECTORY);
        if (!Files.isDirectory(directory)) {
            writeExampleRig(directory);
            return;
        }

        final RigLoadSettings settings = rigLoadSettings();
        try (Stream<Path> files = Files.list(directory)) {
            files.filter(file -> file.getFileName().toString().endsWith(RIG_EXTENSION))
                    .sorted(Comparator.comparing(Path::toString))
                    .forEach(file -> loadRig(file, settings));
        } catch (final IOException unreadable) {
            this.logger.error(Component.text(
                    "Could not list the rig directory " + directory, NamedTextColor.RED), unreadable);
            return;
        }

        this.logger.info(Component.text("Loaded " + this.rigs.size() + " rig(s) from "
                + RIG_DIRECTORY + "/"));
    }

    /**
     * Reads {@code animations/} into {@link #animations}, after the rigs.
     *
     * <h2>Why an absent folder is silent where an absent {@code rigs/} ships an example</h2>
     * A server with no rigs has nothing this plugin can render and the example is the shortest route to a
     * working one. A server with no animations is a perfectly ordinary server: every model kind works, the
     * gait and the physics are untouched, and the only thing missing is a motion somebody would have had to
     * author. Writing an example here would put a file on every operator's disk describing a feature they
     * did not ask for, so the folder is simply read when it exists.
     *
     * <h2>Why the count is logged even when it is zero on a server that has the folder</h2>
     * For {@code loadRigs()}'s reason: an operator who has written animations and sees none loaded has no
     * other way to tell "the folder was not read" from "every file in it was refused", and the diagnostics
     * above the line say which. A folder that does not exist logs nothing at all, because there is no
     * question to answer.
     */
    private void loadAnimations() {
        final Path directory = this.dataFolder.resolve(ANIMATION_DIRECTORY);
        if (!Files.isDirectory(directory)) {
            // Not a diagnostic and not an example. See the javadoc: no animations is a valid server.
            this.animations = PoseAnimationLibrary.EMPTY;
            return;
        }

        final ConfigSnapshot snapshot = this.configs.snapshot();
        final PoseAnimationLoader.Directory read = PoseAnimationLoader.loadDirectory(
                directory,
                this.configs.animation(),
                snapshot.render().emissionHz(),
                // The runtime's own registry, keyed by Rig.normalise already, which is what the loader
                // documents it wants. Handing it in rather than re-keying is what keeps the two sides
                // agreeing about a rig whose name carries a renderer tag prefix.
                this.rigs,
                snapshot.render().animationOwnership());

        // diagnostics.yml's two rig keys govern this as well, deliberately: an operator asking "tell me
        // about files I authored that this plugin could not use" is asking one question, and a second
        // switch for animations would be a key whose only purpose is to disagree with the first.
        //
        // The severities are two separate enums and are translated rather than shared, which is not an
        // oversight on either side: a rig clamps a bad coefficient and carries on where an animation has
        // nothing to clamp, so the two types mean different things by WARNING and sharing one would couple
        // two formats that are free to grow apart. The translation goes through isError() rather than
        // through ordinal(), so neither enum gaining a third constant can silently re-point it.
        final ConfigSnapshot.DiagnosticsOptions options = snapshot.diagnostics();
        for (final PoseAnimationDiagnostic diagnostic : read.diagnostics()) {
            final boolean error = diagnostic.isError();
            if (!options.shouldLog(error
                    ? RigDiagnostic.Severity.ERROR
                    : RigDiagnostic.Severity.WARNING)) {
                continue;
            }
            this.logger.warn(Component.text(diagnostic.format(),
                    error ? NamedTextColor.RED : NamedTextColor.YELLOW));
        }

        this.animations = read.library();
        this.logger.info(Component.text("Loaded " + read.library().size() + " pose animation(s) from "
                + ANIMATION_DIRECTORY + "/"));
    }

    private void loadRig(@NotNull Path file, @NotNull RigLoadSettings settings) {
        final RigLoadResult result = RigLoader.loadFile(file, settings);
        final ConfigSnapshot.DiagnosticsOptions options = this.configs.snapshot().diagnostics();
        if (options.logRigDiagnostics()) {
            for (final RigDiagnostic diagnostic : result.diagnostics()) {
                if (!options.shouldLog(diagnostic.severity())) {
                    continue;
                }
                final Component line = Component.text(diagnostic.format(),
                        diagnostic.isError() ? NamedTextColor.RED : NamedTextColor.YELLOW);
                this.logger.warn(line);
            }
        }
        result.rig().ifPresent(rig -> register(rig, file));
    }

    /**
     * Files a loaded rig under its name, refusing to overwrite one that is already there.
     *
     * <p>Two files declaring the same {@code name} used to be a silent overwrite: rigs are keyed by
     * normalised name and read in alphabetical order, so the later file simply won and the earlier one
     * vanished with nothing said. The operator's symptom was a rig that did not exist, in a file that
     * loaded without a single diagnostic — and the duplicate is most likely a copy-paste of a working
     * file whose {@code name} was never changed, which is exactly the case where silence is worst.
     *
     * <p><strong>First one wins</strong>, rather than last. Alphabetical order is an accident of file
     * naming, so neither choice is more correct — but keeping the first makes the outcome independent of
     * whether somebody renames a file later, and the warning names both files so it does not matter
     * which was kept.
     */
    private void register(@NotNull Rig rig, @NotNull Path file) {
        final String key = Rig.normalise(rig.getName());
        final Rig existing = this.rigs.putIfAbsent(key, rig);
        if (existing != null) {
            this.logger.warn(Component.text(
                    "Rig name '" + rig.getName() + "' is declared twice: " + file.getFileName()
                            + " repeats a name already loaded from another file. Keeping the first and"
                            + " ignoring this one — give one of them a different 'name'.",
                    NamedTextColor.YELLOW));
        }
    }

    /**
     * Ships the commented example on a fresh installation.
     *
     * <p>A directory with one working file in it is a better starting point than an empty one, and the
     * example is exercised by a test, so what lands on disk cannot drift from what the parser accepts.
     */
    private void writeExampleRig(@NotNull Path directory) {
        try {
            Files.createDirectories(directory);
            final Path example = directory.resolve("example" + RIG_EXTENSION);
            if (!Files.exists(example)) {
                Files.writeString(example, RigLoader.EXAMPLE, StandardCharsets.UTF_8);
                this.logger.info(Component.text(
                        "Created " + RIG_DIRECTORY + "/ with a commented example rig"));
            }
        } catch (final IOException failed) {
            throw new UncheckedIOException("Could not create the rig directory " + directory, failed);
        }
    }

    /**
     * Says what a load or a reload did, subject to the diagnostics toggles.
     *
     * <p>Static because {@link #create(Plugin)} reports the first load before this runtime exists, and
     * two copies of the wording would be two things to keep in step.
     */
    private static void report(
            @NotNull ComponentLogger logger,
            @NotNull ConfigService configs,
            @NotNull ConfigReloadResult result,
            @NotNull String verb
    ) {
        if (configs.snapshot().diagnostics().logConfigReloadSummary()) {
            if (result.applied()) {
                logger.info(Component.text(verb + " configuration: " + result.summary()));
            } else {
                logger.error(Component.text(
                        "Configuration refused, keeping the previous values: " + result.summary(),
                        NamedTextColor.RED));
            }
        }
        result.diagnostics().forEach(diagnostic -> logger.warn(
                Component.text(diagnostic.format(), NamedTextColor.YELLOW)));
    }
}
