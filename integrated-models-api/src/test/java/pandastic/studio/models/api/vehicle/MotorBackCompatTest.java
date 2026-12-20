package pandastic.studio.models.api.vehicle;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The three bit-for-bit guarantees the motor owes the fleet that was already driving, each pinned
 * separately so that one future change cannot remove them all at once.
 *
 * <p>{@link VehicleDriftTest}'s technique: the assertions are equalities with a delta of exactly zero,
 * because what is being asserted is not "close enough" but "no term applied".
 *
 * <ol>
 *   <li><strong>At zero heat</strong> every one of the four insertion sites — the forward target, both
 *       rails, and the torque inside the integrator — produces floats identical to the pre-change build,
 *       because {@code 1 + 0 x (M - 1)} is exactly {@code 1F} and one is the multiplicative identity.</li>
 *   <li><strong>With {@link MotorResponse#NONE}</strong> they are identical at <em>every</em> heat,
 *       because both multipliers are one whatever the heat is. A second, independent reason.</li>
 *   <li><strong>With no burst duration</strong> a held boost behaves exactly as a held boost.</li>
 * </ol>
 *
 * <p>This file is also the regression guard named for the deferred overheat penalty: adding a danger zone
 * must not change any of these answers, and if it does the change is visible here rather than on a
 * server.
 */
class MotorBackCompatTest {

    private static final RiderIntent THROTTLE = RiderIntent.ofBits(RiderIntent.FORWARD_BIT);
    private static final RiderIntent ASTERN = RiderIntent.ofBits(RiderIntent.BACKWARD_BIT);
    private static final RiderIntent SPRINTING =
            RiderIntent.ofBits(RiderIntent.FORWARD_BIT | RiderIntent.SPRINT_BIT);

    private static VehicleSteering steering(RiderIntent intent) {
        return VehicleSteering.of(intent, ControlScheme.TURNING);
    }

    /**
     * The car, as it was before this version: the thirteen-argument constructor, no motor, no authority.
     *
     * <p>Built through the compatibility form on purpose — that is the call a consumer who has not been
     * rebuilt makes, so it is the one whose answers have to be unchanged.
     */
    private static VehicleProfile legacyCar() {
        return new VehicleProfile(1F, 0.5F, 0F, 0.25F, 0.5F, 0.5F, 10F, 2F, 1F, 0F,
                ControlScheme.TURNING, VehicleKind.GROUND, TerrainResponse.NONE);
    }

    /**
     * The same chassis with a furnace that <em>multiplies</em> but never earns a thing.
     *
     * <p>Both multipliers set and all four rates zero, so the heat stays at zero for ever — cooling is
     * gated off there and nothing heats it. That is what isolates the four insertion <em>sites</em>,
     * which is what this file is about: a furnace that heated within the step would move the speed by the
     * heat it had just earned, which is the feature working rather than a compatibility break. See
     * {@link #theSpeedUsesThisStepsOwnHeatWhichIsTheDeliberateOrdering()}.
     */
    private static VehicleProfile idleFurnaceCar() {
        return new VehicleProfile(1F, 0.5F, 0F, 0.25F, 0.5F, 0.5F, 10F, 2F, 1F, 0F, 1F,
                ControlScheme.TURNING, VehicleKind.GROUND, TerrainResponse.NONE,
                MotorResponse.builder().speedMultiplier(1.5F).torqueMultiplier(2F).build());
    }

    /** The same chassis with the identity motor spelled out, so the only difference is nothing. */
    private static VehicleProfile explicitlyMotorlessCar() {
        return new VehicleProfile(1F, 0.5F, 0F, 0.25F, 0.5F, 0.5F, 10F, 2F, 1F, 0F, 1F,
                ControlScheme.TURNING, VehicleKind.GROUND, TerrainResponse.NONE,
                MotorResponse.NONE);
    }

    // ------------------------------------------------------ guarantee 1: zero heat

    @Test
    void atZeroHeatEveryInsertionSiteProducesTheIdenticalFloat() {
        final VehicleProfile legacy = legacyCar();
        final VehicleProfile motored = idleFurnaceCar();

        assertAll(
                // The forward target and the accelerating torque, from a standstill.
                () -> assertIdenticalStep(legacy, motored, VehicleState.STOPPED, THROTTLE, 1F),
                // The forward rail, at the ceiling under boost — the site a naive implementation would
                // have changed by scaling the rail with this step's factor.
                () -> assertIdenticalStep(legacy, motored,
                        new VehicleState(2F, 0F, 0F), SPRINTING, 1F),
                // The reverse target and the reverse rail.
                () -> assertIdenticalStep(legacy, motored,
                        new VehicleState(-0.5F, 0F, 0F), ASTERN, 1F),
                // The braking branch, which is deliberately outside the motor altogether.
                () -> assertIdenticalStep(legacy, motored,
                        new VehicleState(1F, 0F, 0F), ASTERN, 1F),
                // And coasting, where the friction is the world rather than the engine.
                () -> assertIdenticalStep(legacy, motored,
                        new VehicleState(1F, 0F, 0F), RiderIntent.NONE, 2F)
        );
    }

    @Test
    void aLegacyProfileIsExactlyTheExplicitIdentity() {
        // The two compatibility constructors substitute identities and never chosen tunings, so these
        // are the same profile in every component rather than merely behaving alike.
        assertAll(
                () -> assertEquals(explicitlyMotorlessCar(), legacyCar()),
                () -> assertSame(MotorResponse.NONE, legacyCar().motor()),
                () -> assertEquals(1F, legacyCar().turnAuthorityAtTopSpeed(), 0F)
        );
    }

    @Test
    void theElevenArgumentFormStillCarriesBothIdentitiesToo() {
        // The chain is 11 -> 13 -> 15, and the oldest caller has to come out the far end unchanged.
        final VehicleProfile ancient = new VehicleProfile(1F, 0.5F, 0F, 0.25F, 0.5F, 0.5F, 10F, 2F,
                ControlScheme.TURNING, VehicleKind.GROUND, TerrainResponse.NONE);

        assertAll(
                () -> assertSame(MotorResponse.NONE, ancient.motor()),
                () -> assertEquals(1F, ancient.turnAuthorityAtTopSpeed(), 0F),
                () -> assertEquals(1F, ancient.driftTurnMultiplier(), 0F),
                () -> assertFalse(ancient.drifts())
        );
    }

    // ------------------------------------------------------ guarantee 2: the identity motor

    @Test
    void withTheIdentityMotorTheAnswersAreTheSameAtEveryHeat() {
        // A separate guarantee from the first one and not implied by it: this one holds for a hot vehicle
        // as well, which is what makes a vehicle given MotorResponse.NONE genuinely motorless rather than
        // merely cold.
        final VehicleProfile legacy = legacyCar();
        final VehicleProfile explicit = explicitlyMotorlessCar();

        assertAll(
                () -> assertIdenticalStep(legacy, explicit, hot(0F, 0.25F), THROTTLE, 1F),
                () -> assertIdenticalStep(legacy, explicit, hot(0.5F, 0.25F), THROTTLE, 1F),
                () -> assertIdenticalStep(legacy, explicit, hot(1F, 0.25F), THROTTLE, 1F),
                () -> assertIdenticalStep(legacy, explicit, hot(1F, 2F), SPRINTING, 1F),
                () -> assertIdenticalStep(legacy, explicit, hot(1F, -0.5F), ASTERN, 1F)
        );
    }

    @Test
    void theIdentityMotorLeavesHeatAndTheTimerAtZeroWithoutAnyBranch() {
        // The absence test, and it is what makes an isInert() predicate on MotorResponse unnecessary —
        // which is the only way the TerrainResponse.isInert() trap cannot recur. Nothing here is gated by
        // a flag: every rate is zero, the multipliers are one, pulsesBoost is false and cooling is
        // skipped at zero heat, so the whole law is a no-op by arithmetic.
        final VehicleProfile explicit = explicitlyMotorlessCar();

        VehicleState state = VehicleState.STOPPED;
        for (int tick = 0; tick < 20; tick++) {
            state = VehicleSolver.advance(state, steering(SPRINTING), explicit, 1F).next();
        }
        final VehicleState driven = state;

        assertAll(
                () -> assertEquals(0F, driven.heat(), 0F),
                () -> assertEquals(0F, driven.heatRatePerTick(), 0F),
                () -> assertEquals(0F, driven.boostTimerTicks(), 0F),
                () -> assertTrue(driven.isBoostReady())
        );
    }

    @Test
    void aMotorlessVehicleThatSomehowCarriesHeatIsStillUnaffectedByIt() {
        // The second half of the same absence: not only does the law not produce heat, it does not read
        // any either. A state scripted hot against an identity motor drives exactly as a cold one.
        final VehicleProfile explicit = explicitlyMotorlessCar();

        final VehicleState fromCold =
                VehicleSolver.advance(hot(0F, 0.25F), steering(THROTTLE), explicit, 1F).next();
        final VehicleState fromHot =
                VehicleSolver.advance(hot(1F, 0.25F), steering(THROTTLE), explicit, 1F).next();

        assertEquals(fromCold.forwardSpeedBlocksPerTick(), fromHot.forwardSpeedBlocksPerTick(), 0F);
    }

    // ------------------------------------------------------ guarantee 3: the held boost

    @Test
    void withNoBurstDurationAHeldBoostBehavesExactlyAsAHeldBoost() {
        final VehicleProfile legacy = legacyCar();
        // The chassis with a furnace that heats and multiplies but declares no burst: the boost half has
        // to be untouched even though the rest of the motor is live.
        final VehicleProfile held = new VehicleProfile(1F, 0.5F, 0F, 0.25F, 0.5F, 0.5F, 10F, 2F, 1F, 0F,
                1F, ControlScheme.TURNING, VehicleKind.GROUND, TerrainResponse.NONE,
                MotorResponse.builder().throttleHeat(0.004F).speedMultiplier(1.5F).build());

        VehicleState legacyState = VehicleState.STOPPED;
        VehicleState heldState = VehicleState.STOPPED;
        for (int tick = 0; tick < 10; tick++) {
            legacyState = VehicleSolver.advance(legacyState, steering(SPRINTING), legacy, 1F).next();
            heldState = VehicleSolver.advance(heldState, steering(SPRINTING), held, 1F).next();
        }
        final VehicleState sprintedHeld = heldState;

        assertAll(
                () -> assertFalse(held.motor().pulsesBoost()),
                // The timer never moves, and the key is read live on every step.
                () -> assertEquals(0F, sprintedHeld.boostTimerTicks(), 0F),
                () -> assertTrue(sprintedHeld.isBoostReady()),
                // Releasing the key stops the boost on that same step, which is a held key's behaviour.
                () -> assertTrue(VehicleSolver
                        .advance(sprintedHeld, steering(THROTTLE), held, 1F).next()
                        .forwardSpeedBlocksPerTick()
                        < sprintedHeld.forwardSpeedBlocksPerTick())
        );
    }

    @Test
    void theTurnAuthorityIdentityLeavesTheHeadingBitForBit() {
        // The fourth site, and its own identity: an authority of exactly one gives base x 1F, and one is
        // the multiplicative identity. Asserted across the whole speed range, because the fraction
        // changes with speed and only the factor's being exactly one makes every one of them identical.
        final VehicleProfile legacy = legacyCar();
        final VehicleProfile motored = idleFurnaceCar();
        final RiderIntent turning =
                RiderIntent.ofBits(RiderIntent.FORWARD_BIT | RiderIntent.RIGHT_BIT);

        assertAll(
                () -> assertIdenticalStep(legacy, motored, new VehicleState(0F, 0F, 37F),
                        turning, 1F),
                () -> assertIdenticalStep(legacy, motored, new VehicleState(0.5F, 0F, 37F),
                        turning, 1F),
                () -> assertIdenticalStep(legacy, motored, new VehicleState(1F, 0F, 37F),
                        turning, 1F),
                () -> assertIdenticalStep(legacy, motored, new VehicleState(2F, 0F, 37F),
                        turning, 1F)
        );
    }

    @Test
    void theSpeedUsesThisStepsOwnHeatWhichIsTheDeliberateOrdering() {
        // The contrast to guarantee 1, and it is a requirement rather than an artefact. The motor is
        // advanced before the speed, so a vehicle setting off on a real furnace is already carrying the
        // heat it earned on that same step — which is what keeps the gauge and the physics from
        // disagreeing by one step, permanently, and what makes a boost impulse help the step it fired on.
        //
        // Pinned here so that "bit for bit at zero heat" is never mistaken for "a motor does nothing on
        // its first step": the first claim is about the FACTOR functions and the sites they reach, and
        // this one is about the order.
        final VehicleProfile idle = idleFurnaceCar();
        final VehicleProfile earning = new VehicleProfile(1F, 0.5F, 0F, 0.25F, 0.5F, 0.5F, 10F, 2F,
                1F, 0F, 1F, ControlScheme.TURNING, VehicleKind.GROUND, TerrainResponse.NONE,
                MotorResponse.builder()
                        .throttleHeat(0.004F).speedMultiplier(1.5F).torqueMultiplier(2F).build());

        final VehicleState idled = VehicleSolver
                .advance(VehicleState.STOPPED, steering(THROTTLE), idle, 1F).next();
        final VehicleState earned = VehicleSolver
                .advance(VehicleState.STOPPED, steering(THROTTLE), earning, 1F).next();

        assertAll(
                () -> assertEquals(0F, idled.heat(), 0F),
                () -> assertEquals(0.004F, earned.heat(), 1.0E-6F),
                () -> assertTrue(earned.forwardSpeedBlocksPerTick()
                                > idled.forwardSpeedBlocksPerTick(),
                        "the torque this step already carries the heat this step earned"),
                // And the difference is exactly the torque the new heat bought: 0.25 x (1 + 0.004 x 1).
                () -> assertEquals(0.251F, earned.forwardSpeedBlocksPerTick(), 1.0E-6F)
        );
    }

    @Test
    void theAirborneParameterChangesNothingAtAllForAVehicleOnTheGround() {
        // The fourth bit-for-bit guarantee, and the one this file's own premise rests on: every
        // assertion above reaches the solver through the four-argument form, which now substitutes a
        // ground state as well as a stoke demand. Each of the four insertion sites is asserted through
        // the explicit form, at a heat that makes all four live, so a default flipped the wrong way
        // round would be caught here rather than by the whole fleet accelerating differently.
        final VehicleProfile hotCar = new VehicleProfile(1F, 0.5F, 0F, 0.25F, 0.5F, 0.5F, 10F, 2F,
                1F, 0F, 1F, ControlScheme.TURNING, VehicleKind.GROUND, TerrainResponse.NONE,
                MotorResponse.builder()
                        .throttleHeat(0.004F)
                        .coastCool(0.002F)
                        .brakeCool(0.012F)
                        .boostHeatImpulse(0.25F)
                        .boostDuration(30F)
                        .boostCooldown(100F)
                        .speedMultiplier(1.5F)
                        .torqueMultiplier(2F)
                        .build());
        final VehicleState rolling = hot(0.5F, 0.5F);

        for (final RiderIntent intent : new RiderIntent[]{THROTTLE, ASTERN, SPRINTING}) {
            final VehicleMove viaDelegate = VehicleSolver.advance(rolling, steering(intent), hotCar, 2F);
            final VehicleMove viaExplicit =
                    VehicleSolver.advance(rolling, steering(intent), hotCar, 2F, 0F, false);
            assertAll(
                    () -> assertEquals(viaDelegate.next().forwardSpeedBlocksPerTick(),
                            viaExplicit.next().forwardSpeedBlocksPerTick(), 0F, "forward speed"),
                    () -> assertEquals(viaDelegate.next().heat(), viaExplicit.next().heat(), 0F, "heat"),
                    () -> assertEquals(viaDelegate.next().heatRatePerTick(),
                            viaExplicit.next().heatRatePerTick(), 0F, "published rate"),
                    () -> assertEquals(viaDelegate.next().boostTimerTicks(),
                            viaExplicit.next().boostTimerTicks(), 0F, "boost timer"),
                    () -> assertEquals(viaDelegate.deltaZ(), viaExplicit.deltaZ(), 0.0D, "displacement")
            );
        }
    }

    /** A rolling state at {@code heat} and {@code speed}, with the boost ready. */
    private static VehicleState hot(float heat, float speed) {
        return new VehicleState(speed, 0F, 0F, TurnSide.NONE, heat, 0F, 0F);
    }

    /**
     * Asserts that two profiles produce bit-for-bit identical motion from the same state.
     *
     * <p>A delta of exactly zero on every component, because the claim is that no term applied rather
     * than that the difference is small.
     */
    private static void assertIdenticalStep(VehicleProfile first, VehicleProfile second,
                                            VehicleState from, RiderIntent intent, float ticks) {
        final VehicleMove one = VehicleSolver.advance(from, steering(intent), first, ticks);
        final VehicleMove two = VehicleSolver.advance(from, steering(intent), second, ticks);

        assertAll(
                () -> assertEquals(one.next().forwardSpeedBlocksPerTick(),
                        two.next().forwardSpeedBlocksPerTick(), 0F, "forward speed"),
                () -> assertEquals(one.next().strafeSpeedBlocksPerTick(),
                        two.next().strafeSpeedBlocksPerTick(), 0F, "strafe speed"),
                () -> assertEquals(one.next().yawDegrees(), two.next().yawDegrees(), 0F, "heading"),
                () -> assertEquals(one.deltaX(), two.deltaX(), 0.0D, "x displacement"),
                () -> assertEquals(one.deltaZ(), two.deltaZ(), 0.0D, "z displacement")
        );
    }
}
