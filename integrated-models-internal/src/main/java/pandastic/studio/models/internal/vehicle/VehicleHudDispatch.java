package pandastic.studio.models.internal.vehicle;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.vehicle.VehicleController;
import pandastic.studio.models.api.vehicle.VehicleHud;
import pandastic.studio.models.api.vehicle.VehicleHudContext;
import pandastic.studio.models.api.vehicle.VehicleHudElement;
import pandastic.studio.models.api.vehicle.VehicleHudRegistry;
import pandastic.studio.models.api.vehicle.VehicleRiderView;
import pandastic.studio.models.internal.input.InputFaultSink;

import java.util.Objects;
import java.util.Optional;

/**
 * One vehicle's view of the HUD it has to render: the consumer's template and however many third-party
 * elements, all contained.
 *
 * <h2>{@link VehicleControllerDispatch}'s twin, and why it is a separate class</h2>
 * Because every call this makes is somebody else's code on a hot path and the handling is identical, so
 * there is exactly one place that gets it right. The control step says "the riders are shown their HUD";
 * this class is the whole answer to "and what if an element throws, or the template does, or a plugin
 * contributes a line a kilobyte wide".
 *
 * <h2>The fault policy is the input layer's, deliberately not a second one</h2>
 * {@link InputFaultSink} is what a bound input handler and a {@link VehicleController} already get —
 * contain, report at most once per configured interval per failing thing, and stop calling it once it has
 * failed as many times <em>in a row</em> as the configuration permits, with a success resetting the count.
 * A HUD element is consumer code asked a question on a scheduled body; it is the same situation and it
 * gets the same answer out of the same two keys. A second pair of keys would be a second answer to one
 * question and the two would drift.
 *
 * <p>{@link RuntimeException} and {@link LinkageError} are caught, matching that layer exactly: a
 * consumer's element can reference a class its own plugin has since unloaded, which is survivable, while
 * an {@link Error} the JVM raised about itself is not something to count and carry on from.
 *
 * <h2>One asymmetry with the controller, stated because it looks inconsistent</h2>
 * A controller detaches <strong>whole and per vehicle</strong>, because one object holds one set of
 * per-vehicle invariants. An element is one object asked a question about a view and holds none we know
 * of, and it is registered once for the whole server — so both its count and its disable are
 * <strong>server-wide</strong>, carried on the registry entry rather than here. A disabled entry is
 * <em>kept</em> rather than removed, so {@link VehicleHudRegistry#registrations()} can report it: a live
 * element and a dead one must not be indistinguishable.
 *
 * <p>The consumer's own {@link VehicleHud} is the other way round: it is this vehicle's kind's template,
 * so a template that keeps throwing detaches the HUD <em>of this vehicle</em>, exactly as its controller
 * would. The count is still shared by every vehicle of the kind, because it answers "is this code
 * broken".
 *
 * <p><strong>Every call out of here honours the sink's answer, and each question has its own key.</strong>
 * There are three — the template's render, the template's element separator, and one element's
 * contribution being too wide — because the count the sink keeps is <em>consecutive</em>, so two
 * questions sharing a key would each reset the other's. And no answer may be discarded: the sink appends
 * <em>"the binding has been closed"</em> to its report once a count runs out, so a caller that ignored
 * the answer would be logging that about something it went on calling. What "closed" means differs per
 * question — the whole HUD, the separator alone, or the element server-wide — and that is what the three
 * latches below are.
 *
 * <h2>The width ceiling, and what it is measured over</h2>
 * {@code hud.maxLineWidth} bounds what third-party contributions may cost, because without it one element
 * can make every rider on the server receive a large packet several times a second with nothing pointing
 * at them. It is applied to the <strong>running plain width of the contributions</strong> rather than to
 * the finished line, and that is the implementable reading of it: per-element attribution is the entire
 * point — "dropping one element is attributable to one plugin where truncating a line points at nothing"
 * — and the finished line's width is not known until after every contribution has been placed. The
 * operator's own template is their own business and is not counted against them.
 *
 * <p>A contribution that would cross the ceiling is dropped for that send, the rest of the line is still
 * assembled and sent, and the drop is reported through the same sink under a key of its own — so an
 * element that throws and an element that is persistently too wide are counted and reported separately,
 * and either can eventually be disabled. Measured with {@link PlainTextComponentSerializer}, which is how
 * the two status reports already measure a column.
 *
 * <h2>Threading</h2>
 * Built when the vehicle is created and used from the thread that owns its root entity. The only mutable
 * state here is {@link #detached}, which the teardown can read from anywhere, so it is volatile. The
 * registry is read lock-free against an immutable snapshot; the per-element disable flags live on the
 * registry's own entries and are volatile there.
 */
public final class VehicleHudDispatch {

    /**
     * A dispatch that does nothing, for a vehicle whose consumer supplied {@link VehicleHud#SILENT}.
     *
     * <p>Shared, because it holds nothing that matters: {@link #isActive()} is false for it, so neither
     * its flag nor its registry can ever be reached and there is no per-vehicle state to keep apart. The
     * {@link VehicleControllerDispatch#INERT} precedent.
     */
    public static final @NotNull VehicleHudDispatch INERT = new VehicleHudDispatch(
            VehicleHud.SILENT, new VehicleHudRegistryImpl(() -> 0), InputFaultSink.ignoring(), "");

    /** Measures what a viewer sees. Stateless and thread-safe by contract, so one instance serves all. */
    private static final @NotNull PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();

    private final @NotNull VehicleHud hud;
    private final @NotNull VehicleHudRegistryImpl registry;
    private final @NotNull InputFaultSink faults;

    /** Whether there is anything to render at all. A constant for this dispatch's life. */
    private final boolean inert;

    /**
     * The sink's key for the consumer's template, which is also what a report names.
     *
     * <p>Built once, naming the HUD's class and the rig, so forty sleds sharing one template share one
     * counter and therefore one report per interval rather than forty. Keyed by the kind and not by the
     * vehicle for the reason {@link VehicleControllerDispatch} gives: the count answers "is this code
     * broken", which is a property of the code, while the detach answers "is this vehicle's HUD still
     * worth rendering", which is a property of one vehicle.
     */
    private final @NotNull String templateKey;

    /**
     * The sink's key for the consumer's element separator, which is a <em>second</em> question about the
     * same template.
     *
     * <p>Its own key rather than {@link #templateKey} for the reason an element's width has its own: the
     * count has to be consecutive about one thing. Sharing the template's would let a separator that
     * throws on every send be wiped clean by the render that follows it, so the count could never run out
     * — and it would simultaneously bring the render's own detach threshold one failure closer on a send
     * where both failed.
     */
    private final @NotNull String separatorKey;

    /** Whether this vehicle has given up on its consumer's template. Written and read from anywhere. */
    private volatile boolean detached;

    /**
     * Whether this vehicle has stopped asking for the element separator because it kept throwing.
     *
     * <p>Separate from {@link #detached}, which is the whole HUD. {@link InputFaultSink#failed} answering
     * false means "stop calling the thing that failed", and the thing that failed here is one fragment of
     * the template rather than the line — so this is what honouring that answer looks like without
     * costing a working HUD its gauges. Discarding the answer instead is not available: the sink appends
     * <em>"the binding has been closed"</em> to the report once its count runs out, so a caller that
     * ignored it would be logging that about a fragment it went on asking for.
     */
    private volatile boolean separatorBroken;

    private VehicleHudDispatch(
            @NotNull VehicleHud hud,
            @NotNull VehicleHudRegistryImpl registry,
            @NotNull InputFaultSink faults,
            @NotNull String rigName
    ) {
        this.hud = hud;
        this.registry = registry;
        this.faults = faults;
        this.inert = !hud.isActive();
        final String subject = "a vehicle HUD (" + hud.getClass().getSimpleName() + ", rig '" + rigName
                + "')";
        this.templateKey = subject + " in render";
        this.separatorKey = subject + " in its element separator";
    }

    /**
     * The dispatch for one vehicle.
     *
     * <p>A HUD that is not active answers {@link #INERT} rather than a fresh object: the common case is a
     * vehicle whose consumer shipped no template, and that case should cost nothing per vehicle.
     *
     * @param hud      what the consumer supplied, through {@code VehicleSetup}
     * @param registry the server-wide element registry
     * @param faults   where a failure goes, and what decides whether to keep calling the thing that failed
     * @param rigName  the rig this vehicle renders, which names the kind in a report
     * @return the dispatch
     */
    public static @NotNull VehicleHudDispatch of(
            @NotNull VehicleHud hud,
            @NotNull VehicleHudRegistryImpl registry,
            @NotNull InputFaultSink faults,
            @NotNull String rigName
    ) {
        Objects.requireNonNull(hud, "hud");
        Objects.requireNonNull(registry, "registry");
        Objects.requireNonNull(faults, "faults");
        Objects.requireNonNull(rigName, "rigName");
        if (!hud.isActive()) {
            return INERT;
        }
        return new VehicleHudDispatch(hud, registry, faults, rigName);
    }

    /**
     * Whether a send would reach anybody.
     *
     * <p>What the control step gates its whole HUD pass on, so a vehicle with no template pays one
     * boolean read for the seam existing. False once the template has been detached for throwing, which is
     * what makes the detach free rather than a wrapped no-op per rider per send.
     */
    public boolean isActive() {
        return !this.inert && !this.detached;
    }

    /** Whether this vehicle has stopped rendering its HUD because the template kept throwing. */
    public boolean isDetached() {
        return this.detached;
    }

    /** How often the consumer's template asks to be re-sent, per second. Unclamped; the operator clamps. */
    public float requestedSendsPerSecond() {
        return this.hud.sendsPerSecond();
    }

    /**
     * One rider's line, with every third-party contribution gathered first.
     *
     * <p>Returns empty for a rider the template has nothing to say to — which is a normal answer, not a
     * failure — and for a template that threw.
     *
     * @param view         the rider's facts, resolved once by the control step
     * @param maxLineWidth the operator's ceiling on what the contributions may cost, as plain text
     * @return the line to send, or empty
     */
    public @NotNull Optional<Component> line(@NotNull VehicleRiderView view, int maxLineWidth) {
        Objects.requireNonNull(view, "view");
        if (!isActive()) {
            return Optional.empty();
        }
        final VehicleHudContext context = new VehicleHudContext(view, slotsFor(view, maxLineWidth));
        final Optional<Component> line;
        try {
            line = this.hud.render(context);
        } catch (final RuntimeException | LinkageError failure) {
            if (!this.faults.failed(this.templateKey, failure)) {
                this.detached = true;
            }
            return Optional.empty();
        }
        this.faults.succeeded(this.templateKey);
        return line;
    }

    /**
     * Every registered element's contribution for {@code view}, gathered into one resolver.
     *
     * <p>Walked in the registry's own order — by slot, then priority, then id — so two plugins in one slot
     * compose in a defined order rather than in the order their jars happened to load.
     *
     * <p>Package-private so a test can assert the composition and the containment without going through a
     * template.
     *
     * @param view         the rider's facts
     * @param maxLineWidth the operator's ceiling on the contributions' total plain width
     * @return the slots, which answer the whole {@code slot_} namespace whether or not anything was
     *         contributed
     */
    @NotNull VehicleHudSlots slotsFor(@NotNull VehicleRiderView view, int maxLineWidth) {
        final VehicleHudRegistryImpl.Entry[] live = this.registry.live();
        // Asked once rather than per contribution, and only when there is at least one: a consumer with
        // no elements registered on the server should not pay a parse for the separator between none.
        final VehicleHudSlots slots = new VehicleHudSlots(
                live.length == 0 ? Component.empty() : separator());
        int width = 0;
        for (final VehicleHudRegistryImpl.Entry entry : live) {
            if (entry.isDisabled()) {
                continue;
            }
            final Optional<Component> contribution = ask(entry, view);
            if (contribution.isEmpty()) {
                continue;
            }
            final Component value = contribution.get();
            final int cost = PLAIN.serialize(value).length();
            if (width + cost > maxLineWidth) {
                reportTooWide(entry, cost, maxLineWidth);
                continue;
            }
            // Consecutive, like every other count this sink keeps: an element that is occasionally
            // crowded out by another plugin's contribution is not misbehaving, and without this reset it
            // would be disabled after however many such sends the operator's limit permits.
            this.faults.succeeded(entry.widthKey());
            width += cost;
            slots.add(entry.slot(), value);
        }
        return slots;
    }

    /**
     * The consumer's element separator, or nothing if asking for it threw or has been given up on.
     *
     * <p>Contained for the same reason the render is: it is the consumer's own template, read on a hot
     * path. A failure here costs the <em>separator</em> and not the line — a vehicle whose gauges render
     * perfectly should not lose its HUD because the one fragment that joins other plugins' contributions
     * is malformed — so the sink's refusal latches {@link #separatorBroken} rather than detaching, and
     * the fragment stops being asked for while everything else carries on. That is the only reading that
     * keeps the report honest; see {@link #separatorBroken}.
     */
    private @NotNull Component separator() {
        if (this.separatorBroken) {
            return Component.empty();
        }
        try {
            final Component separator = this.hud.elementSeparator();
            if (separator == null) {
                // A consumer answering null from a method declared @NotNull. Counted rather than
                // substituted silently, for the reason an element answering null is: the alternative is
                // an NPE reported against a frame of ours. See #ask.
                if (!this.faults.failed(this.separatorKey,
                        new ElementFault("answered null rather than a component"))) {
                    this.separatorBroken = true;
                }
                return Component.empty();
            }
            this.faults.succeeded(this.separatorKey);
            return separator;
        } catch (final RuntimeException | LinkageError failure) {
            if (!this.faults.failed(this.separatorKey, failure)) {
                this.separatorBroken = true;
            }
            return Component.empty();
        }
    }

    /** Asks one element, containing whatever it throws and counting it. */
    private @NotNull Optional<Component> ask(
            @NotNull VehicleHudRegistryImpl.Entry entry,
            @NotNull VehicleRiderView view
    ) {
        final VehicleHudElement element = entry.element();
        final Optional<Component> contribution;
        try {
            contribution = element.render(view);
        } catch (final RuntimeException | LinkageError failure) {
            if (!this.faults.failed(entry.renderKey(), failure)) {
                // Server-wide rather than per vehicle, and kept rather than removed. See the class note.
                entry.disable();
            }
            return Optional.empty();
        }
        if (contribution == null) {
            // A consumer returning null from a method declared to return an Optional. Counted as a
            // failure rather than read as empty, because the alternative is dereferencing it later and
            // reporting the NPE against a frame of ours.
            if (!this.faults.failed(entry.renderKey(),
                    new ElementFault("answered null rather than an empty Optional"))) {
                entry.disable();
            }
            return Optional.empty();
        }
        this.faults.succeeded(entry.renderKey());
        return contribution;
    }

    /** Reports one over-wide contribution, and disables the element if it keeps happening. */
    private void reportTooWide(
            @NotNull VehicleHudRegistryImpl.Entry entry,
            int cost,
            int maxLineWidth
    ) {
        final ElementFault fault = new ElementFault("contributed " + cost + " characters of plain text"
                + " against this server's hud.maxLineWidth of " + maxLineWidth + ", so the contribution"
                + " was dropped and the rest of the line sent");
        if (!this.faults.failed(entry.widthKey(), fault)) {
            entry.disable();
        }
    }

    @Override
    public @NotNull String toString() {
        return "VehicleHudDispatch[" + (this.inert ? "silent" : this.templateKey)
                + (this.detached ? ", detached" : "") + ']';
    }

    /**
     * What a failure that is not a thrown exception is reported as.
     *
     * <p>{@link InputFaultSink#failed} takes a {@link Throwable} because the thing it was written for is a
     * throw, and two of the failures here are not: an element returning {@code null} and one contributing
     * a line too wide to send. Both are still the registration's fault and both have to be reported
     * through the one policy the operator configured, so they arrive as this.
     *
     * <p>No stack trace is captured — there is nowhere useful it would point, since the frames would be
     * this plugin's own — and suppression is disabled. That also makes it free enough to allocate on the
     * path where something is already wrong.
     */
    private static final class ElementFault extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private ElementFault(@NotNull String message) {
            super(message, null, false, false);
        }
    }
}
