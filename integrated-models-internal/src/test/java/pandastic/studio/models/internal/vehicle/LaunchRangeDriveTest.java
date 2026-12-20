package pandastic.studio.models.internal.vehicle;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.RiderIntent;
import pandastic.studio.models.api.vehicle.TerrainResponse;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The owner's second complaint, measured as a range rather than as a percentage.
 *
 * <h2>Why the range is the figure and not the retention</h2>
 * The report was two sentences — no vertical speed off a ramp, and <em>"la velocidad que se mantiene al
 * caer es muy bajo % de la velocidad a la que se iba"</em> — and they are one thing seen twice. A flight
 * with no ascending phase lasts seven ticks, so the horizontal speed has seven ticks to be lost in;
 * whatever the retention, the <em>range</em> is seven blocks. Give the same vehicle an arc and the same
 * retention covers twenty-two. So the figure that answers the complaint is the distance, and the
 * retention is only half of why it moves.
 *
 * <p>The retention itself is pinned bit for bit by {@code VehicleSolverAirborneTest} and by
 * {@code LaunchArcDriveTest.everyAirborneStepCoversTheSameGround}; what this suite adds is the
 * before-and-after a rider would describe.
 */
@DisplayName("drive: the range a jump buys")
class LaunchRangeDriveTest {

    /** The shipped sled's peak horizontal. */
    private static final float PEAK_SPEED = 1.008F;

    /** Forward and the boost, so the forced speed is the lag tick's own target. See the arc suite. */
    private static final int FLAT_OUT = RiderIntent.FORWARD_BIT | RiderIntent.SPRINT_BIT;

    /** How far below the lip the ground is, which is the case a builder actually builds. */
    private static final double DROP = 2.0D;

    /** A twenty-column 45-degree ramp, the recommended run-up, landing two blocks lower. */
    private static @NotNull BallisticFlightSim jump(float efficiency, int airBits) {
        final BallisticFlightSim sim = BallisticFlightSim.sled(efficiency, 0.35F);
        sim.climbRamp(1.0D, 20);
        sim.forceHeat(1F);
        sim.forceSpeed(PEAK_SPEED);
        sim.flyUntil(DROP, FLAT_OUT, airBits, 300);
        return sim;
    }

    // ------------------------------------------------------------------ the before and after

    @Test
    @DisplayName("the same ramp, the same speed, with and without the launch")
    void theLaunchIsWhatTurnsSevenBlocksIntoNineteen() {
        final BallisticFlightSim today = jump(0F, FLAT_OUT);
        final BallisticFlightSim launching = jump(1F, FLAT_OUT);

        assertAll(
                // Today: no ascending phase at all, because the only vertical the vehicle has is the
                // one tick of gravity a grounded tick leaves pending.
                () -> assertEquals(0, today.launchCount()),
                () -> assertEquals(7, today.airTicks()),
                () -> assertEquals(7.056D, today.flightDistanceBlocks(), 5e-3D),
                () -> assertTrue(today.apexBlocks() < 0.0D,
                        "it never gets back to the height it left"),

                // With the launch, at the grade the pipeline actually delivers — which is the WHOLE
                // saturated grade since the lip stopped blending it away, so these are the derivation's
                // own figures for a landing two blocks below the lip rather than a degraded version of
                // them. They read 19 ticks and 19.152 blocks while the carry lost one blend here.
                () -> assertEquals(1, launching.launchCount()),
                () -> assertEquals(22, launching.airTicks()),
                () -> assertEquals(22.176D, launching.flightDistanceBlocks(), 5e-3D),
                () -> assertEquals(3.151D, launching.apexBlocks(), 5e-3D),

                // The figure the specification asks this suite to protect: at least two and a half times
                // today's range off the same lip at the same speed. Measured: 3.14x.
                () -> assertTrue(launching.flightDistanceBlocks()
                                >= 2.5D * today.flightDistanceBlocks(),
                        () -> launching.flightDistanceBlocks() + " against "
                                + today.flightDistanceBlocks())
        );
    }

    @Test
    @DisplayName("and with the keys released in the air it covers exactly the same ground")
    void theRangeIsTheSameHeldAndReleased() {
        final BallisticFlightSim held = jump(1F, FLAT_OUT);
        final BallisticFlightSim released = jump(1F, 0);

        assertAll(
                () -> assertEquals(held.airTicks(), released.airTicks()),
                () -> assertEquals(held.flightDistanceBlocks(), released.flightDistanceBlocks(),
                        "bit for bit: approach is not called while airborne, so no key reaches"
                                + " the speed"),
                () -> assertEquals(held.apexBlocks(), released.apexBlocks())
        );
    }

    @Test
    @DisplayName("which is what the retention is worth: today the same flight would have lost a third")
    void theSameFlightOnGroundFrictionWouldHaveLostAThird() {
        // What the hold replaced, computed from the profile's own friction over the flight's own length
        // rather than from a remembered percentage. The sled's friction is a fiftieth per tick, so a
        // twenty-two-tick coast keeps 0.98^22. Deliberately derived from airTicks() rather than written
        // down: the flight got three ticks longer when the lip learnt to hold its grade, and a hardcoded
        // percentage would have gone quietly stale instead of restating the point more strongly.
        final BallisticFlightSim launching = jump(1F, 0);
        final float friction = launching.profile().frictionPerTick();
        final double retained = Math.pow(1.0D - (double) friction, launching.airTicks());

        assertAll(
                () -> assertEquals(0.641D, retained, 5e-3D,
                        "64.1% over twenty-two ticks, which is the figure the report is about"),
                () -> assertTrue(launching.flightDistanceBlocks()
                                > launching.airTicks() * (double) launching.speedAtTheLip() * 0.99D,
                        "while the flight itself keeps all of it")
        );
    }

    // ------------------------------------------------------------------ the three ramps

    @Test
    @DisplayName("the range grows with the ramp, and a flat ledge is still seven blocks")
    void theRangeGrowsWithTheGrade() {
        final double flat = rangeOffRamp(0.0D);
        final double gentle = rangeOffRamp(0.25D);
        final double slab = rangeOffRamp(0.5D);
        final double steep = rangeOffRamp(1.0D);

        assertAll(
                () -> assertEquals(7.056D, flat, 5e-3D),
                () -> assertTrue(gentle > flat, gentle + " vs " + flat),
                () -> assertTrue(slab > gentle, slab + " vs " + gentle),
                () -> assertTrue(steep > slab, steep + " vs " + slab),
                // And the headline ratio, which is what a rider sees.
                () -> assertTrue(steep / flat > 2.5D, steep + " / " + flat)
        );
    }

    @Test
    @DisplayName("and with the speed, quadratically, because distance is speed times air time")
    void theRangeGrowsFasterThanTheSpeed() {
        // Air time goes as the launch, the launch goes as the speed, and the distance is the product —
        // so halving the speed costs rather more than half the range. That is the shape the ladder in
        // the arc suite states as a ratio and this one measures as a range.
        final TerrainResponse response =
                new TerrainResponse(0F, 0F, 0F, 0F, 1, 1F, 0F, 1F, 0F, 0, 1F, 1F);
        final BallisticFlightSim.Arc half = BallisticFlightSim.arcFrom(
                response.launchSpeedBlocksPerTick(0.504F, 1F),
                BallisticFlightSim.EARTH_GRAVITY_BLOCKS_PER_TICK_SQUARED,
                BallisticFlightSim.EARTH_AIR_DRAG, DROP, 0.504D);
        final BallisticFlightSim.Arc full = BallisticFlightSim.arcFrom(
                response.launchSpeedBlocksPerTick(1.008F, 1F),
                BallisticFlightSim.EARTH_GRAVITY_BLOCKS_PER_TICK_SQUARED,
                BallisticFlightSim.EARTH_AIR_DRAG, DROP, 1.008D);

        assertAll(
                () -> assertTrue(full.distanceBlocks() > 2.0D * half.distanceBlocks(),
                        full.distanceBlocks() + " against twice " + half.distanceBlocks()),
                () -> assertTrue(full.airTicks() > half.airTicks())
        );
    }

    /** The flight range off a ramp of {@code rise} per column, landing two blocks lower. */
    private static double rangeOffRamp(double rise) {
        final BallisticFlightSim sim = BallisticFlightSim.sled(1F, 0.35F);
        if (rise > 0.0D) {
            sim.climbRamp(rise, 20);
        } else {
            sim.runFlat(20);
        }
        sim.forceHeat(1F);
        sim.forceSpeed(PEAK_SPEED);
        sim.flyUntil(DROP, FLAT_OUT, 300);
        return sim.flightDistanceBlocks();
    }
}
