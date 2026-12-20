package pandastic.studio.models.internal.vehicle;

import org.bukkit.Location;
import org.bukkit.World;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.RiderIntent;
import pandastic.studio.models.api.vehicle.TerrainResponse;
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
 * What a control step observes about the ground, what it publishes about it, and what it asks the host
 * to do while a vehicle is in the air.
 *
 * <h2>The three things only a whole step can get wrong</h2>
 * {@code VehicleSolverAirborneTest} owns the hold's arithmetic and {@code VehicleStepperTest} owns the
 * predicate. What is left is observation and publication, and all three failures here are silent:
 *
 * <ul>
 *   <li>reading the flag from the <strong>wrong {@code readInto}</strong>. The step takes two readings on
 *       a displaced step and only the first is honest, because our own in-place write clobbers the
 *       platform's support flag. A step that read the second would report every moving vehicle as
 *       airborne.</li>
 *   <li>publishing a figure that never resets, which is the "no latch" claim.</li>
 *   <li>calling {@link VehicleHost#clearFallDistance()} on a grounded step, which is a write to every
 *       root on the server every tick for nothing.</li>
 * </ul>
 */
@DisplayName("vehicle step: the airborne observation")
final class VehicleAirborneCounterTest {

    private static final float EPSILON = 1.0E-5F;

    private static final RiderIntent FORWARD = RiderIntent.ofBits(RiderIntent.FORWARD_BIT);

    private final FakeVehicleHost host = new FakeVehicleHost();
    private final FakeVehicleVisual visual =
            new FakeVehicleVisual(this.host.sharedJournal()).locators(VehicleFixtures.locators());
    private final VehicleFixtures.SteppableClock clock = new VehicleFixtures.SteppableClock();
    private final List<Throwable> logged = new ArrayList<>();
    private final AtomicInteger stoppedCount = new AtomicInteger();

    /** Held strongly: a {@link Location} keeps its world weakly and would otherwise throw. */
    private final World world = stubWorld();

    // ------------------------------------------------------------------ the observation

    @Test
    @DisplayName("the root is read once before anything is decided, and a grounded vehicle is not airborne")
    void aGroundedStepObservesOnceAndPublishesNothing() {
        final VehicleImpl vehicle = primed(VehicleFixtures.profile());
        this.host.onGround(true);

        this.clock.advanceTicks(1);
        this.host.runOnce();

        assertAll(
                () -> assertEquals(1, this.host.readIntoCount(),
                        "an idle step reads the root exactly once"),
                () -> assertEquals(0F, vehicle.getAirborneTicks()),
                () -> assertFalse(vehicle.isAirborne()),
                () -> assertEquals(0, this.host.fallDistanceClears(),
                        "a grounded root's fall distance is reset by its own landing, every tick")
        );
    }

    @Test
    @DisplayName("the flag is taken from the first reading of the step and from nowhere else")
    void theFlagComesFromTheFirstReadIntoOnly() {
        // The silent failure. A displaced step reads the position back after the move to measure what it
        // achieved, and the platform's Entity.move writes the entity's ground state from "collided
        // vertically AND moving down" unconditionally — so after a horizontal write with no rise the
        // flag is false whatever the ground is doing. A step reading the second answer would therefore
        // publish a flight for every vehicle that is simply driving.
        final VehicleImpl vehicle = driving(VehicleFixtures.profile());
        this.host.onGroundPerRead(true, false);

        this.clock.advanceTicks(1);
        this.host.runOnce();

        assertAll(
                () -> assertEquals(2, this.host.readIntoCount(),
                        "a displaced step reads twice, which is what makes the question real"),
                () -> assertEquals(0F, vehicle.getAirborneTicks(),
                        "the second answer is our own write reflected back and must not be read"),
                () -> assertEquals(0, this.host.fallDistanceClears())
        );
    }

    @Test
    @DisplayName("and the first reading is believed even when the second disagrees the other way")
    void theFirstReadingWinsInBothDirections() {
        final VehicleImpl vehicle = driving(VehicleFixtures.profile());
        this.host.onGroundPerRead(false, true);

        this.clock.advanceTicks(1);
        this.host.runOnce();

        assertAll(
                () -> assertTrue(vehicle.isAirborne()),
                () -> assertEquals(1F, vehicle.getAirborneTicks(), EPSILON)
        );
    }

    // ------------------------------------------------------------------ the counter

    @Test
    @DisplayName("the measured ticks accumulate and reset to exactly zero on the landing step")
    void theCounterAccumulatesAndResets() {
        // Measured and not counted: the scheduler drops missed iterations rather than replaying them, so
        // a step that integrated two ticks of a stall was two ticks of flight.
        final VehicleImpl vehicle = driving(VehicleFixtures.profile());
        this.host.onGround(false);

        this.clock.advanceTicks(1);
        this.host.runOnce();
        final float afterOne = vehicle.getAirborneTicks();
        this.clock.advanceTicks(2);
        this.host.runOnce();
        final float afterThree = vehicle.getAirborneTicks();
        this.host.onGround(true);
        this.clock.advanceTicks(1);
        this.host.runOnce();

        assertAll(
                () -> assertEquals(1F, afterOne, EPSILON),
                () -> assertEquals(3F, afterThree, EPSILON),
                () -> assertEquals(0F, vehicle.getAirborneTicks(),
                        "exactly zero, so isAirborne() is a fixed point rather than almost one"),
                () -> assertFalse(vehicle.isAirborne())
        );
    }

    @Test
    @DisplayName("a flight that resumes starts again from zero rather than from where it left off")
    void thereIsNoLatchToGetStuck() {
        final VehicleImpl vehicle = driving(VehicleFixtures.profile());

        this.host.onGround(false);
        this.clock.advanceTicks(4);
        this.host.runOnce();
        assertEquals(4F, vehicle.getAirborneTicks(), EPSILON);

        this.host.onGround(true);
        this.clock.advanceTicks(1);
        this.host.runOnce();
        this.host.onGround(false);
        this.clock.advanceTicks(1);
        this.host.runOnce();

        assertEquals(1F, vehicle.getAirborneTicks(), EPSILON);
    }

    @Test
    @DisplayName("a relocation forgets the flight, because the platform's teleport zeroes the velocity")
    void aRelocationResetsIt() {
        // CraftEntity's asynchronous teleport hands the entity Vec3.ZERO as its velocity, so whatever
        // the vehicle was doing vertically does not survive one. A figure that outlived the arc it
        // measured would be the one thing in the published interface describing a vehicle that is gone.
        final VehicleImpl vehicle = driving(VehicleFixtures.profile());
        this.host.onGround(false);
        this.clock.advanceTicks(2);
        this.host.runOnce();
        assertEquals(2F, vehicle.getAirborneTicks(), EPSILON);

        assertTrue(vehicle.relocate(new Location(this.world, 10D, 70D, 10D, 90F, 0F), false));

        assertAll(
                () -> assertEquals(0F, vehicle.getAirborneTicks()),
                () -> assertFalse(vehicle.isAirborne()),
                () -> assertTrue(this.host.hasPendingTeleport())
        );
    }

    @Test
    @DisplayName("a step whose own write is a relocation forgets it too")
    void theStepsOwnRelocationResetsIt() {
        // The other relocation path, and the one a vehicle reaches without anybody asking: with no
        // in-place move available every displaced step is a teleport, and a teleport discards the
        // velocity exactly the same way.
        this.host.localMove(false);
        final VehicleImpl vehicle = driving(VehicleFixtures.profile());
        // The priming drive already relocated once; the destination region reports back so the loop is
        // deciding again rather than waiting behind the gate.
        this.host.completeTeleport(true);
        this.host.onGround(false);

        this.clock.advanceTicks(1);
        this.host.runOnce();

        assertAll(
                () -> assertTrue(this.host.hasPendingTeleport(), "no in-place move, so it relocated"),
                () -> assertEquals(0F, vehicle.getAirborneTicks(),
                        "the step published a tick of flight and the relocation forgot it"),
                () -> assertEquals(0, this.host.fallDistanceClears(),
                        "and nothing is written to a root the platform is mid-teleport on")
        );
    }

    @Test
    @DisplayName("the teardown forgets it, so a reader that outlives the vehicle is not told it is flying")
    void theTeardownResetsIt() {
        final VehicleImpl vehicle = driving(VehicleFixtures.profile());
        this.host.onGround(false);
        this.clock.advanceTicks(2);
        this.host.runOnce();
        assertEquals(2F, vehicle.getAirborneTicks(), EPSILON);

        vehicle.despawn();

        assertAll(
                () -> assertEquals(0F, vehicle.getAirborneTicks()),
                () -> assertFalse(vehicle.isAirborne())
        );
    }

    // ------------------------------------------------------------------ the kind gate

    @Test
    @DisplayName("a flyer whose root is unsupported for its whole life is never airborne")
    void aFlyerIsNeverAirborne() {
        // The assertion that stops a flyer losing its only decelerator. A flyer holds its altitude by
        // flying, so the platform's support flag is false from the moment it leaves the ground; judged
        // airborne it would keep its speed for ever, because friction is the only thing that slows one
        // whose rider has let go.
        final VehicleImpl vehicle =
                driving(VehicleFixtures.terrainProfile(VehicleKind.FLYER, TerrainResponse.NONE));
        this.host.onGround(false);

        this.clock.advanceTicks(3);
        this.host.runOnce();

        assertAll(
                () -> assertEquals(0F, vehicle.getAirborneTicks()),
                () -> assertFalse(vehicle.isAirborne()),
                () -> assertEquals(0, this.host.fallDistanceClears(),
                        "and it pays nothing for the question either")
        );
    }

    @Test
    @DisplayName("and a ground vehicle with no terrain response at all is airborne correctly")
    void aGroundVehicleWhoseProfileIsInertIsStillAirborne() {
        // The other half of the kind gate, and the one claim about this feature that would have been
        // false had the flag been routed through the terrain sample: TerrainResponse.NONE is inert, so
        // VehicleImpl computes terrainActive false and sampleTerrain returns after calling unavailable()
        // and before observe() — the ground is never read for such a vehicle at all. The airborne fact
        // reaches the step through VehicleSample and host.readInto instead, which is unconditional, so
        // the hold and the published figure are correct for every profile rather than only for the ones
        // that react to terrain. A route through the sample would have been wrong for exactly the
        // profiles with nothing to be wrong about.
        final VehicleImpl vehicle =
                driving(VehicleFixtures.terrainProfile(VehicleKind.GROUND, TerrainResponse.NONE));
        this.host.onGround(false);

        this.clock.advanceTicks(3);
        this.host.runOnce();

        assertAll(
                () -> assertEquals(3F, vehicle.getAirborneTicks(), EPSILON),
                () -> assertTrue(vehicle.isAirborne()),
                () -> assertEquals(1, this.host.fallDistanceClears(),
                        "and it forgets its fall distance like any other vehicle in the air")
        );
    }

    // ------------------------------------------------------------------ the fall distance

    @Test
    @DisplayName("the fall distance is forgotten on every airborne step and on no grounded one")
    void theFallDistanceIsClearedExactlyWhileAirborne() {
        // One field write replacing the platform's eight-block FALLDAMAGE_RESETTING ray, which
        // Entity.move opens whenever the root has a fall distance and the resolved displacement reaches
        // a block. A grounded vehicle never has one, so a clear there is a write for nothing.
        final VehicleImpl vehicle = driving(VehicleFixtures.profile());

        this.host.onGround(false);
        this.clock.advanceTicks(1);
        this.host.runOnce();
        this.clock.advanceTicks(1);
        this.host.runOnce();
        final int whileFlying = this.host.fallDistanceClears();

        this.host.onGround(true);
        this.clock.advanceTicks(1);
        this.host.runOnce();
        this.clock.advanceTicks(1);
        this.host.runOnce();

        assertAll(
                () -> assertEquals(2, whileFlying, "once per airborne step"),
                () -> assertEquals(2, this.host.fallDistanceClears(), "and never again once supported"),
                () -> assertFalse(vehicle.isAirborne())
        );
    }

    @Test
    @DisplayName("it is cleared after the move, not before it")
    void theClearFollowsTheMove() {
        // Stated as an ordering because it decides which of the two rays it removes: after our own
        // in-place write, so what it kills is the ray on the root's own descending move later in the
        // same tick, which is the one that reaches 15.4 of squared length at terminal velocity.
        driving(VehicleFixtures.profile());
        this.host.onGround(false);
        this.host.clearJournal();

        this.clock.advanceTicks(1);
        this.host.runOnce();

        final List<String> journal = this.host.rootJournal();
        assertAll(
                () -> assertTrue(journal.contains("moveLocal"), () -> journal.toString()),
                () -> assertTrue(journal.contains("clearFallDistance"), () -> journal.toString()),
                () -> assertTrue(journal.indexOf("moveLocal") < journal.indexOf("clearFallDistance"),
                        () -> journal.toString())
        );
    }

    // ------------------------------------------------------------------ the hold, end to end

    @Test
    @DisplayName("a coasting vehicle driven off a ledge keeps every bit of its speed")
    void theWholeStepCarriesTheSpeed() {
        // The owner's complaint, through the real loop: the fixture profile's friction is a half, so a
        // grounded coast over four ticks keeps a sixteenth of the speed. In the air it keeps all of it,
        // and the measured figure the HUD prints agrees with the commanded one because nothing clipped
        // the sweep.
        final VehicleImpl vehicle = driving(VehicleFixtures.profile());
        this.host.holding(RiderIntent.NONE);
        final float takeOff = vehicle.getState().forwardSpeedBlocksPerTick();
        this.host.onGround(false);

        for (int step = 0; step < 4; step++) {
            this.clock.advanceTicks(1);
            this.host.runOnce();
        }

        assertAll(
                () -> assertTrue(takeOff > 0F, "the fixture was actually travelling"),
                () -> assertEquals(takeOff, vehicle.getState().forwardSpeedBlocksPerTick(),
                        "100%, bit for bit, over four ticks of flight"),
                () -> assertEquals(takeOff, vehicle.getGroundSpeedBlocksPerTick(), EPSILON,
                        "and the measured figure agrees, because free air clips nothing"),
                () -> assertEquals(4F, vehicle.getAirborneTicks(), EPSILON)
        );
    }

    @Test
    @DisplayName("and gives it all back to the configuration on the landing step")
    void landingResumesTheConfiguredRegime() {
        // The retention is of the speed and not of the regime: the step the flag goes false is the step
        // friction applies again, at exactly the configured rate.
        final VehicleImpl vehicle = driving(VehicleFixtures.profile());
        this.host.holding(RiderIntent.NONE);
        final float takeOff = vehicle.getState().forwardSpeedBlocksPerTick();
        this.host.onGround(false);
        this.clock.advanceTicks(2);
        this.host.runOnce();

        this.host.onGround(true);
        this.clock.advanceTicks(1);
        this.host.runOnce();

        assertEquals(takeOff * 0.5F, vehicle.getState().forwardSpeedBlocksPerTick(), EPSILON,
                "one tick of the fixture's half-per-tick friction, from the take-off speed");
    }

    // ------------------------------------------------------------------ fixture

    /**
     * A started vehicle whose clock has been seeded by one step at zero elapsed time.
     *
     * <p>The seeding step is not a workaround: the first step of a vehicle's life has nothing to
     * difference against, and every test about what a step does with elapsed time has to get past it.
     */
    private VehicleImpl primed(VehicleProfile profile) {
        final VehicleImpl vehicle = new VehicleImpl(VehicleFixtures.rig(), profile, this.host,
                this.visual, VehicleSettingsSource.fixed(VehicleFixtures.settings()), this.clock,
                (message, thrown) -> this.logged.add(thrown), SeatChartSink.NONE,
                stopped -> this.stoppedCount.incrementAndGet());
        assertTrue(vehicle.start(), "the fixture host should allow a start");
        this.host.runOnce();
        this.host.clearJournal();
        return vehicle;
    }

    /**
     * A primed vehicle with a driver holding forward, stepped once so it is actually travelling.
     *
     * <p>Driven through the real loop rather than handed a state, because the only writer of the state
     * is the control step and a test seam beside it would be a second one.
     */
    private VehicleImpl driving(VehicleProfile profile) {
        this.host.holding(FORWARD);
        final VehicleImpl vehicle = primed(profile);
        assertTrue(vehicle.board(StubPlayer.named("driver")).isAboard(),
                "the fixture rig declares a driver's seat on a locator the fixture model has");
        this.clock.advanceTicks(1);
        this.host.runOnce();
        this.host.clearJournal();
        return vehicle;
    }

    /** A world whose only interesting property is its identity; see {@code VehicleRelocateTest}. */
    private static @NotNull World stubWorld() {
        final UUID id = UUID.randomUUID();
        return (World) Proxy.newProxyInstance(
                VehicleAirborneCounterTest.class.getClassLoader(),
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
