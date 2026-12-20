package pandastic.studio.models.api.vehicle;

import net.kyori.adventure.text.Component;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;
import java.util.Optional;

/**
 * What a vehicle shows its riders on the action bar, per kind of vehicle.
 *
 * <h2>The seam, so that a consumer is never forced through our configuration</h2>
 * This is what the vehicle layer calls; {@link VehicleHudTexts} is one way to satisfy it and not the only
 * one. A plugin with its own text system implements {@link #render(VehicleHudContext)} over that and never
 * touches pandastic-core. A plugin that wants a file gets one from {@link #of(VehicleHudTexts)}. A plugin
 * that wants no HUD uses {@link #SILENT}, which is the default and is what every vehicle built before this
 * existed has. It is {@link VehicleMessages}' twin in every one of those respects.
 *
 * <h2>Rendered per call, not cached — and here the cost has to be stated</h2>
 * {@code VehicleMessages} justifies parsing per call with "nothing in here is ever reached from a control
 * step's hot path". <strong>This is.</strong> One set of parses per rider per send, so forty occupied
 * vehicles with two riders each at four sends a second is 320 line builds a second. Rendering per call is
 * still right — it is what makes a consumer's own reload reach a <em>live</em> vehicle with no re-binding,
 * which is the entire reason the template is a published declaration rather than a key read once when the
 * vehicle was created — but the lever for the cost is {@link #sendsPerSecond()} and the operator's ceiling
 * above it, <em>not</em> caching. Caching would put a vehicle's text one reload behind, which is the
 * configuration-generation hazard this project is careful about everywhere else.
 *
 * <h2>The action bar has no ownership in the protocol</h2>
 * The packet carries one component: no duration, no priority, no sender. So a HUD exists only while it is
 * being re-sent, and any other plugin writing an action bar wins the last send with nothing able to detect
 * the collision. That is why the operator has a switch of their own — {@code vehicle.yml}'s
 * {@code hud.enabled} — which this interface cannot override.
 *
 * @see VehicleHudTexts
 * @see VehicleHudElement
 */
public interface VehicleHud {

    /**
     * A vehicle that shows its riders nothing.
     *
     * <p>The default on a {@link VehicleSetup}, and the fast path: a vehicle whose HUD is this one does no
     * work at all per step — not one registry read, not one element call, not one parse. It is the
     * {@link VehicleController#NONE} precedent, and it is compared by identity.
     *
     * <p>One consequence is intended and worth stating: <strong>a vehicle whose consumer ships no HUD
     * cannot be given one by a third plugin</strong>, because the template is what places the elements.
     * Otherwise a race plugin could put an action bar on somebody's decorative hot-air balloon.
     */
    @NotNull VehicleHud SILENT = new VehicleHud() {

        @Override
        public @NotNull Optional<Component> render(@NotNull VehicleHudContext context) {
            return Optional.empty();
        }

        @Override
        public float sendsPerSecond() {
            // Positive because the cadence refuses a period no interval can run on, and never read:
            // isActive() is false for this instance, so the vehicle layer never asks.
            return 1F;
        }

        @Override
        public @NotNull String toString() {
            return "VehicleHud.SILENT";
        }
    };

    /**
     * Renders one rider's line, or nothing.
     *
     * <p>Empty means "say nothing to this rider", and it is a normal answer rather than a failure: the
     * whole HUD can be switched off, and either of the two lines can be silenced by blanking it.
     *
     * @param context the rider's facts and the third-party slots
     * @return the line, or empty to send nothing
     */
    @NotNull Optional<Component> render(@NotNull VehicleHudContext context);

    /**
     * How often this HUD asks to be re-sent, per second.
     *
     * <p>Clamped by the operator's {@code hud.maxSendsPerSecond} rather than refused, because a rate is a
     * cost the server pays and not behaviour this consumer described. Must be positive.
     *
     * @return sends per second
     */
    float sendsPerSecond();

    /**
     * What joins two third-party contributions in one slot, and what precedes the first of them.
     *
     * <p>Defaulted to nothing, so a hand-written {@link VehicleHud} need not have an opinion: its
     * contributions then run together, which is the identity. {@link #of(VehicleHudTexts)} supplies the
     * configured fragment.
     *
     * <p>Asked once per rider per send, and only when something is actually registered into a slot.
     *
     * @return the separator, already rendered
     */
    @Contract(pure = true)
    default @NotNull Component elementSeparator() {
        return Component.empty();
    }

    /**
     * Whether this HUD would show a rider anything at all.
     *
     * <p>One reference comparison against {@link #SILENT}, which is what the control step gates the whole
     * HUD pass on. A consumer with a cheaper answer of its own may override it; a consumer that has
     * nothing to say should return {@link #SILENT} from its setup rather than override this to
     * {@code false}, because a HUD that is inert but not {@code SILENT} still costs the vehicle its
     * cadence.
     *
     * @return whether the HUD pass is worth running for a vehicle carrying this
     */
    @Contract(pure = true)
    default boolean isActive() {
        return this != SILENT;
    }

    /**
     * The HUD {@code source} describes, re-read on every render.
     *
     * @param source the configuration to read, typically a {@code VehicleHudConfig} the consumer has
     *               pointed at a file of their own
     * @return the renderer
     */
    @Contract(value = "_ -> new", pure = true)
    static @NotNull VehicleHud of(@NotNull VehicleHudTexts source) {
        return new VehicleHudLine(Objects.requireNonNull(source, "source"));
    }

    /**
     * This plugin's own defaults, for a consumer that wants a HUD and has no opinion about its wording.
     *
     * <p>The defaults are the ones {@link VehicleHudTexts}' {@code @ConfigValue} methods declare — one
     * source of truth, no second copy in a constant. The instance behind this is created once, lazily, and
     * is never bound to a file, so these particular strings are in no {@code .yml} on the server: they are
     * the compiled-in values a consumer has chosen not to override, and the way to make them editable is
     * for that consumer to ship a file. Saying so is the honest version of "nothing tunable is hardcoded"
     * — the knob exists and it is in the consumer's hands.
     *
     * @return the default renderer
     */
    @Contract(pure = true)
    static @NotNull VehicleHud defaults() {
        return Defaults.INSTANCE;
    }

    /**
     * The lazy holder for {@link #defaults()}.
     *
     * <p>A holder class rather than a field, because touching the generated configuration class loads
     * pandastic-core — and a consumer implementing {@link VehicleHud} themselves should never need it on
     * their runtime classpath. Class initialisation is what defers that to the first caller who asks.
     */
    final class Defaults {

        private static final @NotNull VehicleHud INSTANCE = VehicleHud.of(new VehicleHudConfig());

        private Defaults() {
        }
    }
}
