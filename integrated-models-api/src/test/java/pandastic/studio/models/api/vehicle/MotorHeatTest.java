package pandastic.studio.models.api.vehicle;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The heat law: every term in isolation, every term in combination, both rails, and the property a heat
 * integrator can silently break.
 *
 * <p>The law is a handful of expressions inside {@link VehicleSolver#advance} and has no object of its
 * own, so it is driven through the solver — which is the only way it can be reached and also the only way
 * it is ever used, exactly as the drift is.
 *
 * <p>{@link #oneStepOfFourTicksEqualsFourStepsOfOneForEveryTermSeparately()} is the one worth naming.
 * Step-size independence is the whole reason this layer is closed form rather than integrated, and a heat
 * term that multiplied by a step count instead of the measured elapsed time would break it in a way
 * nothing visible would report: a vehicle's furnace would fill faster on an idle server than on a loaded
 * one.
 */
class MotorHeatTest {

    /** How close two heat figures have to be to count as the same answer. */
    private static final float EPSILON = 1.0E-6F;

    private static final RiderIntent THROTTLE = RiderIntent.ofBits(RiderIntent.FORWARD_BIT);
    private static final RiderIntent ASTERN = RiderIntent.ofBits(RiderIntent.BACKWARD_BIT);
    private static final RiderIntent COASTING = RiderIntent.NONE;
    private static final RiderIntent DRIFT_RIGHT = RiderIntent.ofBits(
            RiderIntent.FORWARD_BIT | RiderIntent.RIGHT_BIT | RiderIntent.JUMP_BIT);
    private static final RiderIntent DRIFT_RIGHT_COASTING = RiderIntent.ofBits(
            RiderIntent.RIGHT_BIT | RiderIntent.JUMP_BIT);

    private static VehicleSteering steering(RiderIntent intent) {
        return VehicleSteering.of(intent, ControlScheme.TURNING);
    }

    /** A state rolling ahead fast enough to clear the fixture's drift gate, at {@code heat}. */
    private static VehicleState rolling(float heat) {
        return new VehicleState(0.5F, 0F, 0F, TurnSide.NONE, heat, 0F, 0F);
    }

    private static VehicleState step(VehicleState from, RiderIntent intent, VehicleProfile profile,
                                     float ticks) {
        return VehicleSolver.advance(from, steering(intent), profile, ticks).next();
    }

    // ------------------------------------------------------------- the terms, one at a time

    @Test
    void sustainedThrottleReachesFullHeatInTheDerivedTickCount() {
        // The fixture's throttle rate is 1/250 a tick, which is the derivation: 250 ticks — twelve and a
        // half seconds — of flat-out throttle from cold to redline, so the reward is a COMMITMENT and
        // not a tap. The figure is pinned here because it is the whole feel of the feature.
        final VehicleProfile car = VehicleFixtures.furnaceCar();

        VehicleState state = rolling(0F);
        for (int tick = 0; tick < 249; tick++) {
            state = step(state, THROTTLE, car, 1F);
        }
        final VehicleState justShort = state;
        final VehicleState redlined = step(state, THROTTLE, car, 1F);

        assertAll(
                () -> assertTrue(justShort.heat() < 1F, "249 ticks must not be enough"),
                () -> assertEquals(1F, redlined.heat(), EPSILON),
                () -> assertEquals(0.996F, justShort.heat(), 1.0E-4F)
        );
    }

    @Test
    void coolingIsAShareOfTheHeatTheVehicleHasAndThereforeHalvesWithTheGauge() {
        // The gain is absolute and the loss is proportional, which is the whole of the balance review's
        // one structural finding. So a coasting tick removes 0.002 OF THE READING rather than 0.002 of
        // full scale, and the rate a half-full furnace publishes is exactly half the rate a full one does.
        //
        // That is the property, and it is asserted as a property rather than as the two figures: an
        // absolute figure is what the summed law had, and re-pinning one here would let the proportional
        // term be reverted without this file noticing.
        final VehicleProfile car = VehicleFixtures.furnaceCar();

        final VehicleState heated = step(rolling(0.5F), THROTTLE, car, 1F);
        final VehicleState half = step(rolling(0.5F), COASTING, car, 1F);
        final VehicleState full = step(rolling(1F), COASTING, car, 1F);

        assertAll(
                () -> assertEquals(0.504F, heated.heat(), EPSILON, "the gain is untouched"),
                () -> assertEquals(0.004F, heated.heatRatePerTick(), EPSILON),
                () -> assertEquals(0.499F, half.heat(), EPSILON, "0.002 OF 0.5, not 0.002 of full scale"),
                () -> assertEquals(-0.001F, half.heatRatePerTick(), EPSILON),
                () -> assertEquals(full.heatRatePerTick() / 2F, half.heatRatePerTick(), 0F,
                        "and the rate is exactly linear in the heat, to the bit")
        );
    }

    @Test
    void brakeCoolingIsExactlySixTimesCoastCooling() {
        // A RATIO rather than a figure, which is what the requirement is: braking has to reduce the heat
        // drastically COMPARED WITH simply lifting off, so the number that matters is the factor. It now
        // holds at EVERY heat rather than only while there is still speed to lose, because both terms are
        // shares of the same quantity — which is what the proportional law bought.
        //
        // The tolerance is 1.0E-3 rather than this file's EPSILON and that is derived, not slack: the
        // geometric loss is `1 - (float) pow(1 - rate, ticks)`, and subtracting a number near one from one
        // loses about five significant digits, so a rate of 0.002 carries roughly 1.3E-5 of relative
        // error. The measured ratio is 6.00008; the claim is the six, not the fifth decimal of it.
        final VehicleProfile car = VehicleFixtures.furnaceCar();

        final VehicleState braked = step(rolling(0.5F), ASTERN, car, 1F);
        final VehicleState coasted = step(rolling(0.5F), COASTING, car, 1F);

        assertAll(
                () -> assertEquals(-0.006F, braked.heatRatePerTick(), 1.0E-5F,
                        "0.012 of a half-full gauge"),
                () -> assertEquals(-0.001F, coasted.heatRatePerTick(), 1.0E-5F,
                        "against 0.002 of the same half"),
                () -> assertEquals(6F, braked.heatRatePerTick() / coasted.heatRatePerTick(), 1.0E-3F),
                () -> assertEquals(6F,
                        step(rolling(1F), ASTERN, car, 1F).heatRatePerTick()
                                / step(rolling(1F), COASTING, car, 1F).heatRatePerTick(), 1.0E-3F,
                        "and the same six at the top of the gauge")
        );
    }

    @Test
    void driftHeatAddsToTheThrottleGainRatherThanReplacingIt() {
        // The reward structure asked for: a drift held on the throttle earns both, which is what makes
        // drifting the fast way to heat and therefore a technique rather than only cosmetic.
        final VehicleProfile drifter = VehicleFixtures.furnaceDrifter();

        final VehicleState drifting = step(rolling(0.5F), DRIFT_RIGHT, drifter, 1F);
        final VehicleState throttleOnly = step(rolling(0.5F), THROTTLE, drifter, 1F);
        final VehicleState driftOffThrottle = step(rolling(0.5F), DRIFT_RIGHT_COASTING, drifter, 1F);

        assertAll(
                () -> assertTrue(drifting.isDrifting()),
                () -> assertEquals(0.010F, drifting.heatRatePerTick(), EPSILON,
                        "0.004 of throttle plus 0.006 of drift"),
                () -> assertEquals(0.004F, throttleOnly.heatRatePerTick(), EPSILON),
                // Coasting through a drift gains the drift term and loses the coast term, which is the
                // sum and not an exclusion: only braking and coasting are exclusive.
                () -> assertTrue(driftOffThrottle.isDrifting()),
                () -> assertEquals(0.005F, driftOffThrottle.heatRatePerTick(), 1.0E-5F,
                        "0.006 of drift less 0.002 of the half-full gauge")
        );
    }

    @Test
    void brakingAndCoastingAreExclusive() {
        // Braking is the strictly stronger statement, and the point of two rates is that they differ by
        // a factor rather than compound. A braking step therefore loses the brake's share of the gauge and
        // not the brake's plus the coast's: 0.012 of 0.5 rather than 0.014 of it.
        final VehicleProfile car = VehicleFixtures.furnaceCar();

        assertEquals(-0.006F, step(rolling(0.5F), ASTERN, car, 1F).heatRatePerTick(), 1.0E-5F);
    }

    @Test
    void brakingIsRecognisedBothWaysRound() {
        final VehicleProfile car = VehicleFixtures.furnaceCar();

        // Asking astern while rolling ahead, and asking ahead while rolling astern. Both are the rider
        // pressing the opposite key, which is what braking means here.
        final VehicleState aheadBraking = step(rolling(0.5F), ASTERN, car, 1F);
        final VehicleState asternBraking = step(
                new VehicleState(-0.3F, 0F, 0F, TurnSide.NONE, 0.5F, 0F, 0F), THROTTLE, car, 1F);

        assertAll(
                () -> assertEquals(-0.006F, aheadBraking.heatRatePerTick(), 1.0E-5F),
                () -> assertEquals(-0.006F, asternBraking.heatRatePerTick(), 1.0E-5F)
        );
    }

    @Test
    void settingOffFromAStandstillIsNotBrakingAndOnlyTheForwardKeyHeats() {
        // There is nothing to brake. The predicate needs no epsilon for this: the caller snaps a coasting
        // vehicle to a dead stop and the state constructor folds negative zero, so the question is exact.
        //
        // But "not braking" is not the same question as "heats", and conflating the two is what made a
        // held brake refill the furnace: the gain is gated on a POSITIVE throttle, so asking astern from
        // a standstill coasts. See VehicleSolver#automaticHeatRate for what that cost before it did.
        final VehicleProfile car = VehicleFixtures.furnaceCar();
        final VehicleState parked = new VehicleState(0F, 0F, 0F, TurnSide.NONE, 0.5F, 0F, 0F);

        assertAll(
                () -> assertFalse(VehicleSolver.isBrakingRequest(1F, 0F)),
                () -> assertFalse(VehicleSolver.isBrakingRequest(-1F, 0F)),
                () -> assertEquals(0.004F, step(parked, THROTTLE, car, 1F).heatRatePerTick(), EPSILON),
                () -> assertEquals(-0.001F, step(parked, ASTERN, car, 1F).heatRatePerTick(), 1.0E-5F,
                        "asking astern is not braking here, and it is not forward power either")
        );
    }

    @Test
    void reversingUnderPowerCoastsRatherThanEarningTheThrottlesHeat() {
        // The other half of the same gate, and the second face of the defect: `throttle != 0F` is true of
        // the reverse key, so a vehicle crawling backwards used to fill its furnace at exactly the rate a
        // flat-out forward run does. Only forward power heats.
        final VehicleProfile car = VehicleFixtures.furnaceCar();
        final VehicleState reversing = new VehicleState(-0.2F, 0F, 0F, TurnSide.NONE, 0.5F, 0F, 0F);

        assertAll(
                () -> assertFalse(VehicleSolver.isBrakingRequest(-1F, -0.2F),
                        "asking astern while already astern is not braking"),
                () -> assertEquals(-0.001F, step(reversing, ASTERN, car, 1F).heatRatePerTick(), 1.0E-5F,
                        "so it takes the coasting rate, which is the honest reading")
        );
    }

    // ------------------------------------------------------------- step-size independence

    @Test
    void oneStepOfFourTicksEqualsFourStepsOfOneForEveryTermSeparately() {
        // On a chassis whose SPEED barely moves over the window, which is deliberate and is the one
        // subtlety in this file. The heat law is step-size independent for a fixed regime, and the regime
        // is chosen from the speed — so a chassis that brakes to a standstill or coasts below its drift
        // gate inside four ticks changes regime mid-window and the two runs legitimately disagree. That
        // is the solver reading its own inputs once per step and is tested separately below; mixing the
        // two here would have made this test assert the opposite of what it is for.
        final VehicleProfile steady = steadyChassis();

        assertAll(
                () -> assertStepSizeIndependent(steady, THROTTLE, 0F),
                () -> assertStepSizeIndependent(steady, COASTING, 0.5F),
                () -> assertStepSizeIndependent(steady, ASTERN, 0.5F),
                () -> assertStepSizeIndependent(steady, DRIFT_RIGHT, 0.2F)
        );
    }

    @Test
    void theOneRegimeThatIsBothEarningAndCoolingAgreesToSecondOrderRatherThanExactly() {
        // The one place the proportional cooling costs something, stated with its size rather than left
        // for somebody to find. A pure gain is a rate times the step and a pure loss is a geometric decay
        // over the step; both are exact at any step size. Their SUM is not, because four single ticks
        // decay each tick's gain by the ticks that follow it while one four-tick step adds the whole gain
        // after the decay:
        //
        //   iterated   h.r^n + g.(1 + r + ... + r^(n-1))
        //   one step   h.r^n + g.n                        where r = 1 - coolRate
        //
        // so the gap is g.(n - (1 - r^n)/(1 - coolRate)), which is about g.coolRate.n.(n-1)/2. Here that
        // is 0.006 x 0.002 x 6 = 7.2E-5 of the gauge for a four-tick step — the fixture's drift gain
        // against its coast rate — and on the shipped sled's worst case, a drift held on the BRAKE, it is
        // 0.006 x 0.120 x 6 = 0.004, four tenths of one per cent.
        //
        // Second order in (rate x ticks) and therefore invisible, but it is a real narrowing of this
        // layer's step-size guarantee and it only exists for a step that both earns and cools: drifting
        // off the throttle, or drifting on the brake. Every other regime is still exact, which is what the
        // test above asserts.
        final VehicleProfile steady = steadyChassis();

        VehicleState stepped = rolling(0.2F);
        for (int tick = 0; tick < 4; tick++) {
            stepped = step(stepped, DRIFT_RIGHT_COASTING, steady, 1F);
        }
        final VehicleState jumped = step(rolling(0.2F), DRIFT_RIGHT_COASTING, steady, 4F);

        final VehicleState four = stepped;
        assertAll(
                () -> assertEquals(0.2223329F, four.heat(), EPSILON),
                () -> assertEquals(0.2224048F, jumped.heat(), EPSILON),
                () -> assertEquals(7.2E-5F, jumped.heat() - four.heat(), 1.0E-6F,
                        "gain x coolRate x n(n-1)/2, which is the whole of the disagreement"),
                () -> assertEquals(0.006F * 0.002F * 6F, jumped.heat() - four.heat(), 1.0E-6F,
                        "and the closed form predicts it from the two coefficients alone")
        );
    }

    @Test
    void aRegimeIsDecidedOnceFromTheStepsOwnInputsAndNotResampledInsideIt() {
        // The other half of the above, and it is correct rather than a limitation: one step is one
        // decision. A four-tick step that begins above the drift gate earns four ticks of drift heat even
        // though the vehicle would have coasted below the gate part-way through, exactly as it covers the
        // distance its own speed implies rather than re-deciding the speed half way.
        //
        // The same property the drift side already has — resolved once, read once — and the reason a
        // stalled server gets a vehicle that responds late rather than one that travels differently.
        final VehicleProfile drifter = VehicleFixtures.furnaceDrifter();

        VehicleState stepped = rolling(0.2F);
        for (int tick = 0; tick < 4; tick++) {
            stepped = step(stepped, DRIFT_RIGHT_COASTING, drifter, 1F);
        }
        final VehicleState jumped = step(rolling(0.2F), DRIFT_RIGHT_COASTING, drifter, 4F);

        final VehicleState four = stepped;
        assertAll(
                // Four single ticks: the fourth one comes in below the gate, because this chassis halves
                // its speed every tick, so it earns coasting instead of drifting.
                () -> assertEquals(0.2163329F, four.heat(), EPSILON),
                () -> assertEquals(0.2224048F, jumped.heat(), EPSILON),
                () -> assertTrue(jumped.heat() > four.heat())
        );
    }

    @Test
    void aZeroTickStepIntegratesNothingAndRepublishesTheStateUnchanged() {
        final VehicleProfile car = VehicleFixtures.furnaceCar();
        final VehicleState hot = rolling(0.5F);

        final VehicleMove move = VehicleSolver.advance(hot, steering(THROTTLE), car, 0F);

        assertAll(
                () -> assertEquals(0.5F, move.next().heat(), 0F),
                () -> assertEquals(0F, move.next().heatRatePerTick(), 0F,
                        "nothing was commanded, because no time passed")
        );
    }

    // ------------------------------------------------------------- the manual transmission

    @Test
    void aManualTransmissionBlendsTowardTheCommandedFractionAndIgnoresTheDrivingActions() {
        final VehicleProfile locomotive = manual(0.5F);

        // Half the remaining gap per tick, from cold, toward a commanded three quarters.
        final VehicleState first = VehicleSolver
                .advance(rolling(0F), steering(THROTTLE), locomotive, 1F, 0.75F).next();
        final VehicleState second = VehicleSolver
                .advance(first, steering(THROTTLE), locomotive, 1F, 0.75F).next();

        assertAll(
                () -> assertEquals(0.375F, first.heat(), EPSILON),
                () -> assertEquals(0.5625F, second.heat(), EPSILON),
                // The rate is the difference the law produced, so a reader sees the furnace rising even
                // though no driving-action term was read.
                () -> assertEquals(0.375F, first.heatRatePerTick(), EPSILON),
                // And the four driving rates are genuinely not read: the throttle was held the whole
                // time and a cold automatic would have gained 0.004 instead of 0.375.
                () -> assertEquals(0.004F, VehicleSolver
                        .advance(rolling(0F), steering(THROTTLE), VehicleFixtures.furnaceCar(), 1F)
                        .next().heatRatePerTick(), EPSILON)
        );
    }

    @Test
    void aManualFurnaceNobodyStokesGoesOut() {
        // The identity the four-argument form substitutes, and it is a genuine one rather than a
        // convenience: a locomotive with no fireman is a cold locomotive.
        final VehicleProfile locomotive = manual(0.5F);

        final VehicleState first =
                VehicleSolver.advance(rolling(1F), steering(THROTTLE), locomotive, 1F).next();

        assertAll(
                () -> assertEquals(0.5F, first.heat(), EPSILON),
                () -> assertEquals(-0.5F, first.heatRatePerTick(), EPSILON)
        );
    }

    @Test
    void aManualBlendIsStepSizeIndependentToo() {
        final VehicleProfile locomotive = manual(0.5F);

        VehicleState stepped = rolling(0F);
        for (int tick = 0; tick < 4; tick++) {
            stepped = VehicleSolver.advance(stepped, steering(COASTING), locomotive, 1F, 1F).next();
        }
        final VehicleState jumped =
                VehicleSolver.advance(rolling(0F), steering(COASTING), locomotive, 4F, 1F).next();

        assertEquals(stepped.heat(), jumped.heat(), EPSILON);
    }

    @Test
    void aManualBlendOfOneSnapsWhichIsTheIdentity() {
        final VehicleProfile locomotive = manual(1F);

        assertEquals(0.625F, VehicleSolver
                .advance(rolling(0F), steering(COASTING), locomotive, 1F, 0.625F).next().heat(),
                EPSILON);
    }

    @Test
    void aCommandedFractionOutsideTheUnitRangeIsClampedRatherThanRefused() {
        // A demand is a consumer's instruction about a fraction, and the two ends of the fraction are
        // what they mean: everything above one is full, everything below zero is out.
        final VehicleProfile locomotive = manual(1F);

        assertAll(
                () -> assertEquals(1F, VehicleSolver
                        .advance(rolling(0F), steering(COASTING), locomotive, 1F, 5F).next().heat()),
                () -> assertEquals(0F, VehicleSolver
                        .advance(rolling(1F), steering(COASTING), locomotive, 1F, -5F).next().heat())
        );
    }

    @Test
    void anAutomaticTransmissionIgnoresACommandedFractionEntirely() {
        final VehicleProfile car = VehicleFixtures.furnaceCar();

        final VehicleState ignored = VehicleSolver
                .advance(rolling(0F), steering(COASTING), car, 1F, 1F).next();

        // Cold and coasting: the cooling term is skipped at zero heat, so the rate is exactly zero and
        // the demand changed nothing at all.
        assertAll(
                () -> assertEquals(0F, ignored.heat(), 0F),
                () -> assertEquals(0F, ignored.heatRatePerTick(), 0F)
        );
    }

    private static void assertStepSizeIndependent(VehicleProfile profile, RiderIntent intent,
                                                  float startingHeat) {
        VehicleState stepped = rolling(startingHeat);
        for (int tick = 0; tick < 4; tick++) {
            stepped = step(stepped, intent, profile, 1F);
        }
        final VehicleState jumped = step(rolling(startingHeat), intent, profile, 4F);

        assertEquals(stepped.heat(), jumped.heat(), EPSILON,
                "four single ticks and one step of four must agree");
    }

    /**
     * The furnace on a chassis that holds its speed, so a four-tick window stays in one regime.
     *
     * <p>No friction, so coasting keeps the speed exactly; an acceleration and a braking rate of a
     * hundredth, so four ticks of either move the speed by 0.04 and nothing crosses zero or the drift
     * gate. Every figure is exact in binary.
     */
    private static VehicleProfile steadyChassis() {
        return VehicleProfile.builder(VehicleFixtures.HOT_BOUNDS)
                .forwardSpeed(1F)
                .reverseSpeed(0.5F)
                .acceleration(0.01F)
                .braking(0.01F)
                .friction(0F)
                .turnRate(10F)
                .driftTurn(2F)
                .driftMinSpeed(0.1F)
                .motor(VehicleFixtures.furnace())
                .build();
    }

    /** A locomotive: manual, no driving-action rates at all, blending at {@code blend} a tick. */
    private static VehicleProfile manual(float blend) {
        return VehicleProfile.builder(VehicleFixtures.HOT_BOUNDS)
                .forwardSpeed(1F)
                .reverseSpeed(0.5F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .motor(MotorResponse.builder()
                        .transmission(MotorTransmission.MANUAL)
                        .manualHeatBlend(blend)
                        .speedMultiplier(1.5F)
                        .torqueMultiplier(2F)
                        .build())
                .build();
    }
}
