package pandastic.studio.models.api.vehicle;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link VehicleSolver#isBrakingRequest(float, float)}: what counts as braking, and the demonstration
 * that it is deliberately <em>not</em> the integrator's own {@code gaining} predicate.
 *
 * <p>Asked directly rather than inferred from a heat figure, because "the brake is the opposite key" is
 * one sentence with one home and a test that went through the whole law could not tell a wrong predicate
 * from a wrong rate.
 */
class MotorBrakingPredicateTest {

    @Test
    void theOppositeKeyAgainstTheCurrentSpeedIsBraking() {
        assertAll(
                () -> assertTrue(VehicleSolver.isBrakingRequest(-1F, 0.5F),
                        "asking astern while rolling ahead"),
                () -> assertTrue(VehicleSolver.isBrakingRequest(1F, -0.5F),
                        "asking ahead while rolling astern"),
                () -> assertTrue(VehicleSolver.isBrakingRequest(-1F, 0.001F),
                        "however slowly it is still rolling the other way")
        );
    }

    @Test
    void theSameDirectionIsNotBraking() {
        assertAll(
                () -> assertFalse(VehicleSolver.isBrakingRequest(1F, 0.5F)),
                () -> assertFalse(VehicleSolver.isBrakingRequest(-1F, -0.5F))
        );
    }

    @Test
    void aNeutralThrottleIsNotBrakingHoweverFastTheVehicleIsGoing() {
        // Releasing is coasting. That distinction is the requirement: braking has to cost the furnace
        // drastically more than merely lifting off, and the two cannot be told apart by a predicate that
        // calls both of them braking.
        assertAll(
                () -> assertFalse(VehicleSolver.isBrakingRequest(0F, 1F)),
                () -> assertFalse(VehicleSolver.isBrakingRequest(0F, -1F)),
                () -> assertFalse(VehicleSolver.isBrakingRequest(0F, 0F))
        );
    }

    @Test
    void atExactlyZeroSpeedNothingIsBrakingBecauseThereIsNothingToBrake() {
        // Needs no epsilon, and that is a property of the layer rather than a simplification: the stepper
        // snaps a coasting vehicle to a dead stop below its rest threshold and the state's constructor
        // folds negative zero, so the question is exact. Setting off is not braking.
        assertAll(
                () -> assertFalse(VehicleSolver.isBrakingRequest(1F, 0F)),
                () -> assertFalse(VehicleSolver.isBrakingRequest(-1F, 0F)),
                () -> assertFalse(VehicleSolver.isBrakingRequest(-1F, -0.0F),
                        "and negative zero is zero, which is why the fold matters")
        );
    }

    @Test
    void itIsNotTheIntegratorsGainingPredicate() {
        // The demonstration. `gaining` is `speed * (target - speed) >= 0`, so easing off while rolling
        // forward — speed 0.5, target 0 — answers FALSE and therefore selects the braking rate inside the
        // integrator. That is right for the integrator and wrong for the furnace: the rider has not
        // touched the brake, they have let go, and the requirement contrasts exactly those two.
        //
        // The second reason is harder to see and is the binding one: `gaining` compares against the
        // forward TARGET, the target depends on the heat, and the heat would then depend on the target.
        // A cycle, not a preference.
        final float speed = 0.5F;
        final float coastingTarget = 0F;
        final boolean gaining = speed * (coastingTarget - speed) >= 0F;

        assertAll(
                () -> assertFalse(gaining, "the integrator calls a coasting vehicle not-gaining"),
                () -> assertFalse(VehicleSolver.isBrakingRequest(0F, speed),
                        "and the furnace does not call it braking"),
                // And the heat law agrees: coasting at the coast rate, not the brake rate. The figure is
                // the coast rate times the heat, because the two cooling rates are shares of the reading.
                () -> assertEquals(-0.002F * 0.5F, VehicleSolver.advance(
                        new VehicleState(speed, 0F, 0F, TurnSide.NONE, 0.5F, 0F, 0F),
                        VehicleSteering.of(RiderIntent.NONE, ControlScheme.TURNING),
                        VehicleFixtures.furnaceCar(), 1F).next().heatRatePerTick(), 1.0E-6F)
        );
    }
}
