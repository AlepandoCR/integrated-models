package pandastic.studio.models.internal.vehicle;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.input.InputKey;
import pandastic.studio.models.api.input.InputSnapshot;
import pandastic.studio.models.api.input.InputState;
import pandastic.studio.models.api.vehicle.Vehicle;
import pandastic.studio.models.api.vehicle.VehicleController;
import pandastic.studio.models.api.vehicle.VehicleControls;
import pandastic.studio.models.api.vehicle.VehicleHud;
import pandastic.studio.models.api.vehicle.VehicleHudContext;
import pandastic.studio.models.api.vehicle.VehicleHudTexts;
import pandastic.studio.models.api.vehicle.VehicleMessages;
import pandastic.studio.models.api.vehicle.VehiclePilot;
import pandastic.studio.models.api.vehicle.VehicleSetup;
import pandastic.studio.models.internal.input.InputFaultSink;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The per-rider dispatch pass: who is sent a line, how often, in what order, and what a rider who is
 * halfway out of the door costs.
 *
 * <p>Nothing here fakes a server. The one platform call the HUD makes — {@code sendActionBar} — is
 * observed through a {@link Player} proxy, which is the only way to assert the thing a live server cannot
 * be made to report on: that a send aimed at a rider mid-disconnect is contained rather than taking the
 * other rider's line with it.
 */
class VehicleHudStepTest {

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    /** The operator's half, permissive enough that nothing here is dropped for cost. */
    private static final HudSettings PERMISSIVE = new HudSettings(true, 20F, 200, 16);

    private final FakeVehicleHost host = new FakeVehicleHost();

    private final FakeVehicleVisual visual = new FakeVehicleVisual(this.host.sharedJournal())
            .locators(VehicleFixtures.seatedLocators());

    private final VehicleFixtures.SteppableClock clock = new VehicleFixtures.SteppableClock();
    private final List<Throwable> logged = new ArrayList<>();
    private final Map<Player, InputSnapshot> inputs = new HashMap<>();

    private final List<Component> driverBars = new ArrayList<>();
    private final List<Component> passengerBars = new ArrayList<>();

    private final Player driver = StubPlayer.recording("driver", this.driverBars);
    private final Player passenger = StubPlayer.recording("passenger", this.passengerBars);

    private final VehicleHudRegistryImpl registry = new VehicleHudRegistryImpl(() -> 16);

    /** A template whose two lines are a single word each, so an assertion is about who got which. */
    private static final @NotNull VehicleHudTexts TWO_WORDS = new VehicleHudTexts() {

        @Override
        public String driverLine() {
            return "DRIVING<slot_extras>";
        }

        @Override
        public String passengerLine() {
            return "RIDING<slot_extras>";
        }

        @Override
        public float sendsPerSecond() {
            return 4F;
        }
    };

    private @NotNull VehicleImpl vehicle(@NotNull VehicleHud hud, @NotNull HudSettings settings) {
        return vehicle(hud, settings, VehicleController.NONE);
    }

    private @NotNull VehicleImpl vehicle(
            @NotNull VehicleHud hud,
            @NotNull HudSettings settings,
            @NotNull VehicleController controller
    ) {
        final VehicleSetup setup = new VehicleSetup(
                VehicleMessages.SILENT, hud, VehicleControls.NONE, controller);
        return new VehicleImpl(VehicleFixtures.seatedRig(), VehicleFixtures.profile(), this.host,
                this.visual, VehicleSettingsSource.fixed(VehicleFixtures.settingsWithHud(settings)),
                this.clock, this::log, SeatChartSink.NONE, setup, this::snapshotOf,
                InputFaultSink.ignoring(), VehiclePilot.NONE,
                VehicleHudDispatch.of(hud, this.registry, InputFaultSink.ignoring(), "coach"),
                stopped -> {
                });
    }

    /** A started, clock-seeded vehicle with both riders aboard and nothing sent yet. */
    private @NotNull VehicleImpl loaded(@NotNull VehicleHud hud, @NotNull HudSettings settings) {
        final VehicleImpl vehicle = vehicle(hud, settings);
        assertTrue(vehicle.start(), "the fixture host should allow a start");
        this.host.runOnce();
        assertTrue(vehicle.mount(this.driver));
        assertTrue(vehicle.mount(this.passenger));
        this.driverBars.clear();
        this.passengerBars.clear();
        return vehicle;
    }

    private void log(@NotNull String message, @NotNull Throwable thrown) {
        this.logged.add(thrown);
    }

    private @NotNull InputSnapshot snapshotOf(@NotNull Player rider) {
        return this.inputs.getOrDefault(rider, InputSnapshot.IDLE);
    }

    /** A snapshot with the throttle held and no history, which is what a steering input looks like. */
    private static @NotNull InputSnapshot forward() {
        final InputState state = InputState.of(InputKey.FORWARD);
        return InputSnapshot.ofFlags(state, state, 0L);
    }

    private void step(double ticks) {
        this.clock.advanceTicks(ticks);
        this.host.runOnce();
    }

    private static @NotNull List<String> text(@NotNull List<Component> bars) {
        final List<String> rendered = new ArrayList<>();
        for (final Component bar : bars) {
            rendered.add(PLAIN.serialize(bar));
        }
        return rendered;
    }

    // ------------------------------------------------------------------ the audience

    @Test
    void bothOccupantsAreSentTheirOwnSeatsLineAndNobodyElseIsSent() {
        // The owner's rule: the driver and every passenger, in seat index order, and nobody else. An
        // action bar is a packet to one connection, so there is nothing to scope and nothing to leak.
        final VehicleImpl vehicle = loaded(VehicleHud.of(TWO_WORDS), PERMISSIVE);

        step(5);

        assertAll(
                () -> assertEquals(List.of("DRIVING"), text(this.driverBars)),
                () -> assertEquals(List.of("RIDING"), text(this.passengerBars)),
                () -> assertTrue(vehicle.isAlive())
        );
    }

    @Test
    void aVehicleNobodyIsRidingSendsNothing() {
        final VehicleImpl vehicle = vehicle(VehicleHud.of(TWO_WORDS), PERMISSIVE);
        vehicle.start();
        this.host.runOnce();

        step(5);
        step(5);

        assertAll(
                () -> assertEquals(List.of(), this.driverBars),
                () -> assertEquals(List.of(), this.passengerBars)
        );
    }

    @Test
    void aRiderWhoIsNoLongerOnlineIsSkippedRatherThanSentTo() {
        // The cheap half of the containment: a lookup in the platform's own concurrent player map, on
        // this thread, so no ordering between a disconnect and this step can leave a packet aimed at a
        // closed connection.
        final Player departing = StubPlayer.offline("departing");
        final VehicleImpl vehicle = vehicle(VehicleHud.of(TWO_WORDS), PERMISSIVE);
        vehicle.start();
        this.host.runOnce();
        assertTrue(vehicle.mount(departing));
        assertTrue(vehicle.mount(this.passenger));
        this.passengerBars.clear();

        step(5);

        assertAll(
                () -> assertEquals(List.of("RIDING"), text(this.passengerBars),
                        "the rider who is still here keeps their line"),
                () -> assertEquals(List.of(), this.logged,
                        "and being offline is not a fault to report")
        );
    }

    // ------------------------------------------------------------------ ISOLATION, per rider

    @Test
    void aSendThatThrowsCostsThatRidersLineAndNotTheOthers() {
        // Verified rather than defensive: sendActionBar dereferences the connection with no null check,
        // so a rider mid-disconnect genuinely throws — and one pass visits both riders, so without the
        // per-rider catch the second one would silently lose their HUD.
        final Player breaking = StubPlayer.refusingActionBars("breaking");
        final VehicleImpl vehicle = vehicle(VehicleHud.of(TWO_WORDS), PERMISSIVE);
        vehicle.start();
        this.host.runOnce();
        assertTrue(vehicle.mount(breaking), "the driver's seat");
        assertTrue(vehicle.mount(this.passenger));
        this.passengerBars.clear();

        step(5);

        assertAll(
                () -> assertEquals(List.of("RIDING"), text(this.passengerBars)),
                () -> assertEquals(1, this.logged.size()),
                () -> assertTrue(vehicle.isAlive(),
                        "and the control step is untouched, which is the point")
        );
    }

    @Test
    void aThrowingSendDoesNotStopTheStepsThatFollowIt() {
        final Player breaking = StubPlayer.refusingActionBars("breaking");
        final VehicleImpl vehicle = vehicle(VehicleHud.of(TWO_WORDS), PERMISSIVE);
        vehicle.start();
        this.host.runOnce();
        assertTrue(vehicle.mount(breaking));
        assertTrue(vehicle.mount(this.passenger));
        this.passengerBars.clear();

        step(5);
        step(5);
        step(5);

        assertAll(
                () -> assertEquals(3, this.passengerBars.size()),
                () -> assertEquals(3, this.logged.size()),
                () -> assertTrue(vehicle.isAlive())
        );
    }

    @Test
    void aThrowingElementDoesNotCostEitherRiderTheirLine() {
        // The whole-pass version of the dispatch's own isolation test: an element that throws is
        // contained far enough down that the platform send still happens.
        final Plugin race = VehicleFixtures.plugin("Race");
        this.registry.register(race, "extras", "broken", 1, ignored -> {
            throw new IllegalStateException("boom");
        });
        final VehicleImpl vehicle = loaded(VehicleHud.of(TWO_WORDS), PERMISSIVE);

        step(5);

        assertAll(
                () -> assertEquals(List.of("DRIVING"), text(this.driverBars)),
                () -> assertEquals(List.of("RIDING"), text(this.passengerBars)),
                () -> assertTrue(vehicle.isAlive())
        );
    }

    @Test
    void aRegisteredElementReachesBothRidersThroughTheirOwnSlots() {
        final Plugin race = VehicleFixtures.plugin("Race");
        this.registry.register(race, "extras", "race:pos", 1,
                view -> Optional.of(Component.text(view.driver() ? "P1" : "watching")));
        loaded(VehicleHud.of(TWO_WORDS), PERMISSIVE);

        step(5);

        assertAll(
                () -> assertEquals(List.of("DRIVING · P1"), text(this.driverBars)),
                () -> assertEquals(List.of("RIDING · watching"), text(this.passengerBars))
        );
    }

    // ------------------------------------------------------------------ the cadence

    @Test
    void theFirstLineLandsOnTheStepTheRiderMounts() {
        // Primed while off. A HUD that appeared a fifth of a second after the seat would read as a
        // glitch, and the cadence being primed rather than accumulating is what prevents it.
        final VehicleImpl vehicle = vehicle(VehicleHud.of(TWO_WORDS), PERMISSIVE);
        vehicle.start();
        this.host.runOnce();
        assertTrue(vehicle.mount(this.driver));
        this.driverBars.clear();

        step(1);

        assertEquals(List.of("DRIVING"), text(this.driverBars));
    }

    @Test
    void itThenDividesTheControlStepRatherThanSendingEveryTick() {
        // Four a second against a 20 Hz step is one send in five, which is the whole reason the divider
        // exists: a styled line per rider per tick is bandwidth for a change no client can resolve.
        loaded(VehicleHud.of(TWO_WORDS), PERMISSIVE);

        for (int tick = 0; tick < 20; tick++) {
            step(1);
        }

        assertEquals(4, this.driverBars.size(),
                "twenty ticks at four sends a second is four lines, not twenty");
    }

    @Test
    void aStalledStepNeverSendsTwiceInARow() {
        loaded(VehicleHud.of(TWO_WORDS), PERMISSIVE);

        step(6);
        final int afterStall = this.driverBars.size();
        step(1);

        assertAll(
                () -> assertEquals(1, afterStall),
                () -> assertEquals(1, this.driverBars.size(),
                        "the overshoot was discarded rather than carried forward")
        );
    }

    @Test
    void theOperatorsRateCeilingClampsWhatTheConsumerAskedFor() {
        // A clamp and not a refusal: the rate is a cost the server pays rather than behaviour the
        // consumer described, which is the shape maxStepTicks has.
        final VehicleHudTexts fast = new VehicleHudTexts() {

            @Override
            public String driverLine() {
                return "D";
            }

            @Override
            public float sendsPerSecond() {
                return 20F;
            }
        };
        loaded(VehicleHud.of(fast), new HudSettings(true, 2F, 200, 16));

        for (int tick = 0; tick < 20; tick++) {
            step(1);
        }

        assertEquals(2, this.driverBars.size(),
                "clamped to two a second, not the twenty the consumer asked for");
    }

    // ------------------------------------------------------------------ the two switches

    @Test
    void theOperatorsSwitchSilencesEveryVehicleOnTheServer() {
        // The action bar is a single-slot shared client resource with no ownership in the protocol, so
        // this is the operator's only lever and it has to reach a vehicle whose consumer shipped a HUD.
        loaded(VehicleHud.of(TWO_WORDS), new HudSettings(false, 20F, 200, 16));

        step(5);
        step(5);

        assertAll(
                () -> assertEquals(List.of(), this.driverBars),
                () -> assertEquals(List.of(), this.passengerBars)
        );
    }

    @Test
    void aConsumerWhoShippedNoTemplateSendsNothingAndAsksNobody() {
        final Plugin race = VehicleFixtures.plugin("Race");
        this.registry.register(race, "extras", "never", 1, ignored -> {
            throw new AssertionError("a silent HUD must not reach an element");
        });
        loaded(VehicleHud.SILENT, PERMISSIVE);

        step(5);
        step(5);

        assertEquals(List.of(), this.driverBars);
    }

    @Test
    void aBlankLineSilencesOneSeatAndTheOtherStillReceives() {
        final VehicleHudTexts driverOnly = new VehicleHudTexts() {

            @Override
            public String driverLine() {
                return "D";
            }

            @Override
            public String passengerLine() {
                return "";
            }
        };
        loaded(VehicleHud.of(driverOnly), PERMISSIVE);

        step(5);

        assertAll(
                () -> assertEquals(List.of("D"), text(this.driverBars)),
                () -> assertEquals(List.of(), this.passengerBars)
        );
    }

    // ------------------------------------------------------------------ ordering and the vacate

    @Test
    void theHudIsSentAfterTheConsumersOwnStepHook() {
        // Last of all, so a consumer's onStep is entitled to change what a rider should be shown — a lap
        // counter, a fuel reading — and the line a rider receives reflects it on the same step rather
        // than one later.
        final List<String> order = new ArrayList<>();
        final VehicleController recording = new VehicleController() {

            @Override
            public void onStep(@NotNull Vehicle vehicle, float deltaTicks) {
                order.add("controller");
            }
        };
        final VehicleHud watching = new VehicleHud() {

            @Override
            public @NotNull Optional<Component> render(@NotNull VehicleHudContext context) {
                order.add("hud");
                return Optional.of(Component.text("x"));
            }

            @Override
            public float sendsPerSecond() {
                return 20F;
            }
        };
        final VehicleImpl vehicle = vehicle(watching, PERMISSIVE, recording);
        vehicle.start();
        this.host.runOnce();
        assertTrue(vehicle.mount(this.driver));
        order.clear();

        step(1);

        assertEquals(List.of("controller", "hud"), order);
    }

    @Test
    void aRiderWhoDismountsGetsOneBlankSendToClearTheirBar() {
        // An action bar carries no duration, so without this they keep the last line this vehicle sent
        // them until the client's own fade expires — reading, for a second or two, as though they were
        // still driving.
        final VehicleImpl vehicle = loaded(VehicleHud.of(TWO_WORDS), PERMISSIVE);
        step(5);
        this.driverBars.clear();
        this.passengerBars.clear();

        assertTrue(vehicle.dismount(this.driver));

        assertAll(
                () -> assertEquals(1, this.driverBars.size()),
                () -> assertEquals("", PLAIN.serialize(this.driverBars.get(0))),
                () -> assertEquals(List.of(), text(this.passengerBars),
                        "and nobody else is told anything")
        );
    }

    @Test
    void theClearingSendIsWithheldWhenTheOperatorHasTheHudOff() {
        // A server with vehicle HUDs off never writes an action bar at all, and never clears one it did
        // not send.
        final VehicleImpl vehicle = loaded(VehicleHud.of(TWO_WORDS),
                new HudSettings(false, 20F, 200, 16));

        assertTrue(vehicle.dismount(this.driver));

        assertEquals(List.of(), this.driverBars);
    }

    @Test
    void theClearingSendIsWithheldBeforeAnyStepHasRun() {
        // The operator's switch is read out of the step's one configuration read rather than re-read on
        // the vacate path, because the follow pass can empty a seat from the middle of a step and two
        // snapshot reads inside one step is the generation-straddling hazard this project avoids. The
        // consequence here is the right one: a rider who boards and leaves before the first step is
        // cleared of nothing, because nothing was sent.
        final VehicleImpl vehicle = vehicle(VehicleHud.of(TWO_WORDS), PERMISSIVE);
        assertTrue(vehicle.start());
        assertTrue(vehicle.mount(this.driver));
        this.driverBars.clear();

        assertTrue(vehicle.dismount(this.driver));

        assertEquals(List.of(), this.driverBars);
    }

    @Test
    void theClearingSendIsWithheldForAConsumerWithNoTemplate() {
        final VehicleImpl vehicle = loaded(VehicleHud.SILENT, PERMISSIVE);

        assertTrue(vehicle.dismount(this.driver));

        assertEquals(List.of(), this.driverBars);
    }

    @Test
    void aRiderWhoBoardsAgainStartsFromAPrimedCadence() {
        // The cadence is primed whenever nobody is aboard, so a rider who leaves and comes back gets
        // their line on the step they return rather than waiting out an interval that ran while the seat
        // was free.
        final VehicleImpl vehicle = loaded(VehicleHud.of(TWO_WORDS), PERMISSIVE);
        step(5);
        assertTrue(vehicle.dismount(this.driver));
        assertTrue(vehicle.dismount(this.passenger));
        step(1);
        this.driverBars.clear();

        assertTrue(vehicle.mount(this.driver));
        step(1);

        assertEquals(List.of("DRIVING"), text(this.driverBars));
    }

    // ------------------------------------------------------------------ the measured speed

    @Test
    void theLineCarriesTheMeasuredSpeedRatherThanTheCommandedOne() {
        // The one figure on the default line that a server cannot be made to report on. The host here
        // applies every move in full, so the two agree — and the assertion is that the figure published
        // is the one the step measured, which the next test contradicts with a wall.
        final VehicleHudTexts speedOnly = new VehicleHudTexts() {

            @Override
            public String driverLine() {
                return "<speed_gauge>";
            }

            @Override
            public String speedGauge() {
                return "<speed>";
            }

            @Override
            public float sendsPerSecond() {
                return 20F;
            }
        };
        final VehicleImpl vehicle = loaded(VehicleHud.of(speedOnly), PERMISSIVE);
        this.inputs.put(this.driver, forward());

        // Four ticks of a quarter-block-per-tick-squared acceleration reaches one block a tick, which is
        // the fixture's top speed, so the measured displacement settles at the commanded one.
        for (int tick = 0; tick < 8; tick++) {
            step(1);
        }

        assertAll(
                () -> assertEquals(1F, vehicle.getGroundSpeedBlocksPerTick(), 1.0E-4F),
                () -> assertEquals("20.0", text(this.driverBars).get(this.driverBars.size() - 1))
        );
    }

    @Test
    void aVehicleThatCannotMoveReadsZeroWhileItsStateReadsFullAhead() {
        // The case the measurement exists for, built by taking the host's in-place move away: every step
        // becomes a relocation, so nothing is ever read back and the published figure stays at zero while
        // the state climbs to the top speed the rider is asking for.
        this.host.localMove(false);
        final VehicleImpl vehicle = loaded(VehicleHud.of(TWO_WORDS), PERMISSIVE);
        this.inputs.put(this.driver, forward());

        for (int tick = 0; tick < 8; tick++) {
            step(1);
            this.host.completeTeleport(true);
        }

        assertAll(
                () -> assertTrue(vehicle.getState().forwardSpeedBlocksPerTick() > 0.5F,
                        "the commanded speed climbs"),
                () -> assertEquals(0F, vehicle.getGroundSpeedBlocksPerTick(),
                        "and the measured one is held rather than inventing the commanded figure")
        );
    }

    @Test
    void aRelocatingStepOffersARiderNothingToLookAt() {
        // Skipped exactly as the controller hooks are: a step whose root is transiently out of the world
        // has nothing true to show.
        this.host.localMove(false);
        loaded(VehicleHud.of(TWO_WORDS), PERMISSIVE);
        this.inputs.put(this.driver, forward());

        step(5);

        assertEquals(List.of(), this.driverBars,
                "the step that started the relocation returned before the HUD pass");
    }

    @Test
    void theGroundSpeedIsZeroedWhenTheVehicleIsTornDown() {
        final VehicleImpl vehicle = loaded(VehicleHud.of(TWO_WORDS), PERMISSIVE);
        this.inputs.put(this.driver, forward());
        for (int tick = 0; tick < 8; tick++) {
            step(1);
        }
        assertTrue(vehicle.getGroundSpeedBlocksPerTick() > 0F);

        vehicle.despawn();

        assertAll(
                () -> assertEquals(0F, vehicle.getGroundSpeedBlocksPerTick()),
                () -> assertFalse(vehicle.isAlive())
        );
    }
}
