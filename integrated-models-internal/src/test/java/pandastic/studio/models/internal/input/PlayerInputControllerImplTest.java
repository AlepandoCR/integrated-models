package pandastic.studio.models.internal.input;

import org.bukkit.entity.Player;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.input.InputCapability;
import pandastic.studio.models.api.input.InputCombination;
import pandastic.studio.models.api.input.InputDispatch;
import pandastic.studio.models.api.input.InputFamily;
import pandastic.studio.models.api.input.InputIssue;
import pandastic.studio.models.api.input.InputKey;
import pandastic.studio.models.api.input.InputRegistration;
import pandastic.studio.models.api.input.InputResponse;
import pandastic.studio.models.api.input.InputSnapshot;
import pandastic.studio.models.api.input.InputTuning;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The dispatcher, the conflict reporting and the two read-once disciplines.
 *
 * <h2>What is actually at risk here</h2>
 * Not whether a handler runs — that is one line and nothing doubts it. The risks are the things that
 * fail silently: a shadowing pair of bindings that nobody is told about, a suppression that a consumer
 * believes in and does not get, a step that reads its configuration twice and judges one input against
 * two generations of it, and a player who disconnects mid-key and keeps driving. Each of those has a
 * test and each is the reason the corresponding code is shaped the way it is.
 *
 * <h2>And the one that was asserted backwards</h2>
 * There used to be a test here called {@code stalenessStopsADroppedConnection}. It pressed one key,
 * advanced the clock past a configured window and asserted that the input had gone idle — which is
 * exactly the defect rather than the guarantee, because a held key publishes once and then nothing, so
 * the clock it was advancing past was the age of the last <em>change</em>. A rider holding forward and
 * left lost throttle, steering and boost a second and a half in. It is replaced by the three tests
 * under "how long a held key lasts", each of which the old code fails: the input survives twenty times
 * that window, a re-observation of the same keys publishes nothing and is still live, and a hold
 * threshold is reached by holding a key rather than by pressing a different one. The disconnect it was
 * aiming at is asserted by {@link #aDepartedPlayerIsIdle()}, from a snapshot one nanosecond old.
 */
@DisplayName("PlayerInputControllerImpl")
final class PlayerInputControllerImplTest {

    private static final long MILLISECOND = 1_000_000L;
    private static final long NOW = 1_000L * MILLISECOND;

    /** What the platform source alone offers: everything but suppressing movement and seeing it early. */
    private static final Set<InputCapability> PLATFORM_ONLY = Set.of(
            InputCapability.OBSERVE_MOVEMENT,
            InputCapability.OBSERVE_ACTIONS,
            InputCapability.SUPPRESS_ACTIONS);

    /** What a server with the packet source has. */
    private static final Set<InputCapability> EVERYTHING =
            EnumSet.allOf(InputCapability.class);

    // ----------------------------------------------------------------- dispatch

    @Test
    @DisplayName("a chord fires once when it starts matching and not again until it stops")
    void dispatchesOnTheEdge() {
        final InputFixtures.CountingSettingsSource settings =
                new InputFixtures.CountingSettingsSource(InputFixtures.defaults());
        final PlayerInputControllerImpl controller = controller(settings, EVERYTHING, null);
        final Player player = InputFixtures.player("rider");
        final List<String> fired = new ArrayList<>();

        controller.bind(InputCombination.chord(InputKey.SPRINT, InputKey.JUMP),
                event -> fired.add(event.combination().describe()));

        // Not matching yet.
        controller.movement(delivery(player, NOW), InputKey.SPRINT.mask());
        assertEquals(List.of(), fired);

        // Matching: one dispatch.
        controller.movement(delivery(player, NOW + MILLISECOND),
                InputKey.SPRINT.mask() | InputKey.JUMP.mask());
        assertEquals(List.of("sprint+jump"), fired);

        // Still matching — a third key arrived, which is a new publication the chord is indifferent to
        // — and inside the repeat interval, so no second dispatch. Note what makes this test possible:
        // a *change*. A player holding sprint and jump perfectly still produces no publication at all,
        // which is why the repeat interval is a bound on a run of changes and not a timer.
        controller.movement(delivery(player, NOW + 2L * MILLISECOND),
                InputKey.SPRINT.mask() | InputKey.JUMP.mask() | InputKey.SNEAK.mask());
        assertEquals(1, fired.size());

        // Past the repeat interval: it fires again.
        final long repeat = InputFixtures.defaults().tuning().repeatIntervalNanos();
        controller.movement(delivery(player, NOW + 2L * MILLISECOND + repeat),
                InputKey.SPRINT.mask() | InputKey.JUMP.mask());
        assertEquals(2, fired.size());
    }

    @Test
    @DisplayName("every matching handler runs, in registration order, with no winner picked")
    void dispatchIsMulticast() {
        final PlayerInputControllerImpl controller = controller(EVERYTHING, null);
        final Player player = InputFixtures.player("rider");
        final List<String> fired = new ArrayList<>();

        controller.bind(InputCombination.held(InputKey.SNEAK), event -> fired.add("general"));
        controller.bind(InputCombination.chord(InputKey.SNEAK, InputKey.USE),
                event -> fired.add("specific"));

        controller.movement(delivery(player, NOW), InputKey.SNEAK.mask());
        assertEquals(List.of("general"), fired);

        controller.pulse(delivery(player, NOW + MILLISECOND), InputKey.USE);
        // The general binding is still inside its repeat interval, so only the specific one is new.
        assertEquals(List.of("general", "specific"), fired);
    }

    @Test
    @DisplayName("a player-scoped binding only fires for that player")
    void scoping() {
        final PlayerInputControllerImpl controller = controller(EVERYTHING, null);
        final UUID riderId = UUID.randomUUID();
        final Player rider = InputFixtures.player("rider", riderId);
        final Player other = InputFixtures.player("other");
        final List<String> fired = new ArrayList<>();

        controller.bind(riderId, InputCombination.held(InputKey.FORWARD), InputResponse.OBSERVE,
                event -> fired.add(event.player().getName()));

        controller.movement(delivery(other, NOW), InputKey.FORWARD.mask());
        assertEquals(List.of(), fired);

        controller.movement(delivery(rider, NOW), InputKey.FORWARD.mask());
        assertEquals(List.of("rider"), fired);
    }

    @Test
    @DisplayName("a closed registration stops matching")
    void closing() {
        final PlayerInputControllerImpl controller = controller(EVERYTHING, null);
        final Player player = InputFixtures.player("rider");
        final List<String> fired = new ArrayList<>();

        final InputRegistration registration = controller.bind(
                InputCombination.held(InputKey.FORWARD), event -> fired.add("x"));
        assertTrue(registration.isActive());
        assertEquals(1, controller.bindingCount());

        registration.close();

        assertFalse(registration.isActive());
        assertEquals(0, controller.bindingCount());
        controller.movement(delivery(player, NOW), InputKey.FORWARD.mask());
        assertEquals(List.of(), fired);
    }

    // -------------------------------------------------------------- suppression

    @Test
    @DisplayName("a suppressing handler on a capable source stops the input and says so")
    void suppressionHonoured() {
        final PlayerInputControllerImpl controller = controller(EVERYTHING, null);
        final Player player = InputFixtures.player("rider");

        controller.bind(InputCombination.held(InputKey.FORWARD), InputResponse.SUPPRESS,
                event -> assertTrue(event.suppress(), "a capable source must honour it"));

        // The sink's answer is what the packet source uses to decide whether to drop the packet, so
        // it has to come back true from the same call that dispatched.
        assertTrue(controller.movement(suppressible(player, NOW), InputKey.FORWARD.mask()));
    }

    @Test
    @DisplayName("a suppressing handler on an incapable source is told at registration and at delivery")
    void suppressionRefusedWhenUnavailable() {
        // The degraded shape: no NMS adapter, so movement cannot be suppressed. The point is that the
        // consumer is told twice — once while it is still in its own enable method, and again on the
        // delivery — rather than silently having no effect.
        final PlayerInputControllerImpl controller = controller(PLATFORM_ONLY, "no adapter");
        final Player player = InputFixtures.player("rider");

        assertFalse(controller.canSuppress(InputFamily.MOVEMENT));
        assertTrue(controller.canSuppress(InputFamily.ACTION));

        final InputRegistration registration = controller.bind(
                InputCombination.held(InputKey.FORWARD), InputResponse.SUPPRESS,
                event -> {
                    assertFalse(event.canSuppress());
                    assertFalse(event.suppress());
                });

        assertTrue(registration.isActive(), "losing suppression must not cost the observation");
        assertEquals(List.of(InputIssue.Kind.SUPPRESSION_UNSUPPORTED), kinds(registration));
        assertFalse(controller.movement(delivery(player, NOW), InputKey.FORWARD.mask()));
    }

    @Test
    @DisplayName("an observing binding cannot suppress even on a capable source")
    void observingCannotSuppress() {
        // Otherwise a binding would acquire by accident an effect it never declared, and the
        // registration-time check that is the whole point of declaring it would mean nothing.
        final PlayerInputControllerImpl controller = controller(EVERYTHING, null);
        final Player player = InputFixtures.player("rider");

        controller.bind(InputCombination.held(InputKey.FORWARD), event -> {
            assertFalse(event.canSuppress());
            assertFalse(event.suppress());
        });

        assertFalse(controller.movement(suppressible(player, NOW), InputKey.FORWARD.mask()));
    }

    // ------------------------------------------------------------------- issues

    @Test
    @DisplayName("a weaker binding is reported as shadowing the one already there")
    void shadowingIsReported() {
        final PlayerInputControllerImpl controller = controller(EVERYTHING, null);

        controller.bind(InputCombination.chord(InputKey.SNEAK, InputKey.USE), event -> { });
        final InputRegistration general =
                controller.bind(InputCombination.held(InputKey.SNEAK), event -> { });

        assertEquals(List.of(InputIssue.Kind.SHADOWS), kinds(general));
        assertTrue(general.isActive(), "an overlap is a legitimate design, so it is reported not refused");
        assertTrue(general.issues().getFirst().message().contains("sneak+use"),
                "the report has to name the other binding, or it is unactionable");
    }

    @Test
    @DisplayName("the same combination twice is reported as equivalent")
    void equivalenceIsReported() {
        final PlayerInputControllerImpl controller = controller(EVERYTHING, null);

        controller.bind(InputCombination.held(InputKey.JUMP), event -> { });
        final InputRegistration second =
                controller.bind(InputCombination.held(InputKey.JUMP), event -> { });

        assertEquals(List.of(InputIssue.Kind.EQUIVALENT), kinds(second));
    }

    @Test
    @DisplayName("mutually exclusive bindings are reported as nothing at all")
    void independenceIsSilent() {
        final PlayerInputControllerImpl controller = controller(EVERYTHING, null);

        controller.bind(InputCombination.chord(InputKey.USE, InputKey.SNEAK), event -> { });
        final InputRegistration modifierless = controller.bind(
                InputCombination.held(InputKey.USE).without(InputKey.SNEAK), event -> { });

        assertEquals(List.of(), modifierless.issues(),
                "reporting the normal case would bury the two findings that are not normal");
    }

    @Test
    @DisplayName("two bindings scoped to different players never shadow each other")
    void scopesDoNotCollide() {
        final PlayerInputControllerImpl controller = controller(EVERYTHING, null);

        controller.bind(UUID.randomUUID(), InputCombination.chord(InputKey.SNEAK, InputKey.USE),
                InputResponse.OBSERVE, event -> { });
        final InputRegistration other = controller.bind(UUID.randomUUID(),
                InputCombination.held(InputKey.SNEAK), InputResponse.OBSERVE, event -> { });

        assertEquals(List.of(), other.issues());
    }

    @Test
    @DisplayName("an audit finds a shadow that only exists because of registration order")
    void auditSeesBothDirections() {
        // bind() compares a new binding against the ones that were there. An audit compares the whole
        // set, which is the only way to see the pair a reader would have ordered the other way.
        final PlayerInputControllerImpl controller = controller(EVERYTHING, null);

        controller.bind(InputCombination.held(InputKey.SNEAK), event -> { });
        controller.bind(InputCombination.chord(InputKey.SNEAK, InputKey.USE), event -> { });

        final List<InputIssue.Kind> kinds = controller.audit().stream().map(InputIssue::kind).toList();
        assertEquals(List.of(InputIssue.Kind.SHADOWS), kinds);
    }

    @Test
    @DisplayName("an unsatisfiable combination is refused rather than silently never firing")
    void unsatisfiableIsRefused() {
        final PlayerInputControllerImpl controller = controller(EVERYTHING, null);

        final InputRegistration registration = controller.bind(
                InputCombination.hold(InputKey.ATTACK), event -> { });

        assertFalse(registration.isActive());
        assertEquals(List.of(InputIssue.Kind.UNSATISFIABLE), kinds(registration));
        assertTrue(registration.issues().getFirst().isRefusal());
        assertEquals(0, controller.bindingCount());
    }

    @Test
    @DisplayName("a binding past the configured ceiling is refused")
    void limitIsEnforced() {
        final PlayerInputControllerImpl controller = controller(
                InputSettingsSource.fixed(InputFixtures.withMaxBindings(1)), EVERYTHING, null);

        assertTrue(controller.bind(InputCombination.held(InputKey.FORWARD), event -> { }).isActive());
        final InputRegistration refused =
                controller.bind(InputCombination.held(InputKey.BACKWARD), event -> { });

        assertFalse(refused.isActive());
        assertEquals(List.of(InputIssue.Kind.LIMIT_REACHED), kinds(refused));
        assertEquals(1, controller.bindingCount());
    }

    @Test
    @DisplayName("a combination naming an unobservable family is registered and reported")
    void unobservableFamilyIsReported() {
        // Registered rather than refused, because a server that gains the missing source should find
        // the binding already there rather than need the consumer to re-register.
        final PlayerInputControllerImpl controller = controller(
                Set.of(InputCapability.OBSERVE_MOVEMENT), "actions are off");

        final InputRegistration registration =
                controller.bind(InputCombination.held(InputKey.USE), event -> { });

        assertTrue(registration.isActive());
        assertEquals(List.of(InputIssue.Kind.FAMILY_UNOBSERVABLE), kinds(registration));
        assertFalse(controller.canObserve(InputFamily.ACTION));
    }

    // ------------------------------------------------------------ the read-once disciplines

    @Test
    @DisplayName("one observation reads the settings exactly once")
    void settingsAreReadOncePerObservation() {
        // A dispatcher that read per value would pass every behavioural test here and still be able to
        // judge one input against two generations of configuration — which is the hazard the settings
        // source's contract names, and this count is the only thing that can detect it.
        final InputFixtures.CountingSettingsSource settings =
                new InputFixtures.CountingSettingsSource(InputFixtures.defaults());
        final PlayerInputControllerImpl controller = controller(settings, EVERYTHING, null);
        final Player player = InputFixtures.player("rider");

        controller.bind(InputCombination.held(InputKey.FORWARD), event -> { });
        controller.bind(InputCombination.hold(InputKey.SNEAK), event -> { });
        controller.bind(InputCombination.doubleTap(InputKey.FORWARD), event -> { });
        settings.resetCount();

        controller.movement(delivery(player, NOW), InputKey.FORWARD.mask());

        assertEquals(1L, settings.reads(),
                "three bindings and one observation still has to be one read");
    }

    @Test
    @DisplayName("a reload between two observations is seen by the second and not the first")
    void aReloadLandsBetweenObservations() {
        final InputSettings first = InputFixtures.defaults();
        final InputFixtures.CountingSettingsSource settings =
                new InputFixtures.CountingSettingsSource(first);
        final PlayerInputControllerImpl controller = controller(settings, EVERYTHING, null);

        // Identity, not equality: a source whose value is identity-stable while the configuration is
        // unchanged is a contract this project has broken once, elsewhere, with no test noticing.
        assertSame(first.tuning(), controller.tuning());
        assertSame(first.tuning(), controller.tuning());

        final InputTuning replacement = InputTuning.ofMillis(10L, 20L, 30L);
        settings.publish(InputFixtures.withTuning(replacement));

        assertSame(replacement, controller.tuning());
    }

    // ----------------------------------------------------------- how long a held key lasts

    /** Twenty times the staleness window that used to be here, which is the figure that matters. */
    private static final long LONGER_THAN_THE_OLD_WINDOW = 30_000L * MILLISECOND;

    @Test
    @DisplayName("a chord held with nothing else happening stays held, with no time limit")
    void aHeldChordNeverExpires() {
        // The owner's bug, verbatim: "presiono w y a, luego de ese tiempo, el input deja de leerse".
        // There used to be a 1.5-second staleness window here and this is what it did — a rider holding
        // two keys perfectly still lost both, because the age it measured was the age of the last
        // *change* and holding a key changes nothing. Half a minute is twenty times that window and is
        // an ordinary straight on a race track.
        final InputFixtures.ManualClock clock = new InputFixtures.ManualClock();
        final PlayerInputControllerImpl controller = new PlayerInputControllerImpl(
                InputSettingsSource.fixed(InputFixtures.defaults()), clock,
                RegionDispatcher.inline(), InputFaultSink.ignoring(), EVERYTHING, null);
        final Player player = InputFixtures.player("rider");
        final int forwardAndLeft = InputKey.FORWARD.mask() | InputKey.LEFT.mask();

        clock.set(NOW);
        controller.movement(delivery(player, NOW), forwardAndLeft);

        clock.advance(LONGER_THAN_THE_OLD_WINDOW);

        final InputSnapshot held = controller.snapshot(player);
        assertAll(
                () -> assertTrue(held.isDown(InputKey.FORWARD), "forward is still down; nobody let go"),
                () -> assertTrue(held.isDown(InputKey.LEFT), "and so is left"),
                () -> assertEquals(LONGER_THAN_THE_OLD_WINDOW, held.heldNanos(InputKey.FORWARD),
                        "a poll is stamped at the read, so the hold duration grows while nothing"
                                + " arrives — measured against the publication it would read zero")
        );
    }

    @Test
    @DisplayName("repeating the identical observation keeps the input live without publishing")
    void aRedundantObservationIsStillLive() {
        // The mechanism underneath the bug, and the reason no value of the old window could have fixed
        // it: an observation whose state equals the published one is dropped before it reaches a
        // timestamp, so even a client that resent its input every tick could not have refreshed the
        // clock. Both capture sources do exactly this on every movement change.
        final InputFixtures.ManualClock clock = new InputFixtures.ManualClock();
        final PlayerInputControllerImpl controller = new PlayerInputControllerImpl(
                InputSettingsSource.fixed(InputFixtures.defaults()), clock,
                RegionDispatcher.inline(), InputFaultSink.ignoring(), EVERYTHING, null);
        final Player player = InputFixtures.player("rider");

        clock.set(NOW);
        controller.movement(delivery(player, NOW), InputKey.FORWARD.mask());
        for (long elapsed = MILLISECOND; elapsed <= LONGER_THAN_THE_OLD_WINDOW;
                elapsed += 50L * MILLISECOND) {
            clock.set(NOW + elapsed);
            assertFalse(controller.movement(delivery(player, NOW + elapsed), InputKey.FORWARD.mask()),
                    "an unchanged observation publishes nothing, which is what makes the publication"
                            + " time useless as evidence that the player is still there");
        }

        final InputSnapshot held = controller.snapshot(player);
        assertAll(
                () -> assertTrue(held.isDown(InputKey.FORWARD)),
                () -> assertEquals(1L, held.sequence(),
                        "one publication for one press, however many times it was re-observed")
        );
    }

    @Test
    @DisplayName("a hold threshold is reached by holding the key, not by pressing something else")
    void aHoldIsReachedByWaiting() {
        // The same frozen clock seen from the combination side. Evaluated against the publication a
        // hold(FORWARD) could only ever match if some *other* input changed late enough, so a player
        // who simply held forward never reached the threshold at all.
        final InputFixtures.ManualClock clock = new InputFixtures.ManualClock();
        final PlayerInputControllerImpl controller = new PlayerInputControllerImpl(
                InputSettingsSource.fixed(InputFixtures.defaults()), clock,
                RegionDispatcher.inline(), InputFaultSink.ignoring(), EVERYTHING, null);
        final Player player = InputFixtures.player("rider");
        final InputCombination hold = InputCombination.hold(InputKey.FORWARD);

        clock.set(NOW);
        controller.movement(delivery(player, NOW), InputKey.FORWARD.mask());
        assertFalse(hold.matches(controller.snapshot(player), controller.tuning()),
                "it has just gone down");

        clock.advance(InputFixtures.defaults().tuning().holdThresholdNanos() + 1L);

        assertTrue(hold.matches(controller.snapshot(player), controller.tuning()),
                "the key has now been down for longer than the configured threshold");
    }

    @Test
    @DisplayName("an unseen player reads as idle rather than as null")
    void unseenPlayerIsIdle() {
        final PlayerInputControllerImpl controller = controller(EVERYTHING, null);

        assertSame(InputSnapshot.IDLE, controller.snapshot(UUID.randomUUID()));
        assertSame(InputSnapshot.IDLE, controller.snapshot(InputFixtures.player("stranger")));
    }

    @Test
    @DisplayName("a player who left reads as idle however recent their input was")
    void aDepartedPlayerIsIdle() {
        // The other half of what replaced the staleness window, and the half that makes it sound: the
        // discriminator is whether the player is still here, not how old their last packet is. Here the
        // input is one nanosecond old — fresher than any window would have required — and it still goes
        // away, because the player did. InputRuntime calls this from the quit handler, which the
        // platform fires for a clean quit, a kick and a keep-alive timeout alike.
        final InputFixtures.ManualClock clock = new InputFixtures.ManualClock();
        final PlayerInputControllerImpl controller = new PlayerInputControllerImpl(
                InputSettingsSource.fixed(InputFixtures.defaults()), clock,
                RegionDispatcher.inline(), InputFaultSink.ignoring(), EVERYTHING, null);
        final Player player = InputFixtures.player("rider");

        clock.set(NOW);
        controller.movement(delivery(player, NOW), InputKey.FORWARD.mask());
        assertTrue(controller.snapshot(player).isDown(InputKey.FORWARD));

        clock.set(NOW + 1L);
        controller.forget(player.getUniqueId());

        assertSame(InputSnapshot.IDLE, controller.snapshot(player));
    }

    // -------------------------------------------------------------------- faults

    @Test
    @DisplayName("a handler that keeps throwing has its binding closed")
    void faultsCloseABinding() {
        final List<String> reports = new ArrayList<>();
        final InputSettingsSource settings =
                InputSettingsSource.fixed(InputFixtures.withFaultLimit(2));
        final PlayerInputControllerImpl controller = new PlayerInputControllerImpl(
                settings, new InputFixtures.ManualClock(), RegionDispatcher.inline(),
                (binding, failure) -> {
                    reports.add(binding);
                    return reports.size() < 2;
                },
                EVERYTHING, null);
        final Player player = InputFixtures.player("rider");

        final InputRegistration registration = controller.bind(
                InputCombination.pressed(InputKey.JUMP),
                event -> {
                    throw new IllegalStateException("a consumer's bug");
                });

        controller.movement(delivery(player, NOW), InputKey.JUMP.mask());
        assertTrue(registration.isActive());

        controller.movement(delivery(player, NOW + MILLISECOND), 0);
        controller.movement(delivery(player, NOW + 2L * MILLISECOND), InputKey.JUMP.mask());

        assertFalse(registration.isActive(), "a handler that always throws must stop being called");
        assertEquals(2, reports.size());
    }

    @Test
    @DisplayName("a handler that throws does not stop the others")
    void faultsAreIsolated() {
        final PlayerInputControllerImpl controller = controller(EVERYTHING, null);
        final Player player = InputFixtures.player("rider");
        final List<String> fired = new ArrayList<>();

        controller.bind(InputCombination.held(InputKey.FORWARD), event -> {
            throw new IllegalStateException("a consumer's bug");
        });
        controller.bind(InputCombination.held(InputKey.FORWARD), event -> fired.add("second"));

        controller.movement(delivery(player, NOW), InputKey.FORWARD.mask());

        assertEquals(List.of("second"), fired);
    }

    @Test
    @DisplayName("shutdown closes every binding and forgets every player")
    void shutdown() {
        final PlayerInputControllerImpl controller = controller(EVERYTHING, null);
        final Player player = InputFixtures.player("rider");
        final InputRegistration registration =
                controller.bind(InputCombination.held(InputKey.FORWARD), event -> { });
        controller.movement(delivery(player, NOW), InputKey.FORWARD.mask());

        assertEquals(1, controller.shutdown());

        assertFalse(registration.isActive());
        assertEquals(0, controller.bindingCount());
        assertSame(InputSnapshot.IDLE, controller.snapshot(player));
    }

    @Test
    @DisplayName("the reason for a reduced capability set is carried, not inferred")
    void unavailableReason() {
        assertEquals("no adapter",
                controller(PLATFORM_ONLY, "no adapter").unavailableReason().orElseThrow());
        assertTrue(controller(EVERYTHING, null).unavailableReason().isEmpty());
    }

    // ----------------------------------------------------------------- fixtures

    private static PlayerInputControllerImpl controller(
            Set<InputCapability> capabilities,
            String unavailableReason
    ) {
        return controller(
                InputSettingsSource.fixed(InputFixtures.defaults()), capabilities, unavailableReason);
    }

    private static PlayerInputControllerImpl controller(
            InputSettingsSource settings,
            Set<InputCapability> capabilities,
            String unavailableReason
    ) {
        return new PlayerInputControllerImpl(
                settings,
                new InputFixtures.ManualClock(),
                RegionDispatcher.inline(),
                InputFaultSink.ignoring(),
                capabilities,
                unavailableReason);
    }

    /** An observation that cannot be suppressed, which is what the platform source makes for movement. */
    private static InputDelivery delivery(Player player, long nowNanos) {
        return InputDelivery.observing(player, nowNanos, InputDispatch.PLAYER_REGION);
    }

    /** An observation that can be suppressed, which is what the packet source makes. */
    private static InputDelivery suppressible(Player player, long nowNanos) {
        return new InputDelivery(player, nowNanos, InputDispatch.NETWORK, () -> true);
    }

    private static List<InputIssue.Kind> kinds(InputRegistration registration) {
        return registration.issues().stream().map(InputIssue::kind).toList();
    }
}
