package pandastic.studio.models.internal.vehicle;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.input.InputKey;
import pandastic.studio.models.api.input.InputSnapshot;
import pandastic.studio.models.api.input.InputState;
import pandastic.studio.models.api.vehicle.MoveKind;
import pandastic.studio.models.api.vehicle.RiderIntent;
import pandastic.studio.models.api.vehicle.TerrainResponse;
import pandastic.studio.models.api.vehicle.TurnSide;
import pandastic.studio.models.api.vehicle.VehicleKind;
import pandastic.studio.models.api.vehicle.VehicleProfile;
import pandastic.studio.models.api.vehicle.VehicleSetup;
import pandastic.studio.models.api.vehicle.VehicleState;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The published hold: {@code Vehicle.holdStill(boolean)} and {@code isHeldStill()}.
 *
 * <h2>What is being pinned, and why half of it is pure</h2>
 * A hold is one volatile boolean read on one line of {@link VehicleStepper#plan}, so the half that
 * decides anything is a pure function and is asserted here as one — including the thing a live server
 * cannot report on, which is that a held step wrote <em>nothing</em> rather than something small. The
 * other half is the plumbing between the published setter and that line, plus the three things that
 * release a hold and the one that deliberately does not, and that half needs the real loop.
 *
 * <p>The exact-value assertion is the one to keep. A held step publishes {@link VehicleState#atRest()}
 * and the claim is that it is <em>precisely</em> that — which keeps all three motor components — because
 * a per-component assertion on a motorless fixture passes against the three-argument constructor as
 * well, and reaching for that constructor is how {@code VehicleStepper.settle} emptied the furnace of
 * every vehicle that coasted to a stop for a whole release.
 */
class VehicleHoldStillTest {

    private static final float EPSILON = 1.0E-5F;

    private final FakeVehicleHost host = new FakeVehicleHost();

    private final FakeVehicleVisual visual = new FakeVehicleVisual(this.host.sharedJournal())
            .locators(VehicleFixtures.seatedLocators());

    private final VehicleFixtures.SteppableClock clock = new VehicleFixtures.SteppableClock();
    private final List<Throwable> logged = new ArrayList<>();
    private final Map<Player, InputSnapshot> inputs = new HashMap<>();

    private final Player driver = StubPlayer.named("driver");

    /** Held strongly: a {@link Location} keeps its world weakly and would otherwise throw. */
    private final World world = stubWorld();

    // ------------------------------------------------------------------ the pure half

    /** A vehicle in the middle of everything: travelling, sliding, drifting, hot and mid-boost. */
    private static @NotNull VehicleState busy() {
        return new VehicleState(0.75F, 0.25F, 137F, TurnSide.RIGHT, 0.6F, 0.004F, 12F);
    }

    @Test
    void aHeldStepPublishesExactlyAtRest() {
        final VehicleState before = busy();

        final VehicleStepper.Plan plan = held(before, RiderIntent.ofBits(
                RiderIntent.FORWARD_BIT | RiderIntent.LEFT_BIT | RiderIntent.JUMP_BIT));

        assertAll(
                // Stated as one exact value rather than component by component. atRest() keeps the heat,
                // the published heat trend and the boost timer — a hold is not a reason to empty a
                // furnace — and no per-component assertion on a motorless fixture would catch a future
                // caller reaching for the three-argument VehicleState here.
                () -> assertEquals(before.atRest(), plan.move().next()),
                () -> assertEquals(0F, plan.move().next().forwardSpeedBlocksPerTick()),
                () -> assertEquals(0F, plan.move().next().strafeSpeedBlocksPerTick()),
                () -> assertEquals(137F, plan.move().next().yawDegrees(), EPSILON,
                        "a vehicle being held has not forgotten which way it points"),
                () -> assertSame(TurnSide.NONE, plan.move().next().driftSide(),
                        "a vehicle standing on the grid is not cornering"),
                () -> assertEquals(0.6F, plan.move().next().heat(), EPSILON),
                () -> assertEquals(0.004F, plan.move().next().heatRatePerTick(), EPSILON),
                () -> assertEquals(12F, plan.move().next().boostTimerTicks(), EPSILON)
        );
    }

    @Test
    void theHeatNeitherRisesNorFallsWhileTheHoldIsInForce() {
        // The motor law lives in the solver a held step does not reach, so a hold is not a radiator
        // either. Three consecutive held steps with the throttle held down move nothing.
        VehicleState state = busy();
        for (int step = 0; step < 3; step++) {
            state = held(state, RiderIntent.ofBits(RiderIntent.FORWARD_BIT)).move().next();
        }

        assertEquals(0.6F, state.heat(), EPSILON);
    }

    @Test
    void aHeldStepIsNoneOnEveryHostAndStationaryInAllThreeComponents() {
        final VehicleStepper.Plan onARealHost =
                held(busy(), RiderIntent.ofBits(RiderIntent.FORWARD_BIT));
        final VehicleStepper.Plan withNoInPlaceMove = VehicleStepper.plan(busy(),
                RiderIntent.ofBits(RiderIntent.FORWARD_BIT), VehicleFixtures.profile(),
                VehicleFixtures.settings(), VehicleStepper.NANOS_PER_TICK, TerrainAttitude.LEVEL,
                new TerrainSample(), false, 0F, false, true);

        assertAll(
                () -> assertSame(MoveKind.NONE, onARealHost.kind()),
                () -> assertTrue(onARealHost.move().isStationary()),
                () -> assertEquals(0.0D, onARealHost.move().deltaY()),
                // The one that matters for "a teleport is impossible from a held step": NONE is left
                // alone by #reachable, so a host with no in-place move cannot promote it either.
                () -> assertSame(MoveKind.NONE, withNoInPlaceMove.kind()),
                () -> assertTrue(withNoInPlaceMove.move().isStationary())
        );
    }

    @Test
    void theRidersKeysReachTheSteeringAndNothingElse() {
        // getSteering() is a statement about the RIDER, so it keeps telling the truth: a consumer's seat
        // listeners and controller are entitled to every key a held rider presses.
        final VehicleStepper.Plan plan = held(VehicleState.STOPPED, RiderIntent.ofBits(
                RiderIntent.FORWARD_BIT | RiderIntent.LEFT_BIT | RiderIntent.JUMP_BIT));

        assertAll(
                () -> assertEquals(1F, plan.steering().throttle()),
                () -> assertEquals(-1F, plan.steering().turn()),
                () -> assertTrue(plan.steering().jumping()),
                () -> assertFalse(plan.steering().isNeutral()),
                () -> assertEquals(0F, plan.move().next().forwardSpeedBlocksPerTick(),
                        "and not one of those three did anything to the vehicle")
        );
    }

    @Test
    void aHeldStepWritesNoRiseAgainstAKerbItIsTouchingAndCarriesNoClimb() {
        // A vehicle standing still against a kerb is exactly the case arrivesWithinTheClimb admits
        // unconditionally, so this is the shape a hold would otherwise lose to: a sled creeping up the
        // grid's own kerb during the countdown, one quarter of a block at a time.
        final VehicleProfile profile = VehicleFixtures.terrainProfile(
                VehicleKind.GROUND, VehicleFixtures.snapping(0F, 0F, 0F, 1F, 4));
        final TerrainSample touching = new TerrainSample();
        touching.set(64.0D, 64.0D, true, 65.0D, 1.0D, 0.0D);

        final VehicleStepper.Plan unheld = VehicleStepper.plan(VehicleState.STOPPED, RiderIntent.NONE,
                profile, VehicleFixtures.settings(), VehicleStepper.NANOS_PER_TICK,
                TerrainAttitude.LEVEL, touching, true, 0F, false, false);
        final VehicleStepper.Plan heldPlan = VehicleStepper.plan(VehicleState.STOPPED, RiderIntent.NONE,
                profile, VehicleFixtures.settings(), VehicleStepper.NANOS_PER_TICK,
                TerrainAttitude.LEVEL, touching, true, 0F, false, true);

        assertAll(
                // The fixture has to climb when it is not held, or the assertion below is vacuous.
                () -> assertTrue(unheld.terrain().hasRise(), "the fixture kerb: " + unheld),
                () -> assertFalse(heldPlan.terrain().hasRise()),
                () -> assertEquals(0.0D, heldPlan.terrain().rise()),
                () -> assertEquals(0.0D, heldPlan.move().deltaY()),
                () -> assertSame(MoveKind.NONE, heldPlan.kind()),
                // And nothing is owed on release, which is the half a withheld permission cannot do for
                // itself: it PRESERVES the three climb numbers, so a frozen absolute target plus a
                // vehicle sinking under the server's own gravity is a whole step height of pop on the
                // step the countdown ends.
                () -> assertFalse(heldPlan.terrain().next().isClimbing()),
                () -> assertEquals(0F, heldPlan.terrain().next().climbRemainingBlocks()),
                () -> assertEquals(0F, heldPlan.terrain().next().climbPerTickBlocks())
        );
    }

    @Test
    void aHeldStepLaunchesNothingOffTheRampItWasClimbing() {
        // A launch is a VELOCITY written into the root's own pending movement, so it is the one thing a
        // zero displacement does not already refuse. It is refused three independent ways: the climb
        // permission, the forgotten grade, and a published speed of exactly zero.
        final VehicleProfile profile = VehicleFixtures.launchProfile(
                VehicleKind.GROUND, VehicleFixtures.launching(0F, 0F, 1F, 4, 1F, 1F));
        final TerrainAttitude onARamp = new TerrainAttitude(
                0F, 0F, 0F, 0F, TerrainAttitude.NO_TARGET, 0F, 0F, 1F);
        final TerrainSample lip = new TerrainSample();
        lip.set(64.0D, 64.0D, false, 0.0D);
        final VehicleState fast = new VehicleState(1F, 0F, 0F);

        final VehicleStepper.Plan unheld = VehicleStepper.plan(fast, RiderIntent.NONE, profile,
                VehicleFixtures.launchSettings(), VehicleStepper.NANOS_PER_TICK, onARamp, lip,
                true, 0F, true, false);
        final VehicleStepper.Plan heldPlan = VehicleStepper.plan(fast, RiderIntent.NONE, profile,
                VehicleFixtures.launchSettings(), VehicleStepper.NANOS_PER_TICK, onARamp, lip,
                true, 0F, true, true);

        assertAll(
                () -> assertTrue(unheld.terrain().hasLaunch(), "the fixture ramp: " + unheld),
                () -> assertFalse(heldPlan.terrain().hasLaunch()),
                () -> assertEquals(0.0D, heldPlan.terrain().launchSpeedBlocksPerTick()),
                () -> assertEquals(0F, heldPlan.terrain().next().ascendingGrade(),
                        "and the belief it would have been computed from is forgotten as well")
        );
    }

    @Test
    void theLeanSettlesTowardLevelRatherThanFreezingWhereTheHoldFoundIt() {
        // A vehicle that is not turning has a roll target of level, and a sled standing on the grid
        // still leaning into a corner it is no longer taking reads as a bug in the model.
        final VehicleProfile snapping = VehicleFixtures.terrainProfile(
                VehicleKind.GROUND, VehicleFixtures.snapping(14F, 0F, 0F, 1F, 4));
        // A blend of a half rather than the snapping one, so the assertion below is about settling
        // rather than about a target: half the remaining gap per tick is exact in binary.
        final VehicleProfile blending = VehicleFixtures.terrainProfile(VehicleKind.GROUND,
                new TerrainResponse(14F, 0F, 0F, 1F, 4, 0.5F));
        final TerrainAttitude leaning = new TerrainAttitude(
                14F, 0F, 0F, 0F, TerrainAttitude.NO_TARGET, 0F, 0F, 0F);

        final VehicleStepper.Plan snapped = VehicleStepper.plan(busy(),
                RiderIntent.ofBits(RiderIntent.LEFT_BIT), snapping, VehicleFixtures.settings(),
                VehicleStepper.NANOS_PER_TICK, leaning, new TerrainSample(), true, 0F, false, true);
        final VehicleStepper.Plan easing = VehicleStepper.plan(busy(),
                RiderIntent.ofBits(RiderIntent.LEFT_BIT), blending, VehicleFixtures.settings(),
                VehicleStepper.NANOS_PER_TICK, leaning, new TerrainSample(), true, 0F, false, true);

        assertAll(
                () -> assertEquals(0F, snapped.terrain().bankDegrees(), EPSILON,
                        "a blend of one snaps, so the target itself is visible"),
                // Settling and not snapping for an ordinary profile: the hold does not teleport the
                // model level, it stops asking it to lean.
                () -> assertTrue(easing.terrain().bankDegrees() < 14F
                                && easing.terrain().bankDegrees() > 0F,
                        "strictly between: " + easing.terrain().bankDegrees())
        );
    }

    @Test
    void theNoseKeepsLyingAlongTheHillsideItIsParkedOn() {
        // The slope pitch is the hillside's, and the hillside has not moved. Only the two fractions the
        // VEHICLE supplies — the yaw rate and the acceleration — go to zero.
        final VehicleProfile profile = VehicleFixtures.terrainProfile(
                VehicleKind.GROUND, VehicleFixtures.snapping(0F, 20F, 0F, 1F, 4));
        final TerrainSample uphill = new TerrainSample();
        uphill.set(64.0D, 64.0D, true, 64.5D, 1.0D, 4.0D);

        final VehicleStepper.Plan plan = VehicleStepper.plan(busy(), RiderIntent.NONE, profile,
                VehicleFixtures.settings(), VehicleStepper.NANOS_PER_TICK, TerrainAttitude.LEVEL,
                uphill, true, 0F, false, true);

        assertEquals(-10F, plan.terrain().pitchDegrees(), EPSILON,
                "half a block over a run of one is half the ceiling, nose up");
    }

    // ------------------------------------------------------------------ what an unheld vehicle pays

    @Test
    void anUnheldStepIsTheOlderArityBitForBit() {
        // The identity value, asserted over a vehicle in the middle of everything rather than over a
        // parked one: travelling, sliding, drifting, hot, mid-boost, in the air, with a climb owed and a
        // grade in hand. Record equality compares every float of every nested value, so this is the
        // bit-for-bit claim and not an approximate one.
        final VehicleProfile profile = VehicleFixtures.heavySteeringProfile(
                VehicleKind.GROUND, VehicleFixtures.snapping(14F, 20F, 6F, 1F, 4));
        final TerrainAttitude carried = new TerrainAttitude(
                9F, -4F, 0.5F, 0.25F, 65.0D, 2F, 0.22F, 0.5F);
        final TerrainSample reading = new TerrainSample();
        reading.set(64.5D, 64.0D, true, 65.0D, 2.0D, 3.0D);

        final VehicleStepper.Plan tenArguments = VehicleStepper.plan(busy(),
                RiderIntent.ofBits(RiderIntent.FORWARD_BIT | RiderIntent.LEFT_BIT
                        | RiderIntent.JUMP_BIT | RiderIntent.SPRINT_BIT),
                profile, VehicleFixtures.hotSettings(), VehicleStepper.NANOS_PER_TICK * 2L,
                carried, reading, true, 0.4F, true);
        final VehicleStepper.Plan elevenArguments = VehicleStepper.plan(busy(),
                RiderIntent.ofBits(RiderIntent.FORWARD_BIT | RiderIntent.LEFT_BIT
                        | RiderIntent.JUMP_BIT | RiderIntent.SPRINT_BIT),
                profile, VehicleFixtures.hotSettings(), VehicleStepper.NANOS_PER_TICK * 2L,
                carried, reading, true, 0.4F, true, false);

        assertAll(
                () -> assertEquals(tenArguments, elevenArguments),
                // And the fixture is not accidentally one a hold would leave alone, which would make the
                // assertion above true for the wrong reason.
                () -> assertNotEquals(tenArguments, VehicleStepper.plan(busy(),
                        RiderIntent.ofBits(RiderIntent.FORWARD_BIT | RiderIntent.LEFT_BIT
                                | RiderIntent.JUMP_BIT | RiderIntent.SPRINT_BIT),
                        profile, VehicleFixtures.hotSettings(), VehicleStepper.NANOS_PER_TICK * 2L,
                        carried, reading, true, 0.4F, true, true))
        );
    }

    // ------------------------------------------------------------------ the plumbing

    private @NotNull VehicleImpl vehicle() {
        return new VehicleImpl(VehicleFixtures.seatedRig(), VehicleFixtures.profile(), this.host,
                this.visual, VehicleSettingsSource.fixed(VehicleFixtures.hotSettings()), this.clock,
                this::log, SeatChartSink.NONE, VehicleSetup.silent(), this::snapshotOf, stopped -> {
                });
    }

    /** A started vehicle with a driver aboard holding forward, stepped until it is really travelling. */
    private @NotNull VehicleImpl driving() {
        final VehicleImpl vehicle = vehicle();
        assertTrue(vehicle.start(), "the fixture host should allow a start");
        // The first step has no elapsed time to difference against, so it only seeds the clock.
        this.host.runOnce();
        assertTrue(vehicle.mount(this.driver));
        this.inputs.put(this.driver, forward());
        step(1);
        assertTrue(vehicle.getState().forwardSpeedBlocksPerTick() > 0F,
                "the fixture has to be travelling for a hold to mean anything");
        this.host.clearJournal();
        return vehicle;
    }

    @Test
    void aHeldVehicleStopsAndWritesNothingToTheRootHoweverHardTheRiderAsks() {
        final VehicleImpl vehicle = driving();

        assertTrue(vehicle.holdStill(true));
        step(1);

        assertAll(
                () -> assertTrue(vehicle.isHeldStill()),
                () -> assertEquals(0F, vehicle.getState().forwardSpeedBlocksPerTick()),
                () -> assertFalse(this.host.rootJournal().contains("moveLocal")),
                () -> assertFalse(this.host.rootJournal().contains("teleport")),
                () -> assertFalse(this.host.rootJournal().stream()
                        .anyMatch(entry -> entry.startsWith("setYaw"))),
                () -> assertFalse(this.host.rootJournal().stream()
                        .anyMatch(entry -> entry.startsWith("launchVertical"))),
                // And the rider is still reported as asking for it, which is the whole of what a hold
                // leaves a consumer: the keys are readable and they move nothing.
                () -> assertEquals(1F, vehicle.getSteering().throttle())
        );
    }

    @Test
    void aHoldIsHonouredByTheNextStepAndNotByTheOneThatIsRunning() {
        // One volatile read per step, taken beside the one configuration read, so a hold asked for now
        // cannot land half way through a step that is already deciding.
        final VehicleImpl vehicle = driving();
        final float travelling = vehicle.getState().forwardSpeedBlocksPerTick();

        vehicle.holdStill(true);

        assertAll(
                () -> assertEquals(travelling, vehicle.getState().forwardSpeedBlocksPerTick(),
                        "nothing has stepped yet, so nothing has been honoured"),
                () -> {
                    step(1);
                    assertEquals(0F, vehicle.getState().forwardSpeedBlocksPerTick());
                }
        );
    }

    @Test
    void releasingTheHoldGivesTheRiderTheVehicleBack() {
        final VehicleImpl vehicle = driving();
        vehicle.holdStill(true);
        step(1);
        assertEquals(0F, vehicle.getState().forwardSpeedBlocksPerTick());

        assertTrue(vehicle.holdStill(false));
        step(1);

        assertAll(
                () -> assertFalse(vehicle.isHeldStill()),
                () -> assertTrue(vehicle.getState().forwardSpeedBlocksPerTick() > 0F,
                        "the countdown ended and the sled is away"),
                () -> assertTrue(this.host.rootJournal().contains("moveLocal"))
        );
    }

    @Test
    void aHoldIsNotAFreezeOfTheRootAndTheFlightIsStillReported() {
        // Gravity is the server's and stays the server's: this layer's promise is only that IT writes
        // nothing. A vehicle held in the air falls, and says so.
        final VehicleImpl vehicle = driving();
        vehicle.holdStill(true);
        this.host.onGround(false);
        step(2);

        assertTrue(vehicle.getAirborneTicks() > 0F,
                "a held vehicle off the ground is in the air, not suspended in it");
    }

    // ------------------------------------------------------------------ what releases it

    @Test
    void theTeardownReleasesTheHold() {
        // So that a handle outliving its vehicle does not report a hold being enforced by a loop that
        // has stopped.
        final VehicleImpl vehicle = driving();
        vehicle.holdStill(true);

        vehicle.despawn();

        assertFalse(vehicle.isHeldStill());
    }

    @Test
    void holdingADespawnedVehicleAnswersFalseEitherWay() {
        // A countdown is entitled to be told that what it was holding has gone, rather than finding out
        // when the grid is empty.
        final VehicleImpl vehicle = driving();
        vehicle.despawn();

        assertAll(
                () -> assertFalse(vehicle.holdStill(true)),
                () -> assertFalse(vehicle.holdStill(false)),
                () -> assertFalse(vehicle.isHeldStill())
        );
    }

    @Test
    void aRelocationReleasesTheHold() {
        // A hold is a statement about where the vehicle is STANDING. Carried across a relocation it
        // would pin the vehicle at a destination the hold never described, so "hold it on the grid"
        // would silently become "hold it wherever anything sends it next".
        final VehicleImpl vehicle = driving();
        assertTrue(vehicle.holdStill(true));

        assertTrue(vehicle.relocate(new Location(this.world, 10.0D, 64.0D, 10.0D, 90F, 0F), true));

        assertFalse(vehicle.isHeldStill(), "hold after sending, not before");
    }

    @Test
    void theDriversSeatEmptyingDoesNotReleaseTheHold() {
        // The asymmetry with the stoke demand, which IS cleared there. A stoke demand is a lever
        // somebody is holding, so it dies with the hand on it; a grid hold predates anybody boarding and
        // outlives them standing up. Released here, a rider stepping off during a countdown would send
        // their own sled down the hill with nobody aboard — and the consumer could not put the hold
        // back, because it never asked for it to be lifted.
        final VehicleImpl vehicle = driving();
        vehicle.holdStill(true);
        step(1);

        assertTrue(vehicle.dismount(this.driver));
        step(1);

        assertAll(
                () -> assertTrue(vehicle.isHeldStill()),
                () -> assertEquals(0F, vehicle.getState().forwardSpeedBlocksPerTick()),
                () -> assertFalse(this.host.rootJournal().contains("moveLocal"))
        );
    }

    // ------------------------------------------------------------------ fixtures

    /** One held step of {@link VehicleFixtures#profile()}, with no terrain to react to. */
    private static @NotNull VehicleStepper.Plan held(
            @NotNull VehicleState state,
            @NotNull RiderIntent intent
    ) {
        return VehicleStepper.plan(state, intent, VehicleFixtures.profile(),
                VehicleFixtures.settings(), VehicleStepper.NANOS_PER_TICK, TerrainAttitude.LEVEL,
                new TerrainSample(), true, 0F, false, true);
    }

    private void log(@NotNull String message, @NotNull Throwable thrown) {
        this.logged.add(thrown);
    }

    private @NotNull InputSnapshot snapshotOf(@NotNull Player rider) {
        return this.inputs.getOrDefault(rider, InputSnapshot.IDLE);
    }

    private void step(double ticks) {
        this.clock.advanceTicks(ticks);
        this.host.runOnce();
    }

    /** A snapshot with the throttle held. */
    private static @NotNull InputSnapshot forward() {
        final InputState state = InputState.of(InputKey.FORWARD);
        return InputSnapshot.ofFlags(state, state, 0L);
    }

    /**
     * A {@link World} that answers its own identity and nothing else.
     *
     * <p>{@code VehicleRelocateTest}'s own stub, for the one relocation this suite performs: a
     * {@link Location} needs a non-null world to have one at all, and the only thing this layer asks a
     * world is which one it is.
     */
    private static @NotNull World stubWorld() {
        final UUID identity = UUID.randomUUID();
        return (World) Proxy.newProxyInstance(
                VehicleHoldStillTest.class.getClassLoader(),
                new Class<?>[]{World.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getUID" -> identity;
                    case "getName" -> "stub-" + identity;
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "StubWorld[" + identity + ']';
                    default -> throw new AssertionError("A relocation read " + method.getName()
                            + " off the world");
                });
    }
}
