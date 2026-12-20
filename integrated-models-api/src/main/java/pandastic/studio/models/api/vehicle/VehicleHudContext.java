package pandastic.studio.models.api.vehicle;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.Context;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.tag.resolver.ArgumentQueue;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * What the <strong>template renderer</strong> sees: one rider's facts, and the slots third-party plugins
 * have contributed to.
 *
 * <h2>Why the slots are a resolver and not a map</h2>
 * Because a line is MiniMessage and the operator decides where a slot goes by writing its tag. So the
 * contributions arrive in the only shape a template can consume: a {@link TagResolver} that answers every
 * name beginning {@link #SLOT_PREFIX} and nothing else.
 *
 * <p>That prefix is the whole of the safety argument and it is structural rather than a reserved-name
 * list. A plugin can only ever write into {@code slot_*}, and this plugin's own vocabulary —
 * {@code <heat_bar>}, {@code <speed>}, {@code <boost>} — never uses that prefix, so <em>shadowing the
 * gauge is unrepresentable</em> instead of being refused by a check somebody has to remember to extend.
 * An unregistered slot resolves to an empty insertion rather than being left unresolved, so an operator's
 * template keeps working when the plugin that contributed to it is uninstalled: the tag goes silent
 * instead of printing itself at a rider.
 *
 * <h2>What a custom renderer owes</h2>
 * A consumer implementing {@link VehicleHud} themselves should pass {@link #slots()} to its own
 * {@code deserialize} call, or the operator's {@code <slot_*>} tags will be left as literal text. That is
 * the one obligation a hand-written renderer has beyond returning a component.
 *
 * @param view  the rider this line is being drawn for
 * @param slots every third-party contribution, as a resolver over the {@code slot_} namespace
 */
public record VehicleHudContext(
        @NotNull VehicleRiderView view,
        @NotNull TagResolver slots
) {

    /**
     * The one namespace a third-party contribution can ever land in.
     *
     * <p>Published because it is a contract rather than an implementation choice: an operator writes
     * {@code <slot_extras>} in a file and a plugin registers into {@code "extras"}, and the prefix is what
     * joins the two. It is also what makes this plugin's own placeholder names unreachable from a
     * registration — see the class note.
     */
    public static final @NotNull String SLOT_PREFIX = "slot_";

    public VehicleHudContext {
        Objects.requireNonNull(view, "view");
        Objects.requireNonNull(slots, "slots");
    }

    /**
     * A context with no third-party contributions at all.
     *
     * <p>Every {@code <slot_*>} tag still resolves, to nothing — which is what the engine does for a slot
     * nobody registered into, and is therefore the right behaviour here rather than
     * {@link TagResolver#empty()}: an operator's template must not start printing its own tags at a rider
     * because a plugin was uninstalled.
     *
     * @param view the rider this line is being drawn for
     */
    public VehicleHudContext(@NotNull VehicleRiderView view) {
        this(view, silentSlots());
    }

    /**
     * A resolver that answers the whole {@code slot_} namespace with nothing.
     *
     * <p>The identity for the slot seam, and the shape every unregistered slot takes even when others
     * are registered. Shared, because it holds no state.
     *
     * @return the resolver
     */
    @Contract(pure = true)
    public static @NotNull TagResolver silentSlots() {
        return SilentSlots.INSTANCE;
    }

    /** The holder for {@link #silentSlots()}: one shared instance, no state. */
    private static final class SilentSlots implements TagResolver {

        private static final @NotNull TagResolver INSTANCE = new SilentSlots();

        private SilentSlots() {
        }

        @Override
        public @NotNull Tag resolve(
                @NotNull String name,
                @NotNull ArgumentQueue arguments,
                @NotNull Context context
        ) {
            return Tag.selfClosingInserting(Component.empty());
        }

        @Override
        public boolean has(@NotNull String name) {
            return name.startsWith(SLOT_PREFIX);
        }
    }
}
