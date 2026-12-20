package pandastic.studio.models.internal.vehicle;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.VehicleHud;
import pandastic.studio.models.api.vehicle.VehicleHudContext;
import pandastic.studio.models.api.vehicle.VehicleHudElement;
import pandastic.studio.models.api.vehicle.VehicleHudRegistration;
import pandastic.studio.models.api.vehicle.VehicleRiderView;
import pandastic.studio.models.api.vehicle.VehicleState;
import pandastic.studio.models.internal.input.InputFaultSink;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The isolation contract, which is the deliverable rather than an implementation detail: a third-party
 * element that throws must not take the HUD down, must not take the control step down, and must not
 * detach anything but itself.
 *
 * <p>Driven with deliberately broken elements, a counting {@link InputFaultSink} and the registry
 * directly, as {@code VehicleControllerDispatch}'s own tests are. The one thing not covered here is the
 * platform send, which is {@code VehicleHudStepTest}'s.
 */
class VehicleHudDispatchTest {

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    /** Wide enough that nothing here is dropped for width unless the test is about width. */
    private static final int WIDE = 1000;

    private final VehicleHudRegistryImpl registry = new VehicleHudRegistryImpl(() -> 16);
    private final Plugin race = VehicleFixtures.plugin("Race");
    private final Plugin horns = VehicleFixtures.plugin("Horns");
    private final CountingFaults faults = new CountingFaults(3);

    private @NotNull VehicleHudDispatch dispatch(@NotNull VehicleHud hud) {
        return VehicleHudDispatch.of(hud, this.registry, this.faults, "sled");
    }

    private static @NotNull VehicleRiderView view() {
        return VehicleFixtures.view(true, VehicleState.STOPPED);
    }

    private static @NotNull VehicleHudElement saying(@NotNull String text) {
        return ignored -> Optional.of(Component.text(text));
    }

    private static @NotNull VehicleHudElement throwing(@NotNull RuntimeException failure) {
        return ignored -> {
            throw failure;
        };
    }

    // ------------------------------------------------------------------ the fast path

    @Test
    void aSilentHudIsTheSharedInertDispatchAndAsksNobodyAnything() {
        this.registry.register(this.race, "extras", "pos", 1, ignored -> {
            throw new AssertionError("an inert dispatch must not reach an element");
        });

        final VehicleHudDispatch inert = dispatch(VehicleHud.SILENT);

        assertAll(
                () -> assertSame(VehicleHudDispatch.INERT, inert),
                () -> assertFalse(inert.isActive()),
                () -> assertTrue(inert.line(view(), WIDE).isEmpty())
        );
    }

    // ------------------------------------------------------------------ ISOLATION

    @Test
    void aThrowingElementCostsItsOwnContributionAndNothingElse() {
        // The first of the three isolation properties. The line still renders, the other element still
        // runs, and nothing propagates out of the dispatch.
        this.registry.register(this.race, "extras", "broken", 1,
                throwing(new IllegalStateException("boom")));
        this.registry.register(this.horns, "extras", "horn", 2, saying("HORN"));

        final VehicleHudSlots slots = dispatch(VehicleHud.defaults()).slotsFor(view(), WIDE);

        assertAll(
                () -> assertEquals(" · HORN", PLAIN.serialize(slots.assemble("extras"))),
                () -> assertEquals(1, this.faults.count())
        );
    }

    @Test
    void aThrowingElementsSlotResolvesToEmptyRatherThanToALiteralTag() {
        this.registry.register(this.race, "extras", "broken", 1,
                throwing(new IllegalStateException("boom")));

        final VehicleHudSlots slots = dispatch(VehicleHud.defaults()).slotsFor(view(), WIDE);

        assertAll(
                () -> assertEquals(Component.empty(), slots.assemble("extras")),
                () -> assertTrue(slots.has("slot_extras"),
                        "the namespace is still owned, so the tag never prints itself")
        );
    }

    @Test
    void bothARuntimeExceptionAndALinkageErrorAreCaught() {
        // Matching the input layer exactly: a consumer's element can reference a class its own plugin has
        // since unloaded, which is survivable, while an Error the JVM raised about itself is not.
        this.registry.register(this.race, "extras", "runtime", 1,
                throwing(new IllegalArgumentException("runtime")));
        this.registry.register(this.race, "extras", "linkage", 2, ignored -> {
            throw new NoClassDefFoundError("tcc/gamers/race/RaceEntry");
        });

        final VehicleHudSlots slots = dispatch(VehicleHud.defaults()).slotsFor(view(), WIDE);

        assertAll(
                () -> assertTrue(slots.isEmpty()),
                () -> assertEquals(2, this.faults.count())
        );
    }

    @Test
    void anElementAnsweringNullIsContainedRatherThanDereferenced() {
        // A consumer returning null from a method declared to return an Optional. Counted as a failure,
        // because the alternative is an NPE reported against a frame of ours.
        this.registry.register(this.race, "extras", "null", 1, ignored -> null);
        this.registry.register(this.horns, "extras", "horn", 2, saying("HORN"));

        final VehicleHudSlots slots = dispatch(VehicleHud.defaults()).slotsFor(view(), WIDE);

        assertAll(
                () -> assertEquals(" · HORN", PLAIN.serialize(slots.assemble("extras"))),
                () -> assertEquals(1, this.faults.count()),
                () -> assertTrue(this.faults.lastFailure().getMessage().contains("null"),
                        this.faults.lastFailure().getMessage())
        );
    }

    @Test
    void aThrowingTemplateCostsThisVehiclesHudAndNotTheControlStep() {
        // The consumer's own template is the other way round from an element: it is this vehicle's kind's,
        // so it detaches the HUD of this vehicle exactly as a controller would. Nothing propagates.
        final VehicleHud broken = new VehicleHud() {

            @Override
            public @NotNull Optional<Component> render(@NotNull VehicleHudContext context) {
                throw new IllegalStateException("bad template");
            }

            @Override
            public float sendsPerSecond() {
                return 4F;
            }
        };
        final VehicleHudDispatch dispatch = dispatch(broken);

        assertAll(
                () -> assertTrue(dispatch.line(view(), WIDE).isEmpty()),
                () -> assertTrue(dispatch.line(view(), WIDE).isEmpty()),
                () -> assertTrue(dispatch.line(view(), WIDE).isEmpty()),
                () -> assertTrue(dispatch.isDetached(),
                        "three consecutive failures is the operator's configured limit"),
                () -> assertFalse(dispatch.isActive()),
                () -> assertEquals(3, this.faults.count())
        );
    }

    @Test
    void aThrowingElementSeparatorCostsTheSeparatorAndNotTheLine() {
        // The separator is the consumer's template too, read on the same hot path. A vehicle whose gauges
        // render perfectly should not lose its HUD because the fragment joining other plugins'
        // contributions is malformed.
        final VehicleHud brokenSeparator = new VehicleHud() {

            @Override
            public @NotNull Optional<Component> render(@NotNull VehicleHudContext context) {
                return Optional.of(Component.text("line"));
            }

            @Override
            public float sendsPerSecond() {
                return 4F;
            }

            @Override
            public @NotNull Component elementSeparator() {
                throw new IllegalStateException("bad separator");
            }
        };
        this.registry.register(this.race, "extras", "pos", 1, saying("P2"));
        final VehicleHudDispatch dispatch = dispatch(brokenSeparator);
        final VehicleHudSlots slots = dispatch.slotsFor(view(), WIDE);

        assertAll(
                () -> assertEquals("P2", PLAIN.serialize(slots.assemble("extras")),
                        "the contribution survives with no separator"),
                () -> assertFalse(dispatch.isDetached()),
                () -> assertEquals(1, this.faults.count())
        );
    }

    @Test
    void aPersistentlyBrokenSeparatorStopsBeingAskedForWithoutCostingTheLine() {
        // The sink's answer may not be discarded: it appends "the binding has been closed" to its own
        // report once the count runs out, so a caller that ignored it would be logging that about a
        // fragment it went on asking for. Honoured here by giving up on the SEPARATOR, which is the thing
        // that failed, rather than on the HUD — so the gauges survive and the log is true.
        final AtomicInteger asked = new AtomicInteger();
        final VehicleHud brokenSeparator = separatorThrowing(asked);
        this.registry.register(this.race, "extras", "pos", 1, saying("P2"));
        final VehicleHudDispatch dispatch = dispatch(brokenSeparator);

        for (int send = 0; send < 6; send++) {
            dispatch.slotsFor(view(), WIDE);
        }

        assertAll(
                () -> assertEquals(3, asked.get(),
                        "asked until the operator's limit of three ran out, then never again"),
                () -> assertEquals(3, this.faults.count(),
                        "and reported exactly as often as it was asked"),
                () -> assertFalse(dispatch.isDetached(), "the HUD is not the thing that failed"),
                () -> assertTrue(dispatch.isActive()),
                () -> assertEquals("P2",
                        PLAIN.serialize(dispatch.slotsFor(view(), WIDE).assemble("extras")),
                        "and the contributions still compose, now permanently unseparated")
        );
    }

    @Test
    void theSeparatorsCountAndTheRendersCountAreKeptApart() {
        // Two questions about one template, so two keys. Sharing one would let the render that follows a
        // broken separator wipe its count clean on every send — the count could then never run out, which
        // is the same defect in the other direction: a latch that can never latch.
        final AtomicInteger asked = new AtomicInteger();
        final VehicleHudDispatch dispatch = dispatch(separatorThrowing(asked));
        this.registry.register(this.race, "extras", "pos", 1, saying("P2"));

        for (int send = 0; send < 4; send++) {
            // The whole line, so the render succeeds on every pass and clears its own count.
            assertFalse(dispatch.line(view(), WIDE).isEmpty(), "the gauges render on every send");
        }

        assertAll(
                () -> assertEquals(3, asked.get(), "the separator's count ran out despite every render"
                        + " succeeding, which it could not do on a shared key"),
                () -> assertFalse(dispatch.isDetached(),
                        "and the render's own detach threshold was never touched")
        );
    }

    /** A template whose gauges are fine and whose element separator always throws. */
    private static @NotNull VehicleHud separatorThrowing(@NotNull AtomicInteger asked) {
        return new VehicleHud() {

            @Override
            public @NotNull Optional<Component> render(@NotNull VehicleHudContext context) {
                return Optional.of(Component.text("line"));
            }

            @Override
            public float sendsPerSecond() {
                return 4F;
            }

            @Override
            public @NotNull Component elementSeparator() {
                asked.incrementAndGet();
                throw new IllegalStateException("bad separator");
            }
        };
    }

    // ------------------------------------------------------------------ the disable, and its scope

    @Test
    void consecutiveFailuresDisableTheElementServerWideAndKeepItListed() {
        // Server-wide, because one element is registered once and asked about every vehicle on the
        // server. Kept rather than removed, so registrations() can report it: a live element and a dead
        // one must not be indistinguishable.
        this.registry.register(this.race, "extras", "broken", 1,
                throwing(new IllegalStateException("boom")));
        final VehicleHudDispatch dispatch = dispatch(VehicleHud.defaults());

        dispatch.slotsFor(view(), WIDE);
        dispatch.slotsFor(view(), WIDE);
        assertFalse(this.registry.registrations().get(0).disabled(), "two is not three");
        dispatch.slotsFor(view(), WIDE);

        final VehicleHudRegistration entry = this.registry.registrations().get(0);
        assertAll(
                () -> assertTrue(entry.disabled()),
                () -> assertEquals(1, this.registry.registrations().size()),
                () -> assertEquals("broken", entry.id()),
                // And it stops being called, which is what makes the disable free rather than a wrapped
                // no-op per rider per send.
                () -> assertEquals(3, this.faults.count()),
                () -> assertDoesNotRun(dispatch)
        );
    }

    private void assertDoesNotRun(@NotNull VehicleHudDispatch dispatch) {
        final int before = this.faults.count();
        dispatch.slotsFor(view(), WIDE);
        assertEquals(before, this.faults.count(), "a disabled element must not be asked again");
    }

    @Test
    void aSuccessBetweenFailuresResetsTheCount() {
        // Consecutive, not total: an element that threw once an hour ago and has worked since is not
        // broken, and a counter that never reset would eventually disable every element on the server.
        final AtomicInteger calls = new AtomicInteger();
        this.registry.register(this.race, "extras", "flaky", 1, ignored -> {
            if (calls.getAndIncrement() % 2 == 0) {
                throw new IllegalStateException("odd one out");
            }
            return Optional.of(Component.text("ok"));
        });
        final VehicleHudDispatch dispatch = dispatch(VehicleHud.defaults());

        for (int send = 0; send < 10; send++) {
            dispatch.slotsFor(view(), WIDE);
        }

        assertAll(
                () -> assertFalse(this.registry.registrations().get(0).disabled()),
                () -> assertEquals(5, this.faults.count())
        );
    }

    @Test
    void oneBrokenElementDoesNotDisableAnother() {
        // The counters are keyed per registration, so a plugin whose element throws cannot cost another
        // plugin's its chances.
        this.registry.register(this.race, "extras", "broken", 1,
                throwing(new IllegalStateException("boom")));
        this.registry.register(this.horns, "extras", "horn", 2, saying("HORN"));
        final VehicleHudDispatch dispatch = dispatch(VehicleHud.defaults());

        for (int send = 0; send < 5; send++) {
            dispatch.slotsFor(view(), WIDE);
        }
        final List<VehicleHudRegistration> live = this.registry.registrations();

        assertAll(
                () -> assertTrue(live.get(0).disabled()),
                () -> assertFalse(live.get(1).disabled()),
                () -> assertEquals(" · HORN",
                        PLAIN.serialize(dispatch.slotsFor(view(), WIDE).assemble("extras")))
        );
    }

    @Test
    void aBrokenTemplateOnOneVehicleDoesNotDetachAnother() {
        // The count answers "is this code broken" and is shared by the kind; the detach answers "is this
        // vehicle's HUD worth rendering" and is per vehicle. So the second vehicle's own first failure is
        // what detaches it, not the first vehicle's third.
        final VehicleHud broken = new VehicleHud() {

            @Override
            public @NotNull Optional<Component> render(@NotNull VehicleHudContext context) {
                throw new IllegalStateException("bad template");
            }

            @Override
            public float sendsPerSecond() {
                return 4F;
            }
        };
        final VehicleHudDispatch first = dispatch(broken);
        final VehicleHudDispatch second = dispatch(broken);

        first.line(view(), WIDE);
        first.line(view(), WIDE);

        assertAll(
                () -> assertFalse(first.isDetached()),
                () -> assertFalse(second.isDetached()),
                () -> assertTrue(second.line(view(), WIDE).isEmpty()),
                () -> assertTrue(second.isDetached(),
                        "the shared count had run out, so this vehicle's own failure detached it"),
                () -> assertFalse(first.isDetached(),
                        "and the first vehicle has not been detached by the second's failure")
        );
    }

    // ------------------------------------------------------------------ the width ceiling

    @Test
    void anOverWideContributionIsDroppedAndTheRestOfTheLineIsStillAssembled() {
        // Dropping one element is attributable to one plugin; truncating a line points at nothing.
        this.registry.register(this.race, "extras", "huge", 1, saying("x".repeat(50)));
        this.registry.register(this.horns, "extras", "small", 2, saying("ok"));

        final VehicleHudSlots slots = dispatch(VehicleHud.defaults()).slotsFor(view(), 10);

        assertAll(
                () -> assertEquals(" · ok", PLAIN.serialize(slots.assemble("extras"))),
                () -> assertEquals(1, this.faults.count()),
                () -> assertTrue(this.faults.lastFailure().getMessage().contains("maxLineWidth"),
                        this.faults.lastFailure().getMessage()),
                () -> assertTrue(this.faults.lastFailure().getMessage().contains("50"))
        );
    }

    @Test
    void theBudgetIsTheRunningTotalSoTwoModestElementsCanTogetherCrossIt() {
        this.registry.register(this.race, "extras", "a", 1, saying("12345"));
        this.registry.register(this.horns, "extras", "b", 2, saying("67890"));
        this.registry.register(this.horns, "extras", "c", 3, saying("over"));

        final VehicleHudSlots slots = dispatch(VehicleHud.defaults()).slotsFor(view(), 10);

        assertAll(
                () -> assertEquals(" · 12345 · 67890", PLAIN.serialize(slots.assemble("extras"))),
                () -> assertEquals(1, this.faults.count())
        );
    }

    @Test
    void theWidthIsMeasuredAsPlainTextWithTheFormattingRemoved() {
        // How both status reports already measure a column. A contribution whose decoration was counted
        // would be dropped for being styled rather than for being long.
        this.registry.register(this.race, "extras", "styled", 1,
                ignored -> Optional.of(Component.text("P2")
                        .color(NamedTextColor.GOLD)
                        .decorate(TextDecoration.BOLD)));

        final VehicleHudSlots slots = dispatch(VehicleHud.defaults()).slotsFor(view(), 2);

        assertEquals(" · P2", PLAIN.serialize(slots.assemble("extras")));
    }

    @Test
    void aPersistentlyOverWideElementIsEventuallyDisabledUnderItsOwnCount() {
        // Reported through the same policy the throws are, under a key of its own — so an element that
        // throws and one that is persistently too wide are two complaints about one registration and
        // neither resets the other's count.
        this.registry.register(this.race, "extras", "huge", 1, saying("x".repeat(50)));
        final VehicleHudDispatch dispatch = dispatch(VehicleHud.defaults());

        dispatch.slotsFor(view(), 10);
        dispatch.slotsFor(view(), 10);
        assertFalse(this.registry.registrations().get(0).disabled());
        dispatch.slotsFor(view(), 10);

        assertTrue(this.registry.registrations().get(0).disabled());
    }

    @Test
    void theWidthCountAndTheThrowCountAreKeptApart() {
        this.registry.register(this.race, "extras", "huge", 1, saying("x".repeat(50)));
        final VehicleHudDispatch dispatch = dispatch(VehicleHud.defaults());

        // Two over-wide sends, then two sends that fit, then two more over-wide ones. If the width count
        // were shared with anything else, or never reset, the element would be disabled by now.
        dispatch.slotsFor(view(), 10);
        dispatch.slotsFor(view(), 10);
        dispatch.slotsFor(view(), WIDE);
        dispatch.slotsFor(view(), WIDE);
        dispatch.slotsFor(view(), 10);
        dispatch.slotsFor(view(), 10);

        assertFalse(this.registry.registrations().get(0).disabled());
    }

    // ------------------------------------------------------------------ the whole line

    @Test
    void theContributionReachesTheConsumersTemplateThroughTheSlotTag() {
        this.registry.register(this.race, "extras", "pos", 1, saying("P2 L3/5"));

        final Component line = dispatch(VehicleHud.defaults()).line(view(), WIDE).orElseThrow();

        assertTrue(PLAIN.serialize(line).endsWith(" · P2 L3/5"), PLAIN.serialize(line));
    }

    @Test
    void aTemplateThatSaysNothingToThisRiderIsNotAFailure() {
        final VehicleHud quiet = new VehicleHud() {

            @Override
            public @NotNull Optional<Component> render(@NotNull VehicleHudContext context) {
                return Optional.empty();
            }

            @Override
            public float sendsPerSecond() {
                return 4F;
            }
        };
        final VehicleHudDispatch dispatch = dispatch(quiet);

        assertAll(
                () -> assertTrue(dispatch.line(view(), WIDE).isEmpty()),
                () -> assertEquals(0, this.faults.count()),
                () -> assertFalse(dispatch.isDetached())
        );
    }

    @Test
    void theRequestedRateComesFromTheConsumersTemplateUnclamped() {
        // The operator's clamp is applied by HudSettings, which is where the key lives; the dispatch
        // hands through what the consumer asked for so that only one place decides.
        final VehicleHud fast = new VehicleHud() {

            @Override
            public @NotNull Optional<Component> render(@NotNull VehicleHudContext context) {
                return Optional.empty();
            }

            @Override
            public float sendsPerSecond() {
                return 60F;
            }
        };

        assertEquals(60F, dispatch(fast).requestedSendsPerSecond());
    }

    /**
     * An {@link InputFaultSink} that counts and keeps the last failure, and gives up after a limit.
     *
     * <p>The production sink is time-throttled against a clock; a test about <em>what</em> is contained
     * should not also be a test of a clock, so this one reports every time and counts consecutively per
     * key — which is the half of the policy the dispatch's behaviour depends on.
     */
    private static final class CountingFaults implements InputFaultSink {

        private final int limit;
        private final List<Throwable> failures = new ArrayList<>();
        private final Map<String, Integer> consecutive = new HashMap<>();

        private CountingFaults(int limit) {
            this.limit = limit;
        }

        @Override
        public boolean failed(@NotNull String binding, @NotNull Throwable failure) {
            this.failures.add(failure);
            final int count = this.consecutive.merge(binding, 1, Integer::sum);
            return count < this.limit;
        }

        @Override
        public void succeeded(@NotNull String binding) {
            this.consecutive.remove(binding);
        }

        private int count() {
            return this.failures.size();
        }

        private @NotNull Throwable lastFailure() {
            return this.failures.get(this.failures.size() - 1);
        }
    }
}
