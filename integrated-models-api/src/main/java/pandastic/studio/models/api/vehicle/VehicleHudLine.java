package pandastic.studio.models.api.vehicle;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.render.EmissionCadence;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * The assembler behind {@link VehicleHud#of(VehicleHudTexts)}: three gauges, then the line that places
 * them.
 *
 * <h2>Pure, and that is what makes it testable</h2>
 * Everything here is a function of a {@link VehicleHudTexts} and a {@link VehicleHudContext} to a
 * component. No vehicle, no player, no server, no clock — so the parse rule, the bar's cell count, the
 * four band colours, the three trend states and the three boost phases are all assertable with nothing
 * running, which is the only way the "did a human type this into a YAML file" rule can be held to.
 *
 * <h2>Two levels, because one of the three substitution kinds has no closing tag</h2>
 * {@code speed_colour} and {@code heat_colour} are substituted through {@link Placeholder#parsed}, which
 * inserts the operator's fragment into the token stream — so {@code <aqua>} becomes an <em>open</em> tag
 * that colours whatever follows it, and there is no {@code </heat_colour>} to close because a
 * substitution is a tag and not a scope. Building each gauge from its own template confines that to a
 * string that ends at the gauge's own boundary; the outer line substitutes finished components and
 * therefore cannot inherit a colour from one of them. That containment is the whole reason for the two
 * levels.
 *
 * <h2>What it costs, counted rather than guessed</h2>
 * At most <strong>eight</strong> {@code deserialize} calls per rider per send on the shipped template:
 * the speed cell, the heat cell, the trend inside it, the bar's two runs, the boost cell, the separator
 * and the line. Seven at either rail, where one of the bar's runs is empty and is built rather than
 * parsed, and <strong>nine</strong> on the one step a vehicle is travelling astern with a non-blank
 * {@link VehicleHudTexts#speedAsternPrefix()} — a case that costs nothing while driving forwards, because
 * the branch is on the state's own sign. All against one shared, stateless {@link MiniMessage}, which is
 * the same justification the menu layer and {@link VehicleMessages} give for holding one instance.
 *
 * <p>The lever on that cost is {@link VehicleHudTexts#sendsPerSecond()} and the operator's ceiling above
 * it — deliberately <em>not</em> a cache; see {@link VehicleHud}'s class note for why caching would put a
 * live vehicle's text one reload behind.
 */
final class VehicleHudLine implements VehicleHud {

    /**
     * The serialiser. Stateless and thread-safe by contract, so one instance serves every vehicle on
     * every region thread; the parser is the expensive part of a build and one per gauge would be the
     * only measurable cost in this layer.
     */
    private static final @NotNull MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    /**
     * The tag the bar's two runs are inserted under while their colour fragment is parsed around them.
     *
     * <p>A private detail of {@link #bar}, not a placeholder an operator can write: it only ever appears
     * in a string this class builds, never in one read from a file.
     */
    private static final @NotNull String RUN_TAG = "<run>";

    /** Percent, so that {@code heat_percent} is a whole number of them. A unit conversion. */
    private static final float PERCENT = 100F;

    private final @NotNull VehicleHudTexts source;

    VehicleHudLine(@NotNull VehicleHudTexts source) {
        this.source = Objects.requireNonNull(source, "source");
    }

    @Override
    public @NotNull Optional<Component> render(@NotNull VehicleHudContext context) {
        Objects.requireNonNull(context, "context");
        if (!this.source.enabled()) {
            return Optional.empty();
        }
        final VehicleRiderView view = context.view();
        final String template = view.driver()
                ? this.source.driverLine()
                : this.source.passengerLine();
        if (template.isBlank()) {
            // Blank silences one line, which is this project's convention wherever a line is optional.
            // Checked before the prefix so that a prefix cannot resurrect a line the author emptied.
            return Optional.empty();
        }

        final TagResolver[] resolvers = {
                Placeholder.component("speed_gauge", speedGauge(view)),
                Placeholder.component("heat_gauge", heatGauge(view.state())),
                Placeholder.component("boost", boostCell(view.state())),
                Placeholder.component("separator", MINI_MESSAGE.deserialize(this.source.separator())),
                context.slots(),
        };
        final Component body = MINI_MESSAGE.deserialize(template, resolvers);
        final String prefix = this.source.prefix();
        return Optional.of(prefix.isBlank()
                ? body
                : MINI_MESSAGE.deserialize(prefix, resolvers).append(body));
    }

    @Override
    public float sendsPerSecond() {
        return this.source.sendsPerSecond();
    }

    @Override
    public @NotNull Component elementSeparator() {
        return MINI_MESSAGE.deserialize(this.source.elementSeparator());
    }

    /**
     * The speed cell.
     *
     * <p>The figure is the <em>measured</em> ground speed in blocks per second, unparsed because it is a
     * number this plugin produced; the colour is parsed in place, because its purpose is to style the
     * rest of this template.
     *
     * <h2>The astern sign, and why it is a branch rather than a format</h2>
     * The measured speed is a magnitude, so the direction has to come from the state — see
     * {@link VehicleHudTexts#speedAsternPrefix()} for what an unsigned figure reads like when a driver
     * over-brakes. The prefix is an operator fragment and is therefore <em>parsed</em>, while the figure
     * beside it stays literal, so the two are assembled as two children of an unstyled root: a parsed
     * component with the figure appended <em>to</em> it would inherit its colour, which is the opposite of
     * what a prefix is for.
     *
     * <p>When the vehicle is not reversing, or the key is blank, the substitution is
     * {@link Placeholder#unparsed} exactly as it was — the same placeholder, the same component, not one
     * wrapper allocated. So a forward-travelling vehicle's line is bit-identical to the line it rendered
     * before this key existed.
     */
    private @NotNull Component speedGauge(@NotNull VehicleRiderView view) {
        final String figure = decimals(view.groundSpeedBlocksPerSecond(), this.source.speedDecimals());
        final String astern = this.source.speedAsternPrefix();
        // Exactly zero is not astern: the rest snap is the only producer of one and the state folds
        // negative zero, so this is the same exact boundary VehicleSolver.isBrakingRequest asks about.
        final TagResolver speed =
                view.state().forwardSpeedBlocksPerTick() < 0F && !astern.isBlank()
                        ? Placeholder.component("speed", Component.text()
                                .append(MINI_MESSAGE.deserialize(astern))
                                .append(Component.text(figure))
                                .build())
                        : Placeholder.unparsed("speed", figure);
        return MINI_MESSAGE.deserialize(this.source.speedGauge(),
                Placeholder.parsed("speed_colour", this.source.speedColour()),
                speed);
    }

    /** The heat cell: the icon, the bar, the band colour, the two figures and the trend. */
    private @NotNull Component heatGauge(@NotNull VehicleState state) {
        final float heat = state.heat();
        final String band = bandColour(heat);
        return MINI_MESSAGE.deserialize(this.source.heatGauge(),
                // A component by construction, because the glyph was never parsed: one carrying its own
                // colour tag would override the band colour, and one carrying a click event would put a
                // command on an operator's line.
                Placeholder.component("heat_icon", Component.text(this.source.heatIcon())),
                Placeholder.component("heat_bar", bar(heat, band)),
                Placeholder.parsed("heat_colour", band),
                Placeholder.unparsed("heat_percent", Integer.toString(Math.round(heat * PERCENT))),
                Placeholder.unparsed("heat_degrees",
                        Integer.toString(Math.round(heat * this.source.heatDisplayMaxDegrees()))),
                Placeholder.component("trend", MINI_MESSAGE.deserialize(trendTemplate(state))));
    }

    /**
     * The bar: a filled run in the band colour, then an empty run in its own.
     *
     * <p>{@code Math.round} rather than a floor, so ten cells and a percentage derived from the same
     * fraction round the same way and the bar can never disagree with the number beside it.
     */
    private @NotNull Component bar(float heat, @NotNull String band) {
        final int cells = Math.max(0, this.source.heatBarCells());
        final int filled = Math.clamp(Math.round(heat * cells), 0, cells);
        return Component.text()
                .append(run(band, this.source.heatBarFilledGlyph(), filled))
                .append(run(this.source.heatBarEmptyColour(), this.source.heatBarEmptyGlyph(),
                        cells - filled))
                .build();
    }

    /**
     * {@code count} copies of {@code glyph}, coloured by the operator's {@code colour} fragment.
     *
     * <p>The glyph is inserted as a component and the colour is parsed around it, which is the only
     * arrangement that lets the colour be arbitrary MiniMessage while keeping the glyph literal text.
     */
    private static @NotNull Component run(
            @NotNull String colour,
            @NotNull String glyph,
            int count
    ) {
        if (count <= 0 || glyph.isEmpty()) {
            return Component.empty();
        }
        return MINI_MESSAGE.deserialize(colour + RUN_TAG,
                Placeholder.component("run", Component.text(glyph.repeat(count))));
    }

    /** The boost cell, selected by the phase the timer's sign names. */
    private @NotNull Component boostCell(@NotNull VehicleState state) {
        if (state.isBoostActive()) {
            return MINI_MESSAGE.deserialize(this.source.boostActive());
        }
        if (state.isBoostReady()) {
            return MINI_MESSAGE.deserialize(this.source.boostReady());
        }
        return MINI_MESSAGE.deserialize(this.source.boostCooling(),
                Placeholder.unparsed("cooldown_seconds", decimals(
                        state.boostCooldownTicksRemaining() / (float) EmissionCadence.CLIENT_TICK_HZ,
                        this.source.cooldownDecimals())));
    }

    /**
     * Which trend fragment this state reads as.
     *
     * <p>The sign of the rate the motor law <em>commanded</em>, with no deadband and no threshold: every
     * rate in that law is a configured constant, so an exact zero means no term applied. A cold parked
     * vehicle therefore reads steady and a redlined one on full throttle reads rising, which is the
     * asymmetry the motor publishes the rate for in the first place.
     */
    private @NotNull String trendTemplate(@NotNull VehicleState state) {
        final float rate = state.heatRatePerTick();
        if (rate > 0F) {
            return this.source.trendRising();
        }
        if (rate < 0F) {
            return this.source.trendFalling();
        }
        return this.source.trendSteady();
    }

    /** Which band {@code heat} falls in, as the operator's own fragment. */
    private @NotNull String bandColour(float heat) {
        if (heat > this.source.heatPeakAbove()) {
            return this.source.heatColourPeak();
        }
        if (heat > this.source.heatHotAbove()) {
            return this.source.heatColourHot();
        }
        if (heat > this.source.heatWarmAbove()) {
            return this.source.heatColourWarm();
        }
        return this.source.heatColourCold();
    }

    /**
     * {@code value} with {@code places} decimals, in {@link Locale#ROOT}.
     *
     * <p>The locale is not a detail: a European default prints {@code 9,7} into a MiniMessage template,
     * where a comma is harmless but wrong, and a server's locale is not a thing an operator writing this
     * file can see. The count is a key rather than a format string on purpose — a {@code %d} typed
     * against a float throws, once per rider per send.
     */
    private static @NotNull String decimals(float value, int places) {
        return String.format(Locale.ROOT, "%." + Math.max(0, places) + 'f', value);
    }

    @Override
    public @NotNull String toString() {
        return "VehicleHudLine[" + this.source.getClass().getSimpleName() + ']';
    }
}
