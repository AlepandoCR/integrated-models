package pandastic.studio.models.internal.vehicle;

import net.kyori.adventure.text.Component;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.VehicleHudElement;
import pandastic.studio.models.api.vehicle.VehicleHudRegistration;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The server-wide element registry: ordering, replacement, the two lifecycle paths, and the ceiling.
 *
 * <p>Each of these is a way a pluggable registry rots. The ordering one is the least obvious and the
 * most important: registration order is plugin load order, which an operator changes by renaming a jar,
 * so a HUD whose layout depended on it would shift for a reason nobody could explain.
 */
class VehicleHudRegistryTest {

    private final AtomicInteger ceiling = new AtomicInteger(16);
    private final VehicleHudRegistryImpl registry =
            new VehicleHudRegistryImpl(this.ceiling::get);

    private final Plugin race = VehicleFixtures.plugin("Race");
    private final Plugin horns = VehicleFixtures.plugin("Horns");

    /** An element that says one fixed thing, so a test can tell two of them apart. */
    private static @NotNull VehicleHudElement saying(@NotNull String text) {
        return view -> Optional.of(Component.text(text));
    }

    private @NotNull List<String> ids() {
        final List<String> named = new ArrayList<>();
        for (final VehicleHudRegistration registration : this.registry.registrations()) {
            named.add(registration.id());
        }
        return named;
    }

    // ------------------------------------------------------------------ ordering

    @Test
    void theOrderIsPriorityThenIdAndNeverRegistrationOrder() {
        // Registered in the worst possible order on purpose. Nothing about the answer may depend on it.
        this.registry.register(this.race, "extras", "zulu", 100, saying("z"));
        this.registry.register(this.horns, "extras", "alpha", 100, saying("a"));
        this.registry.register(this.race, "extras", "mike", 10, saying("m"));

        assertEquals(List.of("mike", "alpha", "zulu"), ids());
    }

    @Test
    void theSameRegistrationsInAnyOrderProduceTheSameLayout() {
        final VehicleHudRegistryImpl forwards = new VehicleHudRegistryImpl(this.ceiling::get);
        forwards.register(this.race, "extras", "a", 5, saying("a"));
        forwards.register(this.horns, "extras", "b", 5, saying("b"));
        forwards.register(this.race, "extras", "c", 1, saying("c"));

        final VehicleHudRegistryImpl backwards = new VehicleHudRegistryImpl(this.ceiling::get);
        backwards.register(this.race, "extras", "c", 1, saying("c"));
        backwards.register(this.horns, "extras", "b", 5, saying("b"));
        backwards.register(this.race, "extras", "a", 5, saying("a"));

        assertEquals(forwards.registrations(), backwards.registrations());
    }

    @Test
    void slotsAreGroupedBeforePrioritiesSoOnePassCanWalkTheArray() {
        this.registry.register(this.race, "zulu", "one", 1, saying("1"));
        this.registry.register(this.race, "alpha", "two", 99, saying("2"));

        assertEquals(List.of("two", "one"), ids());
    }

    @Test
    void aNegativePriorityOrdersBeforeZero() {
        // Priority is a plain int, so a plugin that wants to be first says so rather than racing.
        this.registry.register(this.race, "extras", "late", 0, saying("l"));
        this.registry.register(this.horns, "extras", "early", -100, saying("e"));

        assertEquals(List.of("early", "late"), ids());
    }

    // ------------------------------------------------------------------ replacement

    @Test
    void aNewIdAnswersTrueAndAReplacementAnswersFalse() {
        assertAll(
                () -> assertTrue(this.registry.register(this.race, "extras", "pos", 1, saying("a"))),
                () -> assertFalse(this.registry.register(this.race, "extras", "pos", 1, saying("b"))),
                () -> assertEquals(1, this.registry.registrations().size())
        );
    }

    @Test
    void aReplacementTakesTheNewSlotAndPriorityRatherThanKeepingTheOld() {
        // What lets a plugin reload its own element without leaking the previous one.
        this.registry.register(this.race, "extras", "pos", 1, saying("a"));
        this.registry.register(this.race, "header", "pos", 50, saying("b"));

        final VehicleHudRegistration only = this.registry.registrations().get(0);
        assertAll(
                () -> assertEquals(1, this.registry.registrations().size()),
                () -> assertEquals("header", only.slot()),
                () -> assertEquals(50, only.priority())
        );
    }

    @Test
    void idsAndSlotsAreMatchedCaseInsensitively() {
        // Every other name in this plugin is, so a registration that differed only in case would be a
        // second entry an operator's template could not tell apart.
        this.registry.register(this.race, "Extras", "Pos", 1, saying("a"));

        assertAll(
                () -> assertFalse(this.registry.register(this.race, "extras", "pos", 1, saying("b"))),
                () -> assertEquals("extras", this.registry.registrations().get(0).slot()),
                () -> assertEquals("pos", this.registry.registrations().get(0).id())
        );
    }

    // ------------------------------------------------------------------ lifecycle

    @Test
    void unregisteringAnIdRemovesExactlyThatEntry() {
        this.registry.register(this.race, "extras", "a", 1, saying("a"));
        this.registry.register(this.horns, "extras", "b", 2, saying("b"));

        assertAll(
                () -> assertTrue(this.registry.unregister("A")),
                () -> assertFalse(this.registry.unregister("A")),
                () -> assertEquals(List.of("b"), ids())
        );
    }

    @Test
    void unregisterAllRemovesExactlyThatPluginsEntries() {
        // What onDisable calls, and the api's one mandatory obligation: an element left registered after
        // its plugin unloads fails on its first lazy class load, inside somebody else's control step.
        this.registry.register(this.race, "extras", "race:pos", 1, saying("p"));
        this.registry.register(this.race, "extras", "race:lap", 2, saying("l"));
        this.registry.register(this.horns, "extras", "horns:horn", 3, saying("h"));

        assertAll(
                () -> assertEquals(2, this.registry.unregisterAll(this.race)),
                () -> assertEquals(List.of("horns:horn"), ids()),
                () -> assertEquals(0, this.registry.unregisterAll(this.race),
                        "a second call removes nothing rather than failing")
        );
    }

    @Test
    void unregisterAllMatchesByNameSoTheRegistryHoldsNoPluginReference() {
        // Deliberate: a Plugin reference would pin that plugin's classloader for as long as the entry
        // lived, which is exactly the hazard unregisterAll exists to let a plugin avoid.
        this.registry.register(this.race, "extras", "pos", 1, saying("p"));

        assertEquals(1, this.registry.unregisterAll(VehicleFixtures.plugin("Race")),
                "a different Plugin object with the same name is the same owner");
    }

    @Test
    void clearDropsEveryPluginsEntriesAndSaysHowMany() {
        // Not on the published interface: "wipe every plugin's elements" is not something one consumer
        // should be able to do to another's. The one caller is this plugin's own shutdown.
        this.registry.register(this.race, "extras", "a", 1, saying("a"));
        this.registry.register(this.horns, "extras", "b", 2, saying("b"));

        assertAll(
                () -> assertEquals(2, this.registry.clear()),
                () -> assertEquals(List.of(), ids()),
                () -> assertEquals(0, this.registry.clear())
        );
    }

    // ------------------------------------------------------------------ the ceiling

    @Test
    void theCeilingRefusesTheOverflowByNameAndNamesTheKey() {
        this.ceiling.set(2);
        this.registry.register(this.race, "extras", "a", 1, saying("a"));
        this.registry.register(this.race, "extras", "b", 2, saying("b"));

        final IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> this.registry.register(this.horns, "extras", "c", 3, saying("c")));

        assertAll(
                () -> assertTrue(refused.getMessage().contains("hud.maxElements"),
                        "the refusal has to name the key, or a plugin whose element silently never ran"
                                + " would have nothing to look at: " + refused.getMessage()),
                () -> assertTrue(refused.getMessage().contains("Horns")),
                () -> assertTrue(refused.getMessage().contains("'c'")),
                () -> assertEquals(2, this.registry.registrations().size())
        );
    }

    @Test
    void replacingAnIdAtTheCeilingIsStillPermitted() {
        // The count does not move, so refusing it would mean a plugin at the ceiling could never reload
        // its own element.
        this.ceiling.set(1);
        this.registry.register(this.race, "extras", "a", 1, saying("a"));

        assertAll(
                () -> assertFalse(this.registry.register(this.race, "extras", "a", 2, saying("b"))),
                () -> assertEquals(1, this.registry.registrations().size())
        );
    }

    @Test
    void theCeilingIsReadPerRegistrationSoAReloadTakesEffect() {
        this.ceiling.set(1);
        this.registry.register(this.race, "extras", "a", 1, saying("a"));
        assertThrows(IllegalStateException.class,
                () -> this.registry.register(this.horns, "extras", "b", 2, saying("b")));

        this.ceiling.set(2);

        assertTrue(this.registry.register(this.horns, "extras", "b", 2, saying("b")));
    }

    @Test
    void loweringTheCeilingBelowTheLiveCountRemovesNothing() {
        // The only defensible answer: an operator lowering a number is not asking this plugin to decide
        // which other plugin's element to throw away, and a registration that vanished under a plugin
        // that had already been told it succeeded would be worse than a count briefly above the ceiling.
        this.registry.register(this.race, "extras", "a", 1, saying("a"));
        this.registry.register(this.horns, "extras", "b", 2, saying("b"));
        this.ceiling.set(0);

        assertAll(
                () -> assertEquals(2, this.registry.registrations().size()),
                () -> assertThrows(IllegalStateException.class,
                        () -> this.registry.register(this.race, "extras", "c", 3, saying("c")))
        );
    }

    @Test
    void aCeilingOfZeroRefusesEveryRegistrationWithoutDisablingAnybodysOwnTemplate() {
        // Zero is legal and is not the same as switching the HUD off: it refuses third-party
        // contributions while a consumer's own gauges keep working.
        this.ceiling.set(0);

        assertThrows(IllegalStateException.class,
                () -> this.registry.register(this.race, "extras", "a", 1, saying("a")));
    }

    // ------------------------------------------------------------------ what a registration refuses

    @Test
    void aBlankSlotOrIdIsRefusedByName() {
        assertAll(
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> this.registry.register(this.race, "  ", "a", 1, saying("a")))
                        .getMessage().contains("slot")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> this.registry.register(this.race, "extras", "", 1, saying("a")))
                        .getMessage().contains("id"))
        );
    }

    @Test
    void aSlotRegisteredWithThePrefixIsCaughtAndCorrected() {
        // Accepted silently it would need <slot_slot_extras> in the operator's file, which is a mistake
        // nobody would find. The message spells out the name to use.
        final IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> this.registry.register(this.race, "slot_extras", "a", 1, saying("a")));

        assertTrue(refused.getMessage().contains("register \"extras\""), refused.getMessage());
    }

    @Test
    void everyArgumentIsRefusedByNameWhenNull() {
        assertAll(
                () -> assertEquals("owner", assertThrows(NullPointerException.class,
                        () -> this.registry.register(null, "extras", "a", 1, saying("a")))
                        .getMessage()),
                () -> assertEquals("element", assertThrows(NullPointerException.class,
                        () -> this.registry.register(this.race, "extras", "a", 1, null))
                        .getMessage()),
                () -> assertEquals("id", assertThrows(NullPointerException.class,
                        () -> this.registry.unregister(null)).getMessage()),
                () -> assertEquals("owner", assertThrows(NullPointerException.class,
                        () -> this.registry.unregisterAll(null)).getMessage())
        );
    }

    // ------------------------------------------------------------------ the diagnostic

    @Test
    void theRegistrationsAreASnapshotAndNotALiveView() {
        this.registry.register(this.race, "extras", "a", 1, saying("a"));
        final List<VehicleHudRegistration> held = this.registry.registrations();
        this.registry.register(this.horns, "extras", "b", 2, saying("b"));

        assertAll(
                () -> assertEquals(1, held.size()),
                () -> assertEquals(2, this.registry.registrations().size()),
                () -> assertThrows(UnsupportedOperationException.class, held::clear)
        );
    }

    @Test
    void aRegistrationReportsTheOwnerThePriorityAndThatItIsLive() {
        this.registry.register(this.race, "extras", "race:pos", 100, saying("p"));
        final VehicleHudRegistration only = this.registry.registrations().get(0);

        assertAll(
                () -> assertEquals("race:pos", only.id()),
                () -> assertEquals("extras", only.slot()),
                () -> assertEquals(100, only.priority()),
                () -> assertEquals("Race", only.owner()),
                () -> assertFalse(only.disabled())
        );
    }
}
