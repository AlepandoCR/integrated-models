package pandastic.studio.models.internal;

import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Mob;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pandastic.studio.models.api.ai.CreatureAi;
import pandastic.studio.models.api.binding.ModelBinder;
import pandastic.studio.models.api.binding.RiggedModel;
import pandastic.studio.models.api.decoration.Decoration;
import pandastic.studio.models.api.decoration.DecorationBinder;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.api.vehicle.Vehicle;
import pandastic.studio.models.api.vehicle.VehicleBinder;
import pandastic.studio.models.internal.config.ConfigFile;
import pandastic.studio.models.internal.config.ConfigMapper;
import pandastic.studio.models.internal.config.ConfigReloadResult;
import pandastic.studio.models.internal.config.ConfigSnapshot;
import pandastic.studio.models.internal.decoration.DecorationSettings;
import pandastic.studio.models.internal.render.RenderSettings;
import pandastic.studio.models.internal.sim.SimulationSettings;
import pandastic.studio.models.internal.vehicle.VehicleSettings;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the wiring is, as distinct from what any layer does.
 *
 * <h2>The four claims, and why none of them is any layer's own business</h2>
 * <ol>
 *   <li><strong>The graph is reachable and built in the one order that works.</strong> A vehicle's
 *       visual is a model handed out by the model binder, so the binder has to exist first; nothing
 *       below this type can observe that, because each layer is handed its collaborators already
 *       built.</li>
 *   <li><strong>A shutdown reaches every mandatory hook, in an order that leaves nothing
 *       scheduled.</strong> Five methods are each documented as mandatory on disable, and the cost of
 *       missing one is a repeating task that outlives the plugin's classloader — a failure that arrives
 *       during shutdown pointing at a lazy class load rather than at the model that leaked it.</li>
 *   <li><strong>A reload reaches every layer that owns a repeating task, and a refused one reaches
 *       none.</strong> Four layers own a task whose rate belongs to the platform. A layer left out
 *       keeps dispatching at the old period with nothing to report it.</li>
 *   <li><strong>Every settings source answers the same instance while the configuration behind it is
 *       unchanged.</strong> This is the regression test for the worst defect this project has had; see
 *       {@link #everySettingsSourceAnswersTheSameInstanceWhileConfigurationIsUnchanged()}.</li>
 * </ol>
 *
 * <h2>No server anywhere</h2>
 * Every platform seam is a recording double; see {@link RuntimeFixtures}. The configuration, by
 * contrast, is the real {@code ConfigService} over a temporary directory, because a fixed settings
 * source cannot be reloaded and a suite built on one would pass for a runtime that never re-read a
 * file.
 */
class ModelRuntimeTest {

    @TempDir
    Path directory;

    private final RuntimeFixtures.Journal journal = new RuntimeFixtures.Journal();

    private @NotNull RuntimeFixtures.Harness started() {
        return startedIn(this.directory);
    }

    /**
     * A started runtime over the configuration in {@code directory}.
     *
     * <p>Separate from {@link #started()} for the capability lines alone: those are reported once, from
     * {@code start()}, off values that were in force when it ran — so a case about one of them has to
     * write its file <em>before</em> the runtime is built rather than reloading afterwards.
     */
    private @NotNull RuntimeFixtures.Harness startedIn(@NotNull Path directory) {
        final RuntimeFixtures.Harness harness = RuntimeFixtures.harness(directory, this.journal);
        this.journal.observing(harness.runtime());
        harness.runtime().start();
        return harness;
    }

    // ------------------------------------------------------------ reachability

    @Test
    void theRuntimeHandsOutAllFourBindersAndTheAiService() {
        // The audit this work exists to answer found every one of these with zero construction sites in
        // main, which made them unreachable on a running server however well tested they were.
        //
        // The boss binder is the fourth, and it is here because it happened AGAIN: api.boss and
        // internal.boss were built complete across two phases, 196 tests of their own, and assembled by
        // nothing — BossRuntime had no construction site, IntegratedModels had no getBossBinder(), and
        // boss.yml's keys were written to an operator's disk and read by no reachable code. The lesson
        // this list encodes is that a layer's own suite cannot answer the question this test asks.
        final RuntimeFixtures.Harness harness = started();

        assertAll(
                () -> assertEquals(0, harness.runtime().models().size()),
                () -> assertEquals(0, harness.runtime().decorations().size()),
                () -> assertEquals(0, harness.runtime().vehicles().size()),
                () -> assertEquals(0, harness.runtime().bosses().count()),
                // Not merely present: the bounds have to come off the live configuration, which is the
                // half that proves the settings source was wired rather than a default handed in.
                () -> assertEquals(100, harness.runtime().bosses().getBounds().maxLevel()),
                // Both listeners exist and are the layer's own. They are registered by create(Plugin),
                // which needs a server; what is assertable here is that the runtime can produce them,
                // because a null here is a boss that takes platform damage straight to its vanilla health.
                () -> assertNotNull(harness.runtime().bosses().listener()),
                () -> assertNotNull(harness.runtime().bosses().projectileListener()),
                () -> assertTrue(harness.runtime().creatureAi().isPresent(),
                        "the AI service has to be published when an adapter resolved"),
                () -> assertTrue(harness.runtime().loop().isRunning()),
                () -> assertTrue(harness.runtime().drivers().isRunning()),
                () -> assertTrue(harness.runtime().view().isRunning()),
                // Three repeating tasks for the whole server, each dispatched once: the simulation loop,
                // the decoration driver loop and the view culling pass. Anything more would be a loop
                // per model. The per-player viewer samplers are not among them — those are entity
                // scheduled, which is the one thing this scheduler is not.
                () -> assertEquals(3, harness.scheduler().dispatches().size()));
    }

    @Test
    void aModelBoundThroughTheApiSpawnsAndStepsOnTheRuntimesOwnLoop() {
        final RuntimeFixtures.Harness harness = started();
        final ModelBinder binder = harness.runtime().models();

        final RiggedModel model = binder.bind(RuntimeFixtures.rig(), RuntimeFixtures.entity());
        final boolean spawned = model.spawn();

        assertAll(
                () -> assertTrue(spawned),
                () -> assertTrue(model.isAlive()),
                // The registration is what makes the model move: a bound model nothing registered is a
                // model standing still with a tracker open.
                () -> assertEquals(1, harness.runtime().loop().size()),
                () -> assertEquals(1, harness.runtime().models().size()),
                // Past the three dispatches start() recorded: the simulation loop, the decoration
                // driver loop and the view culling pass.
                () -> assertEquals(List.of("model0-render", "model0-schedule"),
                        this.journal.events().subList(3, this.journal.events().size()),
                        "a spawn opens the renderer-side binding and then dispatches the sampler"));
    }

    @Test
    void aDecorationBoundThroughTheApiRegistersWithBothServerWideLoops() {
        final RuntimeFixtures.Harness harness = started();
        final DecorationBinder binder = harness.runtime().decorations();

        final Decoration decoration = binder.bind(RuntimeFixtures.rig(), location());
        final boolean spawned = decoration.spawn();

        assertAll(
                () -> assertTrue(spawned),
                () -> assertTrue(decoration.isAlive()),
                () -> assertEquals(1, harness.runtime().loop().size()),
                // A decoration has no entity to be driven by, so without the driver loop it is a model
                // that hangs perfectly still forever. Both registrations, or neither is any use.
                () -> assertEquals(1, harness.runtime().drivers().size()),
                () -> assertEquals(1, harness.runtime().decorations().size()));
    }

    @Test
    void turningGlowOffTravelsFromThePublishedApiToTheRendererSeamOnBothRigPaths() {
        // The one assertion about the glow channel that covers the whole engine rather than one layer.
        // Both halves of the owner's report ("the glow never comes off") are answered here, through the
        // real runtime, the real binder and the real model handle: a false leaves Model.setGlow and a
        // false arrives at the renderer seam, so nothing between the two holds, latches or inverts it.
        //
        // The decoration half could not have passed before 2.1.0 at all — DecorationImpl implemented
        // none of the appearance vocabulary, so every one of these calls was Model's empty default and
        // the backend adapter behind this seam was unreachable code.
        final RuntimeFixtures.Harness harness = started();

        final RiggedModel model = harness.runtime().models()
                .bind(RuntimeFixtures.rig(), RuntimeFixtures.entity());
        model.spawn();
        final Decoration decoration = harness.runtime().decorations()
                .bind(RuntimeFixtures.rig(), location());
        decoration.spawn();

        model.setGlow(true);
        model.setBoneGlow("head", true);
        decoration.setGlow(true);
        decoration.setBoneGlow("head", true);

        assertAll(
                () -> assertEquals(Boolean.TRUE, harness.anchors().getLast().rendering().glow()),
                () -> assertEquals(Boolean.TRUE, harness.anchors().getLast().rendering().boneGlow()),
                () -> assertEquals(Boolean.TRUE, harness.worlds().getLast().rendering().glow()),
                () -> assertEquals(Boolean.TRUE, harness.worlds().getLast().rendering().boneGlow()));

        model.setGlow(false);
        model.setBoneGlow("head", false);
        decoration.setGlow(false);
        decoration.setBoneGlow("head", false);

        assertAll(
                () -> assertEquals(Boolean.FALSE, harness.anchors().getLast().rendering().glow(),
                        "a rigged model's glow-off has to reach the renderer as off"),
                () -> assertEquals(Boolean.FALSE, harness.anchors().getLast().rendering().boneGlow()),
                () -> assertEquals("head", harness.anchors().getLast().rendering().bone()),
                () -> assertEquals(Boolean.FALSE, harness.worlds().getLast().rendering().glow(),
                        "and so does a decoration's, which reached nothing at all before 2.1.0"),
                () -> assertEquals(Boolean.FALSE, harness.worlds().getLast().rendering().boneGlow()),
                () -> assertEquals("head", harness.worlds().getLast().rendering().bone()));
    }

    @Test
    void aVehicleIsBuiltOnTheModelBinderAndNotBesideIt() {
        // The construction-order proof. VehicleVisualFactory.binding(ModelBinder) means the model binder
        // has to exist before the vehicle binder; the observable consequence is that creating a vehicle
        // produces a model in the *binder's* registry, which is also what makes the model get torn down
        // at shutdown rather than leaking its sampler.
        final RuntimeFixtures.Harness harness = started();
        final VehicleBinder binder = harness.runtime().vehicles();

        final Vehicle vehicle = binder.create(
                RuntimeFixtures.rig(), RuntimeFixtures.vehicleProfile(), RuntimeFixtures.entity());

        assertAll(
                () -> assertTrue(vehicle.isAlive()),
                () -> assertEquals(1, harness.runtime().vehicles().size()),
                () -> assertEquals(1, harness.runtime().models().size(),
                        "a vehicle's visual has to be a model the binding layer handed out"),
                () -> assertEquals(1, harness.runtime().loop().size()),
                () -> assertEquals(1, harness.anchors().size()),
                () -> assertEquals(1, harness.hosts().size()));
    }

    @Test
    void theAiServiceInstallsAPlanThroughTheRuntimesOwnRuntime() {
        final RuntimeFixtures.Harness harness = started();
        final CreatureAi ai = harness.runtime().creatureAi().orElseThrow();

        final Mob mob = RuntimeFixtures.mob();
        ai.install(RuntimeFixtures.plan(), mob).join();

        assertAll(
                () -> assertEquals(1, harness.brains().liveInstallations()),
                // The bounds come from ai.yml through the runtime's own source, not from the plan.
                () -> assertEquals(RuntimeFixtures.AI_BOUNDS, ai.getBounds()));
    }

    // ---------------------------------------------------------------- shutdown

    @Test
    void shutdownStopsEveryOffTickLoopBeforeItTouchesAnythingInTheWorld() {
        final RuntimeFixtures.Harness harness = started();
        spawnOneOfEverything(harness);
        this.journal.clear();

        harness.runtime().shutdown();

        final List<String> annotated = this.journal.annotated();
        assertAll(
                () -> assertEquals(List.of("cancel", "cancel", "cancel"),
                        this.journal.events().subList(0, 3),
                        "all three server-wide tasks are cancelled before anything else happens"),
                // The claim the annotation exists for: by the time any teardown is recorded, no
                // loop is live. A pass that kept running would be writing poses for models being
                // released, and no entry below could have been written while one was.
                () -> assertTrue(annotated.subList(3, annotated.size()).stream()
                                .allMatch(entry -> entry.endsWith("@loop=stopped,drivers=stopped")),
                        () -> "every teardown must happen with the loops stopped: " + annotated),
                () -> assertFalse(harness.runtime().loop().isRunning()),
                () -> assertFalse(harness.runtime().drivers().isRunning()),
                () -> assertFalse(harness.runtime().view().isRunning()));
    }

    @Test
    void shutdownTearsDownADependentLayerBeforeTheLayerItWasBuiltOn() {
        final RuntimeFixtures.Harness harness = started();
        spawnOneOfEverything(harness);
        this.journal.clear();

        harness.runtime().shutdown();

        // Read the whole sequence rather than spot-checking it: the ordering is the subject, and a
        // partial assertion would pass for a sequence that did the right things in the wrong order.
        //
        // model1 is the vehicle's visual and model0 is the standalone model, because the fake anchor
        // factory names them by creation order. model1 going first is the reverse-construction-order
        // claim: a vehicle is a dependent of the model binder, so it is torn down before it.
        assertEquals(List.of(
                        "cancel",             // the simulation loop
                        "cancel",             // the decoration driver loop
                        "cancel",             // the view culling pass
                        "vehicle0-cancel",    // the vehicle's control loop
                        "model1-cancel",      // its visual's sampler
                        "model1-detach",
                        "model1-close",
                        "decoration0-detach",
                        "decoration0-close",
                        "model0-cancel",      // and only then the model nothing else owned
                        "model0-detach",
                        "model0-close",
                        "ai-uninstall"),
                this.journal.events());
    }

    @Test
    void shutdownReachesEveryMandatoryHookAndLeavesNothingScheduled() {
        final RuntimeFixtures.Harness harness = started();
        spawnOneOfEverything(harness);

        harness.runtime().shutdown();

        assertAll(
                // The five methods each documented as mandatory on disable, by their effects.
                () -> assertEquals(0, harness.runtime().models().size(), "ModelBinderImpl.despawnAll"),
                () -> assertEquals(0, harness.runtime().decorations().size(),
                        "DecorationBinderImpl.despawnAll"),
                () -> assertEquals(0, harness.runtime().vehicles().size(),
                        "VehicleBinderImpl.despawnAll"),
                () -> assertEquals(0, harness.brains().liveInstallations(), "AiRuntime.shutdown"),
                () -> assertEquals(0, harness.scheduler().live(),
                        "SimulationLoop.stop and DecorationDriverLoop.stop"),

                // And the property all five exist for: a region- or entity-scheduled repeating task is
                // never swept for a plugin, so anything still dispatched here outlives the classloader.
                () -> assertTrue(harness.anchors().stream()
                                .allMatch(RecordingEntityAnchor::isSamplerCancelled),
                        "every anchor sampler has to be cancelled by hand"),
                () -> assertTrue(harness.hosts().stream()
                                .allMatch(RecordingVehicleHost::isControlCancelled),
                        "every vehicle control loop has to be cancelled by hand"),
                () -> assertTrue(harness.runtime().rigs().isEmpty()),
                () -> assertTrue(harness.runtime().isStopped()));
    }

    @Test
    void shutdownEmptiesTheHudElementRegistry() {
        // A registry that outlived the runtime would hold other plugins' objects, resolved from other
        // plugins' classloaders, listed as live — which is the hazard onDisable calls shutdown() first
        // for. A well-behaved consumer calls unregisterAll from its own onDisable; this covers the one
        // that does not, and the plugin-disable order that puts us first.
        final RuntimeFixtures.Harness harness = started();
        final Plugin contributor = RuntimeFixtures.plugin();
        harness.runtime().hudElements().register(contributor, "extras", "third-party:thing", 1,
                view -> Optional.of(Component.text("x")));
        assertEquals(1, harness.runtime().hudElements().registrations().size());

        harness.runtime().shutdown();

        assertEquals(List.of(), harness.runtime().hudElements().registrations());
    }

    @Test
    void theHudElementCeilingIsReadFromTheLiveSnapshotRatherThanCaptured() {
        // The key is hot-reloadable like everything else, so a registration asks the snapshot rather
        // than a figure read when the runtime was built. Sixteen is the shipped default; the assertion
        // is that the seventeenth is refused by name rather than admitted.
        final RuntimeFixtures.Harness harness = started();
        final Plugin contributor = RuntimeFixtures.plugin();
        for (int element = 0; element < 16; element++) {
            harness.runtime().hudElements().register(contributor, "extras", "e" + element, element,
                    view -> Optional.empty());
        }

        assertTrue(assertThrows(IllegalStateException.class,
                () -> harness.runtime().hudElements().register(contributor, "extras", "over", 99,
                        view -> Optional.empty()))
                .getMessage().contains("hud.maxElements"));
    }

    @Test
    void shutdownIsIdempotent() {
        final RuntimeFixtures.Harness harness = started();
        spawnOneOfEverything(harness);
        harness.runtime().shutdown();
        this.journal.clear();

        harness.runtime().shutdown();
        harness.runtime().shutdown();

        // A plugin manager that disables an already-disabled plugin, or a double onDisable, must not
        // re-run the sequence: every hook below it is idempotent, so the cost would only be a second
        // summary line claiming to have torn down nothing — but a latch is cheaper than trusting five
        // collaborators to stay idempotent forever.
        assertEquals(List.of(), this.journal.events());
    }

    // -------------------------------------------------------- the capability lines

    @Test
    void theEnableLineStatesTheLaunchCeilingAndWhatInheritsIt() {
        // The figure an operator checks against, and the one thing no key they can open says: the
        // ceiling is a FRACTION, and what the platform's velocity ceiling is measured against is that
        // fraction times four other numbers. At the shipped defaults that is
        // 1 x sin45 x (0.5 x 2.5 x 1.15) = 1.0164, and nothing inherits it.
        final RuntimeFixtures.Harness harness = started();

        final String line = harness.oneLineContaining("Vehicle launches");

        assertAll(
                () -> assertTrue(line.contains(Float.toString(
                                ConfigMapper.worstLaunchBlocksPerTick(1F, 0.5F, 2.5F, 1.15F))),
                        () -> "the absolute launch, not the fraction: " + line),
                () -> assertTrue(line.contains("terrain.maxLaunchEfficiency"), () -> line),
                () -> assertTrue(line.contains("terrain.groundLaunchEfficiency is 0"),
                        () -> "the shipped default is the identity and the line has to say so: " + line),
                () -> assertFalse(line.contains("forbidden"),
                        () -> "a permissive ceiling is not a refusal: " + line));
    }

    @Test
    void theEnableLineSaysSoWhenTheServerForbidsJumpingAndWhenSomethingInheritsIt() {
        // Both branches, because each one is the honest report of a state an operator chose and would
        // otherwise have no way to tell from the other. A zero ceiling is wholesale: it refuses the
        // profile rather than weakening the jump, so the plugin that asked spawns nothing.
        final Path forbids = this.directory.resolve("forbids");
        RuntimeFixtures.write(forbids, ConfigFile.VEHICLE,
                "terrain:", "  maxLaunchEfficiency: 0.0");
        final RuntimeFixtures.Harness forbidden = startedIn(forbids);

        final Path inherits = this.directory.resolve("inherits");
        RuntimeFixtures.write(inherits, ConfigFile.VEHICLE,
                "terrain:", "  groundLaunchEfficiency: 0.75");
        final RuntimeFixtures.Harness inherited = startedIn(inherits);

        assertAll(
                () -> assertTrue(forbidden.oneLineContaining("Vehicle launches").contains("forbidden"),
                        () -> forbidden.oneLineContaining("Vehicle launches")),
                () -> assertTrue(forbidden.oneLineContaining("Vehicle launches")
                                .contains("does not spawn that vehicle at all"),
                        "the consequence, which is the half that surprises people"),
                () -> assertTrue(inherited.oneLineContaining("Vehicle launches")
                                .contains("redirects 0.75 of its speed"),
                        () -> inherited.oneLineContaining("Vehicle launches")));
    }

    @Test
    void theEnableLineStatesWhatABossMayFieldAsAProductAcrossTwoFiles() {
        // The boss layer is REACHABLE, which is the assertion this test exists for rather than the
        // wording. Every class in api.boss and internal.boss was built complete, tested on its own and
        // wired into nothing at all: BossRuntime was never constructed, neither listener was ever
        // registered, and boss.yml's 29 keys were written to an operator's disk and read by no code a
        // running server could reach. A capability line is the cheapest thing that cannot be true unless
        // the layer is actually assembled, because the figure in it comes off the live settings source.
        //
        // The figure itself is the jump line's shape: a product across boss.yml's own summon ceiling and
        // ai.yml's sensor ceiling, which is why no single key an operator opens says it.
        final RuntimeFixtures.Harness harness = started();

        final String line = harness.oneLineContaining("Bosses:");

        assertAll(
                () -> assertTrue(line.contains("retained scheduled tasks"),
                        () -> "the product, which is the whole reason the line exists: " + line),
                () -> assertTrue(line.contains("sensors apiece from ai.yml"),
                        () -> "it has to name the other file, or the product is unattributable: " + line),
                () -> assertTrue(line.contains("correctness ceiling"),
                        () -> "maxSummonSpreadBlocks is the one ceiling here that is not about balance,"
                                + " and on plain Paper a wrong-region spawn passes silently: " + line));
    }

    @Test
    void theTeardownStopsTheBossLayerAndSaysSo() {
        // Two halves. The count in the summary is what proves shutdown() reaches the boss layer at all —
        // without the call the line simply has no boss clause, so this fails by absence rather than by a
        // wrong number. And the ORDER matters as much: a boss's visual, every modelled projectile's
        // carrier and every summon's model all came from the model binder, so the boss layer has to be
        // swept before the three despawnAll() calls, exactly as the vehicle layer is.
        final RuntimeFixtures.Harness harness = started();

        harness.runtime().shutdown();

        final String summary = harness.oneLineContaining("Stopped:");
        assertAll(
                () -> assertTrue(summary.contains("0 boss(es)"),
                        () -> "the boss clause is what says shutdown() reached the layer: " + summary),
                () -> assertTrue(summary.indexOf("boss(es)") < summary.indexOf("AI installation(s)"),
                        () -> "a boss is torn down before the AI layer it may hold a brain hold on: "
                                + summary),
                () -> assertTrue(harness.runtime().bosses().count() == 0,
                        "and the layer itself reports empty"));
    }

    // ------------------------------------------------------------- animations/

    @Test
    void theAnimationFolderIsReadAfterTheRigsAndItsDiagnosticsReachTheConsole() {
        // Two claims, and the second is the one that could not be got at any other way.
        //
        // 1. animations/ is read at all. PoseAnimationLoader had no caller anywhere in main, so every
        //    file an operator wrote was parsed by nothing and animation.yml's four ceilings bounded
        //    nothing — the same shape the boss layer was in.
        //
        // 2. It is read AFTER the rigs. Every rig-dependent check — a bone the rig does not declare, a
        //    model: assertion that disagrees — is performed against whatever is loaded at the time, so a
        //    pass that ran first would report a clean load for a file naming a bone that does not exist.
        //    The assertion for it is the DIAGNOSTIC: this file names a bone no rig in this fixture has,
        //    and the warning can only appear if the rig was already there to be contradicted.
        // A rig on disk, because the fixture's temp folder has none: loadRigs() writes the commented
        // example into a fresh rigs/ and returns WITHOUT loading it, so a first start has an empty
        // registry and no rig-dependent check could fire whatever the order was.
        RuntimeFixtures.writeFile(this.directory.resolve("rigs"), "parcel.yml",
                "name: parcel",
                "model: parcel",
                "kind: decoration",
                "gait:",
                "  enabled: false",
                "bones:",
                "  body: {}");
        RuntimeFixtures.writeFile(this.directory.resolve("animations"), "wrong_bone.yml",
                "name: wrong_bone",
                "rig: parcel",
                "duration: 20",
                "tracks:",
                "  nosuchbone:",
                "    rotate:",
                "      - { t: 0,  pitch: 0 }",
                "      - { t: 10, pitch: 30 }");

        final RuntimeFixtures.Harness harness = started();

        final String line = harness.oneLineContaining("pose animation(s) from");
        assertAll(
                () -> assertTrue(line.contains("Loaded 1 pose animation(s)"),
                        () -> "a bone warning does not withdraw the animation: " + line),
                () -> assertEquals(1, harness.runtime().animations().size()),
                () -> assertTrue(harness.runtime().animations().contains("wrong_bone")),
                () -> assertTrue(harness.lines().stream()
                                .anyMatch(each -> each.contains("nosuchbone")),
                        () -> "the rig-dependent check has to have run, which it only can if the rigs"
                                + " were loaded first: " + harness.lines()));
    }

    @Test
    void aServerWithNoAnimationFolderSaysNothingAndShipsNoExample() {
        // Deliberately unlike rigs/, which ships a commented example on a fresh installation. A server
        // with no rigs can render nothing; a server with no animations is an ordinary server, so putting
        // a file on every operator's disk would be this plugin advertising a feature they did not ask
        // for. The absence of a line is the assertion, and it is worth pinning because the obvious
        // symmetry with loadRigs() is the change somebody will make.
        final RuntimeFixtures.Harness harness = started();

        assertAll(
                () -> assertTrue(harness.runtime().animations().isEmpty()),
                () -> assertFalse(Files.exists(this.directory.resolve("animations")),
                        "no example is written"),
                () -> assertTrue(harness.lines().stream()
                                .noneMatch(each -> each.contains("pose animation(s) from")),
                        () -> "there is no question to answer, so there is no line: " + harness.lines()));
    }

    // ------------------------------------------------------------------ reload

    @Test
    void anAppliedReloadRedispatchesEveryLayerThatOwnsARepeatingTask() {
        final RuntimeFixtures.Harness harness = started();
        spawnOneOfEverything(harness);
        final long loopPeriodBefore = harness.runtime().loop().scheduledPeriodNanos();
        final long driverPeriodBefore = harness.runtime().drivers().scheduledPeriodNanos();

        movePeriods();
        final ConfigReloadResult result = harness.runtime().reload();

        assertAll(
                () -> assertTrue(result.applied(), result::summary),

                // 1. The simulation loop. 40 Hz still divides the 20 Hz emission rate, so the cadence
                //    is coherent and the reload is about the dispatched period alone.
                () -> assertEquals(40, harness.runtime().loop().simulationHz()),
                () -> assertEquals(1_000_000_000L / 40,
                        harness.runtime().loop().scheduledPeriodNanos()),
                () -> assertNotEquals(loopPeriodBefore,
                        harness.runtime().loop().scheduledPeriodNanos()),

                // 2. Every bound model's own per-entity sampler.
                () -> assertTrue(harness.anchors().stream()
                                .allMatch(anchor -> anchor.scheduleCount() == 2),
                        "every sampler has to be cancelled and dispatched again"),
                () -> assertTrue(harness.anchors().stream()
                                .allMatch(anchor -> anchor.periodTicks() == 3L),
                        () -> "at the new period: " + harness.anchors().stream()
                                .map(RecordingEntityAnchor::periodTicks).toList()),

                // 3. Every vehicle's control loop.
                () -> assertEquals(2, harness.hosts().getFirst().repeatCount()),
                () -> assertEquals(2L, harness.hosts().getFirst().periodTicks()),

                // 4. The one decoration driver loop.
                () -> assertEquals(1_000_000_000L / 10,
                        harness.runtime().drivers().scheduledPeriodNanos()),
                () -> assertNotEquals(driverPeriodBefore,
                        harness.runtime().drivers().scheduledPeriodNanos()),

                // And the rigs, re-read against the snapshot that was actually published.
                () -> assertEquals(1, harness.runtime().rigs().size(),
                        "the example rig written on first start has to be picked up"));
    }

    @Test
    void aRefusedReloadRedispatchesNothingAtAll() {
        final RuntimeFixtures.Harness harness = started();
        spawnOneOfEverything(harness);
        final ConfigSnapshot live = harness.configs().snapshot();
        final long loopPeriodBefore = harness.runtime().loop().scheduledPeriodNanos();
        final long driverPeriodBefore = harness.runtime().drivers().scheduledPeriodNanos();

        // Every period moved, and one file that cannot be accepted: minMass above maxMass is legal YAML
        // and refused arithmetic. A reload is all or nothing, so the periods must not be applied either.
        movePeriods();
        RuntimeFixtures.write(this.directory, ConfigFile.PHYSICS, "minMass: 50.0");
        final ConfigReloadResult result = harness.runtime().reload();

        assertAll(
                () -> assertFalse(result.applied()),
                () -> assertSame(live, harness.configs().snapshot(),
                        "the live snapshot has to be the same object, not an equal one"),
                () -> assertEquals(loopPeriodBefore,
                        harness.runtime().loop().scheduledPeriodNanos()),
                () -> assertEquals(driverPeriodBefore,
                        harness.runtime().drivers().scheduledPeriodNanos()),
                () -> assertTrue(harness.anchors().stream()
                                .allMatch(anchor -> anchor.scheduleCount() == 1),
                        "no sampler may be re-dispatched at a rate no file describes"),
                () -> assertEquals(1, harness.hosts().getFirst().repeatCount()),
                // Rigs too: re-reading them against a rejected snapshot would be exactly the
                // half-applied state the configuration layer exists to refuse.
                () -> assertTrue(harness.runtime().rigs().isEmpty()));
    }

    // --------------------------------------------------- the settings sources

    @Test
    void everySettingsSourceAnswersTheSameInstanceWhileConfigurationIsUnchanged() {
        // THE regression test. ModelSimulation.step detects a reloaded calibration by comparing the
        // solver it is handed against the one it holds BY IDENTITY, and rebuilds its PhysicsState when
        // they differ. A source that allocates per call therefore makes that guard fire on every step,
        // and every firing zeroes the physics, clears the pose, resets the locomotion, restarts the
        // cadence and clears the elapsed-time baseline — so the next delta is zero. The result is a
        // model frozen at its bind pose that nothing throws about and that no test of either class can
        // see, because the defect lives in the seam between them.
        //
        // This project has shipped that bug once. Every source is checked, not only the simulation's:
        // the others are not identity-compared today, and a seam that only happens not to be is one
        // refactor away from being one.
        final RuntimeFixtures.Harness harness = started();

        final SimulationSettings simulation = harness.runtime().simulationSettings().current();
        final RenderSettings render = harness.runtime().renderSettings().current();
        final DecorationSettings decoration = harness.runtime().decorationSettings().current();
        final VehicleSettings vehicle = harness.runtime().vehicleSettings().current();

        assertAll(
                () -> assertSame(simulation, harness.runtime().simulationSettings().current()),
                () -> assertSame(simulation.solver(),
                        harness.runtime().simulationSettings().current().solver(),
                        "the solver's identity is the one this contract is written for"),
                () -> assertSame(render, harness.runtime().renderSettings().current()),
                () -> assertSame(decoration, harness.runtime().decorationSettings().current()),
                () -> assertSame(vehicle, harness.runtime().vehicleSettings().current()),
                // Read a hundred times, which is three seconds of simulation at 30 Hz. Still one object.
                () -> assertTrue(IntStream.range(0, 100)
                                .allMatch(ignored -> harness.runtime().simulationSettings().current()
                                        .solver() == simulation.solver()),
                        "a hundred reads must not produce a hundred solvers"),
                // And the three values the vehicle source hands THROUGH rather than rebuilding, which is
                // the other half of how that bundle keeps its identity. Each is also an inertness trap:
                // an argument left off the constructor call silently substitutes the compatibility
                // identity, so the whole group of keys behind it stops being read with nothing to point
                // at. terrainSampling defaults to EVERY_STEP, hud defaults to SILENT.
                () -> assertSame(vehicle.seats(),
                        harness.runtime().vehicleSettings().current().seats()),
                () -> assertSame(vehicle.terrainSampling(),
                        harness.runtime().vehicleSettings().current().terrainSampling()),
                () -> assertSame(vehicle.hud(),
                        harness.runtime().vehicleSettings().current().hud()));
    }

    @Test
    void theVehicleSourceHandsTheConfiguredHudThroughRatherThanTheSilentIdentity() {
        // The inertness check, separate from the identity one because they fail differently. Left off the
        // constructor call the bundle takes HudSettings.SILENT, so every hud.* key in vehicle.yml is
        // unreachable: no vehicle on the server can show a rider HUD however its consumer is configured,
        // and nothing anywhere says why. The shipped defaults have the HUD on, which is what makes this
        // assertion able to tell the two apart.
        final RuntimeFixtures.Harness harness = started();

        final VehicleSettings vehicle = harness.runtime().vehicleSettings().current();

        assertAll(
                () -> assertNotSame(pandastic.studio.models.internal.vehicle.HudSettings.SILENT,
                        vehicle.hud(),
                        "the compatibility identity reaching a live runtime is the whole failure"),
                () -> assertTrue(vehicle.hud().enabled()),
                () -> assertEquals(5F, vehicle.hud().maxSendsPerSecond()),
                () -> assertEquals(120, vehicle.hud().maxLineWidth()),
                () -> assertEquals(16, vehicle.hud().maxElements()),
                // And the motor ceilings, which ride inside the bounds the snapshot stores whole.
                () -> assertEquals(1.15F, vehicle.bounds().motor().maxSpeedMultiplier()),
                () -> assertEquals(3F, vehicle.bounds().motor().maxTorqueMultiplier()),
                () -> assertEquals(0.25F, vehicle.bounds().minTurnAuthorityAtTopSpeed())
        );
    }

    @Test
    void aRefusedReloadLeavesEverySettingsSourceAnsweringTheSameInstance() {
        // The other half, and the one that matters at the moment an operator breaks a file: a refused
        // reload leaves the previous snapshot live by identity, so every source built from it must keep
        // answering the same value. If it did not, a typo in physics.yml would silently reset every
        // live PhysicsState on the server.
        final RuntimeFixtures.Harness harness = started();
        final SimulationSettings before = harness.runtime().simulationSettings().current();

        RuntimeFixtures.write(this.directory, ConfigFile.PHYSICS, "minMass: 50.0");
        assertFalse(harness.runtime().reload().applied());

        assertSame(before, harness.runtime().simulationSettings().current());
    }

    @Test
    void anAppliedReloadAnswersANewInstanceSoTheIdentityGuardFiresExactlyOnce() {
        final RuntimeFixtures.Harness harness = started();
        final SimulationSettings before = harness.runtime().simulationSettings().current();
        final DecorationSettings decorationBefore =
                harness.runtime().decorationSettings().current();

        RuntimeFixtures.write(this.directory, ConfigFile.PHYSICS, "stiffnessToRate: 180.0");
        assertTrue(harness.runtime().reload().applied());

        final SimulationSettings after = harness.runtime().simulationSettings().current();
        assertAll(
                () -> assertNotSame(before, after),
                () -> assertNotSame(before.solver(), after.solver(),
                        "a new calibration has to be a new solver, or nothing rebuilds its state"),
                // And it has to settle immediately: a second read after the swap is the same object
                // again, so the guard fires once per reload rather than once per step forever.
                () -> assertSame(after, harness.runtime().simulationSettings().current()),
                // physics.yml does not describe the ambient field, but one snapshot carries every file,
                // so the decoration value is rebuilt too. Equal, and deliberately not the same object:
                // the snapshot is the unit of publication, which is what makes a mixed-generation read
                // unrepresentable.
                () -> assertEquals(decorationBefore,
                        harness.runtime().decorationSettings().current()),
                () -> assertNotSame(decorationBefore,
                        harness.runtime().decorationSettings().current()));
    }

    // ------------------------------------------------------------------ helpers

    /** One model, one decoration and one vehicle, all spawned, through the published interfaces. */
    private void spawnOneOfEverything(@NotNull RuntimeFixtures.Harness harness) {
        final Rig rig = RuntimeFixtures.rig();

        final RiggedModel model = harness.runtime().models().bind(rig, RuntimeFixtures.entity());
        model.spawn();

        final Decoration decoration = harness.runtime().decorations().bind(rig, location());
        decoration.spawn();

        harness.runtime().vehicles()
                .create(rig, RuntimeFixtures.vehicleProfile(), RuntimeFixtures.entity());

        harness.runtime().creatureAi().orElseThrow()
                .install(RuntimeFixtures.plan(), RuntimeFixtures.mob()).join();
    }

    /** Moves the configured period of all four layers that own a repeating task. */
    private void movePeriods() {
        RuntimeFixtures.write(this.directory, ConfigFile.SIMULATION,
                "loopRateHz: 40", "decorationDriverUpdateHz: 10");
        RuntimeFixtures.write(this.directory, ConfigFile.BINDING, "samplePeriodTicks: 3");
        RuntimeFixtures.write(this.directory, ConfigFile.VEHICLE, "controlPeriodTicks: 2");
    }

    /**
     * A location in a world that answers nothing.
     *
     * <p>Held in a local for the duration of the call because {@link Location} keeps a reference to its
     * world that is allowed to be cleared; the decoration layer reads the world and the five numbers
     * once, here, and keeps a value rather than the location.
     */
    private @NotNull Location location() {
        final World world = world();
        return new Location(world, 0D, 64D, 0D, 0F, 0F);
    }

    private @NotNull World world() {
        return (World) Proxy.newProxyInstance(
                ModelRuntimeTest.class.getClassLoader(),
                new Class<?>[]{World.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "FakeWorld";
                    default -> null;
                });
    }
}
