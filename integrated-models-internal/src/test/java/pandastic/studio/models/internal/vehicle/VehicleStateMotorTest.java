package pandastic.studio.models.internal.vehicle;

import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.MotorResponse;
import pandastic.studio.models.api.vehicle.RiderIntent;
import pandastic.studio.models.api.vehicle.TurnSide;
import pandastic.studio.models.api.vehicle.VehicleProfile;
import pandastic.studio.models.api.vehicle.VehicleState;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The silent-wipe guard: every place a {@link VehicleState} is <em>restated</em> rather than advanced,
 * checked for what it keeps and what it drops.
 *
 * <h2>Why this one test lives in the internal module</h2>
 * Because the restatement site that matters most is not on the record at all. {@code VehicleStepper}'s
 * rest snap used to build a state from the three-argument constructor, which supplies the three motor
 * identities — so every vehicle that coasted to a stop had its furnace emptied, every time, with nothing
 * to point at and nothing in the compiler to catch it. That site and the record's own three restatement
 * methods are one class of bug, so they are pinned together, where both are reachable.
 *
 * <p>{@link #theRestSnapKeepsTheFurnaceAlight()} is the one that would have failed on the unfixed build.
 */
class VehicleStateMotorTest {

    private static final float EPSILON = 1.0E-6F;

    /** A state with every component set to something distinguishable. */
    private static final VehicleState LOADED =
            new VehicleState(0.5F, -0.25F, 137F, TurnSide.LEFT, 0.75F, -0.002F, -40F);

    // ------------------------------------------------------------------ the record's restatements

    @Test
    void theStoppedConstantIsEveryAdditiveIdentity() {
        assertAll(
                () -> assertEquals(0F, VehicleState.STOPPED.forwardSpeedBlocksPerTick()),
                () -> assertEquals(0F, VehicleState.STOPPED.strafeSpeedBlocksPerTick()),
                () -> assertEquals(0F, VehicleState.STOPPED.yawDegrees()),
                () -> assertSame(TurnSide.NONE, VehicleState.STOPPED.driftSide()),
                () -> assertEquals(0F, VehicleState.STOPPED.heat()),
                () -> assertEquals(0F, VehicleState.STOPPED.heatRatePerTick()),
                () -> assertEquals(0F, VehicleState.STOPPED.boostTimerTicks()),
                () -> assertTrue(VehicleState.STOPPED.isBoostReady())
        );
    }

    @Test
    void withYawRestatesAllSixOtherComponents() {
        // A heading correction is not an event in the life of a furnace. A vehicle resynchronised with
        // the entity it is bound to has not had its fire go out, lost its commanded rate or had its
        // boost cooldown cancelled.
        final VehicleState turned = LOADED.withYaw(-90F);

        assertAll(
                () -> assertEquals(-90F, turned.yawDegrees()),
                () -> assertEquals(0.5F, turned.forwardSpeedBlocksPerTick()),
                () -> assertEquals(-0.25F, turned.strafeSpeedBlocksPerTick()),
                () -> assertSame(TurnSide.LEFT, turned.driftSide()),
                () -> assertEquals(0.75F, turned.heat()),
                () -> assertEquals(-0.002F, turned.heatRatePerTick()),
                () -> assertEquals(-40F, turned.boostTimerTicks())
        );
    }

    @Test
    void atRestKeepsTheHeadingAndTheMotorAndDropsTheMotionAndTheDrift() {
        final VehicleState snapped = LOADED.atRest();

        assertAll(
                () -> assertEquals(0F, snapped.forwardSpeedBlocksPerTick()),
                () -> assertEquals(0F, snapped.strafeSpeedBlocksPerTick()),
                () -> assertEquals(137F, snapped.yawDegrees(), EPSILON,
                        "a vehicle that stopped has not forgotten which way it points"),
                () -> assertSame(TurnSide.NONE, snapped.driftSide(),
                        "a vehicle at a dead stop is not cornering, however its keys are held"),
                () -> assertEquals(0.75F, snapped.heat(), "and its fire has not gone out"),
                () -> assertEquals(-0.002F, snapped.heatRatePerTick()),
                () -> assertEquals(-40F, snapped.boostTimerTicks())
        );
    }

    // ------------------------------------------------------------------ the mandatory one

    @Test
    void theRestSnapKeepsTheFurnaceAlight() {
        // The edit the compiler could not catch, and the reason VehicleState.atRest() is a named method
        // rather than a constructor call. On the unfixed build this assertion reads 0.75 expected, 0.0
        // actual: the snap went through the three-argument constructor, which supplies the three motor
        // identities, so coasting to a halt emptied the furnace of every vehicle on the server.
        //
        // The fixture coasts below the settings' rest speed of a twentieth of a block a tick with a hot
        // furnace and a boost cooldown running, which is exactly the state a driver notices losing.
        final VehicleState crawlingHot =
                new VehicleState(0.04F, 0F, 137F, TurnSide.NONE, 0.75F, 0F, -40F);

        final VehicleStepper.Plan plan = VehicleStepper.plan(crawlingHot, RiderIntent.NONE,
                pulsingProfile(), VehicleFixtures.settings(), VehicleStepper.NANOS_PER_TICK);
        final VehicleState settled = plan.move().next();

        assertAll(
                () -> assertEquals(0F, settled.forwardSpeedBlocksPerTick(), "it did stop"),
                () -> assertEquals(137F, settled.yawDegrees(), EPSILON, "and kept its heading"),
                () -> assertEquals(0.75F, settled.heat(),
                        "and kept its heat, which is what this test exists for"),
                // The cooldown advanced by the step's one tick and then survived the snap. Both halves
                // matter: a snap that restated the timer from the incoming state would freeze every
                // cooldown on a parked vehicle, and one that dropped it would hand the rider their boost
                // back for stopping.
                () -> assertEquals(-39F, settled.boostTimerTicks(),
                        "and its boost cooldown, which a stop neither cancels nor freezes")
        );
    }

    @Test
    void aProfileWhoseBoostDoesNotPulseNeverCarriesATimerThroughASnapEither() {
        // Said out loud because it is why the test above needs a pulsing profile: the identity branch
        // publishes a timer of exactly zero every step, so a motorless vehicle has nothing to preserve
        // and "the snap kept the timer" would have been vacuously true against it.
        final VehicleState crawling =
                new VehicleState(0.04F, 0F, 137F, TurnSide.NONE, 0F, 0F, -40F);

        final VehicleStepper.Plan plan = VehicleStepper.plan(crawling, RiderIntent.NONE,
                VehicleFixtures.profile(), VehicleFixtures.settings(), VehicleStepper.NANOS_PER_TICK);

        assertAll(
                () -> assertFalse(VehicleFixtures.profile().motor().pulsesBoost()),
                () -> assertEquals(0F, plan.move().next().boostTimerTicks())
        );
    }

    /**
     * A chassis whose boost is a pulse and whose furnace earns nothing.
     *
     * <p>No rates at all, so the heat a test scripts stays exactly where it was put and an assertion
     * about preservation is not also an assertion about a cooling rate.
     */
    private static VehicleProfile pulsingProfile() {
        return VehicleProfile
                .builder(VehicleFixtures.HOT_VEHICLE_BOUNDS)
                .forwardSpeed(1F)
                .reverseSpeed(0.5F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .motor(MotorResponse.builder()
                        .boostDuration(30F)
                        .boostCooldown(100F)
                        .speedMultiplier(1.5F)
                        .torqueMultiplier(2F)
                        .build())
                .build();
    }

    @Test
    void aVehicleThatIsStillBeingDrivenIsNotSnappedAtAll() {
        // The guard above the snap, unchanged: it fires only while the steering is neutral, which is also
        // why dropping the drift side there provably cannot matter.
        final VehicleState crawlingHot =
                new VehicleState(0.04F, 0F, 137F, TurnSide.NONE, 0.75F, 0F, 0F);

        final VehicleStepper.Plan plan = VehicleStepper.plan(crawlingHot,
                RiderIntent.ofBits(RiderIntent.FORWARD_BIT),
                VehicleFixtures.profile(), VehicleFixtures.settings(), VehicleStepper.NANOS_PER_TICK);

        assertAll(
                () -> assertTrue(plan.move().next().forwardSpeedBlocksPerTick() > 0.04F),
                () -> assertEquals(0.75F, plan.move().next().heat())
        );
    }

    // ------------------------------------------------------------------ the compat constructors

    @Test
    void bothCompatConstructorsSupplyTheThreeAdditiveIdentities() {
        final VehicleState threeArg = new VehicleState(0.5F, -0.25F, 137F);
        final VehicleState fourArg = new VehicleState(0.5F, -0.25F, 137F, TurnSide.LEFT);

        assertAll(
                () -> assertEquals(0F, threeArg.heat()),
                () -> assertEquals(0F, threeArg.heatRatePerTick()),
                () -> assertEquals(0F, threeArg.boostTimerTicks()),
                () -> assertSame(TurnSide.NONE, threeArg.driftSide()),
                () -> assertEquals(0F, fourArg.heat()),
                () -> assertEquals(0F, fourArg.heatRatePerTick()),
                () -> assertEquals(0F, fourArg.boostTimerTicks()),
                () -> assertSame(TurnSide.LEFT, fourArg.driftSide(),
                        "the four-argument form keeps the side it was given")
        );
    }

    // ------------------------------------------------------------------ validation and folding

    @Test
    void negativeZeroIsFoldedOnBothSignedMotorComponents() {
        // A record's generated equality compares floats bitwise, so a cooling rate that reached -0.0 and
        // one that reached 0.0 would be unequal while being indistinguishable arithmetically. Both signed
        // motor components are approached from below, which is why they need it most.
        final VehicleState folded =
                new VehicleState(0F, 0F, 0F, TurnSide.NONE, -0.0F, -0.0F, -0.0F);

        assertAll(
                () -> assertEquals(0, Float.compare(0F, folded.heat())),
                () -> assertEquals(0, Float.compare(0F, folded.heatRatePerTick())),
                () -> assertEquals(0, Float.compare(0F, folded.boostTimerTicks())),
                () -> assertEquals(VehicleState.STOPPED, folded,
                        "and so it is equal to the identity rather than merely equivalent to it")
        );
    }

    @Test
    void heatOutsideTheUnitRangeIsRefusedRatherThanClamped() {
        // The solver clamps before it builds a state, so a value out of range here is a caller that
        // invented one — and a silent clamp would leave it reasoning about a furnace it did not describe.
        assertAll(
                () -> assertNamed("heat",
                        () -> new VehicleState(0F, 0F, 0F, TurnSide.NONE, 1.5F, 0F, 0F)),
                () -> assertNamed("heat",
                        () -> new VehicleState(0F, 0F, 0F, TurnSide.NONE, -0.5F, 0F, 0F)),
                // Both ends are legal.
                () -> assertEquals(0F, new VehicleState(0F, 0F, 0F, TurnSide.NONE, 0F, 0F, 0F).heat()),
                () -> assertEquals(1F, new VehicleState(0F, 0F, 0F, TurnSide.NONE, 1F, 0F, 0F).heat())
        );
    }

    @Test
    void everyNewComponentHasToBeFinite() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new VehicleState(0F, 0F, 0F, TurnSide.NONE, Float.NaN, 0F, 0F)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new VehicleState(0F, 0F, 0F, TurnSide.NONE, 0F, Float.NaN, 0F)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new VehicleState(0F, 0F, 0F, TurnSide.NONE, 0F, 0F,
                                Float.POSITIVE_INFINITY))
        );
    }

    // ------------------------------------------------------------------ the four boost accessors

    @Test
    void theFourBoostAccessorsHideTheSignConvention() {
        final VehicleState ready = new VehicleState(0F, 0F, 0F, TurnSide.NONE, 0F, 0F, 0F);
        final VehicleState bursting = new VehicleState(0F, 0F, 0F, TurnSide.NONE, 0F, 0F, 12F);
        final VehicleState cooling = new VehicleState(0F, 0F, 0F, TurnSide.NONE, 0F, 0F, -64F);

        assertAll(
                () -> assertTrue(ready.isBoostReady()),
                () -> assertFalse(ready.isBoostActive()),
                () -> assertEquals(0F, ready.boostActiveTicksRemaining()),
                () -> assertEquals(0F, ready.boostCooldownTicksRemaining()),

                () -> assertFalse(bursting.isBoostReady()),
                () -> assertTrue(bursting.isBoostActive()),
                () -> assertEquals(12F, bursting.boostActiveTicksRemaining()),
                () -> assertEquals(0F, bursting.boostCooldownTicksRemaining(),
                        "never negative, so a caller can print it without a guard"),

                () -> assertFalse(cooling.isBoostReady()),
                () -> assertFalse(cooling.isBoostActive()),
                () -> assertEquals(0F, cooling.boostActiveTicksRemaining()),
                () -> assertEquals(64F, cooling.boostCooldownTicksRemaining())
        );
    }

    @Test
    void burstingAndCoolingAtOnceIsUnrepresentableRatherThanRefused() {
        // The reason the timer is one signed float and not two. There is no pair of values that makes
        // both predicates true, by construction, so no validator has to say so and no reader has to
        // handle the combination.
        for (int ticks = -5; ticks <= 5; ticks++) {
            final VehicleState state =
                    new VehicleState(0F, 0F, 0F, TurnSide.NONE, 0F, 0F, ticks);
            assertFalse(state.isBoostActive() && state.boostCooldownTicksRemaining() > 0F,
                    "at " + ticks);
        }
    }

    @Test
    void isAtRestStillIgnoresTheMotorBecauseItIsAboutTranslation() {
        // A parked vehicle with a lit furnace has stopped moving. The snap is what keeps the fire alight
        // through it, which is the division of labour between this predicate and atRest().
        final VehicleState parkedHot =
                new VehicleState(0F, 0F, 90F, TurnSide.NONE, 1F, 0.004F, 30F);

        assertTrue(parkedHot.isAtRest(0.001F));
    }

    private static void assertNamed(String name, Runnable construction) {
        final IllegalArgumentException refused =
                assertThrows(IllegalArgumentException.class, construction::run);
        assertTrue(refused.getMessage().contains(name),
                "the complaint has to name the component; it said: " + refused.getMessage());
    }
}
