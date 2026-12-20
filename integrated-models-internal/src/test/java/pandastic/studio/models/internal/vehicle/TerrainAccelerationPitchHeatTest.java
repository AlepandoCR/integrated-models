package pandastic.studio.models.internal.vehicle;

import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.TerrainResponse;
import pandastic.studio.models.api.vehicle.TurnSide;
import pandastic.studio.models.api.vehicle.VehicleKind;
import pandastic.studio.models.api.vehicle.VehicleProfile;
import pandastic.studio.models.api.vehicle.VehicleState;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The acceleration-pitch denominator with a motor, which is the third instance of one lesson.
 *
 * <p>The lesson is the drift's: a term that raises what a vehicle <em>achieves</em> has to raise the
 * figure the fraction is measured against, or {@link Math#clamp} eats the excess and the angle saturates.
 * Here the achieved acceleration carries the furnace and the denominator has to as well; omit it and
 * {@code change / rate} exceeds one at any heat, so a hot boat pitches to its ceiling and stops reading
 * its own throttle at exactly the point the throttle is doing the most.
 *
 * <p>Moot for the shipped sled — {@link VehicleKind#GROUND} does not pitch from acceleration at all, and
 * a ground vehicle's pitch is the hill it is on — and live for {@link VehicleKind#FLYER},
 * {@link VehicleKind#SUBMARINE} and {@link VehicleKind#BOAT}, which is why it is in this change and not
 * the next. Pure, and {@code TerrainSolver.respond}'s <em>compatible</em> form did not move, so
 * {@link TerrainSolverTest} compiles untouched.
 *
 * <p>That sentence used to say the signature itself did not move, and it stopped being true in 2.1.0:
 * {@code respond} gained an eighth parameter for the airborne fact and the seven-parameter form became a
 * delegate passing {@code false}. Which is what every call site in this suite and the four beside it
 * reaches, so the claim the sentence was making — that these tests are regression tests for the grounded
 * path rather than tests of a new default — is stronger than it was rather than weaker.
 */
class TerrainAccelerationPitchHeatTest {

    private static final float EPSILON = 1.0E-5F;

    private static final double WATER_Y = 62.0D;

    /** Pitches sixteen degrees under full acceleration and snaps, so the target is the answer. */
    private static final TerrainResponse PITCHING = VehicleFixtures.snapping(0F, 0F, 16F, 0F, 1);

    private final TerrainSample sample = new TerrainSample();

    @Test
    void aFullRateAccelerationPitchesTheWholeCeilingAtEveryHeat() {
        // The doctrine, with the furnace in it. The rate in force at full heat is twice the profile's, so
        // a full-rate acceleration there is twice as large a change — and it is still a FULL-rate one, so
        // the pitch is still exactly the ceiling.
        final VehicleProfile boat = VehicleFixtures.motoredProfile(VehicleKind.BOAT, PITCHING);
        surface();

        assertAll(
                () -> assertEquals(-16F, pitchAt(boat, 0F, 0.25F).pitchDegrees(), EPSILON),
                () -> assertEquals(-16F, pitchAt(boat, 0.5F, 0.375F).pitchDegrees(), EPSILON),
                () -> assertEquals(-16F, pitchAt(boat, 1F, 0.5F).pitchDegrees(), EPSILON)
        );
    }

    @Test
    void theFractionStaysInsideTheUnitRangeWithAHotMotor() {
        // The failure the fix prevents, asserted as the invariant rather than as the symptom.
        final VehicleProfile boat = VehicleFixtures.motoredProfile(VehicleKind.BOAT, PITCHING);
        surface();

        for (int tenths = 0; tenths <= 10; tenths++) {
            final float heat = tenths / 10F;
            // The largest change a step at this heat can produce, which is the rate in force.
            final float change = 0.25F * boat.motor().torqueFactor(heat);
            final float pitch = pitchAt(boat, heat, change).pitchDegrees();
            assertTrue(Math.abs(pitch) <= 16F + EPSILON, "at " + heat + " the pitch was " + pitch);
        }
    }

    @Test
    void aHotBoatStillReadsAPartialThrottleRatherThanSaturating() {
        // The point of the whole fix. Half the rate in force at full heat is a change of 0.25, which on
        // the unfixed denominator would have been a fraction of exactly one — the ceiling — and would have
        // read identically to full throttle.
        final VehicleProfile boat = VehicleFixtures.motoredProfile(VehicleKind.BOAT, PITCHING);
        surface();

        final float halfThrottleHot = pitchAt(boat, 1F, 0.25F).pitchDegrees();
        final float fullThrottleHot = pitchAt(boat, 1F, 0.5F).pitchDegrees();

        assertAll(
                () -> assertEquals(-8F, halfThrottleHot, EPSILON),
                () -> assertEquals(-16F, fullThrottleHot, EPSILON),
                () -> assertTrue(halfThrottleHot > fullThrottleHot,
                        "nose-up is negative, so a smaller throttle is a smaller magnitude")
        );
    }

    @Test
    void withoutTheFixTheSameStepWouldHaveSaturated() {
        // The arithmetic of the bug, stated so a future reader can check it rather than take it on trust.
        final VehicleProfile boat = VehicleFixtures.motoredProfile(VehicleKind.BOAT, PITCHING);

        final float nominalRate = boat.accelerationBlocksPerTickSquared();
        final float rateInForceHot = nominalRate * boat.motor().torqueFactor(1F);
        final float fullRateChangeHot = rateInForceHot;

        assertAll(
                () -> assertEquals(0.5F, fullRateChangeHot, EPSILON),
                () -> assertEquals(2F, fullRateChangeHot / nominalRate, EPSILON,
                        "the unfixed fraction, which Math.clamp would have eaten down to one"),
                () -> assertEquals(1F, fullRateChangeHot / rateInForceHot, EPSILON,
                        "and the fixed one, which is exactly a full-rate input")
        );
    }

    @Test
    void theBrakingBranchIsUnscaledBecauseTheSolversIs() {
        // Braking stays cold, in the physics as well as on the gauge, which keeps stopping distance a
        // property of the profile alone. So a decelerating step divides by the braking rate whatever the
        // furnace is doing, and a full-rate deceleration pitches the whole ceiling at every heat.
        final VehicleProfile boat = VehicleFixtures.motoredProfile(VehicleKind.BOAT, PITCHING);
        surface();

        final TerrainSolver.Motion cold = decelerating(boat, 0F);
        final TerrainSolver.Motion hot = decelerating(boat, 1F);

        assertAll(
                () -> assertEquals(16F, cold.pitchDegrees(), EPSILON),
                () -> assertEquals(hot.pitchDegrees(), cold.pitchDegrees(), 0F)
        );
    }

    @Test
    void aMotorlessProfileIsUnaffectedBitForBit() {
        // The identity, and why no existing terrain test had to move: torqueFactor is exactly 1F for a
        // profile with no motor at every heat, and one is the multiplicative identity.
        final VehicleProfile plain = VehicleFixtures.terrainProfile(VehicleKind.BOAT, PITCHING);
        surface();

        assertAll(
                () -> assertEquals(-16F, pitchAt(plain, 0F, 0.25F).pitchDegrees(), EPSILON),
                () -> assertEquals(pitchAt(plain, 0F, 0.125F).pitchDegrees(),
                        pitchAt(plain, 1F, 0.125F).pitchDegrees(), 0F)
        );
    }

    @Test
    void aGroundVehicleIsUnaffectedBecauseItsKindDoesNotPitchFromAcceleration() {
        // Said out loud because it is why the shipped sled could not have shown this bug: the term is
        // ignored rather than refused for a kind that does not honour it, which is VehicleKind's rule.
        final VehicleProfile sled = VehicleFixtures.motoredProfile(VehicleKind.GROUND, PITCHING);
        surface();

        assertAll(
                () -> assertEquals(0F, pitchAt(sled, 1F, 0.5F).pitchDegrees(), EPSILON),
                () -> assertTrue(!VehicleKind.GROUND.pitchesFromAcceleration())
        );
    }

    /** A sample on the surface, flat, with nothing to climb. */
    private void surface() {
        this.sample.set(WATER_Y, WATER_Y, true, WATER_Y);
    }

    /**
     * One step at {@code heat} whose forward speed grew by {@code change} over one tick.
     *
     * <p>The two states come in and leave at speeds whose magnitudes grow, which is what selects the
     * accelerating branch; the heat is carried on {@code current}, which is where the solver reads it.
     */
    private TerrainSolver.Motion pitchAt(VehicleProfile profile, float heat, float change) {
        final VehicleState previous = new VehicleState(0F, 0F, 0F);
        final VehicleState current = new VehicleState(change, 0F, 0F,
                TurnSide.NONE, heat, 0F, 0F);
        return TerrainSolver.respond(TerrainAttitude.LEVEL, this.sample, profile,
                previous, current, 1F, true);
    }

    /** One step at {@code heat} whose forward speed shrank by the whole braking rate. */
    private TerrainSolver.Motion decelerating(VehicleProfile profile, float heat) {
        final VehicleState previous = new VehicleState(1F, 0F, 0F);
        final VehicleState current = new VehicleState(0.5F, 0F, 0F,
                TurnSide.NONE, heat, 0F, 0F);
        return TerrainSolver.respond(TerrainAttitude.LEVEL, this.sample, profile,
                previous, current, 1F, true);
    }
}
