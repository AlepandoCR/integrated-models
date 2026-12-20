package pandastic.studio.models.api.vehicle;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The boost as a rider uses it: <em>"el boost cuando lo lanzas (que ahora tendrá cooldown) aumentará en un
 * valor drástico el calor actual, por lo que sería gran aliado de salir de curvas"</em>.
 *
 * <h2>The defect this suite was written for</h2>
 * The impulse never reached {@link VehicleState#heatRatePerTick()}. It was added to the heat on its own
 * line and the published rate was never revised, so the one step a rider is most likely to be watching the
 * gauge on — the step they fired the boost — printed the <em>opposite</em> trend: a sled coasting to a
 * corner exit at heat 0.30 gained 0.348 of full scale while the rate said {@code -0.002}, and the shipped
 * HUD selects its glyph from {@code signum} of that figure. Parked and cold it was worse: exactly zero,
 * i.e. "steady", on the step the furnace went from nothing to a third of its scale.
 *
 * <p>The repair publishes the impulse divided by the step, so the figure is the average rate the law
 * commanded over that step, and {@link #theImpulseReachesThePublishedRateDividedByTheStep()} is the
 * regression guard. It deliberately does <strong>not</strong> clamp it:
 * {@link VehicleState#heatRatePerTick()}'s contract is "what the law asked for, before the unit clamp",
 * which is the same rail asymmetry that has a redlined sled on full throttle publishing a positive rate —
 * and it is now the only thing anywhere that reports an impulse the rail threw away.
 *
 * <h2>Two findings here are balance and are left alone</h2>
 * {@link #theImpulseIsClippedAgainstTheHeatItIsAddedTo()} and
 * {@link #theSpikeCanBeHarvestedAtAStandstill()} are consequences of heat being a bounded fraction and of
 * the impulse being unconditional, which is what the owner asked for. Both are measured so the balance
 * review has the figures.
 */
class MotorBoostDriveTest {

    /** How close two heat figures have to be to count as the same answer. */
    private static final float EPSILON = 1.0E-6F;

    @Test
    @DisplayName("the impulse is a third of the gauge, which is four and a half seconds of throttle")
    void theImpulseIsAThirdOfTheGaugeDeliveredInOneStep() {
        // The size of the spike, measured against the only other thing that produces heat, because
        // "drástico" is a comparison and 0.35 on its own is just a number. Eighty-eight ticks of held
        // throttle, in one step.
        final VehicleDriveSim.Trace fired = VehicleDriveSim.drive(ShippedSledFixture.sled(),
                VehicleDriveSim.rollingAt(ShippedSledFixture.TOP_SPEED, 0.30F), 1,
                VehicleDriveSim.holding(VehicleDriveSim.boosting()));

        assertAll(
                () -> assertEquals(0.644F, fired.finalState().heat(), 1.0E-5F,
                        "0.30, less the coast tick's 2% of it, plus the impulse"),
                () -> assertEquals(87.5F,
                        ShippedSledFixture.BOOST_IMPULSE / ShippedSledFixture.THROTTLE_HEAT, 1.0E-3F,
                        "87.5 ticks of held throttle — 4.4 seconds — delivered in one"),
                () -> assertTrue(fired.finalState().heat() > 0.6F,
                        "and it crosses the hot band in that one step")
        );
    }

    @Test
    @DisplayName("the impulse reaches the published rate, divided by the step")
    void theImpulseReachesThePublishedRateDividedByTheStep() {
        // THE REGRESSION GUARD. Three cases, because the defect had three faces and the first two are
        // what a rider sees.
        final VehicleProfile sled = ShippedSledFixture.sled();
        final VehicleDriveSim.Trace coastingExit = VehicleDriveSim.drive(sled,
                VehicleDriveSim.rollingAt(ShippedSledFixture.TOP_SPEED, 0.30F), 1,
                VehicleDriveSim.holding(VehicleDriveSim.boosting()));
        final VehicleDriveSim.Trace parkedCold = VehicleDriveSim.drive(sled, VehicleState.STOPPED, 1,
                VehicleDriveSim.holding(VehicleDriveSim.boosting()));
        final VehicleDriveSim.Trace fourTickStep = VehicleDriveSim.drive(sled,
                VehicleDriveSim.rollingAt(ShippedSledFixture.TOP_SPEED, 0.30F), 1, 4F,
                VehicleDriveSim.holding(VehicleDriveSim.boosting()), index -> 0F);

        assertAll(
                // Fired off the throttle, which is what a rider coasting to a corner exit does. The
                // unrepaired law published -0.002 here, so the HUD printed a falling arrow.
                () -> assertEquals(0.344F, coastingExit.finalState().heatRatePerTick(), 1.0E-5F,
                        "the impulse less the coast tick it was fired on"),
                () -> assertTrue(coastingExit.finalState().heatRatePerTick() > 0F,
                        "so a gauge reading signum of it says RISING"),
                // Parked and cold, where the unrepaired law published exactly zero: "steady".
                () -> assertEquals(ShippedSledFixture.BOOST_IMPULSE,
                        parkedCold.finalState().heatRatePerTick(), EPSILON),
                // And it is a RATE, so a step of four ticks reports a quarter of it — which keeps the
                // figure times the step equal to the heat the step actually added.
                () -> assertEquals(0.081678F, fourTickStep.finalState().heatRatePerTick(), 1.0E-5F,
                        "four ticks of coasting off 0.30, plus 0.35, all divided by the four"),
                () -> assertEquals(0.626710F, fourTickStep.finalState().heat(), 1.0E-5F),
                () -> assertEquals(fourTickStep.finalState().heat() - 0.30F,
                        fourTickStep.finalState().heatRatePerTick() * 4F, 1.0E-5F,
                        "rate times ticks is the heat the law delivered, which is what a rate means")
        );
    }

    @Test
    @DisplayName("the impulse helps the same step, because it lands before the speed is computed")
    void theImpulseHelpsTheSameStep() {
        // The ordering the solver's class note calls out first. The control is a profile whose boost is
        // the plain held key — no burst duration, so no impulse and no timer — and is otherwise identical,
        // so the whole difference is the impulse arriving before the torque factor read the heat.
        final VehicleProfile pulsed = ShippedSledFixture.sled();
        final VehicleProfile heldKey = ShippedSledFixture.sledWithAuthority(
                ShippedSledFixture.TURN_AUTHORITY, MotorResponse.builder()
                        .throttleHeat(ShippedSledFixture.THROTTLE_HEAT)
                        .driftHeat(ShippedSledFixture.DRIFT_HEAT)
                        .coastCool(ShippedSledFixture.COAST_COOL)
                        .brakeCool(ShippedSledFixture.BRAKE_COOL)
                        .speedMultiplier(ShippedSledFixture.HEAT_SPEED_MULTIPLIER)
                        .torqueMultiplier(ShippedSledFixture.HEAT_TORQUE_MULTIPLIER)
                        .build());
        final VehicleState rolling = VehicleDriveSim.rollingAt(ShippedSledFixture.TOP_SPEED, 0.30F);

        final float withImpulse = VehicleDriveSim.drive(pulsed, rolling, 1,
                        VehicleDriveSim.holding(VehicleDriveSim.fullThrottleBoosting()))
                .finalState().forwardSpeedBlocksPerTick();
        final float without = VehicleDriveSim.drive(heldKey, rolling, 1,
                        VehicleDriveSim.holding(VehicleDriveSim.fullThrottleBoosting()))
                .finalState().forwardSpeedBlocksPerTick();

        assertAll(
                () -> assertEquals(0.449772F, withImpulse, EPSILON),
                () -> assertEquals(0.443472F, without, EPSILON),
                () -> assertEquals(0.00630F, withImpulse - without, 1.0E-5F,
                        "the impulse is worth 0.0063 b/t on the step it fires")
        );
    }

    @Test
    @DisplayName("the burst is 30 ticks and the whole cycle is 131, which is a 23% duty")
    void theBurstIsThirtyTicksAndTheWholeCycleIsOneHundredAndThirtyOne() {
        // Driven with the key held down for the whole run, which is both the worst case and what a rider
        // actually does. The timer IS the edge detector, so holding it through the cooldown does not
        // re-arm early: ready on step 131, armed again on 132.
        final VehicleDriveSim.Trace held = VehicleDriveSim.drive(ShippedSledFixture.sled(),
                VehicleDriveSim.rollingAt(ShippedSledFixture.TOP_SPEED, 0.30F), 200,
                VehicleDriveSim.holding(VehicleDriveSim.fullThrottleBoosting()));

        assertAll(
                () -> assertTrue(held.step(0).after().isBoostActive(),
                        "the burst is granted on the arming step"),
                () -> assertTrue(held.step(29).after().isBoostActive(), "and lasts 30 ticks"),
                () -> assertFalse(held.step(30).after().isBoostActive()),
                () -> assertTrue(held.step(30).after().boostCooldownTicksRemaining() > 0F,
                        "the cooldown is armed when the burst ENDS, so the phases cannot overlap"),
                () -> assertTrue(held.step(130).after().isBoostReady(), "ready again on step 131"),
                () -> assertTrue(held.step(131).after().isBoostActive(), "and re-armed on 132"),
                () -> assertEquals(0.229F, 30F / 131F, 1.0E-3F, "a 23% duty cycle")
        );
    }

    @Test
    @DisplayName("a hot boosted sled reaches 0.7245 b/t, which is the product of both multipliers")
    void aHotBoostedSledReachesTheProductOfBothMultipliers() {
        // The fastest single step this vehicle will ever take, measured rather than multiplied — it is
        // the figure both of the project's teleport thresholds have to clear, and the reason
        // heat.maxSpeedMultiplier is 1.15 rather than the 2.0 every design proposed.
        final VehicleDriveSim.Trace boosted = VehicleDriveSim.drive(ShippedSledFixture.sled(),
                VehicleDriveSim.rollingAt(ShippedSledFixture.TOP_SPEED, 1F), 30,
                VehicleDriveSim.holding(VehicleDriveSim.fullThrottleBoosting()));

        assertAll(
                () -> assertEquals(0.7245F, boosted.peakSpeed(), EPSILON),
                () -> assertEquals(ShippedSledFixture.TOP_SPEED * ShippedSledFixture.BOOST_MULTIPLIER
                        * ShippedSledFixture.HEAT_SPEED_MULTIPLIER, boosted.peakSpeed(), EPSILON),
                () -> assertEquals(14.49F,
                        boosted.peakSpeed() * ShippedSledFixture.TICKS_PER_SECOND, 1.0E-4F,
                        "14.5 blocks a second")
        );
    }

    @Test
    @DisplayName("BALANCE: the impulse is clipped against the heat it is added to, from 0.646 up")
    void theImpulseIsClippedAgainstTheHeatItIsAddedTo() {
        // MEASURED AND LEFT ALONE. Heat is a bounded fraction, so an impulse added to a nearly full
        // furnace delivers only the gap — and the reward therefore shrinks exactly as the driving that
        // earned the heat improves. At 0.95 the rider gets a seventh of the configured spike and the
        // burst still costs its full 100-tick cooldown.
        //
        // Two things make this a balance question rather than a defect. The cap is structural: 1.0 is
        // full scale and there is nothing above it to give. And the reason a rider is at 0.95 in the
        // first place is the coasting rate, which MotorRewardDriveTest measures as unable to discriminate
        // between driving styles — so the lever is there and not here. What the repair above DID add is
        // that the published rate now states the whole commanded impulse, so the waste is at least
        // visible to a gauge instead of silent.
        final StringBuilder table = new StringBuilder("from  delivered   rate\n");
        for (final float start : new float[]{0F, 0.3F, 0.65F, 0.8F, 0.9F, 0.95F, 1F}) {
            final VehicleState after = VehicleDriveSim.drive(ShippedSledFixture.sled(),
                            VehicleDriveSim.rollingAt(ShippedSledFixture.TOP_SPEED, start), 1,
                            VehicleDriveSim.holding(VehicleDriveSim.fullThrottleBoosting()))
                    .finalState();
            table.append(String.format(Locale.ROOT, "%4.2f %10.3f %6.3f\n",
                    start, after.heat() - start, after.heatRatePerTick()));
        }

        assertEquals("""
                from  delivered   rate
                0.00      0.354  0.354
                0.30      0.354  0.354
                0.65      0.350  0.354
                0.80      0.200  0.354
                0.90      0.100  0.354
                0.95      0.050  0.354
                1.00      0.000  0.354
                """, table.toString());
    }

    @Test
    @DisplayName("BALANCE: the spike can be harvested at a standstill with no driving at all")
    void theSpikeCanBeHarvestedAtAStandstill() {
        // MEASURED AND LEFT ALONE. The owner asked for the impulse unconditionally — "cuando lo lanzas"
        // is an event, not a speed — so gating it on motion would be a new tunable key and a design
        // decision, which belongs to the balance review and to the owner rather than to a repair pass.
        //
        // The exploit is slow rather than free, and the proportional cooling made it slow enough to stop
        // being one. A tap still injects the whole 0.350 from cold, but 130 ticks of coasting is now a
        // geometric decay rather than a subtraction, so only 0.025 of it survives — and because the
        // survivor is itself decayed by the next cycle, the sequence converges to a fixed point of about
        // 0.026 rather than climbing to the redline. Sitting still is no longer a route to a full furnace
        // at any duration, which is the shape the finding wanted and nobody had to write a gate for.
        final VehicleDriveSim.Trace oneCycle = VehicleDriveSim.drive(ShippedSledFixture.sled(),
                VehicleState.STOPPED, 131,
                index -> index == 0 ? VehicleDriveSim.boosting() : VehicleDriveSim.coasting());
        final VehicleDriveSim.Trace tenCycles = VehicleDriveSim.drive(ShippedSledFixture.sled(),
                VehicleState.STOPPED, 1_310,
                index -> index % 131 == 0 ? VehicleDriveSim.boosting() : VehicleDriveSim.coasting());

        assertAll(
                () -> assertEquals(0.350F, oneCycle.step(0).heat(), EPSILON,
                        "the whole impulse from a dead cold standstill"),
                () -> assertEquals(0D, oneCycle.distanceBlocks(), 0D, "with the sled never moving"),
                () -> assertEquals(0.02532F, oneCycle.finalState().heat(), 1.0E-5F,
                        "and only 0.025 of it survives the cooldown, against 0.090 before"),
                () -> assertTrue(oneCycle.finalState().isBoostReady(), "ready to do it again"),
                () -> assertEquals(0.027252F, tenCycles.finalState().heat(), 1.0E-5F,
                        "and ten cycles reach 0.027, not 0.90: the taps no longer accumulate"),
                () -> assertEquals(0.350F * (float) Math.pow(1F - ShippedSledFixture.COAST_COOL, 130)
                                / (1F - (float) Math.pow(1F - ShippedSledFixture.COAST_COOL, 130)),
                        tenCycles.finalState().heat(), 1.0E-4F,
                        "which is the fixed point of impulse x r^cooldown / (1 - r^cooldown)")
        );
    }
}
