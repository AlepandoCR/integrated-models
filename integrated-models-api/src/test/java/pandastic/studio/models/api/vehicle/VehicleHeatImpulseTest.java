package pandastic.studio.models.api.vehicle;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The seventh argument of {@link VehicleSolver#advance}: heat delivered from outside the law.
 *
 * <h2>What this suite is defending</h2>
 * Three things, and the first two are properties rather than values. That a zero impulse is the identity,
 * so the existing fleet is untouched — asserted as record equality against the six-argument form rather
 * than component by component, because that is the only form of the assertion a future component cannot
 * slip past. That the impulse reaches <strong>exactly two expressions</strong>, the heat and the published
 * rate, so "an outside impulse costs nothing and buys nothing except heat" is the absence of a term and
 * not a coefficient somebody could retune. And that the rail behaves the way the boost's own impulse does,
 * including on the one step both land, which is the case a single folded clamp would get wrong.
 *
 * <h2>Why the fixtures here have a motor with no rates</h2>
 * Because an assertion about the impulse has to be an assertion about the impulse. {@code furnaceCar()}'s
 * law moves the heat every step, so every figure would be the impulse plus a gain or minus a decay and
 * none of them would be exact in binary. A furnace whose four driving-action rates are all zero
 * contributes a commanded rate of exactly {@code 0F} at every steering — the decay of zero is the
 * identity and the gain is absent — so the heat after a step is exactly {@code clamp(before + impulse)}
 * and the published rate is exactly {@code impulse / ticks}.
 */
class VehicleHeatImpulseTest {

    private static final float EPSILON = 1.0E-6F;

    /**
     * A furnace that earns and loses nothing, and buys half again on the top speed.
     *
     * <p>The two multipliers are 1.5 and 2 for {@code VehicleFixtures#furnace()}'s reason: they are exact
     * in binary, so a factor can be asserted to the last bit.
     */
    private static @NotNull MotorResponse inertFurnace() {
        return MotorResponse.builder()
                .speedMultiplier(1.5F)
                .torqueMultiplier(2F)
                .build();
    }

    /** The same furnace with a pulsed boost, so that two impulses can land on one step. */
    private static @NotNull MotorResponse pulsedFurnace() {
        return MotorResponse.builder()
                .boostHeatImpulse(0.25F)
                .boostDuration(30F)
                .speedMultiplier(1.5F)
                .torqueMultiplier(2F)
                .build();
    }

    private static @NotNull VehicleProfile carWith(@NotNull MotorResponse motor) {
        return VehicleProfile.builder(VehicleFixtures.HOT_BOUNDS)
                .forwardSpeed(1F)
                .reverseSpeed(0.5F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .driftTurn(2F)
                .driftMinSpeed(0.1F)
                .motor(motor)
                .build();
    }

    /** A manual furnace that closes half the gap to the commanded fraction each tick. */
    private static @NotNull VehicleProfile locomotive(float blendPerTick) {
        return VehicleProfile.builder(VehicleFixtures.HOT_BOUNDS)
                .forwardSpeed(1F)
                .reverseSpeed(0.5F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .motor(MotorResponse.builder()
                        .transmission(MotorTransmission.MANUAL)
                        .manualHeatBlend(blendPerTick)
                        .speedMultiplier(1.5F)
                        .torqueMultiplier(2F)
                        .build())
                .build();
    }

    private static @NotNull VehicleState at(float heat) {
        return new VehicleState(0.5F, 0F, 90F, TurnSide.NONE, heat, 0F, 0F);
    }

    /** Nothing held. */
    private static final @NotNull VehicleSteering NEUTRAL = VehicleSteering.NEUTRAL;

    /** Forward only, which is the one regime an automatic furnace does no cooling in. */
    private static final @NotNull VehicleSteering THROTTLE =
            new VehicleSteering(1F, 0F, 0F, false, false);

    /** Forward with the sprint key down, which arms a burst on a profile whose boost is a pulse. */
    private static final @NotNull VehicleSteering BOOSTING =
            new VehicleSteering(1F, 0F, 0F, true, false);

    /** Forward, left and jump: a drift, so that the drift gain and the boost key are both reachable. */
    private static final @NotNull VehicleSteering DRIFTING =
            new VehicleSteering(1F, 0F, -1F, true, true);

    /** Every combination the identity sweep walks. */
    private static final @NotNull VehicleSteering[] EVERY_INPUT =
            {NEUTRAL, THROTTLE, BOOSTING, DRIFTING};

    // ------------------------------------------------------------------ the identity

    @Test
    void aZeroImpulseIsTheSixArgumentFormForEveryInput() {
        // Record equality rather than a walk over the components, which is what makes this assertion
        // survive a future component being added to VehicleMove or VehicleState.
        final VehicleProfile[] profiles = {
                carWith(inertFurnace()), carWith(pulsedFurnace()),
                VehicleFixtures.furnaceCar(), VehicleFixtures.car(), locomotive(0.5F)};
        assertAll(() -> {
            for (final VehicleProfile profile : profiles) {
                for (final VehicleSteering keys : EVERY_INPUT) {
                    for (final float heat : new float[]{0F, 0.3F, 1F}) {
                        for (final boolean airborne : new boolean[]{false, true}) {
                            for (final float ticks : new float[]{1F, 2.5F}) {
                                assertEquals(
                                        VehicleSolver.advance(at(heat), keys, profile, ticks,
                                                0.4F, airborne),
                                        VehicleSolver.advance(at(heat), keys, profile, ticks,
                                                0.4F, airborne, 0F),
                                        "a zero impulse must be bit-for-bit the form without one");
                            }
                        }
                    }
                }
            }
        });
    }

    // ------------------------------------------------------------------ the heat it moves

    @Test
    void thePositiveImpulseIsAddedToTheHeatAndNothingElseIs() {
        final VehicleMove move = VehicleSolver.advance(at(0.25F), THROTTLE,
                carWith(inertFurnace()), 1F, 0F, false, 0.5F);

        assertEquals(0.75F, move.next().heat(), EPSILON);
    }

    @Test
    void theNegativeImpulseIsSubtracted() {
        final VehicleMove move = VehicleSolver.advance(at(0.75F), THROTTLE,
                carWith(inertFurnace()), 1F, 0F, false, -0.5F);

        assertEquals(0.25F, move.next().heat(), EPSILON);
    }

    @Test
    void itIsClampedWithTheHeatRatherThanRefused() {
        // A caller computing a share of somebody else's gauge should not have to clamp twice, which is
        // Vehicle#stokeMotor's own rule. The unit range is what makes every multiplier that reads the heat
        // a lerp, so the clamp is not a tuning choice.
        final VehicleProfile car = carWith(inertFurnace());

        assertAll(
                () -> assertEquals(1F, VehicleSolver.advance(at(0.9F), THROTTLE,
                        car, 1F, 0F, false, 4F).next().heat()),
                () -> assertEquals(0F, VehicleSolver.advance(at(0.1F), THROTTLE,
                        car, 1F, 0F, false, -4F).next().heat())
        );
    }

    // ------------------------------------------------------------------ the gauge

    @Test
    void theWholeImpulseReachesThePublishedRateDividedByTheStep() {
        // The boost impulse's paid-for lesson, restated: a figure published as "what the law asked for
        // this step" that omits the largest thing that happened to the furnace puts a rising arrow on a
        // gauge that just fell. Divided by the step so that rate x ticks is the heat delivered at any step
        // size, which is what makes the figure an average rate rather than a per-step total.
        assertAll(
                () -> assertEquals(0.4F, VehicleSolver.advance(at(0.2F), THROTTLE,
                        carWith(inertFurnace()), 1F, 0F, false, 0.4F)
                        .next().heatRatePerTick(), EPSILON),
                () -> assertEquals(0.1F, VehicleSolver.advance(at(0.2F), THROTTLE,
                        carWith(inertFurnace()), 4F, 0F, false, 0.4F)
                        .next().heatRatePerTick(), EPSILON,
                        "four ticks of the same delivery is a quarter of the rate")
        );
    }

    @Test
    void thePublishedRateCarriesTheWholeImpulseEvenWhereTheRailDiscardedMostOfIt() {
        // "Before the unit clamp" is the documented contract of heatRatePerTick, and this is the only
        // thing anywhere that reports a delivery the rail threw away. The same asymmetry a redlined
        // vehicle on full throttle already has.
        final VehicleMove move = VehicleSolver.advance(at(0.1F), THROTTLE,
                carWith(inertFurnace()), 1F, 0F, false, -0.5F);

        assertAll(
                () -> assertEquals(0F, move.next().heat(), "the furnace cannot go below cold"),
                () -> assertEquals(-0.5F, move.next().heatRatePerTick(), EPSILON,
                        "and the gauge still says what was asked for")
        );
    }

    @Test
    void aChillPublishesAFallingRateWhichIsWhatAVictimSees() {
        // The one observable consequence for the crew that was chilled: a HUD selecting its glyph from
        // signum(heatRatePerTick) — which is what the shipped one does, and correctly, because
        // VehicleState's own note explains why a reader must not difference the heat.
        final VehicleMove move = VehicleSolver.advance(at(0.8F), THROTTLE,
                VehicleFixtures.furnaceCar(), 1F, 0F, false, -0.2F);

        assertTrue(move.next().heatRatePerTick() < 0F,
                "a chill has to outweigh a tick of throttle gain, or the gauge lies about the direction");
    }

    // ------------------------------------------------------------------ the two clamps

    @Test
    void aChillCannotSpendTheOverflowTheBoostsOwnRailDiscarded() {
        // The one step both impulses land on, and the reason the outside impulse has its own clamp rather
        // than being folded into one sum with the boost's. The boost's overflow is railed and discarded —
        // MotorResponse#boostHeatImpulse says so — so a furnace a burst took to the ceiling really is at
        // the ceiling, and a chill arriving in the same step takes it down from there.
        final VehicleMove move = VehicleSolver.advance(at(0.9F), BOOSTING,
                carWith(pulsedFurnace()), 1F, 0F, false, -0.3F);

        assertAll(
                () -> assertEquals(0.7F, move.next().heat(), EPSILON,
                        "the ceiling, then the chill from the ceiling"),
                () -> assertNotEquals(0.85F, move.next().heat(),
                        "and NOT one folded clamp, which would let 0.15 of discarded overflow pay for it"),
                () -> assertEquals(-0.05F, move.next().heatRatePerTick(), EPSILON,
                        "both impulses reach the published rate, which is unclamped by contract")
        );
    }

    // ------------------------------------------------------------------ the absence of every other term

    @Test
    void itReachesNeitherTheTurnTheDriftNorTheBoostTimer() {
        // Enforced by where the value is read: exactly two expressions, and neither of them is any of
        // these. The same property VehicleDriftTest pins for the drift costing no speed.
        final VehicleProfile car = carWith(pulsedFurnace());
        final VehicleMove without = VehicleSolver.advance(at(0.4F), DRIFTING,
                car, 1F, 0F, false, 0F);
        final VehicleMove with = VehicleSolver.advance(at(0.4F), DRIFTING,
                car, 1F, 0F, false, -0.4F);

        assertAll(
                () -> assertEquals(without.yawDegrees(), with.yawDegrees(),
                        "the heading integrates against the INCOMING speed, so no impulse can move it"),
                () -> assertSame(without.next().driftSide(), with.next().driftSide(),
                        "the side is resolved from the keys, the incoming speed and the profile"),
                () -> assertEquals(without.next().boostTimerTicks(), with.next().boostTimerTicks(),
                        "the timer is its own edge detector and reads no heat at all")
        );
    }

    @Test
    void equalAndOppositeDeliveriesInOneStepCancelExactly() {
        // What makes the engine's accumulation safe: the caller does not have to know the step rate for
        // two deliveries to compose.
        final VehicleProfile car = carWith(inertFurnace());

        assertEquals(
                VehicleSolver.advance(at(0.4F), THROTTLE, car, 1F, 0F, false, 0F),
                VehicleSolver.advance(at(0.4F), THROTTLE, car, 1F, 0F, false,
                        0.3F + -0.3F));
    }

    // ------------------------------------------------------------------ the two transmissions

    @Test
    void aManualFurnaceHonoursItOnTopOfTheBlend() {
        // Honoured rather than a documented no-op, which is the one place this seam differs from
        // stokeMotor: a commanded LEVEL has nothing to mean on an automatic furnace, while a DELIVERY has
        // an unambiguous meaning on every furnace there is.
        final VehicleMove move = VehicleSolver.advance(at(0.4F), NEUTRAL,
                locomotive(0.5F), 1F, 0F, false, 0.3F);

        assertAll(
                () -> assertEquals(0.5F, move.next().heat(), EPSILON,
                        "half the gap to a commanded zero, then the delivery"),
                () -> assertEquals(0.1F, move.next().heatRatePerTick(), EPSILON,
                        "the blend's own rate of -0.2 plus the delivery's +0.3")
        );
    }

    @Test
    void aManualBlendOfOneReclaimsItWithinOneStep() {
        // The honest consequence of a transient-by-construction impulse at manualHeatBlendPerTick's own
        // default, which snaps: one step of effect and then gone. An aircraft, where the heat IS the
        // throttle, reads that as a shove of thrust.
        final VehicleProfile snapping = locomotive(1F);
        final VehicleMove first = VehicleSolver.advance(at(0.2F), NEUTRAL,
                snapping, 1F, 0F, false, 0.6F);

        assertAll(
                () -> assertEquals(0.6F, first.next().heat(), EPSILON,
                        "snapped to the commanded zero, then the delivery"),
                () -> assertEquals(0F, VehicleSolver.advance(first.next(), NEUTRAL,
                        snapping, 1F, 0F, false, 0F).next().heat(), EPSILON,
                        "and the next step has nothing to carry it")
        );
    }

    @Test
    void anAutomaticFurnaceKeepsADeliveryWhileTheThrottleIsHeldAndLosesItWhenItIsNot() {
        // No duration key, because the law IS the decay: the two cooling rates are a share of the heat the
        // vehicle HAS, so a gift goes the moment the rider lifts and stays while they are committed.
        final VehicleProfile car = VehicleFixtures.furnaceCar();
        final VehicleState gifted = VehicleSolver.advance(at(0.3F), THROTTLE,
                car, 1F, 0F, false, 0.4F).next();

        VehicleState coasting = gifted;
        for (int tick = 0; tick < 200; tick++) {
            coasting = VehicleSolver.advance(coasting, NEUTRAL, car, 1F, 0F, false, 0F).next();
        }

        VehicleState committed = gifted;
        for (int tick = 0; tick < 200; tick++) {
            committed = VehicleSolver.advance(committed, THROTTLE, car, 1F, 0F,
                    false, 0F).next();
        }

        final float settled = coasting.heat();
        final float sustained = committed.heat();
        assertAll(
                () -> assertTrue(settled < 0.5F,
                        "two hundred ticks of coasting at a 0.002 share a tick leaves about a third of it,"
                                + " and it was " + settled),
                () -> assertEquals(1F, sustained, EPSILON,
                        "while a committed driver keeps it and reaches the rail sooner, which is the"
                                + " whole of the reward")
        );
    }

    // ------------------------------------------------------------------ the refusal

    @Test
    void aNonFiniteImpulseIsRefusedByName() {
        final VehicleProfile car = carWith(inertFurnace());

        assertAll(
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> VehicleSolver.advance(at(0.5F), NEUTRAL, car, 1F, 0F,
                                false, Float.NaN)).getMessage().contains("heatImpulse")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> VehicleSolver.advance(at(0.5F), NEUTRAL, car, 1F, 0F,
                                false, Float.POSITIVE_INFINITY)).getMessage().contains("heatImpulse"))
        );
    }

    @Test
    void anImpulseAcrossAStepOfNoElapsedTimeIsNotApplied() {
        // Zero ticks returns before the motor runs at all, which is right: no time has passed, so nothing
        // has happened. The engine's drain is what makes this reachable at most once — a step that
        // integrated nothing still consumed the delivery — and it is the one case where a delivery is
        // genuinely lost rather than merely refused. Pinned so that it is a known shape rather than a
        // surprise.
        final VehicleMove move = VehicleSolver.advance(at(0.4F), THROTTLE,
                carWith(inertFurnace()), 0F, 0F, false, 0.5F);

        assertEquals(0.4F, move.next().heat());
    }

    // ------------------------------------------------------------------ the gate the engine reads

    @Test
    void aProfileWithNoMotorHasNoFurnaceToFeed() {
        assertFalse(VehicleFixtures.car().hasMotor());
    }

    @Test
    void aProfileWithAMotorHasOne() {
        assertTrue(VehicleFixtures.furnaceCar().hasMotor());
    }

    @Test
    void aHandBuiltAllIdentityResponseStillCountsAsAFurnace() {
        // The honest consequence of comparing by reference, and it is pinned so that nobody "fixes" it
        // into an equals. FlightResponse#NONE states the same consequence for the same reason: a list of
        // "is every coefficient zero" rots when a component is added, where a reference comparison cannot.
        // Such a profile asked for a furnace and got one that happens to buy nothing.
        final VehicleProfile built = VehicleProfile.builder(VehicleFixtures.BOUNDS)
                .forwardSpeed(1F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .motor(MotorResponse.builder().build())
                .build();

        assertAll(
                () -> assertEquals(MotorResponse.NONE, built.motor(),
                        "it is equal to the identity constant"),
                () -> assertTrue(built.hasMotor(),
                        "and is deliberately not the same object, so it is a furnace")
        );
    }
}
