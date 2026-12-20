package pandastic.studio.models.internal.vehicle;

import org.bukkit.Location;
import org.bukkit.World;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.RiderIntent;
import pandastic.studio.models.api.vehicle.TurnSide;
import pandastic.studio.models.api.vehicle.VehicleState;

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
 * The published relocation: {@code Vehicle.relocate(Location, boolean)}.
 *
 * <p>Everything a relocation does to the world goes through the {@link VehicleHost} seam, so what these
 * tests observe is the sequence the layer asks for — the gate, the forgotten climb, the teleport, the
 * sample left describing the destination, and the state. That is the whole content of the operation and
 * it is exactly what a live server cannot report on: a teleport that went nowhere and one that went
 * somewhere else look identical from above.
 *
 * <h2>Why a {@code Location} is constructible here</h2>
 * It holds its world through a reference and does nothing with it until asked, so a {@link Proxy} over
 * {@link World} answering {@code getUID} is enough — the technique {@code VehicleFixtures.stubVehicle}
 * already uses, and it keeps the test serverless. The proxy is held in a field so the weak reference
 * inside the {@code Location} cannot be cleared mid-test.
 */
class VehicleRelocateTest {

    private static final float EPSILON = 1.0E-5F;

    private final FakeVehicleHost host = new FakeVehicleHost();
    private final FakeVehicleVisual visual =
            new FakeVehicleVisual(this.host.sharedJournal()).locators(VehicleFixtures.locators());
    private final VehicleFixtures.SteppableClock clock = new VehicleFixtures.SteppableClock();
    private final List<Throwable> logged = new ArrayList<>();
    private final AtomicInteger stoppedCount = new AtomicInteger();

    /** Held strongly: a {@link Location} keeps its world weakly and would otherwise throw. */
    private final World world = stubWorld();

    private final World otherWorld = stubWorld();

    private VehicleImpl started() {
        final VehicleImpl vehicle = new VehicleImpl(VehicleFixtures.rig(), VehicleFixtures.profile(),
                this.host, this.visual, VehicleSettingsSource.fixed(VehicleFixtures.settings()),
                this.clock, (message, thrown) -> this.logged.add(thrown), SeatChartSink.NONE,
                stopped -> this.stoppedCount.incrementAndGet());
        assertTrue(vehicle.start(), "the fixture host should allow a start");
        this.host.clearJournal();
        return vehicle;
    }

    /**
     * A started vehicle with a driver holding forward, stepped until it is actually travelling.
     *
     * <p>Driven through the real loop rather than handed a state, because there is no setter and there
     * should not be: the only writer of {@code state} is the control step, and a test seam beside it
     * would be a second one.
     */
    private VehicleImpl driving() {
        this.host.holding(RiderIntent.ofBits(RiderIntent.FORWARD_BIT));
        final VehicleImpl vehicle = started();
        // The first step has no elapsed time to difference against, so it only seeds the clock.
        this.host.runOnce();
        assertTrue(vehicle.board(StubPlayer.named("driver")).isAboard(),
                "the fixture rig declares a driver's seat on a locator the fixture model has");
        this.clock.advanceTicks(1);
        this.host.runOnce();
        this.host.clearJournal();
        return vehicle;
    }

    private @NotNull Location at(@NotNull World destinationWorld, double x, double z, float yaw) {
        return new Location(destinationWorld, x, 64.0D, z, yaw, 0F);
    }

    // ------------------------------------------------------------------ the happy path

    @Test
    void relocatingOnTheOwningThreadGatesTheLoopAndTeleports() {
        final VehicleImpl vehicle = started();

        assertAll(
                () -> assertTrue(vehicle.relocate(at(this.world, 120.0D, -40.0D, 90F), true)),
                // The gate first, so the loop stops deciding before the platform starts removing the
                // entity from its world. Cleared only by the completion callback.
                () -> assertTrue(vehicle.isRelocating()),
                () -> assertTrue(this.host.hasPendingTeleport()),
                () -> assertEquals(List.of("teleport"), this.host.rootJournal()),
                () -> assertEquals(120.0D, this.host.x(), 1.0E-9D),
                () -> assertEquals(-40.0D, this.host.z(), 1.0E-9D),
                () -> assertEquals(90F, this.host.yaw(), EPSILON)
        );
    }

    @Test
    void theCompletionCallbackIsWhatClearsTheGate() {
        final VehicleImpl vehicle = started();
        vehicle.relocate(at(this.world, 10.0D, 10.0D, 0F), true);

        this.host.completeTeleport(true);

        assertFalse(vehicle.isRelocating(),
                "the loop must start deciding again once the platform reports back");
    }

    @Test
    void aClimbInFlightIsForgottenRatherThanAppliedAgainstTerrainNobodyHasSeen() {
        final VehicleImpl vehicle = started();
        // Arming a climb needs a terrain step; what is asserted here is the weaker, sufficient claim
        // that a relocation leaves no climb behind whatever it started with.
        vehicle.relocate(at(this.world, 1.0D, 1.0D, 0F), false);

        assertFalse(vehicle.getAttitude().isClimbing(),
                "a rise armed against the terrain the vehicle is leaving cannot be applied at the"
                        + " destination, so it is dropped on this thread rather than in a callback that"
                        + " runs on the destination region's");
    }

    // ------------------------------------------------------------------ halt

    @Test
    void haltingReplacesTheStateWithAtRestCarryingTheDestinationYaw() {
        final VehicleImpl vehicle = driving();
        final VehicleState before = vehicle.getState();
        assertTrue(before.forwardSpeedBlocksPerTick() > 0F,
                "the fixture has to be travelling for a halt to mean anything: was " + before);

        assertTrue(vehicle.relocate(at(this.world, 0.0D, 0.0D, 215F), true));

        final VehicleState after = vehicle.getState();
        assertAll(
                () -> assertEquals(0F, after.forwardSpeedBlocksPerTick(), EPSILON),
                () -> assertEquals(0F, after.strafeSpeedBlocksPerTick(), EPSILON),
                // -145 and not 215: VehicleState's constructor normalises a heading into [-180, 180),
                // which is the published contract and is why this is asserted rather than assumed. The
                // entity itself is handed the raw 215 — the platform normalises its own — so the two
                // figures disagree by a full turn and both are right.
                () -> assertEquals(-145F, after.yawDegrees(), EPSILON),
                () -> assertEquals(215F, this.host.yaw(), EPSILON),
                () -> assertEquals(TurnSide.NONE, after.driftSide()),
                // Stated as an exact value rather than component by component, because the claim is that
                // the write is precisely atRest().withYaw(...) — which keeps all three motor components.
                // A future caller reaching for the three-argument constructor would empty the furnace of
                // every vehicle that is sent back, which is the defect VehicleStepper.settle already paid
                // for once and which no per-component assertion on a motorless fixture would catch.
                () -> assertEquals(before.atRest().withYaw(215F), after)
        );
    }

    @Test
    void notHaltingLeavesSpeedAndHeadingAlone() {
        final VehicleImpl vehicle = driving();
        final VehicleState before = vehicle.getState();

        assertTrue(vehicle.relocate(at(this.world, 0.0D, 0.0D, 215F), false));

        assertEquals(before, vehicle.getState(),
                "a shove moves a vehicle without telling it anything about how it is travelling");
    }

    // ------------------------------------------------------------------ the refusals

    @Test
    void aDestinationWithNoWorldIsRefused() {
        final VehicleImpl vehicle = started();

        assertAll(
                () -> assertFalse(vehicle.relocate(new Location(null, 1.0D, 2.0D, 3.0D), true)),
                () -> assertFalse(vehicle.isRelocating()),
                () -> assertEquals(List.of(), this.host.rootJournal())
        );
    }

    @Test
    void aNonFiniteCoordinateIsRefusedAtTheCallRatherThanCarriedIntoATeleport() {
        final VehicleImpl vehicle = started();

        assertAll(
                () -> assertFalse(vehicle.relocate(
                        at(this.world, Double.NaN, 0.0D, 0F), true), "NaN x"),
                () -> assertFalse(vehicle.relocate(
                        at(this.world, 0.0D, Double.POSITIVE_INFINITY, 0F), true), "infinite z"),
                () -> assertFalse(vehicle.relocate(
                        at(this.world, 0.0D, 0.0D, Float.NaN), true), "NaN yaw"),
                () -> assertFalse(vehicle.isRelocating()),
                () -> assertEquals(List.of(), this.host.rootJournal())
        );
    }

    @Test
    void aCrossWorldDestinationIsRefusedRatherThanAppliedInTheWrongWorld() {
        final UUID rootWorld = this.world.getUID();
        this.host.inWorld(rootWorld);
        final VehicleImpl vehicle = started();

        assertAll(
                // The host's teleport applies the destination inside the world the root is already in,
                // so carrying on would put the vehicle at these coordinates in the wrong world.
                () -> assertFalse(vehicle.relocate(at(this.otherWorld, 5.0D, 5.0D, 0F), true)),
                () -> assertFalse(vehicle.isRelocating()),
                () -> assertEquals(List.of(), this.host.rootJournal()),
                // And the same destination in its own world still works, so the refusal is about the
                // world and not about the host having one.
                () -> assertTrue(vehicle.relocate(at(this.world, 5.0D, 5.0D, 0F), true))
        );
    }

    @Test
    void aRelocationAlreadyInFlightIsRefused() {
        final VehicleImpl vehicle = started();
        assertTrue(vehicle.relocate(at(this.world, 1.0D, 1.0D, 0F), true));

        assertAll(
                () -> assertFalse(vehicle.relocate(at(this.world, 2.0D, 2.0D, 0F), true)),
                () -> assertEquals(List.of("teleport"), this.host.rootJournal(),
                        "exactly one teleport, because the second was refused rather than queued")
        );
    }

    @Test
    void relocatingADespawnedVehicleAnswersFalse() {
        final VehicleImpl vehicle = started();
        vehicle.despawn();
        this.host.clearJournal();

        assertAll(
                () -> assertFalse(vehicle.relocate(at(this.world, 1.0D, 1.0D, 0F), true)),
                () -> assertEquals(List.of(), this.host.rootJournal())
        );
    }

    // ------------------------------------------------------------------ off the owning thread

    @Test
    void offTheOwningThreadTheWorkIsDeferredRatherThanThrown() {
        final VehicleImpl vehicle = started();
        this.host.owned(false);

        assertAll(
                () -> assertTrue(vehicle.relocate(at(this.world, 70.0D, 80.0D, 45F), true),
                        "accepted, which is what the api promises for a caller on another thread"),
                // Nothing has touched the root yet: the whole point is that the write happens on the
                // thread that owns it.
                () -> assertEquals(List.of("submit"), this.host.rootJournal()),
                () -> assertFalse(vehicle.isRelocating())
        );

        this.host.drainSubmitted();

        assertAll(
                () -> assertTrue(vehicle.isRelocating()),
                () -> assertEquals(70.0D, this.host.x(), 1.0E-9D),
                () -> assertEquals(45F, vehicle.getState().yawDegrees(), EPSILON)
        );
    }

    @Test
    void aVehicleThatDiesBeforeTheDeferredBodyRunsRelocatesNothing() {
        final VehicleImpl vehicle = started();
        this.host.owned(false);
        assertTrue(vehicle.relocate(at(this.world, 70.0D, 80.0D, 45F), true));

        vehicle.despawn();
        this.host.clearJournal();
        this.host.drainSubmitted();

        assertAll(
                () -> assertFalse(vehicle.isRelocating()),
                () -> assertFalse(this.host.hasPendingTeleport()),
                () -> assertFalse(this.host.rootJournal().contains("teleport"),
                        "the conditions are re-checked on the owning thread, so an accepted relocation"
                                + " is not a promise that it happened")
        );
    }

    @Test
    void aHostWithNoThreadLeftToDeferToAnswersFalse() {
        final VehicleImpl vehicle = started();
        this.host.owned(false).refuseSubmit(true);

        assertFalse(vehicle.relocate(at(this.world, 1.0D, 1.0D, 0F), true),
                "there is no thread that could perform it, so this is not an acceptance");
    }

    // ------------------------------------------------------------------ fixtures

    /**
     * A {@link World} that answers its own identity and nothing else.
     *
     * <p>A {@code Location} needs a non-null world to have one at all, and the only thing this layer asks
     * a world is which one it is. Anything else fails naming the method rather than answering zero.
     */
    private static @NotNull World stubWorld() {
        final UUID identity = UUID.randomUUID();
        return (World) Proxy.newProxyInstance(
                VehicleRelocateTest.class.getClassLoader(),
                new Class<?>[]{World.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getUID" -> identity;
                    case "getName" -> "stub-" + identity;
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "StubWorld[" + identity + ']';
                    default -> throw new AssertionError("A relocation read " + method.getName()
                            + " off the world. The only thing this layer asks a destination's world is"
                            + " which one it is.");
                });
    }
}
