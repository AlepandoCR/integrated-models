package pandastic.studio.models.internal.vehicle;

import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.vehicle.VehicleHudContext;
import pandastic.studio.models.api.vehicle.VehicleHudElement;
import pandastic.studio.models.api.vehicle.VehicleHudRegistration;
import pandastic.studio.models.api.vehicle.VehicleHudRegistry;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntSupplier;

/**
 * The server-wide element registry: a concurrent map written at enable, and one immutable sorted array
 * read by every vehicle's control step.
 *
 * <h2>Why two structures and not one</h2>
 * Because the two accesses have nothing in common. Registration happens a handful of times in a server's
 * life, from a plugin's {@code onEnable}, and has to be safe against another plugin doing the same thing
 * at the same moment. Reading happens once per rider per send on however many region threads are stepping
 * vehicles, and must not lock, must not allocate and must be in a <em>stable</em> order. So the map is the
 * authority and the array is what the step reads — rebuilt on every registration, published through one
 * volatile store. It is the {@code CopyOnWriteArrayList} shape the model components already use, written
 * out because the sort is part of it.
 *
 * <h2>The order is {@code (slot, priority, id)} and never registration order</h2>
 * Registration order is plugin load order, which an operator changes by renaming a jar — so a HUD whose
 * layout shifted when a jar was renamed would be unexplainable, and it is simply not an input here.
 * Sorting by slot first is what lets the per-send pass walk the array once and group as it goes; within a
 * slot the order is the published contract, priority ascending and then the id lexicographically.
 *
 * <h2>The ceiling is read per registration, not held</h2>
 * {@code vehicle.yml}'s {@code hud.maxElements} is hot-reloadable like everything else, so it is asked
 * each time rather than captured. Two consequences, both deliberate: a reload that <em>raises</em> it lets
 * the next registration through with no restart, and a reload that <em>lowers</em> it below the current
 * count removes nothing. The second is the only defensible answer — an operator lowering a number is not
 * asking this plugin to decide which other plugin's element to throw away, and a registration that
 * vanished under a plugin that had already been told it succeeded would be worse than a count briefly
 * above the ceiling.
 *
 * <h2>The owner is kept by name</h2>
 * A {@link Plugin} reference would pin that plugin's classloader for as long as the entry lived, which is
 * exactly what {@link #unregisterAll(Plugin)} exists to let a plugin avoid — and the entry already holds
 * the element, so the one reference that must be droppable is enough. Two plugins cannot share a name, so
 * a name answers every question the registry asks of an owner.
 */
public final class VehicleHudRegistryImpl implements VehicleHudRegistry {

    /**
     * The render order within the whole registry: slot, then priority, then id.
     *
     * <p>A total order on values that are all present and all comparable, so the sort is stable without
     * depending on the map's iteration order for anything.
     */
    private static final @NotNull Comparator<Entry> ORDER = Comparator
            .comparing((Entry entry) -> entry.slot)
            .thenComparingInt(entry -> entry.priority)
            .thenComparing(entry -> entry.id);

    /** The authority. Keyed by id, which is what makes a re-registration a replacement. */
    private final @NotNull Map<String, Entry> entries = new ConcurrentHashMap<>();

    /** Where the operator's element ceiling comes from, asked per registration. */
    private final @NotNull IntSupplier elementCeiling;

    /**
     * What the control step reads: the entries in render order, as one immutable array.
     *
     * <p>Replaced wholesale on every change, never mutated. A reader therefore sees one coherent
     * generation of the registry with no lock, which is the property that lets the HUD pass run on a hot
     * path at all.
     */
    private volatile @NotNull Entry @NotNull [] snapshot = new Entry[0];

    /**
     * @param elementCeiling where {@code vehicle.yml}'s {@code hud.maxElements} is read from. A supplier
     *                       rather than a figure, because it is hot-reloadable; see the class note
     */
    public VehicleHudRegistryImpl(@NotNull IntSupplier elementCeiling) {
        this.elementCeiling = Objects.requireNonNull(elementCeiling, "elementCeiling");
    }

    @Override
    public boolean register(
            @NotNull Plugin owner,
            @NotNull String slot,
            @NotNull String id,
            int priority,
            @NotNull VehicleHudElement element
    ) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(slot, "slot");
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(element, "element");
        if (slot.isBlank()) {
            throw new IllegalArgumentException("A HUD element's slot must not be blank: it is the name an"
                    + " operator writes as <slot_name> in their template, so there is nothing for a blank"
                    + " one to be placed by");
        }
        if (id.isBlank()) {
            throw new IllegalArgumentException("A HUD element's id must not be blank: it is what"
                    + " unregisters it and what names it in a fault report");
        }
        if (slot.startsWith(VehicleHudContext.SLOT_PREFIX)) {
            // Caught by name rather than silently accepted, because the two readings produce different
            // templates: a plugin registering "slot_extras" would need <slot_slot_extras> in the file.
            throw new IllegalArgumentException("A HUD element's slot is the BARE name — register \""
                    + slot.substring(VehicleHudContext.SLOT_PREFIX.length()) + "\" rather than \"" + slot
                    + "\". The operator's template is what adds the '"
                    + VehicleHudContext.SLOT_PREFIX + "' prefix");
        }

        // Read once, here, rather than when a diagnostic is asked for: the owner is kept by name, so a
        // plugin whose getName() answered null would otherwise build an entry that threw later, in
        // registrations(), with nothing pointing at the registration that caused it.
        final String ownerName = Objects.requireNonNull(owner.getName(), "owner.getName()");
        final String canonicalId = id.toLowerCase(Locale.ROOT);
        final Entry replacing = this.entries.get(canonicalId);
        if (replacing == null) {
            final int ceiling = this.elementCeiling.getAsInt();
            if (this.entries.size() >= ceiling) {
                throw new IllegalStateException("This server permits " + ceiling + " vehicle HUD"
                        + " element(s) in total and already has " + this.entries.size() + ", so '" + id
                        + "' from " + ownerName + " was refused. The ceiling is hud.maxElements in"
                        + " this plugin's vehicle.yml; each element is one call for every rider on every"
                        + " refresh, which is what it bounds");
            }
        }
        this.entries.put(canonicalId, new Entry(canonicalId, slot.toLowerCase(Locale.ROOT), priority,
                ownerName, element));
        rebuild();
        return replacing == null;
    }

    @Override
    public boolean unregister(@NotNull String id) {
        Objects.requireNonNull(id, "id");
        if (this.entries.remove(id.toLowerCase(Locale.ROOT)) == null) {
            return false;
        }
        rebuild();
        return true;
    }

    @Override
    public int unregisterAll(@NotNull Plugin owner) {
        Objects.requireNonNull(owner, "owner");
        final String name = owner.getName();
        int removed = 0;
        for (final Entry entry : this.entries.values()) {
            if (entry.owner.equals(name) && this.entries.remove(entry.id, entry)) {
                removed++;
            }
        }
        if (removed > 0) {
            rebuild();
        }
        return removed;
    }

    @Override
    public @NotNull List<VehicleHudRegistration> registrations() {
        final Entry[] live = this.snapshot;
        final List<VehicleHudRegistration> described = new ArrayList<>(live.length);
        for (final Entry entry : live) {
            described.add(new VehicleHudRegistration(
                    entry.id, entry.slot, entry.priority, entry.owner, entry.disabled));
        }
        return List.copyOf(described);
    }

    /**
     * Drops every entry, whoever owns them.
     *
     * <p>Deliberately <strong>not</strong> on the published interface: "wipe every plugin's elements" is
     * not an operation one consumer should be able to perform on another's. The one caller is this
     * plugin's own shutdown, which has to do it for the reason {@code onDisable} calls
     * {@code ModelRuntime.shutdown()} first — a registry that outlived the classloader would hold elements
     * resolved from plugins that are themselves being unloaded, and the next server start would find them
     * still listed.
     *
     * @return how many were dropped
     */
    public int clear() {
        final int held = this.entries.size();
        this.entries.clear();
        rebuild();
        return held;
    }

    /**
     * The entries in render order, for one send.
     *
     * <p>The array itself, not a copy: it is immutable by convention — nothing but {@link #rebuild()}
     * writes one, and a rebuild replaces rather than mutates — and copying it per rider per send is the
     * allocation this shape exists to avoid. Package-private, so the convention is enforceable by reading
     * one package.
     *
     * @return the live snapshot
     */
    @NotNull Entry @NotNull [] live() {
        return this.snapshot;
    }

    /** Rebuilds and publishes the sorted snapshot. Called under no lock; the map is the authority. */
    private void rebuild() {
        final Entry[] rebuilt = this.entries.values().toArray(new Entry[0]);
        Arrays.sort(rebuilt, ORDER);
        this.snapshot = rebuilt;
    }

    /**
     * One registration.
     *
     * <p>A mutable class rather than a record because of one field: {@link #disabled} is set by the
     * dispatch when an element has failed often enough in a row, and the entry is <em>kept</em> rather
     * than removed so {@link #registrations()} can say so. Everything else is final.
     *
     * <p>{@code disabled} is volatile because it is written by whichever region thread's vehicle noticed
     * the failure and read by every other one.
     *
     * <h2>Both fault keys are built here, once</h2>
     * The dispatch reports a success for every element on every send — that is what makes the failure
     * count <em>consecutive</em> — so a key built per call would be a string allocated per element per
     * rider per send on the path where nothing is wrong. {@link VehicleControllerDispatch} builds its five
     * keys at construction for exactly this reason.
     *
     * <p>Neither key names the rig, and that is the decision rather than an omission: an element is
     * registered once for the whole server and is asked about every kind of vehicle on it, so its count
     * and its disable are server-wide. A key carrying the rig would split one broken element into one
     * counter per rig and report it once per interval per rig.
     */
    static final class Entry {

        private final @NotNull String id;
        private final @NotNull String slot;
        private final int priority;
        private final @NotNull String owner;
        private final @NotNull VehicleHudElement element;

        /** The sink's key for this element throwing, and what such a report names. */
        private final @NotNull String renderKey;

        /**
         * The sink's key for this element's contribution being too wide to send.
         *
         * <p>Separate from {@link #renderKey} on purpose: throwing and being persistently over the
         * operator's width ceiling are two different complaints about one registration, and one count
         * covering both would let a single over-wide send reset the throw count or the other way round.
         */
        private final @NotNull String widthKey;

        private volatile boolean disabled;

        private Entry(
                @NotNull String id,
                @NotNull String slot,
                int priority,
                @NotNull String owner,
                @NotNull VehicleHudElement element
        ) {
            this.id = id;
            this.slot = slot;
            this.priority = priority;
            this.owner = owner;
            this.element = element;
            final String subject = "a vehicle HUD element ('" + id + "' in slot '" + slot + "' from "
                    + owner + ')';
            this.renderKey = subject + " in render";
            this.widthKey = subject + " in its contribution's width";
        }

        @NotNull String id() {
            return this.id;
        }

        @NotNull String slot() {
            return this.slot;
        }

        @NotNull String owner() {
            return this.owner;
        }

        @NotNull VehicleHudElement element() {
            return this.element;
        }

        @NotNull String renderKey() {
            return this.renderKey;
        }

        @NotNull String widthKey() {
            return this.widthKey;
        }

        boolean isDisabled() {
            return this.disabled;
        }

        void disable() {
            this.disabled = true;
        }

        @Override
        public @NotNull String toString() {
            return "Entry[" + this.id + " -> " + this.slot + " @" + this.priority + ']';
        }
    }
}
