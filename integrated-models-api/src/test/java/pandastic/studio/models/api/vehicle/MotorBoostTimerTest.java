package pandastic.studio.models.api.vehicle;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The boost phase machine: three phases in one signed float, every transition against measured ticks.
 *
 * <p>Driven through the solver, because the machine is a handful of expressions inside
 * {@link VehicleSolver#advance} and the timer it publishes is the whole of its state. Four properties
 * here are decisions rather than consequences, and each has its own test: the cooldown armed from the
 * burst's <em>end</em>, the overshoot <em>discarded</em>, a sub-step duration still yielding one step of
 * boost, and the timer being the edge detector so there is no held-key field to get stuck.
 */
class MotorBoostTimerTest {

    private static final float EPSILON = 1.0E-5F;

    private static final RiderIntent SPRINTING =
            RiderIntent.ofBits(RiderIntent.FORWARD_BIT | RiderIntent.SPRINT_BIT);
    private static final RiderIntent THROTTLE = RiderIntent.ofBits(RiderIntent.FORWARD_BIT);

    private static VehicleSteering steering(RiderIntent intent) {
        return VehicleSteering.of(intent, ControlScheme.TURNING);
    }

    /** A state rolling ahead at {@code heat}, with the timer at {@code timer}. */
    private static VehicleState rolling(float heat, float timer) {
        return new VehicleState(0.5F, 0F, 0F, TurnSide.NONE, heat, 0F, timer);
    }

    private static VehicleState step(VehicleState from, RiderIntent intent, VehicleProfile profile,
                                     float ticks) {
        return VehicleSolver.advance(from, steering(intent), profile, ticks).next();
    }

    // -------------------------------------------------------------------- the three phases

    @Test
    void sprintFromReadyArmsTheBurstAndTheBurstIsActiveOnTheSameStep() {
        final VehicleProfile car = VehicleFixtures.furnaceCar();

        final VehicleState fired = step(rolling(0F, 0F), SPRINTING, car, 1F);

        assertAll(
                () -> assertEquals(30F, fired.boostTimerTicks(), EPSILON),
                () -> assertTrue(fired.isBoostActive()),
                () -> assertFalse(fired.isBoostReady()),
                () -> assertEquals(30F, fired.boostActiveTicksRemaining(), EPSILON),
                () -> assertEquals(0F, fired.boostCooldownTicksRemaining())
        );
    }

    @Test
    void theBurstCountsDownAndThenArmsTheCooldownFromItsOwnEnd() {
        // "Ready" is honest and the phases cannot overlap: the cooldown begins when the burst ends, not
        // when it started, so a rider is never told the boost is cooling while it is still pushing.
        final VehicleProfile car = VehicleFixtures.furnaceCar();

        VehicleState state = rolling(0F, 0F);
        state = step(state, SPRINTING, car, 1F);
        for (int tick = 0; tick < 29; tick++) {
            state = step(state, SPRINTING, car, 1F);
        }
        final VehicleState lastBurstStep = state;
        final VehicleState justCooled = step(state, SPRINTING, car, 1F);

        assertAll(
                () -> assertEquals(1F, lastBurstStep.boostTimerTicks(), EPSILON),
                () -> assertTrue(lastBurstStep.isBoostActive()),
                () -> assertEquals(-100F, justCooled.boostTimerTicks(), EPSILON),
                () -> assertFalse(justCooled.isBoostActive()),
                () -> assertFalse(justCooled.isBoostReady()),
                () -> assertEquals(100F, justCooled.boostCooldownTicksRemaining(), EPSILON)
        );
    }

    @Test
    void theCooldownCountsBackUpToReady() {
        final VehicleProfile car = VehicleFixtures.furnaceCar();

        VehicleState state = rolling(0F, -4F);
        state = step(state, THROTTLE, car, 1F);
        final VehicleState threeLeft = state;
        state = step(state, THROTTLE, car, 3F);
        final VehicleState ready = state;

        assertAll(
                () -> assertEquals(-3F, threeLeft.boostTimerTicks(), EPSILON),
                () -> assertEquals(0F, ready.boostTimerTicks(), 0F),
                () -> assertTrue(ready.isBoostReady())
        );
    }

    // -------------------------------------------------------------------- the four decisions

    @Test
    void theBurstsOvershootIsDiscardedRatherThanCarriedIntoTheCooldown() {
        // So a server that stalled cannot shorten a cooldown. A four-tick step landing on a burst with
        // one tick left overruns by three, and those three are thrown away.
        final VehicleProfile car = VehicleFixtures.furnaceCar();

        final VehicleState cooled = step(rolling(0F, 1F), SPRINTING, car, 4F);

        assertEquals(-100F, cooled.boostTimerTicks(), EPSILON,
                "the whole cooldown, not ninety-seven of it");
    }

    @Test
    void aDurationShorterThanOneStepStillYieldsExactlyOneStepOfBoost() {
        // The floor a pulse can be. The burst is granted on the arming step and counted from the next, so
        // a quarter-tick duration is one step of boost rather than none.
        final VehicleProfile brief = pulsing(0.25F, 10F);

        final VehicleState fired = step(rolling(0F, 0F), SPRINTING, brief, 1F);
        final VehicleState after = step(fired, SPRINTING, brief, 1F);

        assertAll(
                () -> assertTrue(fired.isBoostActive(), "one step of boost"),
                () -> assertEquals(-10F, after.boostTimerTicks(), EPSILON),
                () -> assertFalse(after.isBoostActive())
        );
    }

    @Test
    void theTimerIsTheEdgeDetectorSoHoldingSprintThroughACooldownDoesNotReArmEarly() {
        // No "was sprint down last step" field, and therefore nothing to get stuck. The key is read live
        // every step and the timer is what refuses it.
        final VehicleProfile car = VehicleFixtures.furnaceCar();

        VehicleState state = rolling(0F, -3F);
        for (int tick = 0; tick < 3; tick++) {
            state = step(state, SPRINTING, car, 1F);
            assertFalse(state.isBoostActive(), "still cooling, however hard the key is held");
        }
        final VehicleState ready = state;
        final VehicleState reArmed = step(state, SPRINTING, car, 1F);

        assertAll(
                () -> assertTrue(ready.isBoostReady()),
                () -> assertTrue(reArmed.isBoostActive(),
                        "and the step AFTER the cooldown expires is when it fires again")
        );
    }

    @Test
    void theImpulseIsAppliedOnceOnTheArmingStepAndIsClamped() {
        final VehicleProfile car = VehicleFixtures.furnaceCar();

        final VehicleState fired = step(rolling(0.5F, 0F), SPRINTING, car, 1F);
        final VehicleState during = step(fired, SPRINTING, car, 1F);

        assertAll(
                // 0.5 plus a tick of throttle plus the 0.25 impulse.
                () -> assertEquals(0.754F, fired.heat(), EPSILON),
                // And not again on the next step, although the key is still down.
                () -> assertEquals(0.758F, during.heat(), EPSILON)
        );
    }

    @Test
    void theImpulseIsClampedAtFullHeat() {
        final VehicleProfile car = VehicleFixtures.furnaceCar();

        // 0.875 plus a tick of throttle plus 0.25 would be 1.129.
        final VehicleState fired = step(rolling(0.875F, 0F), SPRINTING, car, 1F);

        assertEquals(1F, fired.heat(), 0F);
    }

    @Test
    void theImpulseHelpsTheSameStepsSpeed() {
        // The reason the impulse is applied before the speed is computed: firing the boost has to help
        // the step it was fired on, which is what "launch the boost" should feel like.
        final VehicleProfile car = VehicleFixtures.furnaceCar();

        final VehicleState fired = step(rolling(0F, 0F), SPRINTING, car, 1F);
        final VehicleState unboosted = step(rolling(0F, 0F), THROTTLE, car, 1F);

        assertTrue(fired.forwardSpeedBlocksPerTick() > unboosted.forwardSpeedBlocksPerTick(),
                "the acceleration this step already carries the injected heat");
    }

    // -------------------------------------------------------------------- the identity

    @Test
    void aProfileWithNoBurstDurationKeepsTheHeldKeyBehaviourAndNeverCarriesATimer() {
        // MotorResponse.pulsesBoost() false is the identity: the key is read live, exactly as it was
        // before a timer existed, with no impulse and nothing to carry.
        final VehicleProfile held = VehicleProfile.builder(VehicleFixtures.HOT_BOUNDS)
                .forwardSpeed(1F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .boost(2F)
                .motor(MotorResponse.builder()
                        .throttleHeat(0.004F)
                        .boostHeatImpulse(0.25F)
                        .build())
                .build();

        VehicleState state = rolling(0F, 0F);
        for (int tick = 0; tick < 5; tick++) {
            state = step(state, SPRINTING, held, 1F);
        }
        final VehicleState sprinted = state;

        assertAll(
                () -> assertFalse(held.motor().pulsesBoost()),
                () -> assertEquals(0F, sprinted.boostTimerTicks(), 0F),
                () -> assertTrue(sprinted.isBoostReady(),
                        "which is the honest answer for a boost that is a plain held key"),
                // And no impulse was injected on any of the five steps, although the response declares
                // one: an impulse is a shape of a burst and there are no bursts here.
                () -> assertEquals(0.02F, sprinted.heat(), EPSILON)
        );
    }

    @Test
    void aMotorlessProfileNeverCarriesATimerEither() {
        final VehicleProfile car = VehicleFixtures.car();

        final VehicleState sprinted = step(rolling(0F, 0F), SPRINTING, car, 1F);

        assertAll(
                () -> assertEquals(0F, sprinted.boostTimerTicks(), 0F),
                () -> assertEquals(0F, sprinted.heat(), 0F)
        );
    }

    /** A profile whose boost is a pulse of {@code duration} ticks with a {@code cooldown}. */
    private static VehicleProfile pulsing(float duration, float cooldown) {
        return VehicleProfile.builder(VehicleFixtures.HOT_BOUNDS)
                .forwardSpeed(1F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .boost(2F)
                .motor(MotorResponse.builder()
                        .boostDuration(duration)
                        .boostCooldown(cooldown)
                        .build())
                .build();
    }
}
