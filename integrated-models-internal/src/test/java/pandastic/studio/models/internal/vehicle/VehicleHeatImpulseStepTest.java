package pandastic.studio.models.internal.vehicle;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.input.InputSnapshot;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code Vehicle.addHeat}: the accumulation, the once-per-step drain, and the three things that consume a
 * delivery without honouring it.
 *
 * <h2>Why this suite exists even though the arithmetic is pinned in the api</h2>
 * For {@code VehicleStokeTest}'s reason, and one more. The law's half — what an impulse does to the heat
 * and to the published rate — is {@code VehicleHeatImpulseTest}'s, over a pure function. What is pinned
 * here is the thread of plumbing between a published setter callable from anywhere and the solver's
 * seventh argument, and in particular the three properties a pure test structurally cannot see: that two
 * deliveries between two steps <strong>both</strong> arrive, that one delivery is honoured <strong>once
 * </strong>, and that a held step throws it away rather than banking it for the release.
 *
 * <h2>The fixture's furnace earns and loses nothing on purpose</h2>
 * {@code VehicleHeatImpulseTest} states the argument: a motor whose four driving-action rates are zero
 * commands a rate of exactly {@code 0F} at every steering, so the heat after a step is exactly the heat
 * before plus whatever was delivered. Every assertion below is therefore about the plumbing rather than
 * about a gain nobody wrote.
 */
class VehicleHeatImpulseStepTest {

    private static final float EPSILON = 1.0E-5F;

    private final FakeVehicleHost host = new FakeVehicleHost();

    private final FakeVehicleVisual visual = new FakeVehicleVisual(this.host.sharedJournal())
            .locators(VehicleFixtures.seatedLocators());

    private final VehicleFixtures.SteppableClock clock = new VehicleFixtures.SteppableClock();
    private final List<Throwable> logged = new ArrayList<>();
    private final Map<Player, InputSnapshot> inputs = new HashMap<>();

    private final Player driver = StubPlayer.named("driver");

    /** A furnace that earns and loses nothing, so a step moves the heat by exactly what was delivered. */
    private static @NotNull VehicleProfile inertFurnaceSled() {
        return VehicleProfile.builder(VehicleFixtures.HOT_VEHICLE_BOUNDS)
                .forwardSpeed(1F)
                .reverseSpeed(0.5F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .motor(MotorResponse.builder()
                        .speedMultiplier(1.5F)
                        .torqueMultiplier(2F)
                        .build())
                .build();
    }

    /** The same, with a hand lever instead of an automatic furnace. */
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
    void aDeliveryReachesTheSolverOnTheNextStep() {
        // One step of lag, which is the price of draining it exactly once per step beside the one
        // configuration read and the hold.
        final VehicleImpl vehicle = primed(inertFurnaceSled());

        assertTrue(vehicle.addHeat(0.5F));

        assertAll(
                () -> assertEquals(0F, vehicle.getState().heat(),
                        "nothing has stepped yet, so nothing has been honoured"),
                () -> {
                    step(1);
                    assertEquals(0.5F, vehicle.getState().heat(), EPSILON);
                }
        );
    }

    @Test
    void twoDeliveriesBetweenTwoStepsBothArrive() {
        // THE property a volatile field could not have: last-write-wins would deliver 0.3 and silently
        // throw 0.2 away. Two crews chilling one victim in the same step, or a crew boosting while a rival
        // chills them, is an ordinary outcome in a race.
        final VehicleImpl vehicle = primed(inertFurnaceSled());

        assertTrue(vehicle.addHeat(0.2F));
        assertTrue(vehicle.addHeat(0.3F));
        step(1);

        assertEquals(0.5F, vehicle.getState().heat(), EPSILON);
    }

    @Test
    void equalAndOppositeDeliveriesCancel() {
        final VehicleImpl vehicle = primed(inertFurnaceSled());
        assertTrue(vehicle.addHeat(0.6F));
        step(1);
        assertEquals(0.6F, vehicle.getState().heat(), EPSILON);

        assertTrue(vehicle.addHeat(0.4F));
        assertTrue(vehicle.addHeat(-0.4F));
        step(1);

        assertEquals(0.6F, vehicle.getState().heat(), EPSILON);
    }

    @Test
    void oneDeliveryIsHonouredExactlyOnce() {
        // A drain rather than a read. Left in place, a delivery would be applied again on every step for
        // ever, which on this fixture's furnace — which neither earns nor loses — would be a vehicle
        // marching to the rail off one item.
        final VehicleImpl vehicle = primed(inertFurnaceSled());

        assertTrue(vehicle.addHeat(0.25F));
        step(1);
        step(1);
        step(1);

        assertEquals(0.25F, vehicle.getState().heat(), EPSILON);
    }

    @Test
    void theWholeDeliveryReachesThePublishedRate() {
        // What makes a chill visible on the victim's gauge on the step it lands, and the defect this
        // project has already shipped once on the boost's own impulse.
        final VehicleImpl vehicle = primed(inertFurnaceSled());

        assertTrue(vehicle.addHeat(-0.4F));
        assertTrue(vehicle.addHeat(0.9F));
        step(1);

        assertEquals(0.5F, vehicle.getState().heatRatePerTick(), EPSILON);
    }

    @Test
    void aManualFurnaceHonoursADeliveryToo() {
        // Not a documented no-op on either transmission, which is the one place this seam differs from
        // stokeMotor: a commanded LEVEL has nothing to mean on an automatic furnace, while a DELIVERY has
        // an unambiguous meaning on every furnace there is. The blend of one reclaims it next step, which
        // is this fixture saying so rather than a bug.
        final VehicleImpl vehicle = primed(locomotive());

        assertTrue(vehicle.addHeat(0.5F));
        step(1);
        assertEquals(0.5F, vehicle.getState().heat(), EPSILON);

        step(1);
        assertEquals(0F, vehicle.getState().heat(), EPSILON,
                "and the blend takes it back to the commanded zero");
    }

    // ------------------------------------------------------------------ the two refusals

    @Test
    void aVehicleWithNoFurnaceRefusesAndStaysCold() {
        // The groundLaunchEfficiency argument: a plugin that shipped a cart with no motor did not ask for
        // a third plugin to be able to heat it. A reference comparison against MotorResponse.NONE, so
        // adding a component to that record cannot change the answer.
        final VehicleImpl vehicle = primed(VehicleFixtures.profile());

        assertAll(
                () -> assertFalse(vehicle.addHeat(0.5F)),
                () -> {
                    step(1);
                    assertEquals(0F, vehicle.getState().heat());
                }
        );
    }

    @Test
    void aTornDownVehicleRefuses() {
        // A race plugin feeding a wreck is told now rather than when the grid is empty.
        final VehicleImpl vehicle = primed(inertFurnaceSled());
        vehicle.despawn();

        assertFalse(vehicle.addHeat(0.5F));
    }

    @Test
    void aNonFiniteDeliveryIsRefusedAtTheCallerRatherThanInAStep() {
        // Checked before either of the two conditions that answer false, because a number that is not a
        // number is a bug in the caller's arithmetic whatever the vehicle is.
        final VehicleImpl vehicle = primed(inertFurnaceSled());

        assertAll(
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> vehicle.addHeat(Float.NaN)).getMessage().contains("finite")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> vehicle.addHeat(Float.NEGATIVE_INFINITY)).getMessage().contains("finite")),
                () -> {
                    step(1);
                    assertEquals(0F, vehicle.getState().heat(), "and nothing reached the step");
                }
        );
    }

    @Test
    void aMotorlessVehicleIsRefusedWithoutTheArithmeticEverRunning() {
        // The finiteness still throws for it, which is the ordering this test pins: a caller whose
        // delivery was going to be refused anyway is still told that the figure it computed is not one.
        final VehicleImpl vehicle = primed(VehicleFixtures.profile());

        assertThrows(IllegalArgumentException.class, () -> vehicle.addHeat(Float.NaN));
    }

    // ------------------------------------------------------------------ what consumes it unhonoured

    @Test
    void aHeldStepDiscardsTheDeliveryRatherThanBankingIt() {
        // The hold's own doctrine: it REPLACES the motor law with rest, so there is nothing in a held step
        // for an impulse to be applied by. Carrying it over would make it a latch firing on whichever step
        // the hold happened to lift, which is the shape this layer refuses everywhere.
        final VehicleImpl vehicle = primed(inertFurnaceSled());
        assertTrue(vehicle.holdStill(true));

        assertTrue(vehicle.addHeat(0.5F), "accepted: the hold is not part of that answer");
        step(1);
        assertEquals(0F, vehicle.getState().heat(), "a held step publishes rest, which keeps the heat");

        assertTrue(vehicle.holdStill(false));
        step(1);

        assertEquals(0F, vehicle.getState().heat(),
                "and the release owes nothing: the delivery was consumed by the held step");
    }

    @Test
    void theDriversSeatEmptyingDoesNotDiscardADelivery() {
        // The third member of the family stokeMotor and holdStill are the other two of. A lever dies with
        // the hand on it; a grid hold outlives a rider standing up; a delivery has already happened and
        // cannot go stale, so a partner standing up a tick after somebody ate something must not throw
        // that item away.
        final VehicleImpl vehicle = primed(inertFurnaceSled());
        assertTrue(vehicle.mount(this.driver));

        assertTrue(vehicle.addHeat(0.5F));
        assertTrue(vehicle.dismount(this.driver));
        step(1);

        assertEquals(0.5F, vehicle.getState().heat(), EPSILON);
    }
}
