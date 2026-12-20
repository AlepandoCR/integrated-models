package pandastic.studio.models.internal.config;

import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.core.service.api.config.GeneratedConfig;
import pandastic.studio.core.service.api.config.io.ConfigFactory;
import pandastic.studio.core.service.api.config.io.ConfigFolder;
import pandastic.studio.core.service.api.config.io.ConfigInspection;
import pandastic.studio.core.service.api.config.io.ConfigInspector;
import pandastic.studio.core.service.api.config.io.ConfigLoader;
import pandastic.studio.models.api.ai.AiBounds;
import pandastic.studio.models.api.locomotion.BindingBounds;
import pandastic.studio.models.api.locomotion.GaitTuning;
import pandastic.studio.models.api.math.IkTolerance;
import pandastic.studio.models.api.physics.DriverBounds;
import pandastic.studio.models.api.physics.PhysicsTuning;
import pandastic.studio.models.api.render.CadenceBounds;
import pandastic.studio.models.api.rig.ProfileBounds;
import pandastic.studio.models.api.rig.ProfileDefaults;
import pandastic.studio.models.api.rig.RigBounds;
import pandastic.studio.models.api.vehicle.VehicleBounds;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Owns the live {@link ConfigSnapshot} and the only way to replace it.
 *
 * <h2>Snapshot publishing, not mutation</h2>
 * The simulation runs on an asynchronous loop at tens of hertz and reads these values on every step, so
 * nothing here is ever edited in place. A reload builds a complete, fresh, immutable snapshot and
 * publishes it through one {@link AtomicReference}. A reader does a single volatile read, holds the
 * result for the whole step, and is therefore never exposed to a value changing underneath it — there
 * is no lock on the read path and no window in which two values disagree.
 *
 * <h2>All or nothing</h2>
 * {@link #reload()} re-reads every file, builds the value objects, validates them, and swaps the
 * reference only once every file has parsed and every value has passed. A failure at any point leaves
 * the previous snapshot live and comes back as a list of diagnostics naming the file and the key; see
 * {@link ConfigReloadResult}.
 *
 * <h2>Threading</h2>
 * {@link #snapshot()} and every accessor beside it are safe from any thread, including a region thread
 * and the simulation thread. {@link #reload()} is safe from any thread too and does its I/O on the
 * common {@link java.util.concurrent.ForkJoinPool}, so it never blocks the caller and never blocks the
 * simulation. Reloads are serialised against each other: a second reload queues behind the first rather
 * than racing it, which is what keeps the revision counter monotonic and stops two operators from
 * publishing out of order.
 *
 * <h2>Why not {@link ConfigLoader}</h2>
 * The batch loader in {@code pandastic-core} is the natural-looking choice and it is the wrong one
 * here, for two reasons stated in its own documentation. It contains each task's failure and
 * <em>always</em> completes normally, so a run in which two files were unreadable looks exactly like a
 * run in which none were — which is precisely the half-applied reload this class exists to refuse. And
 * it needs a {@link Plugin} for its data folder and its logger, which would put a running server
 * between this layer and any test of it. {@link ConfigFactory} is the right granularity: it loads one
 * file, it propagates what went wrong, and it needs nothing but a {@link File}.
 *
 * <h2>The narrow seam</h2>
 * The accessors below return api value types, so the solver, the rig loader and the renderer can be
 * written against {@code java.util.function.Supplier<PhysicsTuning>} and friends — satisfied by
 * {@code configService::physics} — rather than against this class. Nothing outside this package should
 * need to name {@code ConfigService} except the code that wires the plugin together.
 *
 * <h2>A file that already exists never grows a key, and what this class does about it</h2>
 * <strong>The cause is not here.</strong> A generated configuration's {@code loadOrCreate()} — which is
 * what {@link ConfigFactory#loadOrCreate(File, Class)} calls — is, verbatim from the code the
 * annotation processor emits, {@code if (file.exists()) load(); else save();}. So the declared defaults
 * and their comments are written exactly once, when the file does not exist yet, and {@code load()} is
 * a sequence of {@code if (yaml.contains(key)) field = yaml.get(key);} — a key the file does not mention
 * silently keeps the value the constructor put there, which is the compiled default. Nothing in
 * {@code pandastic-core} re-saves an existing file and nothing anywhere reports the difference.
 *
 * <p>The consequence on a server that has been running since before a key was declared: the value is in
 * force, it is the compiled default, and <em>no file the operator can edit mentions it</em>. That is not
 * a wrong value — it is a tunable the operator cannot reach, which this project's configuration rule
 * makes a defect rather than a cosmetic gap. It is also completely invisible: the plugin behaves, the
 * reload says "applied", and the only evidence is a key absent from a file nobody re-reads.
 *
 * <p>Two things are done here, and the order matters:
 *
 * <ol>
 *   <li><strong>Detected and reported, always.</strong> {@link ConfigInspector} — pandastic-core's own,
 *       and the one part of its configuration layer that already knows how to answer this — is asked
 *       which declared keys the file on disk does not contain. {@code contains} is exactly the predicate
 *       the generated {@code load()} uses, so the answer is the same set of keys that fell back. Each
 *       file with any becomes one {@link ConfigDiagnostic} on {@link ConfigReloadResult#notices()},
 *       naming the file and every key running on its compiled default.</li>
 *   <li><strong>Written back, but only into a reload that was applied.</strong> {@code save()} writes
 *       every declared key with the value now in memory — the file's where the file had one, the
 *       declared default where it did not — plus the declared comments, so the operator's own values and
 *       any unknown keys they added survive and the missing keys appear with the documentation they were
 *       always meant to ship with. A <em>refused</em> reload writes nothing at all: the values that
 *       failed validation are the operator's own text, and rewriting the file in the same pass that
 *       rejected it would overwrite the very characters the diagnostic is telling them to go and fix.
 *       So the notice on a refusal says the keys are missing; on an applied reload it says they were
 *       added.</li>
 * </ol>
 *
 * <p>Neither half makes this a "half-applied reload" in the sense the all-or-nothing rule forbids: the
 * only values written are the ones already in force, no snapshot is published that validation did not
 * pass, and the reload the write happens in is one that succeeded. Note the one cost — a declared
 * comment is re-written, so an operator's own comment <em>on a declared key</em> is replaced by ours.
 * Comments on their own keys, and every value, are kept.
 *
 * <h2>And the same check backwards, because a key can also outlive its declaration</h2>
 * The preservation that makes the write-back safe is exactly what lets a <em>removed</em> key sit in an
 * operator's file for ever: {@code save()} keeps what it does not recognise, so a key an upgrade deleted
 * stays on disk, keeps the comment the old build generated for it, and is read by nothing. That is the
 * missing-key defect with the sign reversed — a line in a file the operator can edit that does not
 * describe the running server — and it happened on the first removal this project made, {@code input.yml}'s
 * {@code staleAfterMillis}. So the inspection is asked both questions and {@link #describeUnknown} reports
 * the second, on an applied reload and a refused one alike. Nothing is deleted: an operator's own key and
 * a retired one are indistinguishable from here, and silently rewriting somebody's file is the one thing
 * this class will not do to resolve an ambiguity.
 */
public final class ConfigService {

    /** Directory the configuration files live in. */
    private final @NotNull File directory;

    /** The published snapshot. One reference, swapped whole; never mutated. */
    private final @NotNull AtomicReference<ConfigSnapshot> live;

    /**
     * Tail of the reload chain, so reloads run one after another.
     *
     * <p>Guarded by {@link #reloadLock}, which is only ever held long enough to attach a continuation
     * — never across the file reads themselves. A caller of {@link #reload()} therefore cannot be made
     * to wait on another caller's disk access.
     */
    private @NotNull CompletableFuture<?> tail = CompletableFuture.completedFuture(null);

    private final @NotNull Object reloadLock = new Object();

    private ConfigService(@NotNull File directory, @NotNull ConfigSnapshot initial) {
        this.directory = directory;
        this.live = new AtomicReference<>(initial);
    }

    /**
     * A service reading every file from {@code plugin}'s data folder.
     *
     * <p>Starts out holding the declared defaults, so it is usable before {@link #reload()} has ever
     * run and stays usable if that first reload is refused. Nothing is read from disk here.
     *
     * @param plugin the plugin whose data folder holds the files
     * @return the service
     */
    @Contract(value = "_ -> new", pure = true)
    public static @NotNull ConfigService create(@NotNull Plugin plugin) {
        return inDirectory(ConfigFolder.root().resolve(plugin));
    }

    /**
     * A service reading every file from an explicit directory.
     *
     * <p>This is also the test seam: everything about loading, validating, refusing and publishing can
     * be exercised against a temporary directory with no server in sight.
     *
     * @param directory the directory holding the files; it does not have to exist yet
     * @return the service
     */
    @Contract(value = "_ -> new", pure = true)
    public static @NotNull ConfigService inDirectory(@NotNull File directory) {
        return new ConfigService(directory, ConfigSnapshot.defaults());
    }

    /**
     * The values in effect.
     *
     * <p>Read this <strong>once</strong> per simulation step and hold the result. Reading it twice
     * within one step lets a reload land between the two reads, which gives one step two different sets
     * of coefficients — the same failure mode as reading the driver sample twice.
     *
     * @return the live snapshot, never {@code null}
     */
    public @NotNull ConfigSnapshot snapshot() {
        return this.live.get();
    }

    /** The solver calibration in effect. Shaped to satisfy {@code Supplier<PhysicsTuning>}. */
    public @NotNull PhysicsTuning physics() {
        return snapshot().physics();
    }

    /** The physics profile bounds in effect. Shaped to satisfy {@code Supplier<ProfileBounds>}. */
    public @NotNull ProfileBounds profileBounds() {
        return snapshot().profileBounds();
    }

    /**
     * The coefficients a rig file inherits in effect. Shaped to satisfy
     * {@code Supplier<ProfileDefaults>}.
     *
     * <p>Already checked against {@link #profileBounds()} by the validator, so a rig loader can pair the
     * two straight off this service without re-deriving the relationship between them.
     */
    public @NotNull ProfileDefaults profileDefaults() {
        return snapshot().profileDefaults();
    }

    /** The rig bounds in effect. Shaped to satisfy {@code Supplier<RigBounds>}. */
    public @NotNull RigBounds rigBounds() {
        return snapshot().rigBounds();
    }

    /** The walk cycle calibration in effect. Shaped to satisfy {@code Supplier<GaitTuning>}. */
    public @NotNull GaitTuning gait() {
        return snapshot().gait();
    }

    /** The locomotion binding bounds in effect. Shaped to satisfy {@code Supplier<BindingBounds>}. */
    public @NotNull BindingBounds bindingBounds() {
        return snapshot().bindingBounds();
    }

    /** The interpolation window bounds in effect. Shaped to satisfy {@code Supplier<CadenceBounds>}. */
    public @NotNull CadenceBounds cadenceBounds() {
        return snapshot().cadenceBounds();
    }

    /** The driver movement bounds in effect. Shaped to satisfy {@code Supplier<DriverBounds>}. */
    public @NotNull DriverBounds driverBounds() {
        return snapshot().driverBounds();
    }

    /** The IK degenerate-target guard in effect. Shaped to satisfy {@code Supplier<IkTolerance>}. */
    public @NotNull IkTolerance ikTolerance() {
        return snapshot().ikTolerance();
    }

    /** The AI plan bounds in effect. Shaped to satisfy {@code Supplier<AiBounds>}. */
    public @NotNull AiBounds aiBounds() {
        return snapshot().aiBounds();
    }

    /** The vehicle profile bounds in effect. Shaped to satisfy {@code Supplier<VehicleBounds>}. */
    public @NotNull VehicleBounds vehicleBounds() {
        return snapshot().vehicleBounds();
    }

    /**
     * The menu text and bounds in effect. Shaped to satisfy {@code MenuSettingsSource}.
     *
     * <p>Written in full because the menu layer's value type and the declaration of {@code menu.yml} in
     * this package share a simple name, which is the deliberate shadow this project uses for every file
     * whose consumer-side value has no api counterpart.
     */
    public @NotNull pandastic.studio.models.internal.menu.MenuSettings menu() {
        return snapshot().menu();
    }

    /**
     * What governs the culling decision. Shaped to satisfy {@code ViewSettingsSource}.
     *
     * <p>Written in full for the reason {@link #menu()} is: the view layer's value type and the
     * declaration of {@code view.yml} in this package share a simple name on purpose.
     *
     * <p>No allocation, because the snapshot already holds the assembled value — which matters here in a
     * way it does not for the render seam, since a culling pass asks one question per pass but the
     * answer is read on the pass's hot path.
     */
    public @NotNull pandastic.studio.models.internal.view.ViewSettings view() {
        return snapshot().view();
    }

    /**
     * What the binding layer reads when it dispatches an anchor sampler. Shaped to satisfy
     * {@code BindingSettingsSource}.
     *
     * <p>Written in full for the same shadow. Also allocation-free, which is what lets the binding
     * layer's source be read on a region thread without putting an object on the per-model sampling
     * path.
     */
    public @NotNull pandastic.studio.models.internal.binding.BindingSettings binding() {
        return snapshot().binding();
    }

    /**
     * Every line the reload command says. Shaped to satisfy {@code CommandSettingsSource}.
     *
     * <p>Written in full for the same shadow. Allocation-free, because the snapshot holds the assembled
     * value — which matters less here than anywhere else, since the command reads it once per
     * invocation, but it is also what makes the value's identity stable for as long as the
     * configuration behind it is.
     */
    public @NotNull pandastic.studio.models.internal.command.CommandSettings command() {
        return snapshot().command();
    }

    /**
     * What the input layer reads when it judges one observation. Shaped to satisfy
     * {@code InputSettingsSource}.
     *
     * <p>Written in full for the same shadow. Allocation-free, because the snapshot holds the
     * assembled value — which matters more here than for the command's settings and for a different
     * reason than for the culler's: an observation can be dispatched on a network thread, and a
     * settings source that allocated per call would put that allocation inside a player's connection
     * read loop.
     */
    public @NotNull pandastic.studio.models.internal.input.InputSettings input() {
        return snapshot().input();
    }

    /**
     * What the boss layer reads for one step and for one hit. Shaped to satisfy
     * {@code BossSettingsSource}.
     *
     * <p>Written in full for the same deliberate shadow the other six carry. Allocation-free, because the
     * snapshot holds the assembled value — which matters here for the same reason it matters for the input
     * layer: a hit arrives inside the server's own damage routine, on a region thread, and a settings source
     * that allocated per call would put that allocation inside every swing landed on a boss.
     *
     * <p>It carries the api bounds <em>inside</em> it rather than beside it, so
     * {@code BossBinder.getBounds()} and a step's own ceilings come from one read. See
     * {@code ConfigMapper.bossSettings} for why.
     */
    public @NotNull pandastic.studio.models.internal.boss.BossSettings boss() {
        return snapshot().boss();
    }

    /**
     * What one read of one animation file is performed against.
     *
     * <p>Assembled rather than stored whole, which is the <em>opposite</em> of the six carried-whole
     * components above and is correct for the same reason they are carried: the shape a consumer wants is
     * the shape the consumer reads. The two halves live in two components because they have two consumers —
     * the bounds are the loader's and the blend defaults are too, while the epsilon is the emission path's
     * — so this method is the one place that puts the loader's two together.
     *
     * <p><strong>It allocates, and that is admissible here where it would not be for the view or input
     * seams.</strong> A load is a bounded operation: one object per file per reload, against a sampler that
     * runs per model per tick. Nothing compares this value by identity, and nothing may start to without
     * memoising it against the snapshot first — see {@code CLAUDE.md} on the identity hazard, which is the
     * one thing in this project that has cost a release.
     *
     * @return the loader's settings, built from the live snapshot
     */
    public @NotNull pandastic.studio.models.internal.animation.AnimationLoadSettings animation() {
        final ConfigSnapshot live = snapshot();
        return new pandastic.studio.models.internal.animation.AnimationLoadSettings(
                live.animationBounds(),
                live.animation().blendInTicks(),
                live.animation().blendOutTicks());
    }

    /**
     * The thresholds a rig's own animation clips are chosen with. Shaped to satisfy
     * {@code ClipSettingsSource}.
     *
     * <p>Allocation-free, because the snapshot holds the assembled value — which is what lets the clip
     * decision be made on a region thread, once per anchor sample, without putting an object on that
     * path. It is also what makes the value's identity stable for as long as the configuration behind it
     * is; nothing compares it by identity today, but see {@code CLAUDE.md} on why a settings source that
     * allocated per call would be a hazard waiting for its first consumer.
     *
     * <p>Note this one reads {@code gait.yml} rather than a file of its own: choosing between a model's
     * own authored walk and the synthesised one is a locomotion question, and splitting it across two
     * files would put the walk threshold and the walk amplitudes in different places.
     */
    public @NotNull pandastic.studio.models.internal.sim.ClipSettings clips() {
        return snapshot().clips();
    }

    /**
     * Re-reads every file and publishes the result, or refuses it.
     *
     * <p>Safe from any thread. The disk work happens on the common
     * {@link java.util.concurrent.ForkJoinPool}; this method only attaches a continuation and returns.
     * Missing files are created with the declared defaults and their comments, which is what makes a
     * fresh installation ship a documented set of files rather than a directory of empty ones.
     *
     * <p>The returned future always completes normally: a refused reload is an outcome, not an error.
     * It completes exceptionally only if something outside this layer's contract fails, which is why
     * {@link #reloadNow()} exists for callers that would rather deal with that synchronously.
     *
     * @return a future completing with what the reload did
     */
    public @NotNull CompletableFuture<ConfigReloadResult> reload() {
        synchronized (this.reloadLock) {
            // handle() first, so a previous reload that somehow failed does not poison this one: the
            // chain exists to order reloads, not to propagate their outcomes. The lock is held only
            // for these three statements, all of which just register a continuation.
            final CompletableFuture<ConfigReloadResult> next = this.tail
                    .handle((ignoredResult, ignoredFailure) -> null)
                    .thenApplyAsync(ignored -> loadAndPublish());
            this.tail = next;
            return next;
        }
    }

    /**
     * Re-reads every file and waits for the answer.
     *
     * <p>For start-up, where blocking is what you want — the plugin should not enable on defaults while
     * a load it could have waited for completes behind it — and for tests, which want the answer rather
     * than a future. Never call this from a region thread once the server is running.
     *
     * <p>Implemented on top of {@link #reload()} rather than beside it, so that a start-up load and a
     * reload racing it still go through the same queue and still produce consecutive revisions.
     *
     * @return what the reload did
     * @throws java.util.concurrent.CompletionException if the reload failed in a way this layer does
     *                                                  not model, which a refused reload is not
     */
    public @NotNull ConfigReloadResult reloadNow() {
        return reload().join();
    }

    /**
     * Reads, validates and - only if everything passed - publishes.
     *
     * <p>The revision is derived from the snapshot being replaced rather than from a counter of its
     * own, which is safe precisely because reloads are serialised: there is never a second publisher
     * reading the same previous revision.
     *
     * @return what the reload did
     */
    private @NotNull ConfigReloadResult loadAndPublish() {
        final ConfigSnapshot previous = this.live.get();
        final Reading reading = read();
        final ConfigMapper.Result mapping = reading.mapping();
        if (!mapping.isSuccess()) {
            // Nothing is written into a refused reload; see the class documentation.
            return ConfigReloadResult.refused(previous, mapping.diagnostics(),
                    describeMissing(reading.incomplete()));
        }

        final ConfigSnapshot fresh = mapping.snapshotOrThrow().withRevision(previous.revision() + 1L);
        this.live.set(fresh);
        return ConfigReloadResult.applied(previous, fresh, complete(reading.incomplete()));
    }

    /**
     * Loads every file and maps them, collecting every failure.
     *
     * <p>Every one is attempted even after the first one fails, because an operator who broke two files
     * would rather hear about two. A fresh generated instance is created per file per reload on purpose:
     * it starts at the declared defaults, so a key the operator deleted goes back to its default instead
     * of keeping whatever the previous reload happened to read. The file is the truth, including about
     * what it no longer says.
     *
     * @return the mapping result, successful only when every file loaded and every value passed, and
     *         every file that was missing declared keys
     */
    private @NotNull Reading read() {
        final List<ConfigDiagnostic> failures = new ArrayList<>();
        final List<Incomplete> incomplete = new ArrayList<>();
        final PhysicsConfig physics =
                open(ConfigFile.PHYSICS, PhysicsConfig.class, failures, incomplete);
        final GaitConfig gait = open(ConfigFile.GAIT, GaitConfig.class, failures, incomplete);
        final RenderConfig render = open(ConfigFile.RENDER, RenderConfig.class, failures, incomplete);
        final SimulationConfig simulation =
                open(ConfigFile.SIMULATION, SimulationConfig.class, failures, incomplete);
        final DiagnosticsConfig diagnostics =
                open(ConfigFile.DIAGNOSTICS, DiagnosticsConfig.class, failures, incomplete);
        final AiConfig ai = open(ConfigFile.AI, AiConfig.class, failures, incomplete);
        final VehicleConfig vehicle =
                open(ConfigFile.VEHICLE, VehicleConfig.class, failures, incomplete);
        final MenuConfig menu = open(ConfigFile.MENU, MenuConfig.class, failures, incomplete);
        final ViewConfig view = open(ConfigFile.VIEW, ViewConfig.class, failures, incomplete);
        final BindingConfig binding =
                open(ConfigFile.BINDING, BindingConfig.class, failures, incomplete);
        final CommandConfig command =
                open(ConfigFile.COMMAND, CommandConfig.class, failures, incomplete);
        final InputConfig input = open(ConfigFile.INPUT, InputConfig.class, failures, incomplete);
        final BossConfig boss = open(ConfigFile.BOSS, BossConfig.class, failures, incomplete);
        final AnimationConfig animation =
                open(ConfigFile.ANIMATION, AnimationConfig.class, failures, incomplete);

        if (physics == null || gait == null || render == null || simulation == null
                || diagnostics == null || ai == null || vehicle == null || menu == null
                || view == null || binding == null || command == null || input == null
                || boss == null || animation == null) {
            return new Reading(new ConfigMapper.Result(null, failures), incomplete);
        }
        return new Reading(
                ConfigMapper.map(physics, gait, render, simulation, diagnostics, ai, vehicle, menu,
                        view, binding, command, input, boss, animation),
                incomplete);
    }

    /**
     * What one pass over the directory produced: the mapping, and the files that were missing keys.
     *
     * @param mapping    the mapped snapshot or the reasons there is none
     * @param incomplete every file that exists and does not declare every key, in read order
     */
    private record Reading(
            @NotNull ConfigMapper.Result mapping,
            @NotNull List<Incomplete> incomplete
    ) {
    }

    /**
     * One file on disk whose keys and this version's declarations do not agree, in either direction.
     *
     * <p>The configuration instance is kept rather than just the key list because completing the file is
     * {@code save()} on this very object: it holds the file's own values for every key the file had, so
     * saving it adds the missing keys without touching anything the operator set. Re-deriving that from
     * the key list would mean a second load.
     *
     * @param file          which file it is, for the notice
     * @param configuration the loaded instance, whose {@code save()} completes the file
     * @param missing       the declared keys the file does not contain, in declaration order
     * @param unknown       the keys the file contains that this version does not declare, in file order
     */
    private record Incomplete(
            @NotNull ConfigFile file,
            @NotNull GeneratedConfig configuration,
            @NotNull List<String> missing,
            @NotNull List<String> unknown
    ) {

        /** Whether this file has anything worth a notice. */
        private boolean hasFindings() {
            return !this.missing.isEmpty() || !this.unknown.isEmpty();
        }
    }

    /**
     * Loads or creates one file, turning any failure into a diagnostic naming it.
     *
     * <p>Blocking, and deliberately so: the caller is already on a pool thread, and
     * {@link ConfigFactory#loadOrCreateAsync(File, Class)} would only hop to the same pool while making
     * the all-or-nothing join harder to read.
     *
     * <p>A file that <strong>already existed</strong> is additionally checked against this version's
     * declarations in both directions: declared keys it does not contain, and keys it contains that are
     * no longer declared. One that did not exist has just been written in full and can be neither. See
     * the class documentation for why those checks are here and what is done with the answers.
     *
     * @param file     which file this is, for the diagnostic
     * @param type     the generated configuration class
     * @param failures accumulator of whole-file failures
     * @param incomplete accumulator of files whose keys and this version's declarations disagree
     * @param <GeneratedConfigType> the generated configuration type
     * @return the loaded configuration, or {@code null} when it could not be read
     */
    private <GeneratedConfigType extends GeneratedConfig> @Nullable GeneratedConfigType open(
            @NotNull ConfigFile file,
            @NotNull Class<GeneratedConfigType> type,
            @NotNull List<ConfigDiagnostic> failures,
            @NotNull List<Incomplete> incomplete
    ) {
        final File path = new File(this.directory, file.fileName());
        final boolean existed = path.isFile();
        final GeneratedConfigType configuration;
        try {
            configuration = ConfigFactory.loadOrCreate(path, type);
        } catch (final RuntimeException exception) {
            // RuntimeException rather than IllegalStateException: the factory documents that one, but
            // broken YAML surfaces through Bukkit's parser and a reload must not die on a shape of
            // failure this layer failed to anticipate. The previous snapshot stays live either way.
            failures.add(ConfigDiagnostic.ofFile(file, "could not be read: " + describe(exception)));
            return null;
        }
        if (existed) {
            final Incomplete report = compare(file, configuration, path, type);
            if (report.hasFindings()) {
                incomplete.add(report);
            }
        }
        return configuration;
    }

    /**
     * How {@code path}'s keys and {@code type}'s declarations differ, in both directions.
     *
     * <p>Asked of {@link ConfigInspector}, which reads the same {@code contains(key)} the generated
     * {@code load()} reads, so "absent here" and "fell back to its compiled default there" are the same
     * set rather than two approximations of it. The other direction is the file's own leaf keys less the
     * declared ones.
     *
     * <p>Answers nothing found rather than throwing for anything that goes wrong, including the
     * inspector finding no annotated keys at all: this is a report about the file, and failing to produce
     * it is not a reason to refuse a reload that otherwise parsed. The file has already been loaded
     * successfully by the time this runs, so a syntax error is not among the possibilities.
     *
     * @param file          which file this is
     * @param configuration the loaded instance
     * @param path          the file on disk
     * @param type          the generated configuration class, whose declaration carries the keys
     * @return the report; empty lists when there is nothing to say or nothing could be read
     */
    private static @NotNull Incomplete compare(
            @NotNull ConfigFile file,
            @NotNull GeneratedConfig configuration,
            @NotNull File path,
            @NotNull Class<?> type
    ) {
        final ConfigInspection inspection;
        try {
            inspection = ConfigInspector.inspect(path.getName(), path, type);
        } catch (final RuntimeException exception) {
            return new Incomplete(file, configuration, List.of(), List.of());
        }
        if (!inspection.fieldMetadataAvailable()) {
            return new Incomplete(file, configuration, List.of(), List.of());
        }
        final List<String> absent = new ArrayList<>();
        for (final ConfigInspection.FieldReport field : inspection.fields()) {
            if (!field.present()) {
                absent.add(field.key());
            }
        }
        return new Incomplete(file, configuration, absent, List.copyOf(inspection.unknownKeys()));
    }

    /**
     * Writes every missing key back into its file and reports what was added.
     *
     * <p>Called only on a reload that is being applied. One failed write does not stop the others and
     * does not fail the reload: the values are already in force either way, so a read-only directory
     * costs the operator reach over those keys and nothing else — which is what the notice then says,
     * instead of the write being silent about having not happened.
     *
     * @param incomplete the files that were missing keys
     * @return one notice per file
     */
    private static @NotNull List<ConfigDiagnostic> complete(@NotNull List<Incomplete> incomplete) {
        final List<ConfigDiagnostic> notices = new ArrayList<>(incomplete.size());
        for (final Incomplete entry : incomplete) {
            if (entry.missing().isEmpty()) {
                describeUnknown(entry, notices);
                continue;
            }
            try {
                entry.configuration().save();
                notices.add(ConfigDiagnostic.ofFile(entry.file(),
                        entry.missing().size() + " key(s) were missing and have been added with their"
                                + " declared defaults, which are the values that were already in force: "
                                + String.join(", ", entry.missing())));
            } catch (final RuntimeException exception) {
                notices.add(ConfigDiagnostic.ofFile(entry.file(),
                        entry.missing().size() + " key(s) are missing and are running on their declared"
                                + " defaults; the file could not be rewritten to add them ("
                                + describe(exception) + "): " + String.join(", ", entry.missing())));
            }
            describeUnknown(entry, notices);
        }
        return notices;
    }

    /**
     * Reports the keys a file holds that this version does not declare, if any.
     *
     * <h2>Why the converse check exists, and why it is a notice rather than a deletion</h2>
     * The missing-key report above covers a key this version declares and the file does not. The other
     * direction is the same defect read backwards and it arrived with the first key this project ever
     * <em>removed</em>: {@code input.yml}'s {@code staleAfterMillis} went in 2.0.0, and because
     * {@code save()} preserves keys it does not know about, every server upgraded into that release still
     * has the key sitting in the file — under the comment we generated for it, which describes behaviour
     * the build no longer has. Read by nothing, reported by nothing. By this project's own rule — a key
     * that exists and cannot be reached <em>is</em> the defect — a key that exists and lies about what it
     * does is the same thing, so it gets the same treatment: named, on every reload, in the one channel
     * that reaches both the console and {@code /imreload}.
     *
     * <p>Named and <strong>not removed</strong>, deliberately. The same preservation is what keeps an
     * operator's own annotations and any key they added for their own purposes, and this layer cannot
     * tell those apart from a key an upgrade retired — so it says what it found and leaves the file's
     * text to the person who wrote it. A typo in a key name lands here too, which is the other thing
     * that used to be silent.
     */
    private static void describeUnknown(
            @NotNull Incomplete entry,
            @NotNull List<ConfigDiagnostic> notices
    ) {
        if (entry.unknown().isEmpty()) {
            return;
        }
        notices.add(ConfigDiagnostic.ofFile(entry.file(),
                entry.unknown().size() + " key(s) in this file are not declared by this version and are"
                        + " read by nothing — a key an upgrade removed, or a misspelt one. They are left"
                        + " alone rather than deleted, because an operator's own keys look the same from"
                        + " here: " + String.join(", ", entry.unknown())));
    }

    /**
     * Reports the missing keys without writing anything.
     *
     * <p>The refused-reload half of {@link #complete}. The keys are named either way, because an
     * operator whose reload was refused still has keys they cannot reach, and the fix for the one is
     * not the fix for the other.
     *
     * @param incomplete the files that were missing keys
     * @return one notice per file
     */
    private static @NotNull List<ConfigDiagnostic> describeMissing(
            @NotNull List<Incomplete> incomplete
    ) {
        final List<ConfigDiagnostic> notices = new ArrayList<>(incomplete.size());
        for (final Incomplete entry : incomplete) {
            if (!entry.missing().isEmpty()) {
                notices.add(ConfigDiagnostic.ofFile(entry.file(),
                        entry.missing().size() + " key(s) are missing and are running on their declared"
                                + " defaults; they will be added once a reload is applied: "
                                + String.join(", ", entry.missing())));
            }
            // Reported on a refusal too: an undeclared key is a statement about the file's text, and the
            // operator reading a refusal is already in the file.
            describeUnknown(entry, notices);
        }
        return notices;
    }

    /**
     * The most specific message an exception chain carries.
     *
     * <p>The outer message from the configuration factory is always "Unable to read &lt;file&gt;", which
     * the diagnostic already says; the cause is where the parser explains what it choked on.
     *
     * @param failure the exception to describe
     * @return a non-blank human readable description
     */
    private static @NotNull String describe(@NotNull Throwable failure) {
        Throwable deepest = failure;
        while (deepest.getCause() != null) {
            deepest = deepest.getCause();
        }
        final String message = deepest.getMessage();
        return message == null || message.isBlank() ? deepest.toString() : message;
    }
}
