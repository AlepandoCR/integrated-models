package pandastic.studio.models.internal.vehicle;

import org.bukkit.Location;
import org.bukkit.World;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.MoveKind;
import pandastic.studio.models.api.vehicle.RiderIntent;
import pandastic.studio.models.api.vehicle.VehicleKind;
import pandastic.studio.models.api.vehicle.VehicleProfile;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Where the launch is written, and the one line whose omission is unrecoverable.
 *
 * <h2>Three silent failures, in the order they would cost most</h2>
 * <ul>
 *   <li><strong>Calling {@code launchVertical} unguarded.</strong> It would reach into the root's own
 *       pending movement on every grounded step of every vehicle on the server. The shipped host
 *       preserves the value it finds, so that is merely wasteful — but a future shape of it that
 *       <em>zeroed</em> the vertical would stop every vehicle accelerating downward, for ever, with
 *       nothing anywhere to point at. {@code itIsNotCalledOnAGroundedStep} is that line.</li>
 *   <li><strong>Writing it before the move.</strong> The platform's {@code Entity.move} revises the delta
 *       through {@code restituteMovementAfterCollisions} whenever either axis collided, so a launch
 *       written first is silently zeroed by any horizontal clip on the way off the lip — that is, for
 *       the vehicle that most needed it. The journal is the only place that ordering is visible.</li>
 *   <li><strong>Folding it into {@code deltaY}.</strong> The component is sitting right there and its own
 *       javadoc used to invite it. A terminal-velocity descent against a flat-out horizontal is 4.05
 *       blocks against a four-block threshold, so the longest fall would be judged a teleport and the
 *       relocation that followed would drop the vertical outright. {@code theMoveCarriesNoVerticalAtAll}
 *       is the refusal.</li>
 * </ul>
 */
@DisplayName("vehicle step: the launch")
final class VehicleLaunchStepTest {

    private static final float EPSILON = 1.0E-5F;

    private static final RiderIntent FORWARD = RiderIntent.ofBits(RiderIntent.FORWARD_BIT);

    /** The ramp's own grade, which the vehicle has to learn before it leaves it. */
    private static final double RAMP_RISE = 1.0D;

    private final FakeVehicleHost host = new FakeVehicleHost();
    private final FakeVehicleVisual visual =
            new FakeVehicleVisual(this.host.sharedJournal()).locators(VehicleFixtures.locators());
    private final VehicleFixtures.SteppableClock clock = new VehicleFixtures.SteppableClock();
    private final List<Throwable> logged = new ArrayList<>();
    private final AtomicInteger stoppedCount = new AtomicInteger();

    /** Held strongly: a {@link Location} keeps its world weakly and would otherwise throw. */
    private final World world = stubWorld();

    /** A ground vehicle that climbs, noses up and launches everything the ramp's angle permits. */
    private static @NotNull VehicleProfile launcher() {
        return VehicleFixtures.launchProfile(VehicleKind.GROUND,
                VehicleFixtures.launching(0F, 24F, 1F, 4, 1F, 1F));
    }

    // ------------------------------------------------------------------ the guard

    @Test
    @DisplayName("a grounded step never touches the root's own movement")
    void itIsNotCalledOnAGroundedStep() {
        // THE line. Driven up a ramp, grounded throughout, with the grade saturated — so everything the
        // launch needs is present except the one condition that decides it.
        final VehicleImpl vehicle = onARamp();
        this.host.onGround(true);

        this.clock.advanceTicks(1);
        this.host.runOnce();

        assertAll(
                () -> assertTrue(this.host.launches().isEmpty(),
                        "a grounded vehicle's root must not be handed a velocity"),
                () -> assertFalse(vehicle.isAirborne())
        );
    }

    @Test
    @DisplayName("and nor does an airborne step whose vehicle remembers no ramp")
    void itIsNotCalledOffAFlatLedge() {
        // The second half of the guard, and the behaviour the specification refuses to add a key for:
        // driving off a cliff produces no jump, because there was nothing to redirect.
        final VehicleImpl vehicle = driving(launcher());
        this.host.onGround(false);

        this.clock.advanceTicks(1);
        this.host.runOnce();

        assertAll(
                () -> assertTrue(vehicle.isAirborne()),
                () -> assertTrue(this.host.launches().isEmpty())
        );
    }

    // ------------------------------------------------------------------ the launch

    @Test
    @DisplayName("it fires exactly once, with the value the plan decided")
    void itFiresOnceWithThePlansOwnFigure() {
        final VehicleImpl vehicle = onARamp();
        final float speed = vehicle.getState().forwardSpeedBlocksPerTick();
        final float grade = 1F;
        final float expected = launcher().terrain().launchSpeedBlocksPerTick(speed, grade);

        // The lip: nothing in the column ahead, and the platform notices the loss of support.
        this.host.terrain(64.0D, Double.NaN).onGround(false);
        this.clock.advanceTicks(1);
        this.host.runOnce();

        assertAll(
                () -> assertEquals(1, this.host.launches().size(), this.host.journal()::toString),
                () -> assertEquals((double) expected, this.host.launches().getFirst(), 1e-6D),
                () -> assertTrue(expected > 0F, "the fixture has to actually launch something")
        );
    }

    @Test
    @DisplayName("and not again on the rest of the fall")
    void itCannotFireTwiceOverAWholeFlight() {
        final VehicleImpl vehicle = onARamp();
        this.host.terrain(64.0D, Double.NaN).onGround(false);

        for (int tick = 0; tick < 6; tick++) {
            this.clock.advanceTicks(1);
            this.host.runOnce();
        }

        assertAll(
                () -> assertEquals(1, this.host.launches().size(),
                        "the grade is the edge detector and the first airborne step clears it"),
                () -> assertTrue(vehicle.getAirborneTicks() >= 6F - EPSILON)
        );
    }

    @Test
    @DisplayName("it is written after the in-place move, which is the ordering that fails silently")
    void itIsWrittenAfterTheMove() {
        final VehicleImpl vehicle = onARamp();
        this.host.terrain(64.0D, Double.NaN).onGround(false);

        this.clock.advanceTicks(1);
        this.host.runOnce();

        final List<String> journal = this.host.rootJournal();
        final int moved = indexOfPrefix(journal, "moveLocal");
        final int launched = indexOfPrefix(journal, "launchVertical");
        final int clearedFall = indexOfPrefix(journal, "clearFallDistance");
        final int readVertical = indexOfPrefix(journal, "verticalVelocity");

        assertAll(
                () -> assertTrue(moved >= 0, journal::toString),
                () -> assertTrue(launched > moved,
                        () -> "a launch written before the move is zeroed by any horizontal clip: "
                                + journal),
                () -> assertTrue(clearedFall > launched, journal::toString),
                () -> assertTrue(readVertical > launched,
                        () -> "and the seats are given the post-launch velocity rather than the fall"
                                + " the platform had pending: " + journal),
                () -> assertTrue(vehicle.isAirborne())
        );
    }

    @Test
    @DisplayName("the seats are carried by the launch itself on the step it fires")
    void theSeatCarryOnALaunchStepIsTheLaunch() {
        // The consequence of the ordering above, stated as a figure rather than as a position in a list:
        // the read after the launch answers the launch, so a rider rises with the hull on the first tick
        // of a jump instead of being left a fifth of a block inside the deck.
        final VehicleImpl vehicle = onARamp();
        final float expected = launcher().terrain().launchSpeedBlocksPerTick(
                vehicle.getState().forwardSpeedBlocksPerTick(), 1F);
        this.host.terrain(64.0D, Double.NaN).onGround(false);

        this.clock.advanceTicks(1);
        this.host.runOnce();

        assertAll(
                () -> assertEquals(1, this.host.verticalVelocityReads()),
                () -> assertEquals((double) expected,
                        this.host.verticalVelocityBlocksPerTick(), 1e-6D,
                        "the host's pending vertical is the launch after the write")
        );
    }

    // ------------------------------------------------------------------ the teleport hazard

    @Test
    @DisplayName("the move carries no vertical at all on a launch step, and its kind is LOCAL")
    void theMoveCarriesNoVerticalAtAll() {
        // The structural half of the teleport hazard, pinned at the only place this module could
        // reintroduce it. Folding the launch into deltaY is the natural thing a future contributor will
        // reach for, and this is the refusal.
        final VehicleImpl vehicle = onARamp();
        final double before = this.host.y();
        this.host.terrain(64.0D, Double.NaN).onGround(false);

        this.clock.advanceTicks(1);
        this.host.runOnce();

        assertAll(
                () -> assertEquals(before, this.host.y(), 1e-12D,
                        "a launch moves the root by nothing at all; the platform's own tick does that"),
                () -> assertFalse(this.host.rootJournal().contains("teleport"),
                        "and the step is an ordinary in-place write rather than a relocation"),
                () -> assertTrue(this.host.rootJournal().contains("moveLocal")),
                () -> assertEquals(1, this.host.launches().size())
        );
    }

    @Test
    @DisplayName("a host with no in-place move launches nothing, because the teleport would discard it")
    void aHostWithNoInPlaceMoveLaunchesNothing() {
        // The platform's asynchronous teleport passes a zero velocity, so a launch written across one is
        // thrown away. The permission is the rise's own and it is refused for the whole step rather than
        // for the write, which is why the plan produces no launch at all rather than one nobody applies.
        this.host.localMove(false);
        final VehicleImpl vehicle = onARamp();
        this.host.terrain(64.0D, Double.NaN).onGround(false);

        // Each relocation has to be completed by hand, because the fake leaves one pending — which is
        // the state a vehicle must survive — and a step that lands while one is in flight decides
        // nothing at all.
        this.clock.advanceTicks(1);
        this.host.runOnce();
        if (this.host.hasPendingTeleport()) {
            this.host.completeTeleport(true);
        }
        this.host.onGround(false);
        this.clock.advanceTicks(1);
        this.host.runOnce();

        assertAll(
                () -> assertTrue(this.host.launches().isEmpty()),
                () -> assertTrue(this.host.rootJournal().contains("teleport"),
                        "every displaced step is a relocation here"),
                // And the published flag reads FALSE throughout, which is the honest answer rather than
                // a gap: every displaced step relocates, relocating forgets the flight because
                // teleportAsync hands the entity a zero velocity, and a vehicle whose arc is discarded
                // every tick is not in one. A server with no movement adapter therefore has no jumps at
                // all, which is the same thing it already has no climbs at all for.
                () -> assertEquals(0F, vehicle.getAirborneTicks()),
                () -> assertFalse(vehicle.isAirborne())
        );
    }

    @Test
    @DisplayName("a relocating step launches nothing and forgets the ramp")
    void aRelocatingStepLaunchesNothing() {
        final VehicleImpl vehicle = onARamp();
        assertTrue(vehicle.relocate(new Location(this.world, 400.0D, 72.0D, 400.0D), true));
        this.host.onGround(false);

        // The step that lands while the relocation is still in flight decides nothing at all.
        this.clock.advanceTicks(1);
        this.host.runOnce();

        assertAll(
                () -> assertTrue(this.host.launches().isEmpty()),
                () -> assertEquals(0F, vehicle.getAirborneTicks(),
                        "and the flight is forgotten, because teleportAsync zeroes the velocity")
        );
    }

    // ------------------------------------------------------------------ the identity

    @Test
    @DisplayName("a vehicle whose response does not launch never touches the root's movement")
    void aVehicleThatDoesNotLaunchIsUntouched() {
        // The whole existing fleet, in one assertion: a response built through a compatibility form
        // carries a zero efficiency, so no step of any flight writes a velocity.
        final VehicleImpl vehicle = onARamp(VehicleFixtures.terrainProfile(VehicleKind.GROUND,
                VehicleFixtures.snapping(0F, 24F, 0F, 1F, 4)));
        this.host.terrain(64.0D, Double.NaN).onGround(false);

        for (int tick = 0; tick < 4; tick++) {
            this.clock.advanceTicks(1);
            this.host.runOnce();
        }

        assertAll(
                () -> assertTrue(this.host.launches().isEmpty()),
                () -> assertTrue(vehicle.isAirborne()),
                () -> assertTrue(this.host.verticalVelocityReads() > 0,
                        "the seat carry still happens, because that is a repair and not the feature")
        );
    }

    // ------------------------------------------------------------------ fixtures

    /**
     * A vehicle driven up a one-block ramp until its carried grade has saturated.
     *
     * <p>Driven through the real loop rather than handed an attitude, because the only writer of the
     * attitude is the control step and a test seam beside it would be a second one. The run-up is
     * {@code 1F} in this fixture, so one grounded step on the ramp is enough.
     */
    private @NotNull VehicleImpl onARamp() {
        return onARamp(launcher());
    }

    private @NotNull VehicleImpl onARamp(@NotNull VehicleProfile profile) {
        this.host.terrain(64.0D, 64.0D + RAMP_RISE);
        final VehicleImpl vehicle = driving(profile);
        this.host.onGround(true);
        this.clock.advanceTicks(1);
        this.host.runOnce();
        if (this.host.hasPendingTeleport()) {
            // Only reachable on a host with no in-place move, where every displaced step is a
            // relocation. Completed here so the next step is allowed to decide anything at all.
            this.host.completeTeleport(true);
        }
        this.host.clearJournal();
        return vehicle;
    }

    /** A primed vehicle with a driver holding forward, stepped once so it is actually travelling. */
    private @NotNull VehicleImpl driving(@NotNull VehicleProfile profile) {
        this.host.holding(FORWARD);
        final VehicleImpl vehicle = new VehicleImpl(VehicleFixtures.rig(), profile, this.host,
                this.visual, VehicleSettingsSource.fixed(VehicleFixtures.launchSettings()),
                this.clock, (message, thrown) -> this.logged.add(thrown), SeatChartSink.NONE,
                stopped -> this.stoppedCount.incrementAndGet());
        assertTrue(vehicle.start(), "the fixture host should allow a start");
        this.host.runOnce();
        assertTrue(vehicle.board(StubPlayer.named("driver")).isAboard(),
                "the fixture rig declares a driver's seat on a locator the fixture model has");
        this.clock.advanceTicks(1);
        this.host.runOnce();
        this.host.clearJournal();
        return vehicle;
    }

    private static int indexOfPrefix(@NotNull List<String> journal, @NotNull String prefix) {
        for (int index = 0; index < journal.size(); index++) {
            if (journal.get(index).startsWith(prefix)) {
                return index;
            }
        }
        return -1;
    }

    /** A world whose only interesting property is its identity; see {@code VehicleRelocateTest}. */
    private static @NotNull World stubWorld() {
        final UUID id = UUID.randomUUID();
        return (World) Proxy.newProxyInstance(
                VehicleLaunchStepTest.class.getClassLoader(),
                new Class<?>[]{World.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getUID" -> id;
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "StubWorld[" + id + ']';
                    default -> null;
                });
    }
}
