package pandastic.studio.models.internal.input;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.input.InputCapability;
import pandastic.studio.models.api.input.PlayerInputController;
import pandastic.studio.models.internal.nms.InputCaptureBridge;
import pandastic.studio.models.internal.nms.NmsBridge;
import pandastic.studio.models.internal.sim.SimulationClock;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The input layer, assembled: the capture sources this server can have, the controller they feed, and
 * the player lifecycle that attaches and forgets.
 *
 * <h2>What it decides</h2>
 * Exactly one thing that nothing else can: which capture sources exist on this server. The platform
 * source always does. The packet source does when there is an NMS adapter whose capture bridge reports
 * itself available <em>and</em> the operator has not switched it off — three conditions with three
 * different operator responses, which is why the reason is a sentence rather than a boolean.
 *
 * <p>Everything downstream is then a function of the resulting capability set:
 * {@link PlayerInputController#capabilities()} publishes it, {@link PlayerInputController#bind} checks
 * a binding against it, and {@link #unavailableReason()} is what {@link #start()} logs once.
 *
 * <h2>Why the degradation is logged once and not refused</h2>
 * Because the half that survives is the larger half. Without the packet source a consumer still sees
 * every movement key, every action input, and can still stop an action; what it loses is stopping a
 * movement key and seeing an input before the server does. Refusing to build the layer over that would
 * take working functionality away to punish a missing optional one — the same judgement the AI layer
 * makes about a missing adapter, and the same shape of answer.
 *
 * <h2>The player lifecycle <em>is</em> the staleness policy</h2>
 * There used to be a configured staleness window instead: past it, a player's published input read as
 * idle, on the argument that a client which disconnects mid-key never sends the release. The argument
 * was right and the window could not implement it, because the age it measured was the age of the last
 * input <strong>change</strong> — a held key publishes once and then nothing — so a rider holding two
 * keys steadily lost every control a second and a half in. At the packet level "held steadily" and
 * "client gone" are the same observation, namely none, so no duration could have told them apart.
 *
 * <p>What can tell them apart is this class's four event handlers, and each is the exact moment one of
 * the two things actually happened:
 *
 * <table>
 *   <caption>What ends or re-reads a player's input</caption>
 *   <tr><th>Event</th><th>Does</th><th>Because</th></tr>
 *   <tr><td>quit</td><td>detach and <strong>forget</strong></td>
 *       <td>the exact moment the server stops believing the connection. A clean quit, a kick and a
 *           keep-alive timeout all arrive here, which is why this one handler covers the whole of the
 *           hazard the window was aimed at</td></tr>
 *   <tr><td>death</td><td><strong>forget</strong></td>
 *       <td>a client on the death screen sends no input, so the last thing they were holding is not an
 *           instruction any more. This handler is the <em>only</em> thing that stops it being obeyed:
 *           a dead player is <strong>not</strong> dismounted — {@code ServerPlayer.die} contains no
 *           {@code unRide}, and the dismount is in {@code ServerPlayer.respawn} — so their seat is
 *           still theirs and a vehicle would keep reading them</td></tr>
 *   <tr><td>respawn</td><td><strong>resync</strong></td>
 *       <td>pairs with the death clear. Without it a player who held forward through their own death
 *           would be unobserved until they let go — which is the removed window's bug in miniature.
 *           The retained input survives a respawn, which is what makes the re-read say something: the
 *           same {@code ServerPlayer} is reused and only two things ever write its retained input, its
 *           constructor and the input packet</td></tr>
 *   <tr><td>world change</td><td><strong>resync</strong></td>
 *       <td>a cross-world move dismounts the player and, on a regionised server, hands them to another
 *           region. Re-reading the server's retained value there is what keeps our published view and
 *           the server's own belief the same statement</td></tr>
 * </table>
 *
 * <p>Note the asymmetry, which is the point: leaving <em>clears</em>, and everything else
 * <em>re-reads</em>. A clear with no re-read strands a player holding a key, because the client will
 * not mention it again until it changes.
 *
 * <p>The residual, stated rather than papered over: a connection that is open but has stopped talking
 * is indistinguishable from a present player holding a key. The server resolves it with its own
 * keep-alive, and the quit handler fires when it does. Nothing shorter is available — and the platform
 * accepts the same bound for its own vehicles, which it steers from the retained input with no window.
 *
 * <h2>Shutdown</h2>
 * {@link #shutdown()} stops the sources, unregisters the lifecycle listener, and closes every binding.
 * It has to run before the plugin's classloader closes: a packet handler left in a player's pipeline
 * holds our classes, and the first lazy class load after that close fails in a stack trace that points
 * nowhere near here. That is the same hazard {@code ModelRuntime.shutdown()} exists to avoid, and this
 * belongs in the same sequence.
 */
public final class InputRuntime implements Listener {

    private final @NotNull Plugin plugin;
    private final @NotNull ComponentLogger logger;
    private final @NotNull PlayerInputControllerImpl controller;
    private final @NotNull List<InputCaptureSource> sources;
    private final @Nullable String unavailableReason;

    private boolean started;

    private InputRuntime(
            @NotNull Plugin plugin,
            @NotNull ComponentLogger logger,
            @NotNull PlayerInputControllerImpl controller,
            @NotNull List<InputCaptureSource> sources,
            @Nullable String unavailableReason
    ) {
        this.plugin = plugin;
        this.logger = logger;
        this.controller = controller;
        this.sources = List.copyOf(sources);
        this.unavailableReason = unavailableReason;
    }

    /**
     * Assembles the layer against the real server.
     *
     * <p>Nothing is started and no listener is registered; see {@link #start()}. A caller that decides
     * not to enable has nothing to unwind.
     *
     * @param plugin   the plugin whose listeners and schedulers this layer uses
     * @param logger   where the one capability line goes
     * @param clock    the monotonic clock every observation is stamped with
     * @param settings where the tuning, the switches and the limits come from
     * @param bridge   the NMS adapter, or {@code null} when this server has none
     * @return the assembled layer
     */
    public static @NotNull InputRuntime create(
            @NotNull Plugin plugin,
            @NotNull ComponentLogger logger,
            @NotNull SimulationClock clock,
            @NotNull InputSettingsSource settings,
            @Nullable NmsBridge bridge
    ) {
        Objects.requireNonNull(plugin, "plugin");
        Objects.requireNonNull(logger, "logger");
        Objects.requireNonNull(clock, "clock");
        Objects.requireNonNull(settings, "settings");

        final List<InputCaptureSource> sources = new ArrayList<>(2);
        sources.add(new PlatformInputCaptureSource(plugin, clock, settings));

        final String reason = packetSource(bridge, settings, clock, sources);

        return create(
                plugin,
                logger,
                clock,
                settings,
                sources,
                reason,
                RegionDispatcher.entityScheduler(plugin),
                InputFaultSink.throttled(settings, clock,
                        (message, failure) -> logger.error(
                                Component.text(message, NamedTextColor.RED), failure)));
    }

    /**
     * Assembles the layer over explicit seams.
     *
     * <p>The test seam, and the one place the whole object graph is visible: capture sources, the
     * region hop and the fault policy are all supplied, so the dispatcher, the conflict reporting and
     * the degraded capability set can be exercised with no server anywhere.
     *
     * @param plugin            the plugin the lifecycle listener is registered for
     * @param logger            where the one capability line goes
     * @param clock             the monotonic clock
     * @param settings          where the configuration comes from
     * @param sources           the capture sources, in the order they are started
     * @param unavailableReason the sentence naming what is missing, or {@code null}
     * @param regions           how a handler gets onto the player's own thread
     * @param faults            where a handler's exception goes
     * @return the assembled layer
     */
    public static @NotNull InputRuntime create(
            @NotNull Plugin plugin,
            @NotNull ComponentLogger logger,
            @NotNull SimulationClock clock,
            @NotNull InputSettingsSource settings,
            @NotNull List<InputCaptureSource> sources,
            @Nullable String unavailableReason,
            @NotNull RegionDispatcher regions,
            @NotNull InputFaultSink faults
    ) {
        final EnumSet<InputCapability> capabilities = EnumSet.noneOf(InputCapability.class);
        for (final InputCaptureSource source : sources) {
            capabilities.addAll(source.capabilities());
        }

        final PlayerInputControllerImpl controller = new PlayerInputControllerImpl(
                settings, clock, regions, faults, capabilities, unavailableReason);
        return new InputRuntime(plugin, logger, controller, sources, unavailableReason);
    }

    /**
     * Adds the packet source if this server can have one, and returns the reason if it cannot.
     *
     * <p>Three refusals, three sentences. The operator reading the log needs to know which of them it
     * was, because the response to each is different: rebuild with the module, upgrade or wait for an
     * adapter, or turn the key back on.
     *
     * <p>Package-private rather than private because it is the whole of the degraded-path decision and
     * the only part of this class that can be exercised without a server: a test hands it a null
     * bridge, a declining one and a disabling configuration, and asserts on the three sentences and on
     * whether a source was added.
     */
    static @Nullable String packetSource(
            @Nullable NmsBridge bridge,
            @NotNull InputSettingsSource settings,
            @NotNull SimulationClock clock,
            @NotNull List<InputCaptureSource> sources
    ) {
        if (!settings.current().packetSourceEnabled()) {
            return "Packet-level input capture is switched off in input.yml"
                    + " (packetSourceEnabled: false). Movement and action inputs are still observed"
                    + " through the platform's own api; a movement input cannot be suppressed.";
        }
        if (bridge == null) {
            return "Packet-level input capture is unavailable: this server has no NMS adapter, so"
                    + " either the adapter module was left out of the build"
                    + " (-PintegratedModels.nms=false) or none shipped for this Minecraft version."
                    + " Movement and action inputs are still observed through the platform's own api;"
                    + " a movement input cannot be suppressed.";
        }

        final InputCaptureBridge capture = bridge.inputCapture();
        if (!capture.isAvailable()) {
            return "Packet-level input capture is unavailable: " + capture.describe()
                    + ". Movement and action inputs are still observed through the platform's own api.";
        }

        sources.add(new BridgeInputCaptureSource(capture, clock));
        return null;
    }

    /** What a consumer reaches through the api. */
    public @NotNull PlayerInputController controller() {
        return this.controller;
    }

    /**
     * Why this server's input capture is less than complete, if it is.
     *
     * @return the sentence, or {@code null} when nothing is missing
     */
    public @Nullable String unavailableReason() {
        return this.unavailableReason;
    }

    /** What the started sources between them can do. */
    public @NotNull Set<InputCapability> capabilities() {
        return this.controller.capabilities();
    }

    /**
     * Starts every source, registers the player lifecycle, and says once what this server can do.
     *
     * <p>Attaching the players who are <em>already</em> online is not an edge case: a plugin that is
     * reloaded, or installed with players on, would otherwise capture nothing from them until they
     * rejoined. Each attach is dispatched on that player's own entity scheduler, because reaching a
     * player's connection goes through the player and a player may only be touched from the region
     * that owns it.
     */
    public synchronized void start() {
        if (this.started) {
            return;
        }
        this.started = true;

        for (final InputCaptureSource source : this.sources) {
            source.start(this.controller);
        }
        this.plugin.getServer().getPluginManager().registerEvents(this, this.plugin);

        for (final Player player : this.plugin.getServer().getOnlinePlayers()) {
            player.getScheduler().run(this.plugin, ignored -> attach(player), null);
        }

        final StringBuilder line = new StringBuilder("Input capture: ");
        for (int index = 0; index < this.sources.size(); index++) {
            if (index > 0) {
                line.append(" + ");
            }
            line.append(this.sources.get(index).name());
        }
        this.logger.info(Component.text(line.toString()));

        // Logged once, and as a warning rather than an error: what is missing is a capability, not a
        // fault, and an operator asking why a movement key cannot be suppressed has no other way to
        // find out which of the three reasons it was.
        if (this.unavailableReason != null) {
            this.logger.warn(Component.text(this.unavailableReason, NamedTextColor.YELLOW));
        }
    }

    /**
     * Stops every source, unregisters the lifecycle listener, and closes every binding.
     *
     * <p>Idempotent, and does not throw. Must run before the plugin's classloader closes; see the
     * class note.
     *
     * @return how many bindings were closed
     */
    public synchronized int shutdown() {
        if (!this.started) {
            return 0;
        }
        this.started = false;

        HandlerList.unregisterAll(this);
        for (final InputCaptureSource source : this.sources) {
            source.stop();
        }
        return this.controller.shutdown();
    }

    /**
     * A player became observable.
     *
     * <p>{@link EventPriority#MONITOR} because this changes nothing about the join and wants to run
     * after anything that might cancel the player's arrival in some other sense. Attaching is
     * idempotent per source, which is what makes a double join — a relog inside one tick — harmless.
     *
     * @param event the join
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(@NotNull PlayerJoinEvent event) {
        attach(event.getPlayer());
    }

    /**
     * A player left.
     *
     * <p>Both halves matter. Detaching removes the packet handler, without which a disconnecting
     * player's pipeline keeps a reference to our classes. Forgetting drops the published state, which
     * would otherwise hold whatever was down at the moment the connection dropped — a client that goes
     * away mid-key never sends the release.
     *
     * <p>This is the whole of the connection-liveness policy, and it is sufficient because it is the
     * platform's own verdict rather than a guess at one: this event fires for a clean quit, for a kick
     * and for a keep-alive timeout alike, which are the three ways a connection ends.
     *
     * @param event the quit
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(@NotNull PlayerQuitEvent event) {
        final Player player = event.getPlayer();
        for (final InputCaptureSource source : this.sources) {
            source.detach(player);
        }
        left(player);
    }

    /**
     * A player died.
     *
     * <p>The capture stays attached — the connection is the same one and they will be back on it — but
     * the published input is dropped: a client on the death screen sends no input, so whatever was last
     * held is no longer anybody's instruction.
     *
     * <h2>Nothing else stops a dead rider driving, which is the opposite of what this used to say</h2>
     * It said the platform dismounts a dead player. It does not: {@code ServerPlayer.die} contains no
     * {@code stopRiding}, {@code unRide} or {@code ejectPassengers} call on the 26.3 server, and the only
     * {@code unRide()} on the respawn path is in {@code ServerPlayer.respawn} — so a dead player stays a
     * passenger for as long as the death screen is up. Their seat therefore does <em>not</em> empty, and
     * a vehicle's follow pass keeps finding them in it. This clear is the whole of what makes a dead
     * rider stop steering, which is why it is not redundant with the seat check in
     * {@link pandastic.studio.models.internal.vehicle.VehicleSeats#readInputs} and must not be deleted as
     * if it were.
     *
     * <p>The retained value the server holds for them is untouched by the death, and
     * {@link #onRespawn} is what reads it back.
     *
     * @param event the death
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(@NotNull PlayerDeathEvent event) {
        died(event.getPlayer());
    }

    /**
     * A player came back.
     *
     * <p>A re-read rather than a clear, and that direction is the whole point: the client reports its
     * input only when it changes, so a cleared state with no re-read leaves a player holding a key
     * unobserved until they let go of it.
     *
     * <p>It has something to read because a respawn does not reset the retained input: the 26.3 server
     * reuses the same {@code ServerPlayer} — {@code respawn(...)} calls {@code unRide()}, removes the
     * player from the level and calls {@code reset()} on the <em>same</em> instance — and the only two
     * writes to its retained input are its constructor and the inbound input packet. So a player who
     * held forward through their own death is still, as far as the server is concerned, holding forward,
     * and this is the call that makes our published view say so again. (The {@code unRide()} in there is
     * also why their seat is given up here rather than at the death: see {@link #onDeath}.)
     *
     * @param event the respawn
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(@NotNull PlayerRespawnEvent event) {
        resync(event.getPlayer());
    }

    /**
     * A player arrived in another world.
     *
     * <p>Which dismounts them and, on a regionised server, moves them to another region's thread — this
     * handler runs on that new thread, which is the one allowed to read the player. Re-reading there is
     * what keeps our published view and the server's own retained value the same statement.
     *
     * @param event the world change
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onChangedWorld(@NotNull PlayerChangedWorldEvent event) {
        resync(event.getPlayer());
    }

    /**
     * Drops everything about a player who is no longer on this server.
     *
     * <p>Package-private so that the policy can be exercised without a platform event: constructing a
     * quit event needs a server, and what is worth testing is that the published input goes away.
     *
     * @param player the player who left
     */
    void left(@NotNull Player player) {
        this.controller.forget(player.getUniqueId());
    }

    /**
     * Drops a dead player's published input.
     *
     * <p>Package-private for the same reason as {@link #left(Player)}. Distinct from it only in that the
     * capture machinery is left in place, which is why the two are separate methods rather than one with
     * a flag: a reader has to be able to see that a death does not touch the connection.
     *
     * @param player the player who died
     */
    void died(@NotNull Player player) {
        this.controller.forget(player.getUniqueId());
    }

    /**
     * Re-reads what the server has retained for a player whose published input may have diverged.
     *
     * @param player the player to re-read
     */
    void resync(@NotNull Player player) {
        for (final InputCaptureSource source : this.sources) {
            source.resync(player);
        }
    }

    private void attach(@NotNull Player player) {
        for (final InputCaptureSource source : this.sources) {
            source.attach(player);
        }
    }
}
