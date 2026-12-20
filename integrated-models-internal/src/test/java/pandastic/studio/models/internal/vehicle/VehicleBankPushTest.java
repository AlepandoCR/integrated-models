package pandastic.studio.models.internal.vehicle;

import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.RiderIntent;
import pandastic.studio.models.api.vehicle.TerrainResponse;
import pandastic.studio.models.api.vehicle.VehicleKind;
import pandastic.studio.models.api.vehicle.VehicleProfile;
import pandastic.studio.models.internal.model.ModelManagerImpl;
import pandastic.studio.models.internal.sim.SimulationLogger;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The emission gate on the bank, which is the half of the attitude the renderer's own rotation cannot
 * carry.
 *
 * <h2>The defect this suite exists for</h2>
 * {@code VehicleImpl#pushRotation} compared the pitch and the yaw and not the roll. Both comparisons are
 * {@code TerrainSolver#isVisiblyDifferent}, which is a rotation-byte question — correct for those two,
 * because the protocol packs them into one byte each. The roll does not travel there at all: it goes
 * through the pose sink's per-bone quaternions, where it is a float. So a step on which only the bank had
 * moved returned before pushing anything, and the bank never reached the visual on exactly the steps it
 * was the only thing that had changed.
 *
 * <p>Those steps are not an edge case. A vehicle sliding sideways on flat ground has a constant heading
 * and a constant pitch and a bank that is still building; a vehicle coming out of a turn has a bank that
 * is still unwinding after its heading has settled. Under the old gate the first never leaned and the
 * second stayed leaning.
 *
 * <p>{@link VehicleTerrainStepTest} owns the rest of the push — the first-push rule, the ordering against
 * the seat follow, and the pitch and yaw half of the gate, including the fact that an unchanged step is
 * still worth no packet at all.
 */
class VehicleBankPushTest {

    private static final float EPSILON = 1.0E-5F;

    /** The surface the scripted vehicle slides across. */
    private static final double GROUND_Y = 64.0D;

    /**
     * A response that banks and does nothing else, which is what isolates the roll.
     *
     * <p>No slope term and no acceleration term, so the pitch stays at zero through every step below and
     * a push can only have been provoked by the roll. It snaps, so the angle a step produces is the angle
     * the ceiling and the input describe rather than also a statement about the blend.
     */
    private static final TerrainResponse BANKING_ONLY =
            VehicleFixtures.snapping(20F, 0F, 0F, 0F, 4);

    private final FakeVehicleHost host = new FakeVehicleHost();
    private final FakeVehicleVisual visual =
            new FakeVehicleVisual(this.host.sharedJournal()).locators(VehicleFixtures.locators());
    private final VehicleFixtures.SteppableClock clock = new VehicleFixtures.SteppableClock();
    private final List<Throwable> logged = new ArrayList<>();
    private final AtomicInteger stoppedCount = new AtomicInteger();

    @Test
    void aStepOnWhichOnlyTheBankMovedStillPushesTheRotation() {
        // Flat ground, constant heading, a slide to the left. The pitch and the yaw are the same two
        // numbers they were last step; the bank is not. Under the old gate this step pushed nothing.
        this.host.at(0D, GROUND_Y, 0D, 0F).terrain(GROUND_Y, GROUND_Y)
                .holding(RiderIntent.ofBits(RiderIntent.LEFT_BIT));
        seat(primed(strafing()));
        this.visual.clearRotations();

        this.clock.advanceTicks(1);
        this.host.runOnce();

        assertAll(
                () -> assertEquals(1, this.visual.rotationCount(),
                        "a bank that moved on its own has to reach the visual"),
                () -> assertEquals(0F, this.visual.pitchDegrees(), EPSILON,
                        "nothing pitched it, so the pitch cannot be what provoked the push"),
                () -> assertEquals(0F, this.visual.yawDegrees(), EPSILON,
                        "and neither did the heading move"),
                () -> assertNotEquals(0F, this.visual.rollDegrees(),
                        "the roll is the component that changed"),
                () -> assertTrue(this.visual.rollDegrees() < 0F,
                        "sliding to its left leans it left, and left side down is negative under this"
                                + " project's sign: was " + this.visual.rollDegrees()));
    }

    @Test
    void aBankThatUnwindsBackToLevelIsPushedToo() {
        // The worse direction. A model that is told to bank and never told to stop stays banked forever,
        // and nothing upstream can notice: the solver has already blended the angle back to zero, so
        // every reading inside this plugin says level while the client is still showing a lean.
        this.host.at(0D, GROUND_Y, 0D, 0F).terrain(GROUND_Y, GROUND_Y)
                .holding(RiderIntent.ofBits(RiderIntent.LEFT_BIT));
        seat(primed(strafing()));
        this.visual.clearRotations();

        this.clock.advanceTicks(1);
        this.host.runOnce();
        final float banked = this.visual.rollDegrees();

        // The rider lets go. The slide decays, so the bank target comes back toward level.
        this.host.holding(RiderIntent.NONE);
        this.visual.clearRotations();
        this.clock.advanceTicks(1);
        this.host.runOnce();

        assertAll(
                () -> assertNotEquals(0F, banked, "the vehicle has to have been banked to begin with"),
                () -> assertEquals(1, this.visual.rotationCount(),
                        "levelling out is a rotation the client has to be told about"),
                () -> assertTrue(Math.abs(this.visual.rollDegrees()) < Math.abs(banked),
                        "and the bank is unwinding toward level: " + this.visual.rollDegrees()
                                + " against " + banked));
    }

    @Test
    void aStepWithNothingMovingAtAllIsStillWorthNoPacket() {
        // The gate is still a gate. Adding the roll to it must not turn every step into a push, which is
        // what comparing it against nothing would have done.
        this.host.at(0D, GROUND_Y, 0D, 0F).terrain(GROUND_Y, GROUND_Y);
        primed(strafing());

        this.clock.advanceTicks(1);
        this.host.runOnce();
        this.clock.advanceTicks(1);
        this.host.runOnce();

        assertAll(
                () -> assertEquals(0, this.visual.rotationCount(),
                        "a parked vehicle on flat ground has nothing to say"),
                () -> assertEquals(0F, this.visual.rollDegrees(), EPSILON));
    }

    @Test
    void anInertVehicleStillTakesOverNoRotationAtAll() {
        // The compatibility claim, re-checked on this path: a vehicle whose terrain response says
        // nothing must not push a roll either, because taking over the body rotation at all replaces the
        // renderer's own smoothing with the value it already had.
        primed(VehicleFixtures.strafingProfile());
        this.clock.advanceTicks(3);
        this.host.runOnce();

        assertEquals(0, this.visual.rotationCount());
    }

    @Test
    void aProfileThatLeansOnlyWhileDriftingIsNotInert() {
        // THE silent-failure trap of the whole drift feature. VehicleImpl computes terrainActive ONCE,
        // from TerrainResponse#isInert, and gates every rotation push on it for the life of the vehicle.
        // A response with a zero ordinary bank and a real drift one would have been judged inert and
        // would have pushed not one float, with nothing anywhere to point at.
        final TerrainResponse driftOnly =
                new TerrainResponse(0F, 0F, 0F, 0F, 1, 1F, 24F, 1F, 0F, 0);
        final VehicleProfile profile = VehicleProfile.builder(VehicleFixtures.VEHICLE_BOUNDS)
                .forwardSpeed(1F).acceleration(0.25F).braking(0.5F).friction(0.5F).turnRate(10F)
                .driftTurn(2F)
                .kind(VehicleKind.GROUND)
                .terrain(driftOnly)
                .build();

        this.host.at(0D, GROUND_Y, 0D, 0F).terrain(GROUND_Y, GROUND_Y)
                // Forward, right and space: the drift combination.
                .holding(RiderIntent.ofBits(RiderIntent.FORWARD_BIT | RiderIntent.RIGHT_BIT
                        | RiderIntent.JUMP_BIT));
        seat(primed(profile));
        this.visual.clearRotations();

        // Two steps: the first gets the vehicle above the (zero) gate and turning, the second is the one
        // with a drift established going into it.
        this.clock.advanceTicks(1);
        this.host.runOnce();
        this.clock.advanceTicks(1);
        this.host.runOnce();

        assertAll(
                () -> assertTrue(profile.drifts()),
                () -> assertTrue(this.visual.rotationCount() > 0,
                        "a drift-only lean has to reach the visual"),
                () -> assertTrue(this.visual.rollDegrees() > 0F,
                        "turning right leans the right side down: was " + this.visual.rollDegrees()));
    }

    @Test
    void aDriftLeansFurtherThanTheSameCornerWithoutIt() {
        // End to end through the real vehicle, which is where the three selections in TerrainSolver and
        // the single-writer push meet. The same corner, the same speed, the same ground — one with space
        // held and one without.
        final float cornering = rollAfterTwoCorneringSteps(
                RiderIntent.ofBits(RiderIntent.FORWARD_BIT | RiderIntent.RIGHT_BIT));
        final float drifting = rollAfterTwoCorneringSteps(
                RiderIntent.ofBits(RiderIntent.FORWARD_BIT | RiderIntent.RIGHT_BIT
                        | RiderIntent.JUMP_BIT));

        assertAll(
                () -> assertTrue(cornering > 0F, "the ordinary corner leans: " + cornering),
                () -> assertTrue(drifting > cornering,
                        "and the drift leans further: " + drifting + " against " + cornering)
        );
    }

    /**
     * The roll after two steps of {@code holding}, on a fresh vehicle that both leans and drifts.
     *
     * <p>Two steps rather than one because the first is the step the drift <em>starts</em> on, and the
     * comparison wanted here is between two established states rather than between an entry and a corner.
     */
    private float rollAfterTwoCorneringSteps(RiderIntent holding) {
        final FakeVehicleHost freshHost = new FakeVehicleHost();
        final FakeVehicleVisual freshVisual = new FakeVehicleVisual(freshHost.sharedJournal())
                .locators(VehicleFixtures.locators());
        final VehicleFixtures.SteppableClock freshClock = new VehicleFixtures.SteppableClock();

        // Fourteen degrees of ordinary lean against twenty-eight of drift, both snapping so the answer is
        // the target rather than a statement about two blends.
        final TerrainResponse both =
                new TerrainResponse(14F, 0F, 0F, 0F, 1, 1F, 28F, 1F, 0F, 0);
        final VehicleProfile profile = VehicleProfile.builder(VehicleFixtures.VEHICLE_BOUNDS)
                .forwardSpeed(1F).acceleration(0.25F).braking(0.5F).friction(0.5F).turnRate(10F)
                .driftTurn(2F)
                .kind(VehicleKind.GROUND)
                .terrain(both)
                .build();

        freshHost.at(0D, GROUND_Y, 0D, 0F).terrain(GROUND_Y, GROUND_Y).holding(holding);
        final VehicleImpl vehicle = new VehicleImpl(VehicleFixtures.rig(), profile, freshHost,
                freshVisual, VehicleSettingsSource.fixed(VehicleFixtures.settings()), freshClock,
                (message, thrown) -> this.logged.add(thrown), SeatChartSink.NONE,
                stopped -> this.stoppedCount.incrementAndGet());
        assertTrue(vehicle.start());
        freshHost.runOnce();
        assertTrue(vehicle.board(StubPlayer.named("driver")).isAboard());

        freshClock.advanceTicks(1);
        freshHost.runOnce();
        freshClock.advanceTicks(1);
        freshHost.runOnce();
        return freshVisual.rollDegrees();
    }

    private static VehicleProfile strafing() {
        return VehicleFixtures.strafingTerrainProfile(VehicleKind.GROUND, BANKING_ONLY);
    }

    /** A started vehicle whose clock has been seeded by one step at zero elapsed time. */
    private VehicleImpl primed(VehicleProfile profile) {
        final VehicleImpl vehicle = new VehicleImpl(VehicleFixtures.rig(), profile, this.host,
                this.visual, VehicleSettingsSource.fixed(VehicleFixtures.settings()), this.clock,
                (message, thrown) -> this.logged.add(thrown), SeatChartSink.NONE,
                stopped -> this.stoppedCount.incrementAndGet());
        assertTrue(vehicle.start(), "the fixture host should allow a start");
        this.host.runOnce();
        this.host.clearJournal();
        this.visual.clearRotations();
        return vehicle;
    }

    /** Puts somebody in the driver's seat, so the control step has an intent to read. */
    private static VehicleImpl seat(VehicleImpl vehicle) {
        assertTrue(vehicle.board(StubPlayer.named("driver")).isAboard(),
                "the fixture rig declares a driver's seat on a locator the fixture model has");
        return vehicle;
    }
}
