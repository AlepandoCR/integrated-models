package pandastic.studio.models.api.vehicle;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The published seam, as opposed to the line it renders: the identity, the compatibility a consumer
 * written before the HUD existed keeps, the slot namespace, and what each of the three new records
 * refuses.
 *
 * <p>{@code VehicleHudLineTest} is the assembler. This is the shape around it.
 */
class VehicleHudSeamTest {

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    // ------------------------------------------------------------------ the identity

    @Test
    void theSilentHudIsInactiveAndSaysNothing() {
        // One reference comparison is what the control step gates its whole pass on, so this is the
        // property that makes a vehicle with no HUD cost nothing per step.
        assertAll(
                () -> assertFalse(VehicleHud.SILENT.isActive()),
                () -> assertTrue(VehicleHud.SILENT.render(new VehicleHudContext(
                        VehicleFixtures.view(true, VehicleState.STOPPED, 0F))).isEmpty()),
                () -> assertTrue(VehicleHud.SILENT.sendsPerSecond() > 0F,
                        "a rate of zero would be a period no cadence can run on, even unread"),
                () -> assertEquals(Component.empty(), VehicleHud.SILENT.elementSeparator())
        );
    }

    @Test
    void aHandWrittenHudIsActiveAndNeedsNoSeparator() {
        // The two-method form a consumer with its own text system implements. elementSeparator is
        // defaulted so that such a consumer is not forced to have an opinion about one.
        final VehicleHud hud = new VehicleHud() {

            @Override
            public Optional<Component> render(VehicleHudContext context) {
                return Optional.of(Component.text("mine"));
            }

            @Override
            public float sendsPerSecond() {
                return 3F;
            }
        };

        assertAll(
                () -> assertTrue(hud.isActive()),
                () -> assertEquals(Component.empty(), hud.elementSeparator()),
                () -> assertEquals("mine", PLAIN.serialize(hud.render(new VehicleHudContext(
                        VehicleFixtures.view(true, VehicleState.STOPPED, 0F))).orElseThrow()))
        );
    }

    @Test
    void theDefaultsAreTheDeclarationsOwnAndAreCreatedOnce() {
        assertAll(
                () -> assertSame(VehicleHud.defaults(), VehicleHud.defaults()),
                () -> assertTrue(VehicleHud.defaults().isActive()),
                () -> assertEquals(4F, VehicleHud.defaults().sendsPerSecond(),
                        "the declared default, not a second copy of it")
        );
    }

    // ------------------------------------------------------------------ the setup

    @Test
    void theShapeTheSetupHadBeforeTheHudExistedSubstitutesTheIdentity() {
        // A delegating constructor in this project substitutes identities and never chosen tunings. A
        // vehicle built before the HUD existed showed its riders nothing, because nothing could.
        final VehicleSetup three = new VehicleSetup(
                VehicleMessages.SILENT, VehicleControls.NONE, VehicleController.NONE);
        final VehicleSetup two = new VehicleSetup(VehicleMessages.SILENT, VehicleControls.NONE);

        assertAll(
                () -> assertSame(VehicleHud.SILENT, three.hud()),
                () -> assertSame(VehicleHud.SILENT, two.hud()),
                () -> assertSame(VehicleHud.SILENT, VehicleSetup.DEFAULT.hud()),
                () -> assertSame(VehicleHud.SILENT, VehicleSetup.silent().hud()),
                () -> assertSame(VehicleHud.SILENT,
                        VehicleSetup.controller(VehicleController.NONE).hud())
        );
    }

    @Test
    void withHudReplacesOnlyTheHudAndEveryOtherComponentSurvives() {
        // The lesson VehicleBinderImpl.withInheritedTerrain paid for: a copy that does not restate every
        // component replaces the ones it does not mention with identities.
        final VehicleControls controls = VehicleControls.builder().onEverySeat(input -> {
        }).build();
        final VehicleController controller = new VehicleController() {
        };
        final VehicleSetup setup = new VehicleSetup(
                VehicleMessages.SILENT, controls, controller).withHud(VehicleHud.defaults());

        assertAll(
                () -> assertSame(VehicleHud.defaults(), setup.hud()),
                () -> assertSame(VehicleMessages.SILENT, setup.messages()),
                () -> assertSame(controls, setup.controls()),
                () -> assertSame(controller, setup.controller()),
                // And the other three copies keep the HUD, which is the same trap backwards.
                () -> assertSame(VehicleHud.defaults(),
                        setup.withMessages(VehicleMessages.defaults()).hud()),
                () -> assertSame(VehicleHud.defaults(),
                        setup.withControls(VehicleControls.NONE).hud()),
                () -> assertSame(VehicleHud.defaults(),
                        setup.withController(VehicleController.NONE).hud())
        );
    }

    @Test
    void theHudOnlyFactoryTakesThisPluginsMessagesAndNothingElse() {
        final VehicleSetup setup = VehicleSetup.hud(VehicleHud.defaults());

        assertAll(
                () -> assertSame(VehicleHud.defaults(), setup.hud()),
                () -> assertSame(VehicleControls.NONE, setup.controls()),
                () -> assertSame(VehicleController.NONE, setup.controller())
        );
    }

    @Test
    void aNullComponentOfTheSetupIsRefusedByName() {
        assertAll(
                () -> assertEquals("hud", assertThrows(NullPointerException.class,
                        () -> new VehicleSetup(VehicleMessages.SILENT, null, VehicleControls.NONE,
                                VehicleController.NONE)).getMessage()),
                () -> assertEquals("messages", assertThrows(NullPointerException.class,
                        () -> new VehicleSetup(null, VehicleHud.SILENT, VehicleControls.NONE,
                                VehicleController.NONE)).getMessage())
        );
    }

    // ------------------------------------------------------------------ the slot namespace

    @Test
    void theSilentSlotsAnswerTheWholeNamespaceAndNothingElse() {
        // Both halves matter. Answering slot_* is what stops an operator's template printing its own tags
        // at a rider when the contributing plugin is uninstalled; answering nothing else is what makes
        // shadowing <heat_bar> unrepresentable rather than refused by a list.
        assertAll(
                () -> assertTrue(VehicleHudContext.silentSlots().has("slot_extras")),
                () -> assertTrue(VehicleHudContext.silentSlots().has("slot_")),
                () -> assertFalse(VehicleHudContext.silentSlots().has("heat_bar")),
                () -> assertFalse(VehicleHudContext.silentSlots().has("speed")),
                () -> assertFalse(VehicleHudContext.silentSlots().has("boost")),
                () -> assertFalse(VehicleHudContext.silentSlots().has("separator")),
                () -> assertSame(VehicleHudContext.silentSlots(), VehicleHudContext.silentSlots())
        );
    }

    @Test
    void anUnregisteredSlotRendersAsNothingRatherThanAsItsOwnTag() {
        final Component rendered = MiniMessage.miniMessage().deserialize(
                "a<slot_position>b", VehicleHudContext.silentSlots());

        assertEquals("ab", PLAIN.serialize(rendered));
    }

    @Test
    void theOneArgumentContextCarriesTheSilentSlots() {
        final VehicleHudContext context =
                new VehicleHudContext(VehicleFixtures.view(true, VehicleState.STOPPED, 0F));

        assertAll(
                () -> assertSame(VehicleHudContext.silentSlots(), context.slots()),
                () -> assertEquals("slot_", VehicleHudContext.SLOT_PREFIX)
        );
    }

    // ------------------------------------------------------------------ the records

    @Test
    void aRiderViewRefusesTheValuesNothingCouldHaveProduced() {
        assertAll(
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> new VehicleRiderView(VehicleFixtures.stubVehicle(),
                                VehicleFixtures.stubPlayer("P"), VehicleFixtures.driverSeat(), true,
                                VehicleState.STOPPED, VehicleSteering.NEUTRAL, -1F, 1F))
                        .getMessage().contains("groundSpeedBlocksPerTick")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> new VehicleRiderView(VehicleFixtures.stubVehicle(),
                                VehicleFixtures.stubPlayer("P"), VehicleFixtures.driverSeat(), true,
                                VehicleState.STOPPED, VehicleSteering.NEUTRAL, Float.NaN, 1F))
                        .getMessage().contains("groundSpeedBlocksPerTick")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> new VehicleRiderView(VehicleFixtures.stubVehicle(),
                                VehicleFixtures.stubPlayer("P"), VehicleFixtures.driverSeat(), true,
                                VehicleState.STOPPED, VehicleSteering.NEUTRAL, 0F, -1F))
                        .getMessage().contains("ticks")),
                () -> assertEquals("viewer", assertThrows(NullPointerException.class,
                        () -> new VehicleRiderView(VehicleFixtures.stubVehicle(), null,
                                VehicleFixtures.driverSeat(), true, VehicleState.STOPPED,
                                VehicleSteering.NEUTRAL, 0F, 1F)).getMessage())
        );
    }

    @Test
    void theGroundSpeedConvertsToBlocksPerSecondOnce() {
        // The conversion lives on the view so that the gauge, a consumer's sound curve and anything else
        // reading it cannot disagree about how many ticks there are in a second.
        final VehicleRiderView view = VehicleFixtures.view(true, VehicleState.STOPPED, 0.25F);

        assertEquals(5F, view.groundSpeedBlocksPerSecond());
    }

    @Test
    void aRegistrationNamesItselfAndItsState() {
        final VehicleHudRegistration live =
                new VehicleHudRegistration("race:position", "extras", 100, "Race", false);
        final VehicleHudRegistration dead =
                new VehicleHudRegistration("race:position", "extras", 100, "Race", true);

        assertAll(
                () -> assertFalse(live.toString().contains("disabled")),
                () -> assertTrue(dead.toString().contains("disabled")),
                () -> assertTrue(live.toString().contains("race:position")),
                () -> assertTrue(live.toString().contains("extras")),
                () -> assertEquals("id", assertThrows(NullPointerException.class,
                        () -> new VehicleHudRegistration(null, "extras", 0, "Race", false))
                        .getMessage())
        );
    }

    @Test
    void anElementIsAFunctionalInterfaceOverOneRiderAtATime() {
        // Written as a lambda, which is the shape the worked example takes and the reason the interface
        // carries the annotation.
        final VehicleHudElement element = view -> view.driver()
                ? Optional.of(Component.text("P1"))
                : Optional.empty();

        assertAll(
                () -> assertEquals("P1", PLAIN.serialize(element
                        .render(VehicleFixtures.view(true, VehicleState.STOPPED, 0F)).orElseThrow())),
                () -> assertTrue(element
                        .render(VehicleFixtures.view(false, VehicleState.STOPPED, 0F)).isEmpty()),
                () -> assertNotNull(VehicleHudElement.class.getAnnotation(FunctionalInterface.class))
        );
    }
}
