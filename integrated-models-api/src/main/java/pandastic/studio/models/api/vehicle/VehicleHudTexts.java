package pandastic.studio.models.api.vehicle;

import pandastic.studio.core.service.api.config.ConfigFormat;
import pandastic.studio.core.service.api.config.ConfigValue;
import pandastic.studio.core.service.api.config.Configurable;

/**
 * What one kind of vehicle shows its riders on the action bar, as a file the <strong>consumer</strong>
 * owns.
 *
 * <h2>Published for the reason {@link VehicleNotifications} is</h2>
 * A sled's HUD and a hot-air balloon's say different things, and the only party that knows how many kinds
 * of vehicle exist is the plugin that created them. So the declaration is published, the implementation
 * the annotation processor generates — {@code VehicleHudConfig} — is published with it, and a downstream
 * plugin points one instance at one file per kind:
 *
 * <pre>{@code
 * VehicleHudConfig sledHud = VehicleHudConfig.create(new File(vehicles, "sled_hud.yml"));
 * sledHud.loadOrCreate();                         // writes the defaults on first run
 * VehicleSetup setup = VehicleSetup.DEFAULT.withHud(VehicleHud.of(sledHud));
 * }</pre>
 *
 * The <em>cost</em> half is the operator's and is not in here: whether vehicles may show a HUD at all,
 * how often one may be re-sent, how wide a line may get and how many third-party elements may be
 * registered are {@code vehicle.yml}'s {@code hud.*} keys. This file is what the line <em>says</em>;
 * those four are what the server pays for it.
 *
 * <h2>Two levels of template, and why</h2>
 * The three gauges are built first, each from its own template, and then placed by
 * {@link #driverLine()} or {@link #passengerLine()}. That is not decoration: two of the keys below —
 * {@link #speedColour()} and the four {@code heatColour*} — are <em>open styles</em>, fragments whose
 * whole purpose is to colour the rest of their own template, and there is no closing tag for them because
 * a substitution is a tag and not a scope. Keeping them inside the gauges confines that to a template
 * that ends at its own boundary, so the outer line never inherits a colour from a gauge.
 *
 * <h2>Three kinds of substitution, and getting one wrong is visible</h2>
 * <ul>
 *   <li><strong>Parsed as a finished component.</strong> Every key below that is itself a template —
 *       {@link #speedGauge()}, {@link #heatGauge()}, the three {@code trend*}, the three {@code boost*},
 *       {@link #separator()} and {@link #elementSeparator()}. These are the operator's MiniMessage, so
 *       they are parsed; substituting the source text would print the tags at the rider, which is a bug
 *       this project has already shipped once in a status report.</li>
 *   <li><strong>Unparsed.</strong> Every <em>figure</em>: {@code speed}, {@code heat_percent},
 *       {@code heat_degrees}, {@code cooldown_seconds}, and every third-party element's contribution. A
 *       value this plugin did not author must not decide what the rest of a line looks like.</li>
 *   <li><strong>Parsed in place, as an open style.</strong> {@code speed_colour} and
 *       {@code heat_colour} only — see the note above.</li>
 * </ul>
 *
 * <p>{@link #heatBarFilledGlyph()}, {@link #heatBarEmptyGlyph()} and {@link #heatIcon()} are
 * <strong>never</strong> parsed: the bar is a component built from them and tinted, so a glyph carrying
 * its own colour tag would override the band colour and the bar would stop tracking the heat. It is the
 * menu layer's paid-for lesson about a colour swatch, and it also stops a glyph key carrying a click
 * event.
 *
 * <h2>Blank silences</h2>
 * A blank {@link #driverLine()} or {@link #passengerLine()} silences that line, checked <em>before</em>
 * the prefix so a prefix cannot resurrect a line the author emptied. A blank {@link #heatIcon()} is
 * simply absent. {@link #enabled()} silences both lines at once. All three are this project's convention
 * wherever a line is optional.
 *
 * <h2>Every glyph here is in the Basic Multilingual Plane, and that is measured rather than assumed</h2>
 * {@code █} U+2588 ships in this plugin's own menu configuration today, and {@code ░} is the same Block
 * Elements range; {@code ▲ ▼} and {@code ◆ ◇} are the same Geometric Shapes block as the {@code ● ◐ ◀ ▶}
 * already shipping in {@code command.yml}; {@code │} and {@code ·} ship verbatim. Astral-plane emoji —
 * {@code U+1F525}, {@code U+1F321} — are outside Minecraft's bundled font provider and would render as a
 * missing-glyph box, so they are refused as defaults rather than offered. The mitigation that makes this
 * safe is that the <em>colour</em> carries the reading independently of the glyph: an uncovered codepoint
 * degrades to a box in the right colour rather than to a wrong reading.
 *
 * @see VehicleHud
 * @see VehicleHudElement
 */
@Configurable(name = "VehicleHudConfig", format = ConfigFormat.YAML)
public interface VehicleHudTexts {

    /**
     * Whether this vehicle shows its riders anything.
     *
     * @return whether to send a HUD
     */
    @ConfigValue(comment = "Whether this vehicle shows its riders an action bar at all. Off makes both lines below silent in one switch. To silence one of them only, leave that line blank. Note the server operator has their own switch in the plugin's vehicle.yml, which turns every vehicle off at once.")
    default boolean enabled() {
        return true;
    }

    /**
     * How often to re-send, per second.
     *
     * <p>Clamped by the operator's {@code hud.maxSendsPerSecond}, never refused: a rate is a cost the
     * server pays rather than behaviour this file describes.
     *
     * @return sends per second
     */
    @ConfigValue(comment = "How often to re-send this vehicle's action bar, per second. There is no duration in the action bar packet, so a HUD only exists while it is being re-sent. Four a second is a bandwidth judgement rather than a perceptual one: the heat bar can move several cells between two sends when a vehicle brakes hard from the top of the gauge, so raising this does buy resolution - it also costs a packet per rider per send. The server operator's own ceiling in vehicle.yml clamps this rather than refusing it.")
    default float sendsPerSecond() {
        return 4F;
    }

    /**
     * Prepended to whichever line is sent.
     *
     * @return the MiniMessage source, or blank for none
     */
    @ConfigValue(comment = "Prepended to whichever line is sent. Blank for none. Checked after the blank test on the line itself, so a prefix cannot resurrect a line you emptied on purpose. MiniMessage.")
    default String prefix() {
        return "";
    }

    /**
     * The line a rider in the driver's seat sees.
     *
     * @return the MiniMessage source; blank to send the driver nothing
     */
    @ConfigValue(comment = "The line the driver sees. Placeholders: speed_gauge, heat_gauge, boost, separator, and slot_<name> for anything another plugin has registered. Blank silences the driver's line. MiniMessage.")
    default String driverLine() {
        return "<speed_gauge> <separator> <heat_gauge> <separator> <boost><slot_extras>";
    }

    /**
     * The line a rider in any other seat sees.
     *
     * @return the MiniMessage source; blank to send a passenger nothing
     */
    @ConfigValue(comment = "The line a passenger sees. Distinguished from the driver's because a passenger is not operating anything: the default drops the boost cell, which only the driver can fire. Same placeholders. Blank silences the passenger's line. MiniMessage.")
    default String passengerLine() {
        return "<speed_gauge> <separator> <heat_gauge><slot_extras>";
    }

    /**
     * What {@code <separator>} inserts.
     *
     * @return the MiniMessage source
     */
    @ConfigValue(comment = "What <separator> inserts between the gauges. Parsed as a finished fragment, so its colour stops at its own end rather than tinting the rest of the line. MiniMessage.")
    default String separator() {
        return "<dark_gray>│";
    }

    /**
     * What joins two third-party contributions in one slot, and what precedes the first of them.
     *
     * <p>A non-empty slot renders as the separator followed by the contributions joined by it, so there is
     * never a dangling separator and a slot nobody contributed to costs nothing.
     *
     * @return the MiniMessage source; blank to opt out
     */
    @ConfigValue(comment = "What joins two plugins' contributions in one slot - and what precedes the first of them, so a slot nobody wrote into adds nothing and a slot that was written into never trails a separator. A slot placed at the very start of a line therefore begins with this; leave it blank to opt out. MiniMessage.")
    default String elementSeparator() {
        return "<dark_gray> · ";
    }

    /**
     * The speed gauge's own template.
     *
     * @return the MiniMessage source
     */
    @ConfigValue(comment = "The speed cell. Placeholders: speed (the figure, in blocks per second) and speed_colour. Note the speed shown is MEASURED rather than commanded, so a vehicle pinned against a wall reads zero while its throttle is still held. MiniMessage.")
    default String speedGauge() {
        return "<speed_colour><speed> <dark_gray>b/s";
    }

    /**
     * What {@code <speed_colour>} opens.
     *
     * @return the MiniMessage source, parsed in place as an open style
     */
    @ConfigValue(comment = "The colour the speed figure is drawn in. Substituted in place as an open tag rather than as a finished fragment, so it colours the rest of the speed cell; there is no closing tag for it, which is why the cell is a template of its own. MiniMessage.")
    default String speedColour() {
        return "<white>";
    }

    /**
     * Placed before the speed figure while the vehicle is travelling astern.
     *
     * <h2>Why a vehicle needs this at all</h2>
     * {@link VehicleRiderView#groundSpeedBlocksPerTick()} is a <em>magnitude</em> — it refuses a negative
     * value by name, because a direction belongs on the state rather than inside a speed — so the gauge
     * prints an unsigned figure. Over-braking into a hairpin therefore reads
     * {@code 9.1 → 6.1 → 3.1 → 0.1 → 1.8 b/s}: a number that falls to nothing and then <em>climbs while
     * the vehicle goes backwards</em>, at the one moment a driver has no attention to spare. {@code 0.1}
     * is also what a vehicle pinned against a wall reads, so the two situations are indistinguishable
     * without it.
     *
     * <p>Substituted when {@link VehicleState#forwardSpeedBlocksPerTick()} is strictly negative, which
     * needs no epsilon: the stepper's rest snap is the only producer of an exact zero and the state's
     * constructor folds negative zero, so it is the same exact boundary the brake predicate already asks
     * about. One character wide, only while reversing, and blank opts out.
     *
     * @return the MiniMessage source, or blank for none
     */
    @ConfigValue(comment = "Placed before the speed figure while the vehicle is travelling backwards. Blank for none. The speed shown is a magnitude, so without this an over-braked entry reads 3.1, 0.1, then 1.8 - a figure that climbs while the vehicle reverses, which is the opposite of what is happening. Parsed as a finished fragment, so its colour stops at its own end and the figure after it keeps speed_colour. MiniMessage.")
    default String speedAsternPrefix() {
        return "<gold>-";
    }

    /**
     * How many decimal places the speed carries.
     *
     * @return the decimal count
     */
    @ConfigValue(comment = "Decimal places on the speed figure. One resolves 0.05 b/s at twenty ticks a second, which is finer than a player can perceive; zero would hold the same integer for several sends and read as frozen.")
    default int speedDecimals() {
        return 1;
    }

    /**
     * The heat gauge's own template.
     *
     * @return the MiniMessage source
     */
    @ConfigValue(comment = "The heat cell. Placeholders: heat_icon, heat_bar, heat_colour, heat_percent, heat_degrees and trend. The bar and the icon are built components rather than parsed text, so a glyph cannot override the band colour. MiniMessage.")
    default String heatGauge() {
        return "<heat_icon><heat_bar> <heat_colour><heat_percent>%<trend>";
    }

    /**
     * A glyph placed before the bar.
     *
     * @return the glyph, taken as plain text; blank for none
     */
    @ConfigValue(comment = "A glyph before the heat bar. Blank by default, because the bar, its colour and the percentage already carry the reading and a default that might render as a missing-glyph box would be reported as a bug. U+2668 or U+26A1 are the obvious upgrades and both are in the plane Minecraft's bundled font covers. Taken as PLAIN TEXT, not MiniMessage.")
    default String heatIcon() {
        return "";
    }

    /**
     * How many cells the bar has.
     *
     * @return the cell count
     */
    @ConfigValue(comment = "Cells in the heat bar. Ten means exactly ten percent per cell, so the bar and the percentage beside it can never disagree, and the whole cell stays about ten characters wide.")
    default int heatBarCells() {
        return 10;
    }

    /**
     * The glyph a filled cell is drawn with.
     *
     * @return the glyph, taken as plain text
     */
    @ConfigValue(comment = "The glyph a filled cell of the heat bar is drawn with, tinted by the band colour. Taken as PLAIN TEXT: a glyph carrying its own colour tag would override the tint and the bar would stop tracking the heat.")
    default String heatBarFilledGlyph() {
        return "█";
    }

    /**
     * The glyph an empty cell is drawn with.
     *
     * @return the glyph, taken as plain text
     */
    @ConfigValue(comment = "The glyph an empty cell of the heat bar is drawn with. Taken as PLAIN TEXT, for the reason the filled glyph is.")
    default String heatBarEmptyGlyph() {
        return "░";
    }

    /**
     * The colour the empty run of the bar is drawn in.
     *
     * @return the MiniMessage source
     */
    @ConfigValue(comment = "The colour the empty run of the heat bar is drawn in. Parsed as a fragment that ends with the bar, so it cannot leak into the figure beside it. MiniMessage.")
    default String heatBarEmptyColour() {
        return "<dark_gray>";
    }

    /**
     * The band colour below {@link #heatWarmAbove()}.
     *
     * @return the MiniMessage source, parsed in place as an open style
     */
    @ConfigValue(comment = "The colour of the lowest heat band. Substituted in place as an open tag, so it colours the rest of the heat cell. MiniMessage.")
    default String heatColourCold() {
        return "<aqua>";
    }

    /**
     * The band colour above {@link #heatWarmAbove()}.
     *
     * @return the MiniMessage source, parsed in place as an open style
     */
    @ConfigValue(comment = "The colour of the second heat band. MiniMessage.")
    default String heatColourWarm() {
        return "<yellow>";
    }

    /**
     * The band colour above {@link #heatHotAbove()}.
     *
     * @return the MiniMessage source, parsed in place as an open style
     */
    @ConfigValue(comment = "The colour of the third heat band. MiniMessage.")
    default String heatColourHot() {
        return "<gold>";
    }

    /**
     * The band colour above {@link #heatPeakAbove()}.
     *
     * @return the MiniMessage source, parsed in place as an open style
     */
    @ConfigValue(comment = "The colour of the top heat band. Deliberately narrow by default: 0.85 is where the top of the gauge stops being reachable by any style that lifts or brakes, so red means 'you are not lifting' rather than merely a lot of heat. Note the speed multiplier itself is linear in the heat, so at 0.85 it has delivered 85% of its range - there is no curve that makes the last fifteen points worth more than the first.")
    default String heatColourPeak() {
        return "<red>";
    }

    /**
     * Where the second band starts.
     *
     * @return the heat fraction
     */
    @ConfigValue(comment = "The heat fraction above which the second band's colour is used. The default is roughly three seconds of flat-out throttle on the shipped sled, which is where sustained throttle has visibly begun to pay.")
    default float heatWarmAbove() {
        return 0.25F;
    }

    /**
     * Where the third band starts.
     *
     * @return the heat fraction
     */
    @ConfigValue(comment = "The heat fraction above which the third band's colour is used. The default is where the speed multiplier has delivered more than half its range, so hot coincides with this is working.")
    default float heatHotAbove() {
        return 0.60F;
    }

    /**
     * Where the top band starts.
     *
     * @return the heat fraction
     */
    @ConfigValue(comment = "The heat fraction above which the top band's colour is used. See heatColourPeak for why the default is as high as it is.")
    default float heatPeakAbove() {
        return 0.85F;
    }

    /**
     * What a full furnace reads as in degrees, for {@code <heat_degrees>}.
     *
     * <p>Presentation only. The physics is a dimensionless fraction, deliberately: a temperature needs an
     * ambient, which would be either a literal nothing reads or a second key defining the first.
     *
     * @return the degrees a full furnace displays as
     */
    @ConfigValue(comment = "What a full furnace reads as, for the heat_degrees placeholder. Presentation only - the physics is a dimensionless fraction and nothing reads this but the gauge. The default is a wood-fired furnace at full draught, so a rider can read it with no legend.")
    default int heatDisplayMaxDegrees() {
        return 900;
    }

    /**
     * What {@code <trend>} inserts while the heat is climbing.
     *
     * @return the MiniMessage source
     */
    @ConfigValue(comment = "What <trend> inserts while the furnace is gaining heat. Selected from the rate the motor law commanded this step, which is published rather than differenced - so a redlined vehicle on full throttle still reads as rising, where a reader differencing the heat would see zero and read steady at the one moment the furnace is working hardest. MiniMessage.")
    default String trendRising() {
        return "<red>▲";
    }

    /**
     * What {@code <trend>} inserts while the heat is falling.
     *
     * @return the MiniMessage source
     */
    @ConfigValue(comment = "What <trend> inserts while the furnace is losing heat. MiniMessage.")
    default String trendFalling() {
        return "<aqua>▼";
    }

    /**
     * What {@code <trend>} inserts while the heat is steady.
     *
     * @return the MiniMessage source
     */
    @ConfigValue(comment = "What <trend> inserts while the furnace is neither gaining nor losing. No deadband and no threshold, by design: a cold vehicle has nothing to cool, so its rate is exactly zero and it reads steady with no epsilon needed. Note the cooling is a share of the heat the vehicle has, which approaches zero without arriving - so a vehicle that has been parked a while keeps reading as falling beside an empty bar, rather than switching to this. Every alternative costs a key whose only purpose is a glyph. MiniMessage.")
    default String trendSteady() {
        return "<dark_gray>·";
    }

    /**
     * What {@code <boost>} inserts while a burst may be fired.
     *
     * @return the MiniMessage source
     */
    @ConfigValue(comment = "What <boost> inserts while a burst may be fired. Also what a vehicle whose motor does not pulse its boost always shows, which is honest: such a vehicle's boost key works whenever it is held. MiniMessage.")
    default String boostReady() {
        return "<aqua>◆ <white>BOOST";
    }

    /**
     * What {@code <boost>} inserts while a burst is running.
     *
     * @return the MiniMessage source
     */
    @ConfigValue(comment = "What <boost> inserts while a burst is running. MiniMessage.")
    default String boostActive() {
        return "<white><bold>◆ BOOST";
    }

    /**
     * What {@code <boost>} inserts while the cooldown is running.
     *
     * @return the MiniMessage source
     */
    @ConfigValue(comment = "What <boost> inserts while the cooldown is running. Placeholder: cooldown_seconds. MiniMessage.")
    default String boostCooling() {
        return "<dark_gray>◇ <gray><cooldown_seconds>s";
    }

    /**
     * How many decimal places the cooldown carries.
     *
     * @return the decimal count
     */
    @ConfigValue(comment = "Decimal places on the boost cooldown figure. One, because zero would hold the same integer for several consecutive sends and read as frozen.")
    default int cooldownDecimals() {
        return 1;
    }
}
