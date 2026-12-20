package pandastic.studio.models.api.vehicle;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The two rails of the heat law, which are deliberately not symmetric — and the asymmetry is what
 * replaces a deadband key.
 *
 * <p>Pinned on its own because it is the one piece of this feature whose <em>only</em> observable is a UI
 * element: the published rate is what a trend indicator reads, and both rails are a case where the naive
 * answer is the wrong one.
 *
 * <ul>
 *   <li>At <strong>zero heat</strong> there is nothing to cool, so the cooling terms contribute exactly
 *       zero and a cold parked vehicle commands exactly zero. That used to be a branch and is now
 *       arithmetic: a loss that is a <em>share</em> of the heat is zero when the heat is, with nothing
 *       gating it. Either way, without it the vehicle would publish a negative rate for ever and read as
 *       <em>falling</em> while sitting at nothing.</li>
 *   <li>At <strong>full heat</strong> the heating terms are <em>not</em> skipped, because sustaining the
 *       ceiling is the one fact a driver most wants confirmed. A reader that differenced the heat itself
 *       would see no change here and read <em>steady</em> at the moment the furnace is working hardest,
 *       which is the whole reason the rate is published rather than differenced.</li>
 * </ul>
 *
 * <p>Together they are also why {@code signum} needs no epsilon <em>at the cold rail</em>: an exact zero
 * there means no term could apply. Away from it the proportional cooling does give the law an interior
 * fixed point, where the rate is zero to within the float resolution of a geometric decay rather than to
 * the bit — see {@link #aCancellationIsNowAnEquilibriumAtOneHeatRatherThanAtEveryHeat()} for the figure
 * and for why it is unreachable in practice.
 */
class MotorRailTest {

    private static final float EPSILON = 1.0E-6F;

    private static final RiderIntent THROTTLE = RiderIntent.ofBits(RiderIntent.FORWARD_BIT);
    private static final RiderIntent ASTERN = RiderIntent.ofBits(RiderIntent.BACKWARD_BIT);

    private static VehicleSteering steering(RiderIntent intent) {
        return VehicleSteering.of(intent, ControlScheme.TURNING);
    }

    private static VehicleState step(VehicleState from, RiderIntent intent, float ticks) {
        return VehicleSolver
                .advance(from, steering(intent), VehicleFixtures.furnaceCar(), ticks).next();
    }

    // ------------------------------------------------------------------ the cold rail

    @Test
    void aColdParkedVehicleCommandsExactlyZeroAndThereforeReadsSteady() {
        final VehicleState parked = new VehicleState(0F, 0F, 0F, TurnSide.NONE, 0F, 0F, 0F);

        final VehicleState next = step(parked, RiderIntent.NONE, 1F);

        assertAll(
                () -> assertEquals(0F, next.heat(), 0F),
                () -> assertEquals(0F, next.heatRatePerTick(), 0F,
                        "exactly zero, so a trend indicator reads steady with no deadband"),
                () -> assertEquals(0F, Math.signum(next.heatRatePerTick()))
        );
    }

    @Test
    void aColdVehicleOnTheBrakesAlsoCommandsExactlyZero() {
        // The brake term is gated by the same "there is something to cool" question the coast term is, so
        // a cold vehicle being braked to a standstill does not read as cooling either.
        final VehicleState rollingCold = new VehicleState(0.5F, 0F, 0F, TurnSide.NONE, 0F, 0F, 0F);

        assertEquals(0F, step(rollingCold, ASTERN, 1F).heatRatePerTick(), 0F);
    }

    @Test
    void aColdVehicleOnTheThrottleStillHeats() {
        // The gate is on the cooling half only. A cold vehicle that is being driven has somewhere to go.
        final VehicleState parked = new VehicleState(0F, 0F, 0F, TurnSide.NONE, 0F, 0F, 0F);

        final VehicleState next = step(parked, THROTTLE, 1F);

        assertAll(
                () -> assertEquals(0.004F, next.heatRatePerTick(), EPSILON),
                () -> assertEquals(1F, Math.signum(next.heatRatePerTick()))
        );
    }

    @Test
    void coolingCannotTakeTheHeatBelowZeroAndNowCannotEvenApproachIt() {
        // The clamp is still there and is now unreachable from this side, which is a strictly stronger
        // guarantee than it being clamped: a loss that is a SHARE of the heat can never exceed the heat,
        // so {@code heat - share x heat} is non-negative for every share in [0, 1] and every heat. That is
        // the whole reason MotorResponse refuses a cooling rate above one — above one the share is not a
        // share, the base of the decay goes negative, and the arithmetic stops being bounded.
        //
        // What it costs is that the furnace never reads exactly zero again. MotorHeatLawDriveTest carries
        // the consequence and the four alternatives that were measured and refused.
        final VehicleState barelyWarm = new VehicleState(0.5F, 0F, 0F, TurnSide.NONE, 0.001F, 0F, 0F);

        final VehicleState next = step(barelyWarm, ASTERN, 1F);

        assertAll(
                () -> assertEquals(0.000988F, next.heat(), 1.0E-6F,
                        "0.001 less the brake's 1.2% of it, which the clamp never sees"),
                () -> assertTrue(next.heat() > 0F),
                // The rate published is what the law COMMANDED, before the clamp — so a reader sees that
                // the brakes were doing something even on the step the furnace all but went out.
                () -> assertEquals(-0.012F * 0.001F, next.heatRatePerTick(), 1.0E-8F)
        );
    }

    @Test
    void aCoolingRateOfExactlyOneIsTheOneThatEmptiesTheFurnaceInASingleTick() {
        // The top of the range, and the reason it is the top: a share of one removes all of it, so there
        // is nothing above one for a file to mean. A fraction of a tick removes a fraction of it,
        // geometrically, with no negative base anywhere — which is the property the ceiling protects.
        final VehicleProfile snuffer = VehicleProfile.builder(VehicleFixtures.HOT_BOUNDS)
                .forwardSpeed(1F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .motor(MotorResponse.builder().coastCool(1F).build())
                .build();
        final VehicleState hot = new VehicleState(0.5F, 0F, 0F, TurnSide.NONE, 1F, 0F, 0F);

        assertAll(
                () -> assertEquals(0F, VehicleSolver
                        .advance(hot, steering(RiderIntent.NONE), snuffer, 1F).next().heat(), 0F),
                () -> assertEquals(0F, VehicleSolver
                        .advance(hot, steering(RiderIntent.NONE), snuffer, 0.5F).next().heat(), 0F,
                        "and half a tick is still the whole of it, because pow(0, x) is 0"),
                () -> assertEquals(-1F, VehicleSolver
                        .advance(hot, steering(RiderIntent.NONE), snuffer, 1F).next()
                        .heatRatePerTick(), EPSILON)
        );
    }

    // ------------------------------------------------------------------ the hot rail

    @Test
    void aRedlinedVehicleOnFullThrottlePublishesAPositiveRate() {
        // The case the owner named, and the one a difference-based indicator gets wrong: the heat does
        // not change, so differencing reads "steady" while the driver is sustaining the ceiling.
        final VehicleState redlined = new VehicleState(1F, 0F, 0F, TurnSide.NONE, 1F, 0F, 0F);

        final VehicleState next = step(redlined, THROTTLE, 1F);

        assertAll(
                () -> assertEquals(1F, next.heat(), 0F, "it cannot go above full"),
                () -> assertEquals(0.004F, next.heatRatePerTick(), EPSILON,
                        "and yet the rate says it is still rising, which is the honest reading"),
                () -> assertEquals(1F, Math.signum(next.heatRatePerTick())),
                () -> assertTrue(next.heat() == redlined.heat(),
                        "so a reader that differenced the heat would have read steady")
        );
    }

    @Test
    void aRedlinedVehicleCoastingPublishesANegativeRate() {
        final VehicleState redlined = new VehicleState(1F, 0F, 0F, TurnSide.NONE, 1F, 0F, 0F);

        final VehicleState next = step(redlined, RiderIntent.NONE, 1F);

        assertAll(
                () -> assertEquals(0.998F, next.heat(), EPSILON),
                () -> assertEquals(-1F, Math.signum(next.heatRatePerTick()))
        );
    }

    @Test
    void aCancellationIsNowAnEquilibriumAtOneHeatRatherThanAtEveryHeat() {
        // The one case where a zero rate does not mean "no term applied", and the proportional cooling
        // moved it from a coincidence to a fixed point. Under the summed law a drift gain of 0.006 against
        // a coast loss of 0.006 netted zero AT EVERY HEAT, which is exactly the defect the balance review
        // found: slope one, no interior, nothing a driver can aim at. Proportionally the same pair cancels
        // at one heat only — gain / coolRate, here 0.006 / 0.012 = 0.5 — and pulls toward it from either
        // side, which is what makes the gauge a quantity rather than a pair of rails.
        //
        // The rate at the fixed point is zero to within the float resolution of the geometric form and not
        // to the bit: `1 - (float) pow(1 - 0.012, 1)` loses five significant digits to cancellation, so
        // the residual is about 1E-7 of the gauge. A trend glyph therefore flickers between rising and
        // falling at a sled parked exactly on its own equilibrium, which is both unreachable in practice
        // and the honest reading of a furnace that is neither gaining nor losing.
        final VehicleProfile balanced = VehicleProfile.builder(VehicleFixtures.HOT_BOUNDS)
                .forwardSpeed(1F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .driftTurn(2F)
                .driftMinSpeed(0.1F)
                .motor(MotorResponse.builder()
                        .driftHeat(0.006F)
                        .coastCool(0.012F)
                        .build())
                .build();
        final RiderIntent driftCoasting =
                RiderIntent.ofBits(RiderIntent.RIGHT_BIT | RiderIntent.JUMP_BIT);

        final VehicleState atRest = VehicleSolver.advance(
                new VehicleState(0.5F, 0F, 0F, TurnSide.NONE, 0.5F, 0F, 0F),
                steering(driftCoasting), balanced, 1F).next();
        final VehicleState fromBelow = VehicleSolver.advance(
                new VehicleState(0.5F, 0F, 0F, TurnSide.NONE, 0.25F, 0F, 0F),
                steering(driftCoasting), balanced, 1F).next();
        final VehicleState fromAbove = VehicleSolver.advance(
                new VehicleState(0.5F, 0F, 0F, TurnSide.NONE, 0.75F, 0F, 0F),
                steering(driftCoasting), balanced, 1F).next();

        assertAll(
                () -> assertTrue(atRest.isDrifting()),
                () -> assertEquals(0.5F, atRest.heat(), 1.0E-6F, "it holds where it is"),
                () -> assertEquals(0F, atRest.heatRatePerTick(), 1.0E-6F,
                        "and publishes nothing, which reads steady"),
                () -> assertTrue(fromBelow.heatRatePerTick() > 0F, "below the fixed point it climbs"),
                () -> assertTrue(fromAbove.heatRatePerTick() < 0F, "and above it, it falls"),
                () -> assertEquals(0.5F, 0.006F / 0.012F, 0F,
                        "the fixed point being gain over coolRate, from the file alone")
        );
    }
}
