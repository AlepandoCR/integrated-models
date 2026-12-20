package pandastic.studio.models.internal.vehicle;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.MotorResponse;
import pandastic.studio.models.api.vehicle.RiderIntent;
import pandastic.studio.models.api.vehicle.TerrainResponse;
import pandastic.studio.models.api.vehicle.TurnSide;
import pandastic.studio.models.api.vehicle.VehicleProfile;
import pandastic.studio.models.api.vehicle.VehicleState;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * How much of a ramp reaches the launch when the lip is not read exactly once.
 *
 * <h2>Why this suite exists beside {@code LaunchArcDriveTest}</h2>
 * Every other launch suite in this module scripts <strong>one</strong> grounded step at the lip, because
 * {@link BallisticFlightSim#flyUntil} supplies the lag tick and nothing else. That is the right shape for
 * the arc and for the run-up, and it is exactly the shape that cannot see the two things measured here —
 * both of which moved the apex off one and the same ramp at one and the same speed by a factor of six
 * before the carry learned to hold its belief:
 *
 * <ul>
 *   <li><strong>How long the lip is read for.</strong> A reading is of the column one ahead of the one the
 *       vehicle's centre is in, so the lip is reported for every step the centre spends inside the last
 *       block of the ramp — which is {@code 1 / speed} steps, one at the shipped sled's peak and three at
 *       its unboosted 0.42. A carry that blended toward the lip's own zero therefore lost
 *       {@code (1 − blend)} per <em>step</em> rather than once, so a slower vehicle forgot more: the cold
 *       sled's apex came out at 0.09 blocks against the 0.61 the derivation gives it.</li>
 *   <li><strong>Whether a climb of this layer's own was lifting the root.</strong>
 *       {@code TerrainSolver.commandedRise} is a servo to an absolute world y, so a climb spread over more
 *       than one tick leaves the root above its surface and the platform's support flag reads false from
 *       the climb's second tick — which is what {@code VehicleStepper.isAirborne}'s third term is about.
 *       A lip first read <em>during</em> such a climb is therefore an airborne step immediately, with no
 *       grounded lip step at all, and a lip read after one settled is not. Measured on the shipped sled at
 *       its peak speed, those two produced 3.15 and 1.95 blocks of apex on the same ramp.</li>
 * </ul>
 *
 * <p>Both are now invariances rather than figures, which is the property worth pinning: a launch depends
 * on the grade of the ramp and on the speed at the lip, and on nothing about the phase the vehicle
 * happened to arrive in. Reverting the hold in {@code TerrainSolver.climb} fails every test here by name.
 *
 * <h2>And the one thing the hold must NOT do</h2>
 * It must not survive ground somebody can read. <em>"Qué tan horizontal fue el salto"</em> is served by
 * the grade decaying on a flat run-out, so a vehicle that levels off before the drop has to launch weakly;
 * {@link #theHoldDoesNotSurviveGroundThatCanBeRead()} is that half, and it is what separates "hold a
 * belief nobody can correct" from "remember a ramp for ever".
 */
@DisplayName("drive: how much of a ramp survives to the launch")
class LaunchGradeHoldDriveTest {

    /** The shipped sled's peak horizontal: {@code 0.42 x 1.5 boost x 1.6 heat}. */
    private static final float PEAK_SPEED = 1.008F;

    /** Forward and the boost, which is the only intent the peak speed is a fixed point of. */
    private static final int FLAT_OUT = RiderIntent.FORWARD_BIT | RiderIntent.SPRINT_BIT;

    /** The recommended run-up for the sled, which is the figure {@code sled.yml} is being handed. */
    private static final float RECOMMENDED_BLEND = 0.35F;

    // ------------------------------------------------------------------ invariance in the lip dwell

    @Test
    @DisplayName("the launch does not depend on how many grounded steps read the lip")
    void theLaunchIsInvariantInHowLongTheLipIsReadFor() {
        // One step is the sled at its peak; three is the sled at its unboosted speed; eight is a crawl.
        // All of them have to produce the same launch, because the ramp they left is the same ramp.
        final double once = drivenLaunch(1);
        final double three = drivenLaunch(3);
        final double eight = drivenLaunch(8);

        assertAll(
                () -> assertEquals(0.7127D, once, 1e-3D,
                        "a saturated 45-degree ramp at the sled's peak speed"),
                () -> assertEquals(once, three, 1e-9D, "three grounded steps at the lip"),
                () -> assertEquals(once, eight, 1e-9D, "eight grounded steps at the lip"),
                // Which is the whole claim restated as the apex an owner judges it by.
                () -> assertEquals(3.151D, drivenApex(8), 5e-3D)
        );
    }

    @Test
    @DisplayName("and it is still exactly one launch, off the grade the ramp itself converged to")
    void aLongDwellAtTheLipStillProducesOneLaunchOffTheRampsOwnGrade() {
        final BallisticFlightSim shortDwell = atTheLip(1);
        shortDwell.flyUntil(0.0D, FLAT_OUT, 200);
        final BallisticFlightSim longDwell = atTheLip(8);
        longDwell.flyUntil(0.0D, FLAT_OUT, 200);

        assertAll(
                () -> assertEquals(1, shortDwell.launchCount()),
                () -> assertEquals(1, longDwell.launchCount(),
                        "a long dwell is still one lip and therefore one launch"),
                // The grade the launch spends is the one the RAMP converged to, bit for bit, whatever
                // the lip did in between — which is the whole of what the hold buys and the one figure
                // the blend rate still decides.
                () -> assertEquals(shortDwell.gradeAtTheLip(), longDwell.gradeAtTheLip(), 0F),
                () -> assertTrue(longDwell.gradeAtTheLip() > 0.99F,
                        () -> "a twenty-column ramp at 0.35 converges: " + longDwell.gradeAtTheLip())
        );
    }

    // ------------------------------------------------------------------ invariance in the climb phase

    @Test
    @DisplayName("nor on whether a climb of this layer's own was lifting the root when the lip arrived")
    void theLaunchIsInvariantInWhetherAClimbWasLiftingTheRoot() {
        // Driven through VehicleStepper.plan rather than through the flight harness, because the harness
        // owns the support flag and this is a question about it: a climb in flight makes the root read
        // airborne while it is still over the ramp, so the lip's first reading lands on an airborne step.
        final double lifted = launchWithLipFirstRead(true, 1);
        final double settled = launchWithLipFirstRead(false, 1);
        final double settledLonger = launchWithLipFirstRead(false, 3);

        assertAll(
                () -> assertEquals(0.7127D, lifted, 1e-3D),
                () -> assertEquals(lifted, settled, 1e-9D,
                        "a climb in flight at the lip must not change the jump"),
                () -> assertEquals(lifted, settledLonger, 1e-9D)
        );
    }

    // ------------------------------------------------------------------ the cold row, now reachable

    @Test
    @DisplayName("the unboosted sled jumps too, at the dwell its own speed gives it")
    void theColdSledReachesItsOwnRow() {
        // Section 3.2's cold row is the one the dwell used to delete: at 0.42 blocks a tick the centre
        // spends about two and a half steps inside the lip block, so three blends toward zero reached the
        // launch and the apex came out at 0.086 blocks. It is a jump again, and the figure is the one the
        // closed form gives for a speed of about 0.46 rather than the forced 0.42 — the lag tick is a
        // grounded step, so `approach` pulls the throttle's target in on it.
        final double atOneStep = coldApex(1);
        final double atThreeSteps = coldApex(3);

        assertAll(
                () -> assertTrue(atOneStep > 0.6D, () -> "a cold sled hops rather than nothing: " + atOneStep),
                () -> assertTrue(atThreeSteps > 0.6D, () -> "and still does after three: " + atThreeSteps),
                // The residual spread is the SPEED the lag ticks accelerate to, not the grade: a longer
                // dwell is more grounded steps of throttle. Bounded well inside the 7x the dwell cost
                // before the hold.
                () -> assertTrue(Math.abs(atThreeSteps - atOneStep) < 0.1D,
                        () -> atOneStep + " vs " + atThreeSteps)
        );
    }

    // ------------------------------------------------------------------ and what the hold must not do

    @Test
    @DisplayName("the hold does not survive ground that can be read, which is the run-out clause")
    void theHoldDoesNotSurviveGroundThatCanBeRead() {
        // The owner's second condition — how horizontal the jump was — is served by the grade decaying
        // over a flat run-out, and the hold must not turn that into "remembers the ramp for ever". A
        // readable column ahead is a measurement and is blended toward, held or not.
        final double straightOff = runOutApex(0);
        final double afterTwo = runOutApex(2);
        final double afterSix = runOutApex(6);

        assertAll(
                () -> assertEquals(3.151D, straightOff, 5e-3D),
                () -> assertTrue(afterTwo < straightOff, afterTwo + " vs " + straightOff),
                () -> assertTrue(afterSix < afterTwo, afterSix + " vs " + afterTwo),
                () -> assertTrue(afterSix < 0.35D,
                        () -> "a sled that levels off for six blocks barely leaves the lip: " + afterSix)
        );
    }

    // ------------------------------------------------------------------ helpers

    /** The sled on a saturated 45-degree ramp, at its peak speed, with {@code dwell} lip steps to come. */
    private static @NotNull BallisticFlightSim atTheLip(int dwell) {
        final BallisticFlightSim sim = BallisticFlightSim.sled(RECOMMENDED_BLEND);
        sim.climbRamp(1.0D, 20);
        sim.forceHeat(1F);
        sim.forceSpeed(PEAK_SPEED);
        sim.lip();
        // Every one of these but the last is a GROUNDED step whose reading is of the lip; the last is the
        // lag tick flyUntil supplies.
        for (int extra = 1; extra < dwell; extra++) {
            sim.step(FLAT_OUT);
        }
        return sim;
    }

    private static double drivenLaunch(int dwell) {
        final BallisticFlightSim sim = atTheLip(dwell);
        sim.flyUntil(0.0D, FLAT_OUT, 200);
        return sim.launchSpeed();
    }

    private static double drivenApex(int dwell) {
        final BallisticFlightSim sim = atTheLip(dwell);
        sim.flyUntil(0.0D, FLAT_OUT, 200);
        return sim.apexBlocks();
    }

    /** The unboosted sled, whose own speed is what gives it a longer dwell. */
    private static double coldApex(int dwell) {
        final BallisticFlightSim sim = BallisticFlightSim.sled(RECOMMENDED_BLEND);
        sim.climbRamp(1.0D, 40);
        sim.forceSpeed(0.42F);
        sim.lip();
        for (int extra = 1; extra < dwell; extra++) {
            sim.step(RiderIntent.FORWARD_BIT);
        }
        sim.flyUntil(0.0D, RiderIntent.FORWARD_BIT, 200);
        return sim.apexBlocks();
    }

    /** The sled with {@code flat} steps of readable level ground between the ramp and the lip. */
    private static double runOutApex(int flat) {
        final BallisticFlightSim sim = BallisticFlightSim.sled(RECOMMENDED_BLEND);
        sim.climbRamp(1.0D, 20);
        if (flat > 0) {
            sim.runFlat(flat);
        }
        sim.forceHeat(1F);
        sim.forceSpeed(PEAK_SPEED);
        sim.flyUntil(0.0D, FLAT_OUT, 200);
        return sim.apexBlocks();
    }

    /**
     * The launch a scripted ramp and lip produce, with the support flag chosen rather than simulated.
     *
     * @param liftedAtLip whether a climb of this layer's own has the root off its surface on the step the
     *                    lip is first read, which is what decides whether that step is airborne
     * @param groundedLip how many steps read the lip before the support flag goes false anyway
     */
    private static double launchWithLipFirstRead(boolean liftedAtLip, int groundedLip) {
        final TerrainResponse terrain = new TerrainResponse(14F, 30F, 0F, 1.5F, 4, 0.18F,
                28F, 0.38F, 0.22F, 3, 1F, RECOMMENDED_BLEND);
        final MotorResponse furnace = MotorDrivingSimulator.sledFurnace(
                MotorDrivingSimulator.SLED_HEAT_SPEED_MULTIPLIER_AS_DEPLOYED);
        final VehicleProfile profile = MotorDrivingSimulator.sledProfile(
                furnace, MotorDrivingSimulator.sledBoundsAsDeployed(), terrain);
        final VehicleSettings settings = BallisticFlightSim.sledSettings();
        final TerrainSample sample = new TerrainSample();

        VehicleState state = new VehicleState(PEAK_SPEED, 0F, 0F, TurnSide.NONE, 1F, 0F, 0F);
        TerrainAttitude attitude = TerrainAttitude.LEVEL;

        // Up the ramp. The support flag follows this layer's own climb, which is the fact the third term
        // of VehicleStepper.isAirborne exists for.
        sample.set(64.0D, 64.0D, true, 65.0D);
        for (int tick = 0; tick < 20; tick++) {
            final VehicleStepper.Plan plan = VehicleStepper.plan(state, RiderIntent.ofBits(FLAT_OUT),
                    profile, settings, VehicleStepper.NANOS_PER_TICK, attitude, sample, true, 0F,
                    attitude.isClimbing());
            state = plan.move().next();
            attitude = plan.terrain().next();
        }

        // Then the lip, for as many steps as the geometry gives it.
        sample.set(64.0D, 64.0D, true, TerrainSample.NO_SURFACE);
        for (int tick = 0; tick < groundedLip + 4; tick++) {
            final boolean offGround = tick == 0 ? liftedAtLip : tick >= groundedLip;
            final VehicleStepper.Plan plan = VehicleStepper.plan(state, RiderIntent.ofBits(FLAT_OUT),
                    profile, settings, VehicleStepper.NANOS_PER_TICK, attitude, sample, true, 0F,
                    offGround);
            state = plan.move().next();
            attitude = plan.terrain().next();
            if (plan.terrain().hasLaunch()) {
                return plan.terrain().launchSpeedBlocksPerTick();
            }
        }
        throw new IllegalStateException("No launch was produced");
    }
}
