package pandastic.studio.models.internal.vehicle;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.VehicleHudContext;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The slot resolver: which names it owns, which it provably cannot, and how two contributions compose.
 *
 * <p>The namespace half is the central safety property of the whole extension seam, so it is asserted
 * from both directions — every {@code slot_*} name resolves, and not one engine placeholder does.
 */
class VehicleHudSlotsTest {

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    private static final MiniMessage MINI = MiniMessage.miniMessage();

    private static final Component DOT = Component.text(" · ");

    // ------------------------------------------------------------------ the namespace

    @Test
    void itAnswersTheWholeSlotNamespace() {
        final VehicleHudSlots slots = new VehicleHudSlots(Component.empty());

        assertAll(
                () -> assertTrue(slots.has("slot_extras")),
                () -> assertTrue(slots.has("slot_position")),
                () -> assertTrue(slots.has("slot_anything_at_all")),
                () -> assertTrue(slots.has(VehicleHudContext.SLOT_PREFIX))
        );
    }

    @Test
    void shadowingAnEnginePlaceholderIsUnrepresentableRatherThanRefused() {
        // The decision this layer turns on. A plugin can only ever write into slot_*, and this plugin's
        // own vocabulary never uses that prefix — so making the gauge lie is not something a check has to
        // catch, which is what a reserved-name list would have required somebody to remember to extend.
        final VehicleHudSlots slots = new VehicleHudSlots(Component.empty());

        assertAll(
                () -> assertFalse(slots.has("heat")),
                () -> assertFalse(slots.has("heat_bar")),
                () -> assertFalse(slots.has("heat_gauge")),
                () -> assertFalse(slots.has("heat_colour")),
                () -> assertFalse(slots.has("heat_percent")),
                () -> assertFalse(slots.has("speed")),
                () -> assertFalse(slots.has("speed_gauge")),
                () -> assertFalse(slots.has("boost")),
                () -> assertFalse(slots.has("trend")),
                () -> assertFalse(slots.has("separator")),
                () -> assertFalse(slots.has("cooldown_seconds")),
                () -> assertFalse(slots.has("red"))
        );
    }

    @Test
    void anUnregisteredSlotNeverLeavesALiteralTagAndNeverThrows() {
        // The operator-file-survives-a-plugin-uninstall case. A template naming a slot whose plugin is
        // gone goes silent rather than printing its own brackets at a rider.
        final VehicleHudSlots slots = new VehicleHudSlots(DOT);

        assertAll(
                () -> assertEquals("ab", PLAIN.serialize(assertDoesNotThrow(
                        () -> MINI.deserialize("a<slot_gone>b", slots)))),
                () -> assertEquals(Component.empty(), slots.assemble("gone")),
                () -> assertTrue(slots.isEmpty())
        );
    }

    // ------------------------------------------------------------------ composition

    @Test
    void oneContributionCarriesItsLeadingSeparator() {
        // Leading rather than trailing, so a slot nobody wrote into costs nothing and a slot that was
        // written into never trails a dangling separator. A slot placed first therefore begins the line
        // with one, which the key's own comment says.
        final VehicleHudSlots slots = new VehicleHudSlots(DOT);
        slots.add("extras", Component.text("P2"));

        assertEquals(" · P2", PLAIN.serialize(MINI.deserialize("<slot_extras>", slots)));
    }

    @Test
    void twoContributionsComposeRatherThanContend() {
        // VehicleControls' stated reason for the same choice: "the driver also gets the horn" is the
        // normal case, and a precedence rule would silently drop one of the two — which reads, to the
        // plugin that lost, as being broken with nothing to point at.
        final VehicleHudSlots slots = new VehicleHudSlots(DOT);
        slots.add("extras", Component.text("P2"));
        slots.add("extras", Component.text("L3/5"));

        assertEquals(" · P2 · L3/5", PLAIN.serialize(MINI.deserialize("<slot_extras>", slots)));
    }

    @Test
    void theOrderIsTheOrderTheyWereAdded() {
        // Which is the registry's resolved order — priority, then id — and never registration order.
        final VehicleHudSlots slots = new VehicleHudSlots(Component.empty());
        slots.add("extras", Component.text("first"));
        slots.add("extras", Component.text("second"));

        assertEquals("firstsecond", PLAIN.serialize(slots.assemble("extras")));
    }

    @Test
    void twoSlotsStayApart() {
        final VehicleHudSlots slots = new VehicleHudSlots(DOT);
        slots.add("header", Component.text("H"));
        slots.add("extras", Component.text("E"));

        assertAll(
                () -> assertEquals(" · H", PLAIN.serialize(slots.assemble("header"))),
                () -> assertEquals(" · E", PLAIN.serialize(slots.assemble("extras"))),
                () -> assertEquals(" · H| · E",
                        PLAIN.serialize(MINI.deserialize("<slot_header>|<slot_extras>", slots)))
        );
    }

    @Test
    void aBlankSeparatorOptsOut() {
        final VehicleHudSlots slots = new VehicleHudSlots(Component.empty());
        slots.add("extras", Component.text("P2"));
        slots.add("extras", Component.text("L3"));

        assertEquals("P2L3", PLAIN.serialize(slots.assemble("extras")));
    }

    @Test
    void aContributionCarryingATagStaysLiteral() {
        // An element answers a component, so whatever text it carries cannot re-colour the operator's
        // line. The brackets surviving into the rendered plain text is the proof.
        final VehicleHudSlots slots = new VehicleHudSlots(Component.empty());
        slots.add("extras", Component.text("<red><bold>oops"));

        assertEquals("<red><bold>oops",
                PLAIN.serialize(MINI.deserialize("<slot_extras>", slots)));
    }

    @Test
    void theSlotsAreReportedForADiagnostic() {
        final VehicleHudSlots slots = new VehicleHudSlots(Component.empty());

        assertAll(
                () -> assertTrue(slots.slots().isEmpty()),
                () -> assertTrue(slots.isEmpty())
        );
        slots.add("extras", Component.text("x"));
        assertAll(
                () -> assertEquals(Set.of("extras"), slots.slots()),
                () -> assertFalse(slots.isEmpty()),
                () -> assertTrue(slots.toString().contains("extras"))
        );
    }
}
