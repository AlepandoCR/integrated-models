package pandastic.studio.models.internal.vehicle;

import org.bukkit.entity.AbstractHorse;
import org.bukkit.entity.Boat;
import org.bukkit.entity.ChestBoat;
import org.bukkit.entity.Camel;
import org.bukkit.entity.Entity;
import org.bukkit.entity.HappyGhast;
import org.bukkit.entity.Llama;
import org.bukkit.entity.Pig;
import org.bukkit.entity.Strider;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.ControlScheme;
import pandastic.studio.models.api.vehicle.MotorResponse;
import pandastic.studio.models.api.vehicle.Vehicle;
import pandastic.studio.models.api.vehicle.VehicleProfile;
import pandastic.studio.models.internal.model.ModelManagerImpl;
import pandastic.studio.models.internal.sim.SimulationLogger;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the binder refuses, in which order, and what it remembers so that shutdown can reach it.
 *
 * <p>The registry is not bookkeeping for its own sake: an entity-scheduled repeating task is never
 * cancelled for a plugin on disable, so a control loop whose handle was dropped keeps writing positions
 * after the plugin's classloader has been closed. That is the failure this class exists to make
 * impossible, and {@link #despawnAllStopsEveryVehicle()} is the assertion that holds it to it.
 */
class VehicleBinderImplTest {

    private final FakeVehicleHost host = new FakeVehicleHost();
    private final FakeVehicleVisual visual = new FakeVehicleVisual(this.host.sharedJournal());
    private final VehicleFixtures.SteppableClock clock = new VehicleFixtures.SteppableClock();

    /** The published registry, which a create has to fill and a teardown has to empty. */
    private final ModelManagerImpl registry = new ModelManagerImpl();

    private VehicleBinderImpl binder() {
        return new VehicleBinderImpl(root -> this.host, (rig, root) -> this.visual,
                VehicleSettingsSource.fixed(VehicleFixtures.settings()), this.clock,
                SimulationLogger.DISCARDING, SeatChartSink.NONE, this.registry);
    }

    // ------------------------------------------------------------------ the authority refusal

    @Test
    void everyRootTheServerWouldHandToTheClientIsRefusedByType() {
        // Over-inclusion costs a refusal for an entity that would have worked; under-inclusion costs
        // rubber-banding that looks like a network fault. So each of these is asserted individually
        // rather than through one representative, because the list is the kind of thing that loses an
        // entry in a refactor.
        final List<Class<? extends Entity>> steered = List.of(
                AbstractHorse.class, Camel.class, Llama.class, Boat.class, ChestBoat.class,
                Pig.class, Strider.class, HappyGhast.class);

        assertAll(steered.stream().map(type -> () -> assertTrue(
                ClientSteeredRoots.isKnownClientSteered(StubEntity.of(type)),
                () -> type.getSimpleName() + " is client-steered and must not be a vehicle root")));
    }

    @Test
    void aPlainEntityIsAcceptableAsARoot() {
        assertFalse(ClientSteeredRoots.isKnownClientSteered(StubEntity.plain()));
    }

    @Test
    void creatingOnAClientSteeredRootIsRefusedWithAnExplanation() {
        final VehicleBinderImpl binder = binder();

        final IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> binder.create(VehicleFixtures.rig(), VehicleFixtures.profile(),
                        StubEntity.of(Pig.class)));

        assertAll(
                () -> assertTrue(thrown.getMessage().contains("controlling passenger")),
                () -> assertEquals(0, binder.size()),
                () -> assertEquals(List.of(), this.host.journal(),
                        "the refusal must come before anything is spawned")
        );
    }

    // ------------------------------------------------------------------ the other refusals

    @Test
    void aProfileOutsideTheOperatorsBoundsIsRefusedFirst() {
        // Pure, so it costs nothing to do first, and it names the component. Asserted to happen before
        // the thread check by refusing both at once and expecting the profile's complaint.
        this.host.owned(false);
        final VehicleProfile tooFast = VehicleProfile.withoutTerrain(
                50F, 0F, 0F, 0.5F, 0.5F, 0F, 1F, 1F, ControlScheme.TURNING);

        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> binder().create(VehicleFixtures.rig(), tooFast, StubEntity.plain()))
                .getMessage().contains("maxSpeedBlocksPerTick"));
    }

    @Test
    void creatingFromAForeignThreadIsRefusedBeforeAnythingIsSpawned() {
        this.host.owned(false);
        final VehicleBinderImpl binder = binder();

        assertAll(
                () -> assertTrue(assertThrows(IllegalStateException.class,
                        () -> binder.create(VehicleFixtures.rig(), VehicleFixtures.profile(),
                                StubEntity.plain())).getMessage().contains("thread")),
                () -> assertEquals(List.of(), this.host.journal()),
                () -> assertEquals(0, binder.size())
        );
    }

    @Test
    void aRigThatCannotBeBoundFailsBeforeAnythingIsScheduled() {
        final VehicleBinderImpl binder = new VehicleBinderImpl(root -> this.host,
                (rig, root) -> {
                    throw new IllegalStateException("bones 'wheel_left', 'wheel_right' not found");
                },
                VehicleSettingsSource.fixed(VehicleFixtures.settings()), this.clock,
                SimulationLogger.DISCARDING, SeatChartSink.NONE, this.registry);

        assertAll(
                () -> assertTrue(assertThrows(IllegalStateException.class,
                        () -> binder.create(VehicleFixtures.rig(), VehicleFixtures.profile(),
                                StubEntity.plain())).getMessage().contains("wheel_right"),
                        "the message has to list every unresolved name, not the first"),
                () -> assertFalse(this.host.isTaskAlive()),
                () -> assertEquals(0, binder.size())
        );
    }

    // ------------------------------------------------------------------ the registry

    @Test
    void creatingRegistersARunningVehicle() {
        final VehicleBinderImpl binder = binder();

        final VehicleImpl vehicle =
                binder.create(VehicleFixtures.rig(), VehicleFixtures.profile(), StubEntity.plain());

        assertAll(
                () -> assertTrue(vehicle.isAlive()),
                () -> assertEquals(1, binder.size()),
                () -> assertTrue(binder.vehicles().contains(vehicle))
        );
    }

    @Test
    void aVehicleRemovesItselfWhenItStopsFromAnyDirection() {
        final VehicleBinderImpl binder = binder();
        final VehicleImpl vehicle =
                binder.create(VehicleFixtures.rig(), VehicleFixtures.profile(), StubEntity.plain());

        vehicle.despawn();

        assertEquals(0, binder.size(),
                "membership is exactly 'created and not yet stopped', however the stop arrived");
    }

    @Test
    void aRunningVehicleIsPublishedInTheModelManagerUntilItStops() {
        final VehicleBinderImpl binder = binder();
        final VehicleImpl vehicle =
                binder.create(VehicleFixtures.rig(), VehicleFixtures.profile(), StubEntity.plain());

        assertAll(
                () -> assertEquals(List.of(vehicle),
                        List.copyOf(this.registry.getModelsByType(Vehicle.class))),
                () -> assertTrue(this.registry.getModel(vehicle.getUniqueIdentifier()).isPresent()));

        vehicle.despawn();

        // The visual is a substitute here rather than a bound rigged model, so the vehicle is the only
        // entry; on a real server its visual is registered alongside it and goes with it.
        assertEquals(0, this.registry.size());
    }

    @Test
    void aRootThatVanishedDuringTheDispatchComesBackAlreadyStopped() {
        // A race a caller cannot avoid and cannot act on, which is why it is a return value rather than
        // an exception — and why the handle has to have taken itself out of the registry.
        this.host.refuseSchedule(true);
        final VehicleBinderImpl binder = binder();

        final VehicleImpl vehicle =
                binder.create(VehicleFixtures.rig(), VehicleFixtures.profile(), StubEntity.plain());

        assertAll(
                () -> assertFalse(vehicle.isAlive()),
                () -> assertTrue(vehicle.isStopped()),
                () -> assertEquals(0, binder.size())
        );
    }

    @Test
    void despawnAllStopsEveryVehicle() {
        final VehicleBinderImpl binder = binder();
        binder.create(VehicleFixtures.rig(), VehicleFixtures.profile(), StubEntity.plain());

        assertAll(
                () -> assertEquals(1, binder.despawnAll()),
                () -> assertEquals(0, binder.size()),
                () -> assertFalse(this.host.isTaskAlive(),
                        "a control loop nobody cancelled outlives the plugin's own classloader")
        );
    }

    // ------------------------------------------------------ inheriting the operator's terrain

    @Test
    void inheritingATerrainDefaultKeepsEveryOtherTermOfTheConsumersProfile() {
        // The pre-existing defect this change fixes, and it is a whole class of bug rather than one
        // field. The rebuild used to go through the eleven-argument compatibility constructor, which
        // supplies identities for everything it does not take — so a consumer whose profile declared no
        // terrain response of its own and WAS drifting had its drift silently erased the moment the
        // server's per-kind default was inherited: the multiplier went back to the neutral one and the
        // gate to zero, which with an inherited response whose drift lean is zero makes
        // VehicleProfile.drifts() answer false. The jump key then stopped being read for the life of the
        // vehicle, with nothing logged.
        //
        // Every term a later compatibility constructor would have replaced is asserted, which is the
        // only form of this test that does not have to be rewritten the next time the record grows.
        final VehicleBinderImpl binder = new VehicleBinderImpl(root -> this.host,
                (rig, root) -> this.visual,
                VehicleSettingsSource.fixed(VehicleFixtures.hotSettingsWithTerrainDefaults()),
                this.clock, SimulationLogger.DISCARDING, SeatChartSink.NONE, this.registry);

        // A consumer's profile: drifting, speed-sensitive, with a furnace — and saying nothing at all
        // about terrain, which is what makes it inherit.
        final VehicleProfile declared = VehicleProfile.builder(VehicleFixtures.HOT_VEHICLE_BOUNDS)
                .forwardSpeed(1F)
                .reverseSpeed(0.5F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .driftTurn(2F)
                .driftMinSpeed(0.1F)
                .turnAuthority(0.25F)
                .motor(MotorResponse.builder()
                        .throttleHeat(0.004F)
                        .speedMultiplier(1.5F)
                        .torqueMultiplier(2F)
                        .build())
                .build();

        final VehicleImpl vehicle =
                binder.create(VehicleFixtures.rig(), declared, StubEntity.plain());
        final VehicleProfile inherited = vehicle.getProfile();

        assertAll(
                // It did inherit, so the rebuild genuinely happened rather than the method returning
                // early — without this the rest of the assertions would be vacuous.
                () -> assertNotSame(declared.terrain(), inherited.terrain()),
                () -> assertEquals(8F, inherited.terrain().bankDegrees(),
                        "the server's ground default"),
                // The two drift terms, which the legacy form reset.
                () -> assertEquals(2F, inherited.driftTurnMultiplier()),
                () -> assertEquals(0.1F, inherited.driftMinSpeedBlocksPerTick()),
                () -> assertTrue(inherited.drifts(),
                        "which is the published consequence: the jump key stays the drift control"),
                // And the two this change added, which it would also have reset.
                () -> assertEquals(0.25F, inherited.turnAuthorityAtTopSpeed()),
                () -> assertSame(declared.motor(), inherited.motor()),
                // Plus everything the legacy form did carry, so the rebuild is a copy and not a rewrite.
                () -> assertEquals(1F, inherited.maxForwardSpeedBlocksPerTick()),
                () -> assertEquals(0.5F, inherited.maxReverseSpeedBlocksPerTick()),
                () -> assertEquals(0.25F, inherited.accelerationBlocksPerTickSquared()),
                () -> assertEquals(0.5F, inherited.brakingBlocksPerTickSquared()),
                () -> assertEquals(0.5F, inherited.frictionPerTick()),
                () -> assertEquals(10F, inherited.turnRateDegreesPerTick()),
                () -> assertSame(declared.controlScheme(), inherited.controlScheme()),
                () -> assertSame(declared.kind(), inherited.kind())
        );
    }

    @Test
    void aProfileThatDeclaresItsOwnTerrainIsHandedBackUntouched() {
        // The early return, and the half of the contract the rebuild must not reach: a plugin that went
        // to the trouble of describing a response has said something, and inheriting over it would make
        // the operator's file override a statement about one vehicle rather than fill a gap in it.
        final VehicleBinderImpl binder = new VehicleBinderImpl(root -> this.host,
                (rig, root) -> this.visual,
                VehicleSettingsSource.fixed(VehicleFixtures.hotSettingsWithTerrainDefaults()),
                this.clock, SimulationLogger.DISCARDING, SeatChartSink.NONE, this.registry);

        final VehicleProfile declared = VehicleFixtures.heavySteeringProfile(
                pandastic.studio.models.api.vehicle.VehicleKind.GROUND,
                VehicleFixtures.snapping(20F, 0F, 0F, 0F, 1));

        final VehicleImpl vehicle =
                binder.create(VehicleFixtures.rig(), declared, StubEntity.plain());

        assertEquals(declared, vehicle.getProfile());
    }

    @Test
    void reloadRedispatchesOnlyTheLoopsWhoseConfiguredPeriodMoved() {
        final long[] period = {3L};
        final VehicleBinderImpl binder = new VehicleBinderImpl(root -> this.host,
                (rig, root) -> this.visual, () -> VehicleFixtures.settingsWithPeriod(period[0]),
                this.clock, SimulationLogger.DISCARDING, SeatChartSink.NONE, this.registry);
        binder.create(VehicleFixtures.rig(), VehicleFixtures.profile(), StubEntity.plain());

        assertEquals(0, binder.reload(), "nothing moved");

        period[0] = 9L;
        assertAll(
                () -> assertEquals(1, binder.reload()),
                () -> assertEquals(9L, this.host.period())
        );
    }
}
