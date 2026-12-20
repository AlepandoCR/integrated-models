package pandastic.studio.models.api.vehicle;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The published half of flight: what a {@link FlightResponse} refuses, what {@link FlightBounds} refuses,
 * and the three questions {@link VehicleProfile} answers about the pair.
 *
 * <p>The gating is asserted <strong>by identity</strong> rather than by value, because that is the
 * contract: {@link VehicleProfile#flies()} compares against the one shared constant, which is what makes
 * it immune to the term-list rot {@link TerrainResponse#isInert()} has shown three times. An equal-but-not-
 * identical response therefore flies, and that is pinned here as a property rather than left to be
 * discovered.
 */
class FlightResponseTest {

    /** A wing that rolls faster than it pitches, coordinates its turns and stalls below a tenth. */
    private static FlightResponse wing() {
        return FlightResponse.builder()
                .pitchRate(4F)
                .rollRate(6F)
                .yawFollowsBank(3F)
                .levelRollReturn(0.25F)
                .speedCoupling(0.02F)
                .stallSpeed(0.1F)
                .stallPitchAuthority(0.5F)
                .stallNoseDrop(30F)
                .stallSink(0.4F)
                .stallSinkBlend(0.125F)
                .build();
    }

    /** Ceilings wide enough for {@link #wing()}, and deliberately not round numbers. */
    private static FlightBounds flightBounds() {
        return new FlightBounds(5F, 7F, 0.03F, 0.5F);
    }

    /** Bounds that admit a flying profile: wide flight ceilings and a turn rate above the yaw follow. */
    private static VehicleBounds flyingBounds() {
        return new VehicleBounds(2F, 1F, 45F, 4F, 3F, 0F,
                VehicleBounds.NO_TERRAIN, VehicleBounds.NO_MOTOR, flightBounds());
    }

    /** The only transmission a flying profile may carry; see the refusal below. */
    private static MotorResponse manual() {
        return MotorResponse.builder().transmission(MotorTransmission.MANUAL).build();
    }

    private static VehicleProfile.Builder aircraft(VehicleBounds bounds) {
        return VehicleProfile.builder(bounds)
                .forwardSpeed(1F)
                .acceleration(0.25F)
                .braking(0.5F)
                .turnRate(10F)
                .controls(ControlScheme.FLIGHT)
                .kind(VehicleKind.FLYER)
                .motor(manual())
                .flight(wing());
    }

    @Test
    void noneIsTheIdentityInEveryTerm() {
        final FlightResponse none = FlightResponse.NONE;
        assertAll(
                () -> assertEquals(0F, none.pitchRateDegreesPerTick()),
                () -> assertEquals(0F, none.rollRateDegreesPerTick()),
                () -> assertEquals(0F, none.yawFollowsBankDegreesPerTick()),
                () -> assertEquals(0F, none.levelRollReturnBlendPerTick(),
                        "zero is the auto-level's 'none', and a blend of zero leaves the angle alone"),
                () -> assertFalse(none.pitchStickInverted()),
                () -> assertEquals(0F, none.speedCouplingBlocksPerTickSquared()),
                () -> assertEquals(0F, none.stallSpeedBlocksPerTick()),
                () -> assertEquals(1F, none.stallPitchAuthority()),
                () -> assertEquals(0F, none.stallNoseDropPitchDegrees()),
                () -> assertEquals(0F, none.stallSinkBlocksPerTick()),
                () -> assertEquals(1F, none.stallSinkBlendPerTick(), "one snaps, which is the identity")
        );
    }

    @Test
    void aStallSpeedOfZeroNeverStallsAtAnyAirspeed() {
        // By arithmetic rather than by a branch: no magnitude is below zero. The same proof
        // MotorResponse.NONE's multipliers carry.
        assertAll(
                () -> assertFalse(FlightResponse.NONE.isStalled(0F, true)),
                () -> assertFalse(FlightResponse.NONE.isStalled(-10F, true)),
                () -> assertFalse(FlightResponse.NONE.isStalled(0.0001F, true))
        );
    }

    @Test
    void aStallNeedsBothTheAirspeedAndTheAir() {
        final FlightResponse wing = wing();
        assertAll(
                () -> assertTrue(wing.isStalled(0.05F, true)),
                () -> assertFalse(wing.isStalled(0.05F, false),
                        "a stall on the runway is a stationary aeroplane, not an emergency"),
                () -> assertFalse(wing.isStalled(0.1F, true), "the boundary is exclusive"),
                () -> assertTrue(wing.isStalled(-0.05F, true),
                        "the magnitude, so an aeroplane being pushed backwards has stopped flying too")
        );
    }

    @Test
    void theStallAuthorityOnlyEverLowersTheElevatorRate() {
        final FlightResponse wing = wing();
        assertAll(
                () -> assertEquals(4F, wing.pitchRateDegreesPerTick(1F, true)),
                () -> assertEquals(2F, wing.pitchRateDegreesPerTick(0.05F, true),
                        "half the rate, which is the configured authority and nothing else"),
                () -> assertEquals(4F, wing.pitchRateDegreesPerTick(0.05F, false),
                        "and the whole rate on the ground, because that is not a stall")
        );
    }

    @Test
    void everyRateIsAMagnitude() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> FlightResponse.builder().pitchRate(-1F).build()),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> FlightResponse.builder().rollRate(-1F).build()),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> FlightResponse.builder().yawFollowsBank(-1F).build()),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> FlightResponse.builder().speedCoupling(-1F).build()),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> FlightResponse.builder().stallSpeed(-1F).build()),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> FlightResponse.builder().stallSink(-1F).build()),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> FlightResponse.builder().stallNoseDrop(-1F).build(),
                        "a stall drops the nose; a negative drop would be a stall that climbs"),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> FlightResponse.builder().pitchRate(Float.NaN).build())
        );
    }

    @Test
    void theTwoBlendsHaveOppositeFloorsAndBothAreDeliberate() {
        assertAll(
                // The auto-level: zero is legal and means "this airframe does not level itself".
                () -> assertEquals(0F,
                        FlightResponse.builder().levelRollReturn(0F).build()
                                .levelRollReturnBlendPerTick()),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> FlightResponse.builder().levelRollReturn(1.5F).build()),
                // The sink: zero would be a sink asked for and never arriving, which is
                // MotorResponse.manualHeatBlendPerTick's own range and own reason.
                () -> assertThrows(IllegalArgumentException.class,
                        () -> FlightResponse.builder().stallSinkBlend(0F).build()),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> FlightResponse.builder().stallSinkBlend(1.5F).build()),
                () -> assertEquals(1F,
                        FlightResponse.builder().stallSinkBlend(1F).build().stallSinkBlendPerTick())
        );
    }

    @Test
    void aStallAuthorityThatVanishesInSinglePrecisionIsRefusedSeparately() {
        // The lesson turnAuthorityAtTopSpeed shipped: 1F - a is exactly 1F for every positive a at or
        // below 2^-25, so a positive fraction can produce a rate in force of exactly zero. Here the
        // authority multiplies rather than subtracts, so the symptom is subtler still — an elevator that
        // rounds to nothing — and the refusal is the same one with the same constant.
        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> FlightResponse.builder().stallPitchAuthority(0F).build()),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> FlightResponse.builder().stallPitchAuthority(1.0e-8F).build()),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> FlightResponse.builder().stallPitchAuthority(1.5F).build()),
                () -> assertEquals(FlightResponse.MIN_STALL_AUTHORITY,
                        FlightResponse.builder()
                                .stallPitchAuthority(FlightResponse.MIN_STALL_AUTHORITY).build()
                                .stallPitchAuthority(),
                        "and the smallest usable value is usable"),
                () -> assertEquals(0x1.0p-24F, FlightResponse.MIN_STALL_AUTHORITY)
        );
    }

    @Test
    void eachBoundedTermIsRefusedByName() {
        final FlightBounds tight = new FlightBounds(1F, 1F, 0.001F, 0.01F);
        assertAll(
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> wing().requireWithin(tight)).getMessage()
                        .contains("pitchRateDegreesPerTick")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> FlightResponse.builder().rollRate(6F).build().requireWithin(tight))
                        .getMessage().contains("rollRateDegreesPerTick")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> FlightResponse.builder().speedCoupling(0.02F).build()
                                .requireWithin(tight)).getMessage()
                        .contains("speedCouplingBlocksPerTickSquared")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> FlightResponse.builder().stallSink(0.4F).build().requireWithin(tight))
                        .getMessage().contains("stallSinkBlocksPerTick"))
        );
    }

    @Test
    void noFlightAdmitsTheIdentityAndRefusesEverythingElse() {
        assertAll(
                () -> FlightResponse.NONE.requireWithin(VehicleBounds.NO_FLIGHT),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> wing().requireWithin(VehicleBounds.NO_FLIGHT)),
                // And it is what every bounds compatibility form supplies, so a configuration that has not
                // been taught about flight refuses the first aircraft by name. The direction is the
                // opposite of FlightResponse.NONE's and both are deliberate.
                () -> assertSame(VehicleBounds.NO_FLIGHT,
                        new VehicleBounds(2F, 1F, 45F, 4F, 3F, 0F,
                                VehicleBounds.NO_TERRAIN, VehicleBounds.NO_MOTOR).flight()),
                () -> assertSame(VehicleBounds.NO_FLIGHT,
                        new VehicleBounds(2F, 1F, 45F, 4F, VehicleBounds.NO_TERRAIN).flight()),
                () -> assertSame(VehicleBounds.NO_FLIGHT,
                        VehicleBounds.withoutTerrain(2F, 1F, 45F, 4F).flight())
        );
    }

    @Test
    void aFlightCeilingOfZeroIsLegalAndNegativeIsNot() {
        assertAll(
                () -> assertEquals(0F, new FlightBounds(0F, 0F, 0F, 0F).maxPitchRateDegreesPerTick()),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new FlightBounds(-1F, 0F, 0F, 0F)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new FlightBounds(0F, 0F, 0F, Float.NaN))
        );
    }

    @Test
    void theGateIsBothHalvesAndTheSecondIsByIdentity() {
        assertAll(
                () -> assertTrue(aircraft(flyingBounds()).build().flies()),
                // A kind with no vertical axis ignores the response rather than being refused by it,
                // which is VehicleKind's own rule — so a GROUND profile carrying one does not fly, and
                // neither of the two flight refusals fires for it.
                () -> assertFalse(VehicleProfile.builder(flyingBounds())
                        .forwardSpeed(1F).acceleration(0.25F).braking(0.5F).turnRate(10F)
                        .kind(VehicleKind.GROUND).flight(wing()).build().flies()),
                // And a flyer with the identity response is driven, not flown.
                () -> assertFalse(VehicleProfile.builder(flyingBounds())
                        .forwardSpeed(1F).acceleration(0.25F).braking(0.5F).turnRate(10F)
                        .kind(VehicleKind.FLYER).build().flies())
        );
    }

    @Test
    void anEqualButNotIdenticalResponseFliesWhichIsTheStatedConsequence() {
        // The documented cost of gating by reference rather than by value, asserted as a property so that
        // nobody "fixes" it into an equals() comparison — which would be a term list by another name, able
        // to rot the moment a component with a non-zero identity is appended.
        final FlightResponse equalToNone = FlightResponse.builder().build();
        assertAll(
                () -> assertEquals(FlightResponse.NONE, equalToNone),
                () -> assertTrue(VehicleProfile.builder(flyingBounds())
                        .forwardSpeed(1F).acceleration(0.25F).braking(0.5F).turnRate(10F)
                        .controls(ControlScheme.FLIGHT).kind(VehicleKind.FLYER).motor(manual())
                        .flight(equalToNone).build().flies())
        );
    }

    @Test
    void aFlyingProfileIsRefusedUnderAnySchemeButFlight() {
        final String message = assertThrows(IllegalArgumentException.class,
                () -> VehicleProfile.builder(flyingBounds())
                        .forwardSpeed(1F).acceleration(0.25F).braking(0.5F).turnRate(10F)
                        .controls(ControlScheme.TURNING).kind(VehicleKind.FLYER).motor(manual())
                        .flight(wing()).build()).getMessage();
        assertTrue(message.contains("ControlScheme.FLIGHT"), message);
    }

    @Test
    void aFlyingProfileIsRefusedWithAnAutomaticFurnace() {
        // Because under FLIGHT the throttle axis IS the elevator, so an automatic furnace would be stoked
        // by pushing the nose down — and MotorResponse.NONE would mean an aircraft that never moves, which
        // is the silent failure a sentence replaces.
        final String message = assertThrows(IllegalArgumentException.class,
                () -> VehicleProfile.builder(flyingBounds())
                        .forwardSpeed(1F).acceleration(0.25F).braking(0.5F).turnRate(10F)
                        .controls(ControlScheme.FLIGHT).kind(VehicleKind.FLYER)
                        .flight(wing()).build()).getMessage();
        assertTrue(message.contains("MotorTransmission.MANUAL"), message);
    }

    @Test
    void theCoordinatedTurnIsCheckedAgainstTheExistingTurnRateCeiling() {
        // No new key: it is a yaw rate, so the ceiling it belongs under is the one the operator already
        // has. The complaint therefore names maxTurnRateDegreesPerTick rather than a flight ceiling.
        // The profile's own turn rate is inside the ceiling and its coordinated turn is not, which is the
        // only arrangement that isolates the clause: a ceiling under both would complain about the rate
        // first, since that check comes earlier.
        final VehicleBounds slowTurning = new VehicleBounds(2F, 1F, 2F, 4F, 3F, 0F,
                VehicleBounds.NO_TERRAIN, VehicleBounds.NO_MOTOR, flightBounds());
        final String message = assertThrows(IllegalArgumentException.class,
                () -> VehicleProfile.builder(slowTurning)
                        .forwardSpeed(1F).acceleration(0.25F).braking(0.5F).turnRate(1F)
                        .controls(ControlScheme.FLIGHT).kind(VehicleKind.FLYER).motor(manual())
                        .flight(wing()).build()).getMessage();
        assertAll(
                () -> assertTrue(message.contains("yawFollowsBankDegreesPerTick"), message),
                () -> assertTrue(message.contains("maxTurnRateDegreesPerTick"), message)
        );
    }

    @Test
    void theProfileShapeBeforeFlightCarriesTheIdentityByReference() {
        // The compatibility form a consumer who has not been rebuilt calls, which is what makes the whole
        // existing fleet take the ground path with no predicate able to decide otherwise.
        final VehicleProfile legacy = new VehicleProfile(1F, 0.5F, 0F, 0.25F, 0.5F, 0.5F, 10F, 2F, 1F,
                0F, 1F, ControlScheme.TURNING, VehicleKind.FLYER, TerrainResponse.NONE,
                MotorResponse.NONE);
        assertAll(
                () -> assertSame(FlightResponse.NONE, legacy.flight()),
                () -> assertFalse(legacy.flies(), "a flyer, and still driven rather than flown"),
                () -> assertSame(FlightResponse.NONE,
                        VehicleProfile.withoutTerrain(1F, 0.5F, 0F, 0.25F, 0.5F, 0.5F, 10F, 2F,
                                ControlScheme.TURNING).flight())
        );
    }
}
