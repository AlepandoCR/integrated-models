package pandastic.studio.models.internal.vehicle;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.input.InputKey;
import pandastic.studio.models.api.input.InputSnapshot;
import pandastic.studio.models.api.input.InputState;
import pandastic.studio.models.api.vehicle.MotorResponse;
import pandastic.studio.models.api.vehicle.MotorTransmission;
import pandastic.studio.models.api.vehicle.VehicleProfile;
import pandastic.studio.models.api.vehicle.VehicleSetup;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code Vehicle.stokeMotor}: the volatile write, the once-per-step read, and the clear that stops a
 * fireman who stood up leaving the firebox commanded for ever.
 *
 * <h2>Why this suite exists even though the motor law is tested in the api</h2>
 * Because the law was <strong>complete and unreachable</strong> until this step. {@code MANUAL} blends
 * toward a commanded fraction and nothing in the engine commanded one, so a manual vehicle's heat blended
 * toward zero whatever a consumer did. What is pinned here is the thread of plumbing between the
 * published setter and the solver's fifth argument, which is the half no pure test can see.
 */
class VehicleStokeTest {

    private static final float EPSILON = 1.0E-5F;

    private final FakeVehicleHost host = new FakeVehicleHost();

    private final FakeVehicleVisual visual = new FakeVehicleVisual(this.host.sharedJournal())
            .locators(VehicleFixtures.seatedLocators());

    private final VehicleFixtures.SteppableClock clock = new VehicleFixtures.SteppableClock();
    private final List<Throwable> logged = new ArrayList<>();
    private final Map<Player, InputSnapshot> inputs = new HashMap<>();

    private final Player fireman = StubPlayer.named("fireman");

    /**
     * A locomotive: manual transmission, none of the four driving-action rates, and a blend of exactly
     * one so the commanded fraction arrives in a single step.
     *
     * <p>A blend of one is the identity — it snaps — which is the only setting under which an assertion
     * about the heat is an assertion about the plumbing rather than about the blend.
     */
    private static @NotNull VehicleProfile locomotive() {
        return VehicleProfile.builder(VehicleFixtures.HOT_VEHICLE_BOUNDS)
                .forwardSpeed(1F)
                .reverseSpeed(0.5F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .motor(MotorResponse.builder()
                        .transmission(MotorTransmission.MANUAL)
                        .manualHeatBlend(1F)
                        .speedMultiplier(1.5F)
                        .torqueMultiplier(2F)
                        .build())
                .build();
    }

    /** The shipped shape: automatic, so the commanded fraction is ignored outright. */
    private static @NotNull VehicleProfile sled() {
        return VehicleProfile.builder(VehicleFixtures.HOT_VEHICLE_BOUNDS)
                .forwardSpeed(1F)
                .reverseSpeed(0.5F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .motor(MotorResponse.builder()
                        .throttleHeat(0.004F)
                        .coastCool(0.002F)
                        .speedMultiplier(1.5F)
                        .torqueMultiplier(2F)
                        .build())
                .build();
    }

    private @NotNull VehicleImpl vehicle(@NotNull VehicleProfile profile) {
        return new VehicleImpl(VehicleFixtures.seatedRig(), profile, this.host, this.visual,
                VehicleSettingsSource.fixed(VehicleFixtures.hotSettings()), this.clock, this::log,
                SeatChartSink.NONE, VehicleSetup.silent(), this::snapshotOf, stopped -> {
                });
    }

    private @NotNull VehicleImpl primed(@NotNull VehicleProfile profile) {
        final VehicleImpl vehicle = vehicle(profile);
        assertTrue(vehicle.start(), "the fixture host should allow a start");
        this.host.runOnce();
        return vehicle;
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

    // ------------------------------------------------------------------ the thread of plumbing

    @Test
    void aCommandedFractionReachesTheSolverOnTheNextStep() {
        // One step of lag, which on a shovel is invisible, and which is the price of reading the demand
        // exactly once per step beside the one configuration read.
        final VehicleImpl vehicle = primed(locomotive());

        vehicle.stokeMotor(0.6F);

        assertAll(
                () -> assertEquals(0F, vehicle.getState().heat(),
                        "nothing has stepped yet, so nothing has been honoured"),
                () -> {
                    step(1);
                    assertEquals(0.6F, vehicle.getState().heat(), EPSILON);
                }
        );
    }

    @Test
    void theLastValueWrittenBeforeAStepIsTheOneThatStepHonours() {
        // A volatile write, so several from another thread between two steps collapse to the last one.
        // That is the right behaviour for a demand: it is a level, not an event.
        final VehicleImpl vehicle = primed(locomotive());

        vehicle.stokeMotor(0.2F);
        vehicle.stokeMotor(0.9F);
        vehicle.stokeMotor(0.45F);
        step(1);

        assertEquals(0.45F, vehicle.getState().heat(), EPSILON);
    }

    @Test
    void aFractionOutsideTheUnitIntervalIsClampedByTheLawRatherThanRefused() {
        // A consumer integrating its own boiler should not have to clamp twice, and the law clamps the
        // target before it blends.
        final VehicleImpl vehicle = primed(locomotive());

        vehicle.stokeMotor(5F);
        step(1);
        assertEquals(1F, vehicle.getState().heat(), EPSILON);

        vehicle.stokeMotor(-5F);
        step(1);
        assertEquals(0F, vehicle.getState().heat(), EPSILON);
    }

    @Test
    void aNonFiniteFractionIsRefusedAtTheCallerRatherThanInAStep() {
        final VehicleImpl vehicle = primed(locomotive());

        assertAll(
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> vehicle.stokeMotor(Float.NaN)).getMessage().contains("finite")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> vehicle.stokeMotor(Float.POSITIVE_INFINITY)).getMessage()
                        .contains("finite")),
                () -> {
                    step(1);
                    assertEquals(0F, vehicle.getState().heat(),
                            "and nothing reached the step");
                }
        );
    }

    @Test
    void anUnstokedManualFurnaceGoesOut() {
        // Zero is the identity the eight-argument plan supplies, and it is the honest reading: a furnace
        // nobody shovels for goes out.
        final VehicleImpl vehicle = primed(locomotive());
        vehicle.stokeMotor(1F);
        step(1);
        assertEquals(1F, vehicle.getState().heat(), EPSILON);

        vehicle.stokeMotor(0F);
        step(1);

        assertEquals(0F, vehicle.getState().heat(), EPSILON);
    }

    // ------------------------------------------------------------------ the documented no-op

    @Test
    void stokingAnAutomaticMotorIsANoOpAndTheDrivingActionsStillHeatIt() {
        // The Vehicle.setRotation shape: documented rather than thrown, because an automatic furnace is
        // heated by the throttle and the drift and there is nothing for a caller to command.
        final VehicleImpl vehicle = primed(sled());
        assertTrue(vehicle.mount(this.fireman));
        this.inputs.put(this.fireman, forward());

        vehicle.stokeMotor(1F);
        step(1);

        assertAll(
                () -> assertEquals(0.004F, vehicle.getState().heat(), EPSILON,
                        "one tick of throttle, not the whole gauge the caller asked for"),
                () -> assertEquals(0.004F, vehicle.getState().heatRatePerTick(), EPSILON)
        );
    }

    @Test
    void stokingAVehicleWithNoMotorAtAllChangesNothing() {
        final VehicleImpl vehicle = primed(VehicleFixtures.profile());

        vehicle.stokeMotor(1F);
        step(1);

        assertEquals(0F, vehicle.getState().heat());
    }

    // ------------------------------------------------------------------ the clear

    @Test
    void theEngineClearsTheDemandWhenTheDriversSeatEmpties() {
        // The lesson a held bone paid for: a fireman who stands up would otherwise leave the firebox
        // commanded at whatever they last asked for, for the rest of the vehicle's life — a vehicle
        // abandoned at full heat for ever. Done in the engine because the consumer is exactly the party
        // that cannot be relied on to do it.
        final VehicleImpl vehicle = primed(locomotive());
        assertTrue(vehicle.mount(this.fireman));
        vehicle.stokeMotor(1F);
        step(1);
        assertEquals(1F, vehicle.getState().heat(), EPSILON);

        assertTrue(vehicle.dismount(this.fireman));
        step(1);

        assertEquals(0F, vehicle.getState().heat(), EPSILON);
    }

    @Test
    void aPassengerLeavingDoesNotClearTheDemand() {
        // The driver's seat is the one the demand belongs to, because it is the one whose emptying means
        // nobody is operating the vehicle. A passenger getting off a locomotive is not the fireman.
        final VehicleImpl vehicle = primed(locomotive());
        final Player passenger = StubPlayer.named("passenger");
        assertTrue(vehicle.mount(this.fireman), "the driver's seat");
        assertTrue(vehicle.mount(passenger));
        vehicle.stokeMotor(0.7F);
        step(1);

        assertTrue(vehicle.dismount(passenger));
        step(1);

        assertEquals(0.7F, vehicle.getState().heat(), EPSILON);
    }

    @Test
    void theDemandIsClearedWhenTheVehicleIsTornDown() {
        // So that a handle a consumer still holds cannot be fed a demand nothing will ever read.
        final VehicleImpl vehicle = primed(locomotive());
        vehicle.stokeMotor(1F);
        step(1);

        vehicle.despawn();

        assertEquals(0F, vehicle.getState().heat(),
                "the published state of a torn-down vehicle describes one that has stopped");
    }

    /** A snapshot with the throttle held, which is what heats an automatic furnace. */
    private static @NotNull InputSnapshot forward() {
        final InputState state = InputState.of(InputKey.FORWARD);
        return InputSnapshot.ofFlags(state, state, 0L);
    }
}
