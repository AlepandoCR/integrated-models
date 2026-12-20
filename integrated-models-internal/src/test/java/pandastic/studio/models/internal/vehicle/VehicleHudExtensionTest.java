package pandastic.studio.models.internal.vehicle;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.TurnSide;
import pandastic.studio.models.api.vehicle.VehicleHud;
import pandastic.studio.models.api.vehicle.VehicleHudElement;
import pandastic.studio.models.api.vehicle.VehicleHudTexts;
import pandastic.studio.models.api.vehicle.VehicleRiderView;
import pandastic.studio.models.api.vehicle.VehicleState;
import pandastic.studio.models.api.vehicle.VehicleSteering;
import pandastic.studio.models.internal.input.InputFaultSink;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The specification's worked example, built and driven end to end: a race plugin's position element,
 * registered server-wide, reaching the rider's line through the operator's own template.
 *
 * <h2>Why this is a test and not shipped code</h2>
 * Because the deliverable of steps 12 to 14 is the <em>extension contract</em>, and the only honest proof
 * that a seam is pluggable rather than a seam in name is a third party going through it and the rendered
 * line coming out right. {@link RacePositionElement} below is written exactly as a race plugin would
 * write it — against the published api only, with no engine type in sight — and nothing in the engine
 * knows it exists.
 *
 * <p>It also pins the four things that example is <em>for</em>: a passenger is cargo and the element says
 * nothing about them; a rider the race has never heard of is silent; the contribution is a component, so
 * a racer's own display name cannot re-colour the operator's line; and the operator keeps every layout
 * decision, including deleting the slot entirely.
 */
class VehicleHudExtensionTest {

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    private static final int WIDE = 1000;

    private final VehicleHudRegistryImpl registry = new VehicleHudRegistryImpl(() -> 16);
    private final Plugin racePlugin = VehicleFixtures.plugin("NavicraftRace");
    private final RaceState race = new RaceState(5);

    private @NotNull VehicleHudDispatch dispatch(@NotNull VehicleHudTexts texts) {
        return VehicleHudDispatch.of(VehicleHud.of(texts), this.registry,
                InputFaultSink.ignoring(), "sled");
    }

    /** A hot, flat-out sled, which is the row of the specification's table this line is drawn against. */
    private static @NotNull VehicleState hot() {
        return new VehicleState(0.485F, 0F, 0F, TurnSide.NONE, 0.78F, 0.004F, 0F);
    }

    private @NotNull VehicleRiderView viewFor(boolean driver, @NotNull String name) {
        return new VehicleRiderView(VehicleFixtures.stubVehicle(), StubPlayer.named(name),
                driver ? VehicleFixtures.driverSeat() : VehicleFixtures.passengerSeat(),
                driver, hot(), VehicleSteering.NEUTRAL,
                0.485F, 1F);
    }

    // ------------------------------------------------------------------ the example, end to end

    @Test
    void theRacePluginsElementReachesTheRidersLineThroughTheOperatorsTemplate() {
        // The race plugin's onEnable, as the specification writes it.
        assertTrue(this.registry.register(this.racePlugin, "extras", "navicraft-race:position", 100,
                new RacePositionElement(this.race)));

        final String driver = "Ana";
        this.race.enter(StubPlayer.named(driver), 2, 3);
        // A different player object with the same name: the element keys on the uuid, which the stub
        // derives from the name, so this is the same racer the plugin entered.
        final String line = PLAIN.serialize(
                dispatch(defaults()).line(viewFor(true, driver), WIDE).orElseThrow());

        // The shipped driverLine already ends with <slot_extras>, so it appears with no edit at all.
        assertEquals("9.7 b/s │ ████████░░ 78%▲ │ ◆ BOOST · P2 L3/5", line);
    }

    @Test
    void thePassengerRowOfTheSpecificationsTableIsWhatAPassengerSees() {
        this.registry.register(this.racePlugin, "extras", "navicraft-race:position", 100,
                new RacePositionElement(this.race));
        this.race.enter(StubPlayer.named("Ana"), 2, 3);

        // Only the driver is racing; a passenger is cargo. Optional.empty() composes for free, so the
        // slot is empty and the line is exactly the passenger template with nothing appended.
        final String line = PLAIN.serialize(
                dispatch(defaults()).line(viewFor(false, "Ana"), WIDE).orElseThrow());

        assertEquals("9.7 b/s │ ████████░░ 78%▲", line);
    }

    @Test
    void aDriverTheRaceHasNeverHeardOfIsSilent() {
        // The property that lets one registration stay silent on forty vehicles it knows nothing about,
        // which is what makes a server-wide registry usable at all.
        this.registry.register(this.racePlugin, "extras", "navicraft-race:position", 100,
                new RacePositionElement(this.race));

        final String line = PLAIN.serialize(
                dispatch(defaults()).line(viewFor(true, "Somebody"), WIDE).orElseThrow());

        assertEquals("9.7 b/s │ ████████░░ 78%▲ │ ◆ BOOST", line);
    }

    @Test
    void aRacersOwnNameCannotRecolourTheOperatorsLine() {
        // The reason the contract is a Component and never a MiniMessage string. A racer called <red>
        // would otherwise decide what the rest of the line looks like.
        this.registry.register(this.racePlugin, "extras", "navicraft-race:name", 100,
                view -> Optional.of(Component.text(view.viewer().getName())));

        final String line = PLAIN.serialize(
                dispatch(defaults()).line(viewFor(true, "<red><bold>x"), WIDE).orElseThrow());

        assertTrue(line.endsWith(" · <red><bold>x"), line);
    }

    // ------------------------------------------------------------------ the operator keeps the layout

    @Test
    void anOperatorWhoWantsItFirstMovesTheTagAndNothingElseChanges() {
        this.registry.register(this.racePlugin, "extras", "navicraft-race:position", 100,
                new RacePositionElement(this.race));
        this.race.enter(StubPlayer.named("Ana"), 2, 3);
        final VehicleHudTexts moved = new VehicleHudTexts() {

            @Override
            public String driverLine() {
                return "<slot_extras><separator> <speed_gauge>";
            }
        };

        // A slot placed first begins the line with its separator, which the key's own comment says.
        assertEquals(" · P2 L3/5│ 9.7 b/s",
                PLAIN.serialize(dispatch(moved).line(viewFor(true, "Ana"), WIDE).orElseThrow()));
    }

    @Test
    void anOperatorWhoDeletesTheTagSilencesTheElementWithNothingThrown() {
        this.registry.register(this.racePlugin, "extras", "navicraft-race:position", 100,
                new RacePositionElement(this.race));
        this.race.enter(StubPlayer.named("Ana"), 2, 3);
        final VehicleHudTexts deleted = new VehicleHudTexts() {

            @Override
            public String driverLine() {
                return "<speed_gauge>";
            }
        };

        assertEquals("9.7 b/s",
                PLAIN.serialize(dispatch(deleted).line(viewFor(true, "Ana"), WIDE).orElseThrow()));
    }

    @Test
    void aVehicleWhoseConsumerShippedNoTemplateCannotBeGivenOne() {
        // Intended and documented: the template is what places the elements, so otherwise a race plugin
        // could put an action bar on somebody's decorative hot-air balloon.
        this.registry.register(this.racePlugin, "extras", "navicraft-race:position", 100,
                new RacePositionElement(this.race));
        this.race.enter(StubPlayer.named("Ana"), 2, 3);
        final VehicleHudDispatch silent = VehicleHudDispatch.of(
                VehicleHud.SILENT, this.registry, InputFaultSink.ignoring(), "balloon");

        assertAll(
                () -> assertFalse(silent.isActive()),
                () -> assertTrue(silent.line(viewFor(true, "Ana"), WIDE).isEmpty())
        );
    }

    // ------------------------------------------------------------------ two plugins, one slot

    @Test
    void aSecondPluginsElementComposesInThePriorityOrderRatherThanTheRegistrationOrder() {
        // "The driver also gets the horn" is the normal case, which is why this composes rather than
        // contends — and the order is the plugins' own numbers, so renaming a jar cannot move it.
        final Plugin horns = VehicleFixtures.plugin("Horns");
        this.registry.register(horns, "extras", "horns:state", 200,
                ignored -> Optional.of(Component.text("HORN", NamedTextColor.GRAY)));
        this.registry.register(this.racePlugin, "extras", "navicraft-race:position", 100,
                new RacePositionElement(this.race));
        this.race.enter(StubPlayer.named("Ana"), 2, 3);

        assertTrue(PLAIN.serialize(dispatch(defaults()).line(viewFor(true, "Ana"), WIDE).orElseThrow())
                .endsWith(" · P2 L3/5 · HORN"));
    }

    @Test
    void theRacePluginsOnDisableRemovesItsOwnAndLeavesTheOthers() {
        // Mandatory rather than hygiene: an element holding a closed classloader fails on the first lazy
        // class load after it, inside somebody else's vehicle's control step.
        final Plugin horns = VehicleFixtures.plugin("Horns");
        this.registry.register(this.racePlugin, "extras", "navicraft-race:position", 100,
                new RacePositionElement(this.race));
        this.registry.register(horns, "extras", "horns:state", 200,
                ignored -> Optional.of(Component.text("HORN")));
        this.race.enter(StubPlayer.named("Ana"), 2, 3);

        assertEquals(1, this.registry.unregisterAll(this.racePlugin));

        assertTrue(PLAIN.serialize(dispatch(defaults()).line(viewFor(true, "Ana"), WIDE).orElseThrow())
                .endsWith(" · HORN"));
    }

    private static @NotNull VehicleHudTexts defaults() {
        return new VehicleHudTexts() {
        };
    }

    // ------------------------------------------------------------------ the third party's own code

    /**
     * The specification's §5.2 element, written exactly as the race plugin would write it.
     *
     * <p>Against the published api only: {@link VehicleHudElement}, {@link VehicleRiderView} and
     * Adventure. Nothing in here names an engine type, which is the point.
     */
    private static final class RacePositionElement implements VehicleHudElement {

        private final @NotNull RaceState race;

        private RacePositionElement(@NotNull RaceState race) {
            this.race = race;
        }

        @Override
        public @NotNull Optional<Component> render(@NotNull VehicleRiderView view) {
            // Only the driver is racing; a passenger is cargo. Optional.empty() is the normal "nothing to
            // say about this rider", and it composes for free — which is what lets one element be
            // registered server-wide and stay silent on forty vehicles it knows nothing about.
            if (!view.driver()) {
                return Optional.empty();
            }
            final RaceEntry entry = this.race.entryFor(view.viewer().getUniqueId());
            if (entry == null) {
                return Optional.empty();
            }
            // A COMPONENT, carrying its own colour, built from values THIS plugin produced. Never a
            // MiniMessage string: a racer's own display name could contain <red> and would recolour the
            // rest of the operator's line.
            return Optional.of(Component.text()
                    .append(Component.text("P" + entry.position(), NamedTextColor.YELLOW))
                    .append(Component.text(" L" + entry.lap() + "/" + this.race.laps(),
                            NamedTextColor.GRAY))
                    .build());
        }
    }

    /** The minigame's own state: any thread, concurrent, as the example's field comment says. */
    private static final class RaceState {

        private final @NotNull Map<UUID, RaceEntry> entries = new ConcurrentHashMap<>();
        private final int laps;

        private RaceState(int laps) {
            this.laps = laps;
        }

        private void enter(@NotNull Player racer, int position, int lap) {
            this.entries.put(racer.getUniqueId(), new RaceEntry(position, lap));
        }

        private @Nullable RaceEntry entryFor(@NotNull UUID racer) {
            return this.entries.get(racer);
        }

        private int laps() {
            return this.laps;
        }
    }

    /** One racer's standing. */
    private record RaceEntry(int position, int lap) {
    }
}
