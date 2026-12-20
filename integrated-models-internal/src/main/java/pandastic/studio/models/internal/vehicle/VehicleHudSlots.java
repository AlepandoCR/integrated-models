package pandastic.studio.models.internal.vehicle;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.minimessage.Context;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.tag.resolver.ArgumentQueue;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.vehicle.VehicleHudContext;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * One rider's worth of third-party contributions, as the resolver their line's {@code <slot_*>} tags are
 * answered by.
 *
 * <h2>It owns the whole {@code slot_} namespace, and that is the central safety property</h2>
 * {@link #has(String)} answers every name beginning {@link VehicleHudContext#SLOT_PREFIX} and nothing
 * else. So a plugin can only ever write into {@code slot_*}, and this plugin's own vocabulary —
 * {@code heat_bar}, {@code speed}, {@code boost}, {@code separator} — is unreachable from a registration.
 * Shadowing the gauge and making it lie is therefore <strong>unrepresentable</strong> rather than refused
 * by a reserved-name list somebody has to remember to extend when a placeholder is added, which is this
 * project's stated preference everywhere.
 *
 * <p>The other half of owning the namespace is that an <em>unregistered</em> slot resolves too — to
 * nothing. An operator's template that names a slot whose plugin has been uninstalled goes silent instead
 * of printing {@code <slot_position>} at a rider, which is the one failure mode a reserved-name approach
 * cannot avoid.
 *
 * <h2>Composition, with the separator leading rather than trailing</h2>
 * Two elements in one slot both render, in the order the registry resolved, joined by the HUD's configured
 * element separator — and a non-empty slot is <em>preceded</em> by one too. That is what keeps a slot
 * nobody wrote into free and a slot that was written into free of a dangling separator, with the layout
 * still entirely the operator's: a slot placed first begins the line with a separator, which the key's own
 * comment says, and a blank separator opts out.
 *
 * <h2>Built per rider per send, and why that is affordable</h2>
 * The contributions are one rider's, so the object cannot be shared between two of them; and it is handed
 * to a consumer's {@link pandastic.studio.models.api.vehicle.VehicleHud}, which could in principle keep
 * the reference, so a reused mutable instance would be one a consumer could watch change. The map behind
 * it is not allocated until something is actually contributed, so the common case — a server with no
 * elements registered at all — costs one small object per rider per send and nothing else. Nothing here is
 * thread-safe and nothing needs to be: it is created, filled and read inside one control step.
 */
public final class VehicleHudSlots implements TagResolver {

    /** What joins two contributions, and what precedes the first. The consumer's, already rendered. */
    private final @NotNull Component separator;

    /**
     * Bare slot name to the components contributed to it, in render order, or {@code null} while nothing
     * has been contributed.
     *
     * <p>A plain {@link HashMap} because this object lives for the length of one assembly on one thread,
     * and because the number of distinct slots on one line is in the single digits. Lazily created: see
     * the class note.
     */
    private @Nullable Map<String, List<Component>> contributions;

    /**
     * @param separator what joins two contributions in one slot and precedes the first of them, already
     *                  rendered from the consumer's own template. {@link Component#empty()} opts out
     */
    public VehicleHudSlots(@NotNull Component separator) {
        this.separator = Objects.requireNonNull(separator, "separator");
    }

    /**
     * Adds one element's contribution to {@code slot}.
     *
     * <p>Called in render order, so the list order is the order the registry resolved — by priority, then
     * by id, never by registration.
     *
     * @param slot         the bare slot name, without the {@code slot_} prefix
     * @param contribution what the element answered
     */
    public void add(@NotNull String slot, @NotNull Component contribution) {
        Objects.requireNonNull(slot, "slot");
        Objects.requireNonNull(contribution, "contribution");
        Map<String, List<Component>> held = this.contributions;
        if (held == null) {
            held = new HashMap<>(4);
            this.contributions = held;
        }
        held.computeIfAbsent(slot, ignored -> new ArrayList<>(2)).add(contribution);
    }

    /** Whether anything at all was contributed. */
    public boolean isEmpty() {
        return this.contributions == null;
    }

    /** Which slots were contributed to, for a diagnostic and for a test. */
    public @NotNull Set<String> slots() {
        return this.contributions == null ? Set.of() : Set.copyOf(this.contributions.keySet());
    }

    @Override
    public boolean has(@NotNull String name) {
        return name.startsWith(VehicleHudContext.SLOT_PREFIX);
    }

    @Override
    public @NotNull Tag resolve(
            @NotNull String name,
            @NotNull ArgumentQueue arguments,
            @NotNull Context context
    ) {
        return Tag.selfClosingInserting(assemble(
                name.substring(VehicleHudContext.SLOT_PREFIX.length())));
    }

    /**
     * What {@code slot} renders as: nothing, or the separator followed by its contributions joined by it.
     *
     * <p>Package-private so a test can assert the composition without going through a parse, which is the
     * half of this class that is arithmetic rather than protocol.
     *
     * @param slot the bare slot name
     * @return the assembled contribution, or an empty component
     */
    @NotNull Component assemble(@NotNull String slot) {
        final Map<String, List<Component>> held = this.contributions;
        if (held == null) {
            return Component.empty();
        }
        final List<Component> contributed = held.get(slot);
        if (contributed == null || contributed.isEmpty()) {
            return Component.empty();
        }
        final TextComponent.Builder assembled = Component.text();
        for (final Component contribution : contributed) {
            assembled.append(this.separator);
            assembled.append(contribution);
        }
        return assembled.build();
    }

    @Override
    public @NotNull String toString() {
        return "VehicleHudSlots" + slots();
    }
}
