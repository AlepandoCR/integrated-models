package pandastic.studio.models.api.vehicle;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Construction, the two factors, the one predicate and the operator's two ceilings.
 *
 * <p>The test worth naming is {@link #theNoneResponseIsTheIdentityByArithmeticAndNotByAFlag()}: it is
 * what makes an {@code isInert()} predicate unnecessary on this type, and therefore what makes the trap
 * {@code TerrainResponse.isInert()} fell into unreachable here. An inert predicate computed from an
 * incomplete list of terms silently disables a layer for the life of a vehicle, which cost this project a
 * build; the answer was not a better predicate but no predicate.
 */
class MotorResponseTest {

    // ------------------------------------------------------------------- the identity

    @Test
    void theNoneResponseIsTheIdentityByArithmeticAndNotByAFlag() {
        final MotorResponse none = MotorResponse.NONE;

        assertAll(
                // Every rate zero, so nothing heats and nothing cools.
                () -> assertEquals(0F, none.throttleHeatPerTick()),
                () -> assertEquals(0F, none.driftHeatPerTick()),
                () -> assertEquals(0F, none.coastCoolPerTick()),
                () -> assertEquals(0F, none.brakeCoolPerTick()),
                () -> assertEquals(0F, none.boostHeatImpulse()),
                // Both multipliers neutral at EVERY heat, not only at zero. That is the second,
                // independent reason an existing profile is untouched.
                () -> assertEquals(1F, none.speedFactor(0F)),
                () -> assertEquals(1F, none.speedFactor(0.5F)),
                () -> assertEquals(1F, none.speedFactor(1F)),
                () -> assertEquals(1F, none.torqueFactor(0F)),
                () -> assertEquals(1F, none.torqueFactor(0.5F)),
                () -> assertEquals(1F, none.torqueFactor(1F)),
                // And the boost reads the live key, which is what it did before a timer existed.
                () -> assertFalse(none.pulsesBoost()),
                () -> assertSame(MotorTransmission.AUTOMATIC, none.transmission())
        );
    }

    @Test
    void theNoneResponseIsASharedConstantSoTwoProfilesAgreeByIdentity() {
        // The TerrainResponse.NONE argument: a consumer comparing two profiles' motors by identity gets
        // the answer it expects, and the vehicle binder's inheritance check depends on exactly this.
        assertSame(MotorResponse.NONE,
                VehicleProfile.builder(VehicleFixtures.BOUNDS)
                        .forwardSpeed(1F).acceleration(0.25F).braking(0.5F).turnRate(10F)
                        .build()
                        .motor());
    }

    @Test
    void aBuilderThatSaysNothingBuildsTheIdentity() {
        assertEquals(MotorResponse.NONE, MotorResponse.builder().build());
    }

    // ------------------------------------------------------------------- the two factors

    @Test
    void bothFactorsAreALerpFromOneToTheMultiplier() {
        final MotorResponse furnace = VehicleFixtures.furnace();

        assertAll(
                () -> assertEquals(1F, furnace.speedFactor(0F), "exactly the multiplicative identity"),
                () -> assertEquals(1.25F, furnace.speedFactor(0.5F)),
                () -> assertEquals(1.5F, furnace.speedFactor(1F)),
                () -> assertEquals(1F, furnace.torqueFactor(0F)),
                () -> assertEquals(1.5F, furnace.torqueFactor(0.5F)),
                () -> assertEquals(2F, furnace.torqueFactor(1F))
        );
    }

    @Test
    void zeroHeatIsExactlyOneAndNotApproximatelyOne() {
        // Bit-for-bit, because what it buys is that every multiplication a cold vehicle takes part in is
        // identical to the one it took before this type existed. An approximate one would not.
        final MotorResponse furnace = VehicleFixtures.furnace();

        assertAll(
                () -> assertEquals(1F, furnace.speedFactor(0F), 0F),
                () -> assertEquals(1F, furnace.torqueFactor(0F), 0F)
        );
    }

    // ------------------------------------------------------------------- the one predicate

    @Test
    void theBoostPulsesOnlyWithAPositiveDuration() {
        assertAll(
                () -> assertFalse(MotorResponse.builder().build().pulsesBoost()),
                // Neither the impulse nor the cooldown can turn it on: they are SHAPES of a burst and
                // cannot produce one. The cooldown cannot even be declared without a duration.
                () -> assertFalse(MotorResponse.builder().boostHeatImpulse(0.5F).build().pulsesBoost()),
                () -> assertTrue(MotorResponse.builder().boostDuration(1F).build().pulsesBoost()),
                () -> assertTrue(MotorResponse.builder().boostDuration(0.25F).build().pulsesBoost())
        );
    }

    @Test
    void aCooldownWithoutADurationIsRefusedRatherThanIgnored() {
        // Refused, because ignoring it is the silent-failure shape: with no duration the boost falls to
        // the held-key branch, which has no phase a cooldown could belong to, so the file would describe
        // a key nothing reads.
        final IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> MotorResponse.builder().boostCooldown(100F).build());

        assertAll(
                () -> assertTrue(refused.getMessage().contains("boostCooldownTicks")),
                () -> assertTrue(refused.getMessage().contains("boostDurationTicks")),
                // And the legal pairing builds.
                () -> assertTrue(MotorResponse.builder().boostDuration(30F).boostCooldown(100F)
                        .build().pulsesBoost())
        );
    }

    // ------------------------------------------------------------------- construction

    @Test
    void everyRateIsRefusedByNameWhenItIsNotAFiniteMagnitude() {
        assertAll(
                () -> assertNamed("throttleHeatPerTick",
                        () -> MotorResponse.builder().throttleHeat(-0.1F).build()),
                () -> assertNamed("driftHeatPerTick",
                        () -> MotorResponse.builder().driftHeat(Float.NaN).build()),
                () -> assertNamed("coastCoolPerTick",
                        () -> MotorResponse.builder().coastCool(-1F).build()),
                () -> assertNamed("brakeCoolPerTick",
                        () -> MotorResponse.builder().brakeCool(Float.POSITIVE_INFINITY).build()),
                () -> assertNamed("boostHeatImpulse",
                        () -> MotorResponse.builder().boostHeatImpulse(-0.01F).build()),
                () -> assertNamed("boostDurationTicks",
                        () -> MotorResponse.builder().boostDuration(-1F).build())
        );
    }

    @Test
    void theTwoCoolingRatesAreRefusedByNameAboveOneBecauseTheyAreExponentBases() {
        // THE REGRESSION GUARD for a step-size-dependent crash loop, which is the worst shape a validation
        // hole can have and the second one of this exact kind in the vehicle layer.
        //
        // The solver decays the heat by pow(1 - rate, ticks). Above one that base is negative, and on this
        // toolchain Math.pow(1 - 1.2, 1.05) is NaN while Math.pow(-0.2, 1) is -0.2 — so a file saying 1.2
        // would run fine on every whole-tick step and throw "A vehicle state must be finite" on the first
        // step whose measured tick count was fractional. Intermittent, load-dependent, and impossible to
        // attribute from the stack trace.
        //
        // It is deliberately NOT on requireRate generally: a throttleHeatPerTick of 2.0 is a silly furnace
        // that fills in half a tick, but it is a legal one and it is not an exponent base.
        final IllegalArgumentException coast = assertThrows(IllegalArgumentException.class,
                () -> MotorResponse.builder().coastCool(1.2F).build());

        assertAll(
                () -> assertNamed("coastCoolPerTick",
                        () -> MotorResponse.builder().coastCool(1.2F).build()),
                () -> assertNamed("brakeCoolPerTick",
                        () -> MotorResponse.builder().brakeCool(1.0001F).build()),
                () -> assertTrue(coast.getMessage().contains("at most 1"),
                        "and the message says what the ceiling is: " + coast.getMessage()),
                // One is the ceiling and is legal: a share of one is the whole of it, which is a furnace
                // that goes out in a single tick. There is nothing above one for a file to mean.
                () -> assertEquals(1F, MotorResponse.builder().coastCool(1F).build().coastCoolPerTick()),
                () -> assertEquals(1F, MotorResponse.builder().brakeCool(1F).build().brakeCoolPerTick()),
                // The other rates keep no ceiling at all.
                () -> assertEquals(2F,
                        MotorResponse.builder().throttleHeat(2F).build().throttleHeatPerTick()),
                () -> assertEquals(2F, MotorResponse.builder().driftHeat(2F).build().driftHeatPerTick())
        );
    }

    @Test
    void anImpulseAboveOneIsLegalBecauseTheUnitRangeAlreadyBoundsIt() {
        // Deliberately NOT refused, and the reason is the refused key heat.maxBoostHeatImpulse: heat is a
        // fraction clamped into [0, 1], so every impulse above one is identical to one and a ceiling
        // would describe nothing.
        assertEquals(5F, MotorResponse.builder().boostHeatImpulse(5F).build().boostHeatImpulse());
    }

    @Test
    void bothMultipliersAreRefusedBelowTheNeutralOne() {
        assertAll(
                () -> assertNamed("heatSpeedMultiplier",
                        () -> MotorResponse.builder().speedMultiplier(0.9F).build()),
                () -> assertNamed("heatSpeedMultiplier",
                        () -> MotorResponse.builder().speedMultiplier(0F).build()),
                () -> assertNamed("heatTorqueMultiplier",
                        () -> MotorResponse.builder().torqueMultiplier(0.5F).build()),
                // One is the floor and is legal: it is the neutral multiplier, not a disabled feature.
                () -> assertEquals(1F,
                        MotorResponse.builder().speedMultiplier(1F).build().heatSpeedMultiplier())
        );
    }

    @Test
    void theManualBlendIsRefusedOutsideTheOpenUnitRange() {
        assertAll(
                () -> assertNamed("manualHeatBlendPerTick",
                        () -> MotorResponse.builder().manualHeatBlend(0F).build()),
                () -> assertNamed("manualHeatBlendPerTick",
                        () -> MotorResponse.builder().manualHeatBlend(1.5F).build()),
                () -> assertNamed("manualHeatBlendPerTick",
                        () -> MotorResponse.builder().manualHeatBlend(-0.1F).build()),
                // One snaps and is the identity, which is what a response that says nothing carries.
                () -> assertEquals(1F, MotorResponse.NONE.manualHeatBlendPerTick())
        );
    }

    @Test
    void aTermTheTransmissionDoesNotHonourIsStillValidatedAndStillCarried() {
        // VehicleKind's own rule, applied here: a file copied from an automatic vehicle to a manual one
        // keeps every key, and the unread half is not blanked. Both directions.
        final MotorResponse automatic = MotorResponse.builder()
                .transmission(MotorTransmission.AUTOMATIC)
                .manualHeatBlend(0.02F)
                .build();
        final MotorResponse manual = MotorResponse.builder()
                .transmission(MotorTransmission.MANUAL)
                .throttleHeat(0.004F)
                .driftHeat(0.006F)
                .build();

        assertAll(
                () -> assertEquals(0.02F, automatic.manualHeatBlendPerTick()),
                () -> assertEquals(0.004F, manual.throttleHeatPerTick()),
                () -> assertEquals(0.006F, manual.driftHeatPerTick()),
                // And the unread term is still refused when malformed, which is what "validated" means.
                () -> assertNamed("manualHeatBlendPerTick", () -> MotorResponse.builder()
                        .transmission(MotorTransmission.AUTOMATIC).manualHeatBlend(0F).build())
        );
    }

    @Test
    void aNullTransmissionIsRefused() {
        assertThrows(NullPointerException.class,
                () -> MotorResponse.builder().transmission(null));
    }

    // ------------------------------------------------------------------- the operator's ceilings

    @Test
    void requireWithinNamesTheCeilingItBroke() {
        final MotorResponse furnace = VehicleFixtures.furnace();

        assertAll(
                // Inside, so nothing is thrown.
                () -> furnace.requireWithin(VehicleFixtures.MOTOR_BOUNDS),
                () -> assertNamedPair("heatSpeedMultiplier", "maxSpeedMultiplier",
                        () -> furnace.requireWithin(new MotorBounds(1.25F, 4F))),
                () -> assertNamedPair("heatTorqueMultiplier", "maxTorqueMultiplier",
                        () -> furnace.requireWithin(new MotorBounds(2F, 1.5F))),
                () -> assertThrows(NullPointerException.class, () -> furnace.requireWithin(null))
        );
    }

    @Test
    void theNoMotorBoundsAdmitTheIdentitysMultipliersAndNothingElse() {
        // The test NO_TERRAIN already has, by construction rather than by coincidence: both ceilings are
        // the neutral multiplier, so the only response that passes is one whose heat buys nothing.
        assertAll(
                () -> MotorResponse.NONE.requireWithin(VehicleBounds.NO_MOTOR),
                () -> assertThrows(IllegalArgumentException.class, () -> MotorResponse.builder()
                        .speedMultiplier(1.01F).build().requireWithin(VehicleBounds.NO_MOTOR)),
                () -> assertThrows(IllegalArgumentException.class, () -> MotorResponse.builder()
                        .torqueMultiplier(1.01F).build().requireWithin(VehicleBounds.NO_MOTOR)),
                // But every RATE passes: a vehicle may still heat, cool and show a gauge under these
                // bounds, because none of that costs the server anything. What is refused is speed.
                () -> MotorResponse.builder()
                        .throttleHeat(1F).driftHeat(1F).coastCool(1F).brakeCool(1F)
                        .boostHeatImpulse(1F).boostDuration(30F).boostCooldown(100F)
                        .build()
                        .requireWithin(VehicleBounds.NO_MOTOR)
        );
    }

    @Test
    void theBoundsRefuseACeilingBelowTheNeutralMultiplier() {
        // A ceiling below one would refuse every response including MotorResponse.NONE, which is the
        // same argument maxBoostMultiplier's own floor makes.
        assertAll(
                () -> assertNamed("maxSpeedMultiplier", () -> new MotorBounds(0.5F, 2F)),
                () -> assertNamed("maxTorqueMultiplier", () -> new MotorBounds(2F, 0F)),
                () -> assertNamed("maxSpeedMultiplier", () -> new MotorBounds(Float.NaN, 2F))
        );
    }

    private static void assertNamed(String name, Runnable construction) {
        final IllegalArgumentException refused =
                assertThrows(IllegalArgumentException.class, construction::run);
        assertTrue(refused.getMessage().contains(name),
                "the complaint has to name the term; it said: " + refused.getMessage());
    }

    private static void assertNamedPair(String term, String bound, Runnable check) {
        final IllegalArgumentException refused =
                assertThrows(IllegalArgumentException.class, check::run);
        assertAll(
                () -> assertTrue(refused.getMessage().contains(term), refused.getMessage()),
                () -> assertTrue(refused.getMessage().contains(bound), refused.getMessage())
        );
    }
}
