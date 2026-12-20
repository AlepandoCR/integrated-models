package pandastic.studio.models.api.vehicle;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the gauge does while somebody drives: the ordering the requirement is written in, measured over the
 * windows a rider actually holds a key for.
 *
 * <h2>Why a rate table is not an answer, and what this suite found</h2>
 * {@code MotorHeatTest} pins each term for one step against one configured rate, which is the right shape
 * for "does this term exist and is it signed the way the file says". It cannot answer the requirement,
 * because the requirement is comparative and the comparison is over <em>time</em>:
 * <em>"frenar reduce drásticamente el calor a comparación de simplemente dejar de acelerar"</em>. A rate
 * six times larger that is reachable for a tenth as long is not six times anything.
 *
 * <p>Driven, the shipped build inverted. The brake term only applied while the vehicle was still
 * travelling the way the rider was not asking for — fourteen ticks from top speed — and the same held key
 * then became a <em>throttle</em>, so the furnace refilled: back at full scale forty-one ticks later with
 * the key never released, and {@code heatRatePerTick} publishing a rising trend at a rider standing on the
 * brake. Past about thirty-eight ticks a plain coast had removed more heat than the brake ever could. The
 * same gate made reversing as rewarding as going flat out. Both are one defect — the law read "any
 * throttle" where the owner said "gas" — and the repair is that only forward power heats and everything
 * else coasts.
 *
 * <p>So every test here is a <em>window</em>, and the ones that were the characterisation of the defect
 * are now its regression guard: {@link #aHeldBrakeEmptiesTheFurnaceAndNeverGivesAnyOfItBack()} and
 * {@link #reversingFlatOutEarnsNothingBecauseOnlyForwardPowerHeats()} both fail on the unrepaired law.
 *
 * <h2>The two findings this file carried are closed, and their measurements are kept</h2>
 * {@link #aDriftCostsABrakeOnlyFivePercentOfItsCooling()} and
 * {@link #aDriftOffTheThrottleSettlesAtItsOwnEquilibrium()} were honest compositions of two instructions
 * the owner gave — a drift adds heat, a brake removes it — and they were left for the balance review with
 * numbers to move against. The review moved them, and not by separating the coefficients: it changed the
 * <em>unit</em> of the two cooling rates to a share of the current heat, which fixed both at once. A drift
 * now costs a brake 5% of its cooling rather than half of it, and a coasting drift settles at
 * {@code driftHeat / coastCool} rather than matching a held throttle to the last digit. Both tests are
 * kept, re-pointed at the property rather than at the old figure, because the figure they used to pin is
 * exactly what somebody re-tuning these keys could undo by accident.
 */
class MotorHeatLawDriveTest {

    /** How close two heat figures have to be to count as the same answer. */
    private static final float EPSILON = 1.0E-6F;

    /** How close two figures that have accumulated over hundreds of steps have to be. */
    private static final float DRIFTED_EPSILON = 1.0E-4F;

    // ------------------------------------------------------------- the ordering, as rates

    @Test
    @DisplayName("every regime a rider can hold is ordered by heat per second as the requirement asks")
    void everyRegimeARiderCanHoldIsOrderedByHeatPerSecond() {
        // One table, because the requirement is an ordering and an ordering is only testable as a whole.
        // A retune that kept every rate legal but crossed two of them over is caught here and nowhere
        // else. The vehicle is mid-range on heat and above the drift gate, so every regime is reachable
        // from this one state.
        final VehicleProfile sled = ShippedSledFixture.sled();
        final VehicleState rolling = VehicleDriveSim.rollingAt(ShippedSledFixture.TOP_SPEED, 0.5F);

        final float brakeDrifting = rate(sled, rolling, VehicleDriveSim.asternDrifting());
        final float brake = rate(sled, rolling, VehicleDriveSim.astern());
        final float coast = rate(sled, rolling, VehicleDriveSim.coasting());
        final float throttle = rate(sled, rolling, VehicleDriveSim.fullThrottle());
        final float coastDrifting = rate(sled, rolling, VehicleDriveSim.coastingDrifting());
        final float throttleDrifting = rate(sled, rolling, VehicleDriveSim.fullThrottleDrifting());

        assertAll(
                // Half of each configured rate, because the gauge is half full and the two cooling rates
                // are shares of the reading rather than of full scale.
                () -> assertEquals(-0.060F, brake, 1.0E-5F,
                        "S held at half a gauge: -1.20 of what is there, a second"),
                () -> assertEquals(-0.054F, brakeDrifting, 1.0E-5F,
                        "and the drift gain barely dents it: the brake keeps 95% of its cooling"),
                () -> assertEquals(-0.010F, coast, 1.0E-5F, "lifting off: -0.20 a second"),
                () -> assertEquals(0.004F, throttle, EPSILON, "W held: +0.08 a second, unchanged"),
                () -> assertEquals(-0.004F, coastDrifting, 1.0E-5F,
                        "and a drift off the throttle now COOLS at half a gauge, where under the summed"
                                + " law it earned the throttle's own rate for asking the engine for"
                                + " nothing"),
                () -> assertEquals(0.010F, throttleDrifting, EPSILON,
                        "the two gains still add: +0.20 a second, the fastest anything gets"),
                // The ordering itself, which is the test. Six comparisons rather than six equalities,
                // because a retune is allowed to move every figure above and is not allowed to reorder
                // them.
                () -> assertTrue(brake < brakeDrifting, "a brake out-cools a drifting brake"),
                () -> assertTrue(brakeDrifting < coast, "and both out-cool a lift-off"),
                () -> assertTrue(coast < 0F, "lifting off cools"),
                () -> assertTrue(throttle > 0F, "the throttle heats"),
                () -> assertTrue(throttleDrifting > throttle, "and a drift on the throttle heats most"),
                () -> assertEquals(6F, brake / coast, 1.0E-4F,
                        "the brake-to-coast ratio the file's comments promise — and it is now the same"
                                + " six at every heat, because both terms scale with the same reading")
        );
    }

    @Test
    @DisplayName("the steering and the jump key on their own do nothing to the furnace")
    void theSteeringAndTheJumpKeyOnTheirOwnDoNothingToTheFurnace() {
        // Space alone cannot drift, so space alone cannot earn drift heat — the requirement by
        // construction rather than by a branch. A rider turning off the power is coasting, which is the
        // whole of what the steering contributes.
        final VehicleProfile sled = ShippedSledFixture.sled();
        final VehicleState rolling = VehicleDriveSim.rollingAt(ShippedSledFixture.TOP_SPEED, 0.5F);

        assertAll(
                () -> assertEquals(-0.010F, rate(sled, rolling, VehicleDriveSim.turning()), 1.0E-5F,
                        "a corner taken off the power is a coast"),
                () -> assertEquals(-0.010F,
                        rate(sled, rolling, new VehicleSteering(0F, 0F, 0F, false, true)), 1.0E-5F,
                        "and the jump key alone is still a coast"),
                () -> assertFalse(VehicleSolver.advance(rolling,
                        new VehicleSteering(0F, 0F, 0F, false, true), sled, 1F).next().isDrifting(),
                        "because space with no direction key is not a drift")
        );
    }

    // ------------------------------------------------------------- the brake, over every window

    @Test
    @DisplayName("braking removes more heat than lifting off over every window a rider can hold")
    void brakingRemovesMoreHeatThanLiftingOffOverEveryWindow() {
        // THE REGRESSION GUARD for the inverted asymmetry, and the reason it is a table of windows and
        // not a ratio. Six times the rate is exactly six times the heat for as long as there is speed to
        // lose; after the vehicle has stopped the rider holding S is reversing, which coasts, so the two
        // regimes converge — the ratio decays toward one from ABOVE and never passes through it. Before
        // the repair it crossed one at forty ticks and reached zero at sixty.
        //
        // The figures are the proportional law's. The brake is worth far more than it was: a 14-tick stop
        // from the rail leaves 0.167 of the gauge where the summed law left 0.832, so the brake pedal
        // cashes 0.833 of a full furnace instead of 0.168 of it. Both columns now decay geometrically
        // rather than linearly, which is why neither reaches zero.
        final StringBuilder table = new StringBuilder("window brakeHeat coastHeat ratio\n");
        for (final int window : new int[]{5, 10, 14, 20, 40, 60, 100, 200}) {
            final float braked = heatAfter(VehicleDriveSim.astern(), window);
            final float coasted = heatAfter(VehicleDriveSim.coasting(), window);
            table.append(String.format(Locale.ROOT, "%6d %9.3f %9.3f %5.2f\n",
                    window, braked, coasted, (1F - braked) / (1F - coasted)));
        }

        assertAll(
                () -> assertEquals("""
                        window brakeHeat coastHeat ratio
                             5     0.528     0.904  4.92
                            10     0.279     0.817  3.94
                            14     0.167     0.754  3.38
                            20     0.148     0.668  2.56
                            40     0.099     0.446  1.63
                            60     0.066     0.298  1.33
                           100     0.029     0.133  1.12
                           200     0.004     0.018  1.01
                        """, table.toString()),
                () -> assertTrue(heatAfter(VehicleDriveSim.astern(), 38)
                                < heatAfter(VehicleDriveSim.coasting(), 38),
                        "thirty-eight ticks is where the unrepaired law crossed over")
        );
    }

    @Test
    @DisplayName("a held brake empties the furnace and never gives any of it back")
    void aHeldBrakeEmptiesTheFurnaceAndNeverGivesAnyOfItBack() {
        // The headline defect, as its regression guard. On the unrepaired law this run bottomed out at
        // 0.832 on tick fourteen — the tick the speed crossed zero — and was back at 1.000 by tick
        // fifty-six with the key still held, because the brake key is also the reverse key and the law
        // read the second meaning as a throttle.
        //
        // "Out" is now a THRESHOLD and not an equality, and that is a property of the proportional law
        // rather than slack here: a geometric decay toward zero never arrives. This run reads 6.3E-19
        // after two thousand ticks and publishes a rate of about -1E-20, so a gauge prints a falling arrow
        // beside a 0% bar for as long as anybody looks at it. Every alternative was measured and refused —
        // a deadband key the specification argues against by name, a floor key whose only purpose is a
        // glyph, or snapping the heat to zero at rest, which is the exact data loss that was just repaired.
        // A thousandth of the gauge is a tenth of the smallest thing the HUD can render.
        final float out = 0.001F;
        final VehicleDriveSim.Trace held = VehicleDriveSim.drive(ShippedSledFixture.sled(),
                VehicleDriveSim.rollingAt(ShippedSledFixture.TOP_SPEED, 1F), 2_000,
                VehicleDriveSim.holding(VehicleDriveSim.astern()));

        assertAll(
                () -> assertTrue(held.finalState().heat() < 1.0E-15F, "the fire is out: 6.3E-19"),
                () -> assertTrue(held.finalState().heat() > 0F,
                        "but never exactly out, because a geometric decay does not arrive"),
                () -> assertEquals(268, held.ticksToCoolTo(out).orElseThrow(),
                        "and it took 268 ticks, against the 342 a coast needs"),
                () -> assertEquals(342, VehicleDriveSim.drive(ShippedSledFixture.sled(),
                                VehicleDriveSim.rollingAt(ShippedSledFixture.TOP_SPEED, 1F), 2_000,
                                VehicleDriveSim.holding(VehicleDriveSim.coasting()))
                        .ticksToCoolTo(out).orElseThrow()),
                () -> assertMonotonicallyCooling(held),
                () -> assertEquals(-ShippedSledFixture.REVERSE_SPEED,
                        held.finalState().forwardSpeedBlocksPerTick(), EPSILON,
                        "and the sled is reversing at its cold reverse rail, the furnace being out")
        );
    }

    @Test
    @DisplayName("the brake's own rate lasts exactly the 14 ticks it takes to stop, then the coast takes over")
    void theBrakesOwnRateLastsExactlyTheFourteenTicksItTakesToStop() {
        // The window every "drastically" claim lives under, stated as a fact rather than as a complaint:
        // 0.42 b/t at 0.030 b/t-squared is fourteen ticks and 2.730 blocks. What the repair changed is
        // what happens next — the rate falls to the coasting one instead of flipping sign — and what the
        // proportional law changed is how much that window is WORTH: 0.833 of a full gauge rather than
        // 0.168 of it, because fourteen ticks at 12% of what is left is a factor of six, not a subtraction.
        //
        // Both published rates are now products of the heat and the configured share, so they are asserted
        // against that product rather than against the key. That is the unit the keys are now in.
        final VehicleDriveSim.Trace braked = VehicleDriveSim.drive(ShippedSledFixture.sled(),
                VehicleDriveSim.rollingAt(ShippedSledFixture.TOP_SPEED, 1F), 20,
                VehicleDriveSim.holding(VehicleDriveSim.astern()));

        assertAll(
                () -> assertEquals(0F, braked.step(13).speed(), EPSILON, "stopped on tick 14"),
                () -> assertEquals(2.730D, braked.pathLengthBlocks(0, 14), 1.0E-3D,
                        "having covered 2.73 blocks"),
                () -> assertEquals(0.167F, braked.step(13).heat(), 1.0E-3F,
                        "with 0.833 of the gauge gone at the brake rate"),
                () -> assertEquals(-ShippedSledFixture.BRAKE_COOL * braked.step(12).heat(),
                        braked.step(13).heatRatePerTick(), 1.0E-5F,
                        "and the last braking tick still publishing the brake's share of what was left"),
                () -> assertEquals(-ShippedSledFixture.COAST_COOL * braked.step(13).heat(),
                        braked.step(14).heatRatePerTick(), 1.0E-5F,
                        "the tick after the stop the rider is reversing, which coasts"),
                () -> assertEquals(0.164F, braked.step(14).heat(), 1.0E-3F,
                        "so the heat keeps falling")
        );
    }

    @Test
    @DisplayName("pressing forward while reversing is a brake, on the tick the sign changes and not before")
    void pressingForwardWhileReversingIsABrakeOnTheTickTheSignChanges() {
        // The predicate read from the other side, which is the half that has not changed: braking is the
        // rider asking against the direction of travel, whichever direction that is. Three ticks of brake
        // rate from -0.08, and then the vehicle is going forwards and the same held key is a throttle.
        final VehicleDriveSim.Trace trace = VehicleDriveSim.drive(ShippedSledFixture.sled(),
                VehicleDriveSim.rollingAt(-ShippedSledFixture.REVERSE_SPEED, 0.5F), 6,
                VehicleDriveSim.holding(VehicleDriveSim.fullThrottle()));

        assertAll(
                () -> assertEquals(-ShippedSledFixture.BRAKE_COOL * 0.5F,
                        trace.step(0).heatRatePerTick(), 1.0E-5F,
                        "the brake's share of the half gauge it opened with"),
                () -> assertEquals(-ShippedSledFixture.BRAKE_COOL * trace.step(1).heat(),
                        trace.step(2).heatRatePerTick(), 1.0E-5F,
                        "and of what was left two ticks later, which is 0.046 rather than 0.060"),
                () -> assertTrue(trace.step(2).speed() > 0F,
                        "the third tick is the one that crosses zero"),
                () -> assertEquals(ShippedSledFixture.THROTTLE_HEAT, trace.step(3).heatRatePerTick(),
                        EPSILON, "and from the fourth the rider is accelerating, not braking")
        );
    }

    // ------------------------------------------------------------- reversing

    @Test
    @DisplayName("reversing flat out earns nothing, because only forward power heats")
    void reversingFlatOutEarnsNothingBecauseOnlyForwardPowerHeats() {
        // THE REGRESSION GUARD for the second face of the same defect. On the unrepaired law this run
        // filled the furnace in exactly the 250 ticks a flat-out FORWARD run takes, having travelled
        // twenty blocks backwards — so "go flat out all the time and you are rewarded" was satisfied by
        // crawling in reverse at a fifth of the forward speed.
        final VehicleDriveSim.Trace reversing = VehicleDriveSim.drive(ShippedSledFixture.sled(), 250,
                VehicleDriveSim.holding(VehicleDriveSim.astern()));
        final VehicleDriveSim.Trace forwards = VehicleDriveSim.drive(ShippedSledFixture.sled(), 250,
                VehicleDriveSim.holding(VehicleDriveSim.fullThrottle()));

        assertAll(
                () -> assertEquals(0F, reversing.peakHeat(), 0F,
                        "the furnace never lights at all going backwards"),
                () -> assertEquals(19.860D, reversing.distanceBlocks(), 1.0E-3D,
                        "19.86 blocks astern"),
                () -> assertEquals(1F, forwards.finalState().heat(), 0F),
                () -> assertEquals(108.302D, forwards.distanceBlocks(), 1.0E-3D,
                        "against 108.30 forwards over the same 250 ticks")
        );
    }

    @Test
    @DisplayName("a hot sled that reverses loses its heat at the coasting rate, which is the honest rate")
    void aHotSledThatReversesLosesItsHeatAtTheCoastingRate() {
        // Asking astern is neither earning nor free: the rider is not asking the engine for the power it
        // is geared to deliver, so the furnace cools exactly as it does with no key down. That keeps the
        // three branches exhaustive with no third rate and no new key, which is why the repair introduced
        // neither.
        final VehicleDriveSim.Trace reversing = VehicleDriveSim.drive(ShippedSledFixture.sled(),
                VehicleDriveSim.rollingAt(0F, 1F), 400,
                VehicleDriveSim.holding(VehicleDriveSim.astern()));

        assertAll(
                () -> assertEquals(0.017588F, reversing.step(199).heat(), DRIFTED_EPSILON,
                        "0.98 to the two hundredth, which is what a share of the reading compounds to"),
                () -> assertEquals(3.0934E-4F, reversing.finalState().heat(), 1.0E-6F,
                        "and 0.98 to the four hundredth"),
                () -> assertEquals(-ShippedSledFixture.COAST_COOL
                                * reversing.step(398).heat(),
                        reversing.finalState().heatRatePerTick(), 1.0E-9F,
                        "the published rate being the coast share of what was there")
        );
    }

    @Test
    @DisplayName("the reverse rail carries the furnace, and it still cannot reach the drift gate")
    void theReverseRailCarriesTheFurnaceAndStillCannotReachTheDriftGate() {
        // Reverse IS scaled by heat, where the boost deliberately is not: the boost's argument is about a
        // key and a furnace is the drive train, which drives both ways. The rail is asserted from a driven
        // step rather than from the product, because scaling the target without the rail achieves nothing
        // — the clamp eats it — and that is the site this proves is live.
        //
        // The consequence nobody can reach: 0.092 b/t astern is still under the 0.12 gate, so a reverse
        // drift is unreachable. Note WHY that holds — it is now a property of vehicle.yml's heat ceiling
        // rather than of the two sled keys, since a speed multiplier of 1.5 would open it.
        final VehicleProfile sled = ShippedSledFixture.sled();
        final float hotRail = VehicleDriveSim.drive(sled,
                VehicleDriveSim.rollingAt(-ShippedSledFixture.REVERSE_SPEED, 1F), 1,
                VehicleDriveSim.holding(VehicleDriveSim.astern()))
                .finalState().forwardSpeedBlocksPerTick();
        final float coldRail = VehicleDriveSim.drive(ShippedSledFixture.sledWithoutMotor(),
                VehicleDriveSim.rollingAt(-ShippedSledFixture.REVERSE_SPEED, 0F), 1,
                VehicleDriveSim.holding(VehicleDriveSim.astern()))
                .finalState().forwardSpeedBlocksPerTick();
        final VehicleState driftAttempt = VehicleSolver.advance(
                VehicleDriveSim.rollingAt(-0.092F, 1F), VehicleDriveSim.asternDrifting(), sled, 1F)
                .next();

        assertAll(
                // 0.08 x 1.147 rather than x 1.15: one tick of the astern key already costs 2% of the
                // gauge under the proportional law, so the hottest reverse rail a rider can actually hold
                // is a shade under the product. The consequence below is unaffected and gets further from
                // the gate rather than closer.
                () -> assertEquals(-0.09176F, hotRail, 1.0E-4F, "0.08 x 1.147, reached astern"),
                () -> assertEquals(-ShippedSledFixture.REVERSE_SPEED, coldRail, EPSILON,
                        "against 0.08 with no furnace"),
                () -> assertTrue(0.092F < ShippedSledFixture.DRIFT_GATE,
                        "the hottest reverse speed is under the gate"),
                () -> assertEquals(TurnSide.NONE, driftAttempt.driftSide(),
                        "so a reverse drift resolves to no side"),
                () -> assertEquals(-ShippedSledFixture.COAST_COOL, driftAttempt.heatRatePerTick(),
                        EPSILON, "and earns no drift heat either")
        );
    }

    // ------------------------------------------------------------- the two rails

    @Test
    @DisplayName("a parked cold vehicle commands exactly zero whichever key is held")
    void aParkedColdVehicleCommandsExactlyZeroWhicheverKeyIsHeld() {
        // The rail asymmetry, reached by parking rather than by constructing a state. Cooling is skipped
        // at zero heat because there is nothing to cool, so an indicator needs no deadband: an exact zero
        // means no term applied.
        final VehicleProfile sled = ShippedSledFixture.sled();
        final VehicleDriveSim.Trace parked = VehicleDriveSim.drive(sled, 100,
                VehicleDriveSim.holding(VehicleDriveSim.coasting()));

        assertAll(
                () -> assertEquals(0F, parked.finalState().heatRatePerTick(), 0F),
                () -> assertEquals(0F, rate(sled, VehicleState.STOPPED, VehicleDriveSim.astern()), 0F),
                () -> assertEquals(0F, rate(sled, VehicleState.STOPPED, VehicleDriveSim.coasting()), 0F),
                () -> assertEquals(ShippedSledFixture.THROTTLE_HEAT,
                        rate(sled, VehicleState.STOPPED, VehicleDriveSim.fullThrottle()), EPSILON,
                        "but setting off heats, because there is nothing to cool and something to do")
        );
    }

    @Test
    @DisplayName("at a standstill the reverse key cools and only the forward key heats")
    void atAStandstillTheReverseKeyCoolsAndOnlyTheForwardKeyHeats() {
        // The exact-zero boundary the whole defect rested on. Neither key is a BRAKE here — there is
        // nothing to brake, and the predicate says so with no epsilon — but that is no longer the same
        // question as whether either key heats. Before the repair both of them did.
        final VehicleProfile sled = ShippedSledFixture.sled();
        final VehicleState parked = VehicleDriveSim.parkedAtHeat(0.5F);

        assertAll(
                () -> assertFalse(VehicleSolver.isBrakingRequest(-1F, 0F),
                        "the predicate is unchanged: a standstill has nothing to brake"),
                () -> assertFalse(VehicleSolver.isBrakingRequest(1F, 0F)),
                () -> assertEquals(-ShippedSledFixture.COAST_COOL * 0.5F,
                        rate(sled, parked, VehicleDriveSim.astern()), 1.0E-5F,
                        "and asking astern from a standstill coasts, at the coast share of a half gauge"),
                () -> assertEquals(ShippedSledFixture.THROTTLE_HEAT,
                        rate(sled, parked, VehicleDriveSim.fullThrottle()), EPSILON)
        );
    }

    @Test
    @DisplayName("the sled now stops 150 ticks AFTER the fire is readably out, where it used to be before")
    void theSledStopsAfterTheFireIsReadablyOut() {
        // Not a defect and worth having a number for, and the proportional law reversed its sign. The
        // cooling is speed-blind either way, but it is now much faster: the furnace leaves the hot band
        // after 26 ticks and is under a twentieth of the gauge at 149, while the sled itself still takes
        // 299 ticks to reach the rest threshold. Under the summed law the order was the other way round —
        // the fire was out at 501 and the sled had stopped 200 ticks earlier.
        //
        // What a rider sees is therefore the honest thing rather than a lie in either direction: a sled
        // still rolling with a cold gauge, where the heat genuinely is gone.
        final VehicleDriveSim.Trace coasting = VehicleDriveSim.drive(ShippedSledFixture.sled(),
                VehicleDriveSim.rollingAt(ShippedSledFixture.TOP_SPEED, 1F), 700,
                VehicleDriveSim.holding(VehicleDriveSim.coasting()));

        assertAll(
                () -> assertEquals(26, coasting.ticksToCoolTo(0.6F).orElseThrow(),
                        "out of the hot band after 1.3 s, against 10.05 s before"),
                () -> assertEquals(35, coasting.ticksToCoolTo(0.5F).orElseThrow(),
                        "the half-life is 35 ticks — 1.75 s — which is the whole commitment reward"),
                () -> assertEquals(149, coasting.ticksToCoolTo(0.05F).orElseThrow(),
                        "and 149 ticks, 7.45 s, to all but out: still 'un tiempo'"),
                () -> assertEquals(299, restSnapStep(coasting), "while the sled stops at tick 299"),
                () -> assertEquals(20.530D, coasting.distanceBlocks(), 1.0E-2D,
                        "a whole lift-off covers 20.53 blocks, unchanged — coasting reads no heat")
        );
    }

    // ------------------------------------------------------------- the drift, composed

    @Test
    @DisplayName("a drift on the throttle fills the furnace in 105 ticks against 250 for a straight line")
    void aDriftOnTheThrottleFillsTheFurnaceInAHundredAndFiveTicks() {
        // The owner's "derrapar lo hace", as a time. The two gains add, so a drifted corner is 2.4 times
        // faster to the redline than a straight — and it still costs no speed, which is pinned bit for
        // bit by VehicleDriftTest and re-measured here as a terminal speed.
        final VehicleDriveSim.Trace drifting = VehicleDriveSim.drive(ShippedSledFixture.sled(), 300,
                VehicleDriveSim.holding(VehicleDriveSim.fullThrottleDrifting()));
        final VehicleDriveSim.Trace straight = VehicleDriveSim.drive(ShippedSledFixture.sled(), 300,
                VehicleDriveSim.holding(VehicleDriveSim.fullThrottleTurning()));

        assertAll(
                () -> assertEquals(105, drifting.ticksToReachHeat(1F).orElseThrow(),
                        "5.25 seconds: the first few ticks are below the drift gate"),
                () -> assertEquals(250, straight.ticksToReachHeat(1F).orElseThrow(),
                        "against 12.5 seconds on the throttle alone"),
                () -> assertEquals(straight.finalState().forwardSpeedBlocksPerTick(),
                        drifting.finalState().forwardSpeedBlocksPerTick(), 0F,
                        "and the drifting sled is going exactly as fast")
        );
    }

    @Test
    @DisplayName("a drift now costs a brake only 5% of its cooling, where it used to cost half")
    void aDriftCostsABrakeOnlyFivePercentOfItsCooling() {
        // THE BALANCE FINDING THIS FILE USED TO CARRY, now closed by the proportional cooling and kept as
        // its measurement. Braking and coasting are exclusive because they are two statements about the
        // throttle, where a drift is a statement about the steering, so the law adds them — and under the
        // summed law the drift's 0.006 gain against the brake's 0.012 loss meant brake-drifting kept HALF
        // the cooling while buying 70% more heading for one extra key. Strictly dominant, and nothing
        // about the mechanism was wrong.
        //
        // The repair was a unit, not a branch: the brake now removes 0.120 of what is there, so at the top
        // of the gauge the drift's absolute gain is a twentieth of it. The drift keeps exactly 95.0% of the
        // cooling and the extra heading is paid for.
        final VehicleProfile sled = ShippedSledFixture.sled();
        final VehicleState hotRail = VehicleDriveSim.rollingAt(0.483F, 1F);
        final VehicleDriveSim.Trace plain = VehicleDriveSim.drive(sled, hotRail, 10,
                VehicleDriveSim.holding(new VehicleSteering(-1F, 0F, 1F, false, false)));
        final VehicleDriveSim.Trace drifted = VehicleDriveSim.drive(sled, hotRail, 10,
                VehicleDriveSim.holding(VehicleDriveSim.asternDrifting()));

        assertAll(
                () -> assertEquals(0.72150F, 1F - plain.finalState().heat(), DRIFTED_EPSILON,
                        "ten ticks of brake from the rail removes 0.72 of the gauge"),
                () -> assertEquals(0.68542F, 1F - drifted.finalState().heat(), DRIFTED_EPSILON),
                () -> assertEquals(0.950F,
                        (1F - drifted.finalState().heat()) / (1F - plain.finalState().heat()),
                        1.0E-3F, "the drift keeps 95.0% of it, against 50.0% under the summed law"),
                () -> assertEquals(plain.finalState().forwardSpeedBlocksPerTick(),
                        drifted.finalState().forwardSpeedBlocksPerTick(), 0F,
                        "and the drift costs not one bit of speed"),
                () -> assertEquals(19.504D, Math.abs(plain.sweptDegrees(0, 10)), 1.0E-3D),
                () -> assertEquals(33.156D, Math.abs(drifted.sweptDegrees(0, 10)), 1.0E-3D,
                        "70% more heading for the one extra key"),
                () -> assertEquals(9.342D, plain.arcRadiusBlocks(0, 10), 1.0E-2D),
                () -> assertEquals(5.495D, drifted.arcRadiusBlocks(0, 10), 1.0E-2D,
                        "on a line 41% tighter")
        );
    }

    @Test
    @DisplayName("a drift off the throttle settles at 0.30 instead of matching a held throttle")
    void aDriftOffTheThrottleSettlesAtItsOwnEquilibrium() {
        // THE SECOND BALANCE FINDING THIS FILE USED TO CARRY, also closed by the proportional cooling and
        // kept as its measurement. Under the summed law the drift gain less the coast loss was
        // 0.006 - 0.002 = 0.004, which is the throttle gain TO THE LAST DIGIT — so a rider asking the
        // engine for nothing at all earned 95% of the reward a held throttle earned, matched exactly
        // rather than approximately, over the whole 69 ticks the sled takes to fall through its own drift
        // gate.
        //
        // Proportionally, the same two coefficients instead define a FIXED POINT: driftHeat / coastCool,
        // which is 0.006 / 0.020 = 0.30. A coasting drift climbs to 0.30 from below and falls to it from
        // above, and it can never do better — so the free technique now has a ceiling of three tenths of
        // the gauge where a held throttle has the whole of it. That is the interior the law did not have.
        final VehicleProfile sled = ShippedSledFixture.sled();
        final VehicleState hotRail = VehicleDriveSim.rollingAt(0.483F, 0.5F);
        final VehicleDriveSim.Trace coastDrift = VehicleDriveSim.drive(sled, hotRail, 200,
                VehicleDriveSim.holding(VehicleDriveSim.coastingDrifting()));
        final VehicleDriveSim.Trace committed = VehicleDriveSim.drive(sled, hotRail, 69,
                VehicleDriveSim.holding(VehicleDriveSim.fullThrottle()));

        assertAll(
                () -> assertEquals(0.30F,
                        ShippedSledFixture.DRIFT_HEAT / ShippedSledFixture.COAST_COOL, 1.0E-5F,
                        "the fixed point, from the two coefficients alone"),
                () -> assertTrue(coastDrift.step(68).after().isDrifting(),
                        "the drift lasts 69 ticks before the speed falls through the gate"),
                () -> assertFalse(coastDrift.step(69).after().isDrifting()),
                () -> assertEquals(0.3496F, coastDrift.step(68).heat(), DRIFTED_EPSILON,
                        "and 69 ticks of it is most of the way from 0.5 down to the 0.30"),
                () -> assertEquals(0.7760F, committed.finalState().heat(), DRIFTED_EPSILON,
                        "where the same 69 ticks of held throttle reach 0.776"),
                () -> assertTrue(coastDrift.step(68).heat() < committed.finalState().heat(),
                        "so commitment is strictly ahead, which it was not")
        );
    }

    // ------------------------------------------------------------- the property a retune can break

    @Test
    @DisplayName("the heat law gives the same answer at 1, 2, 4 and 8 ticks a step inside one regime")
    void theHeatLawGivesTheSameAnswerAtEveryStepSizeInsideOneRegime() {
        // Step-size independence is the whole reason this layer is closed form, and a heat term that
        // multiplied by a step COUNT instead of the measured elapsed time would break it invisibly: a
        // furnace that filled faster on an idle server than on a loaded one.
        //
        // Measured on a window with no regime change in it — full throttle from cold crosses no zero and
        // no drift gate — because the solver decides its regime once per step from that step's own inputs,
        // and a window that changes regime legitimately disagrees. MotorHeatTest pins that half.
        final VehicleProfile sled = ShippedSledFixture.sled();

        assertAll(
                () -> assertEquals(0.960F, heatAfterTicksPerStep(sled, 1F, 240), DRIFTED_EPSILON),
                () -> assertEquals(0.960F, heatAfterTicksPerStep(sled, 2F, 240), DRIFTED_EPSILON),
                () -> assertEquals(0.960F, heatAfterTicksPerStep(sled, 4F, 240), DRIFTED_EPSILON),
                () -> assertEquals(0.960F, heatAfterTicksPerStep(sled, 8F, 240), DRIFTED_EPSILON),
                () -> assertEquals(0.480480F, speedAfterTicksPerStep(sled, 1F), EPSILON),
                () -> assertEquals(0.480480F, speedAfterTicksPerStep(sled, 8F), EPSILON,
                        "and the speed agrees to six decimals at both ends, where the only"
                                + " difference is the order 240 float products were accumulated in")
        );
    }

    @Test
    @DisplayName("the PROPORTIONAL cooling is step-size independent too, at 1, 2, 4, 8 and 9 ticks a step")
    void theProportionalCoolingIsStepSizeIndependentAtEveryStepSize() {
        // THE REGRESSION GUARD for the one thing the proportional cooling could have broken, and the
        // reason the loss is a geometric decay rather than `coolCoolPerTick * heat * ticks`.
        //
        // The naive product is linear in the step, so it is NOT step-size independent — measured over the
        // same 360 ticks it reads 0.000694 at one tick a step, 0.00205 at four and 0.00394 at nine — and
        // worse, a share of the heat multiplied by an unbounded step can exceed the heat it is a share of,
        // which takes the furnace NEGATIVE on a long stall and makes VehicleState refuse it. The decay
        // cannot: it is bounded by construction, and it is the same closed form the friction uses.
        //
        // Nine is in the table on purpose. One, two, four and eight divide 360 and are exact in binary, so
        // a term that was wrong in a way powers of two hide would pass four of these five. Nine is the one
        // that catches it.
        final VehicleProfile sled = ShippedSledFixture.sled();
        final float settled = (float) Math.pow(1F - ShippedSledFixture.COAST_COOL, 360);

        assertAll(
                () -> assertEquals(6.94049E-4F, coolingAfterTicksPerStep(sled, 1F), 1.0E-8F),
                () -> assertEquals(6.94049E-4F, coolingAfterTicksPerStep(sled, 2F), 1.0E-8F),
                () -> assertEquals(6.94049E-4F, coolingAfterTicksPerStep(sled, 4F), 1.0E-8F),
                () -> assertEquals(6.94049E-4F, coolingAfterTicksPerStep(sled, 8F), 1.0E-8F),
                () -> assertEquals(6.94049E-4F, coolingAfterTicksPerStep(sled, 9F), 1.0E-8F,
                        "nine ticks a step, which divides neither 2 nor the tick count exactly"),
                () -> assertEquals(settled, coolingAfterTicksPerStep(sled, 1F), 1.0E-8F,
                        "and the answer is (1 - coastCool) to the 360th, which is what a closed form"
                                + " means"),
                // The same five step sizes on the throttle, which is the no-cooling regime and therefore
                // the one a committed driver is in for every tick of a flat-out run.
                () -> assertEquals(0.864F, heatAfterTicksPerStep(sled, 1F, 216), DRIFTED_EPSILON),
                () -> assertEquals(0.864F, heatAfterTicksPerStep(sled, 9F, 216), DRIFTED_EPSILON,
                        "216 ticks of throttle, at one tick a step and at nine")
        );
    }

    // ------------------------------------------------------------- helpers

    private static float rate(
            VehicleProfile profile,
            VehicleState state,
            VehicleSteering steering
    ) {
        return VehicleSolver.advance(state, steering, profile, 1F).next().heatRatePerTick();
    }

    private static float heatAfter(VehicleSteering steering, int ticks) {
        return VehicleDriveSim.drive(ShippedSledFixture.sled(),
                        VehicleDriveSim.rollingAt(ShippedSledFixture.TOP_SPEED, 1F), ticks,
                        VehicleDriveSim.holding(steering))
                .finalState().heat();
    }

    private static float heatAfterTicksPerStep(
            VehicleProfile profile,
            float ticksPerStep,
            int ticks
    ) {
        return runAtTicksPerStep(profile, ticksPerStep, ticks).finalState().heat();
    }

    private static float speedAfterTicksPerStep(VehicleProfile profile, float ticksPerStep) {
        return runAtTicksPerStep(profile, ticksPerStep, 240)
                .finalState().forwardSpeedBlocksPerTick();
    }

    private static VehicleDriveSim.Trace runAtTicksPerStep(
            VehicleProfile profile,
            float ticksPerStep,
            int ticks
    ) {
        return VehicleDriveSim.drive(profile, VehicleState.STOPPED,
                (int) (ticks / ticksPerStep), ticksPerStep,
                VehicleDriveSim.holding(VehicleDriveSim.fullThrottle()), index -> 0F);
    }

    /**
     * The heat left after 360 ticks of pure coasting from a full furnace, at {@code ticksPerStep}.
     *
     * <p>Driven with the reverse key held from a dead standstill rather than with nothing held, which is
     * deliberate: a neutral steering below the rest threshold makes the harness apply the stepper's own
     * snap, and the question here is the cooling law and not the snap. Asking astern from a standstill is
     * the coasting branch — {@code isBrakingRequest} is false at exactly zero speed and stays false once
     * the sled is travelling the way the key asks — so the whole run is one regime at one rate.
     */
    private static float coolingAfterTicksPerStep(VehicleProfile profile, float ticksPerStep) {
        return VehicleDriveSim.drive(profile, VehicleDriveSim.parkedAtHeat(1F),
                        (int) (360F / ticksPerStep), ticksPerStep,
                        VehicleDriveSim.holding(VehicleDriveSim.astern()), index -> 0F)
                .finalState().heat();
    }

    /** The step the rest snap landed on, counting from one, or {@code -1} if it never did. */
    private static int restSnapStep(VehicleDriveSim.Trace trace) {
        for (int index = 0; index < trace.size(); index++) {
            if (trace.step(index).speed() == 0F) {
                return index + 1;
            }
        }
        return -1;
    }

    /** Every step of {@code trace} is at most as hot as the one before it, with no exceptions. */
    private static void assertMonotonicallyCooling(VehicleDriveSim.Trace trace) {
        float previous = trace.initial().heat();
        for (int index = 0; index < trace.size(); index++) {
            final float heat = trace.step(index).heat();
            assertTrue(heat <= previous, "step " + index + " heated from " + previous + " to " + heat);
            previous = heat;
        }
    }
}
