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
 * What the owner asked for, as a shape rather than as a figure.
 *
 * <h2>Why a shape is a different test from a figure</h2>
 * Every other drive suite here pins a number, and a retune moves numbers legitimately. What a retune must
 * <strong>not</strong> do is change the direction of a relationship: a steeper ramp has to jump higher
 * than a shallower one and a faster vehicle has to jump further than a slower one, at every value of
 * every key, or the feature no longer means what the request meant. Those are the assertions a tuning
 * pass cannot be allowed to satisfy accidentally.
 *
 * <p>And the fourth one is the fleet: a vehicle that does not launch has to fly the arc it flew before
 * this existed, bit for bit, because that is every vehicle on every server until a consumer asks.
 */
@DisplayName("drive: the shape the request describes")
class LaunchMonotonicityDriveTest {

    private static final float PEAK_SPEED = 1.008F;

    private static final int FLAT_OUT = RiderIntent.FORWARD_BIT | RiderIntent.SPRINT_BIT;

    /** A response whose only live term is the launch, for asking the published method directly. */
    private static @NotNull TerrainResponse expression() {
        return new TerrainResponse(0F, 0F, 0F, 0F, 1, 1F, 0F, 1F, 0F, 0, 1F, 1F);
    }

    private static double apexAt(float speed, float grade) {
        return BallisticFlightSim.arcFrom(expression().launchSpeedBlocksPerTick(speed, grade),
                BallisticFlightSim.EARTH_GRAVITY_BLOCKS_PER_TICK_SQUARED,
                BallisticFlightSim.EARTH_AIR_DRAG, 0.0D, speed).apexBlocks();
    }

    // ------------------------------------------------------------------ the two monotonicities

    @Test
    @DisplayName("the apex rises with the grade at every speed")
    void theApexIsMonotoneInTheGrade() {
        for (final float speed : new float[]{0.2F, 0.42F, 0.63F, 1.008F, 2.4F}) {
            double previous = Double.NEGATIVE_INFINITY;
            for (float grade = 0.05F; grade <= 1F; grade += 0.05F) {
                final double apex = apexAt(speed, grade);
                final float at = grade;
                assertTrue(apex > previous,
                        () -> "speed " + speed + " grade " + at + " reached " + apex);
                previous = apex;
            }
        }
    }

    @Test
    @DisplayName("and with the speed at every grade")
    void theApexIsMonotoneInTheSpeed() {
        for (final float grade : new float[]{0.1F, 0.25F, 0.5F, 0.75F, 1F}) {
            double previous = Double.NEGATIVE_INFINITY;
            for (float speed = 0.1F; speed <= 2.4F; speed += 0.1F) {
                final double apex = apexAt(speed, grade);
                final float at = speed;
                assertTrue(apex > previous,
                        () -> "grade " + grade + " speed " + at + " reached " + apex);
                previous = apex;
            }
        }
    }

    @Test
    @DisplayName("and the range rises with both, as a staircase rather than as a curve")
    void theRangeIsMonotoneInBoth() {
        // NON-DECREASING rather than strictly increasing, and that is a property of the measurement
        // rather than a weakening: the range is the air time times the speed, and the air time is a
        // whole number of ticks. So two grades a twentieth apart can share a tick count and cover the
        // same ground — a staircase, not a curve. What must never happen is a step DOWN.
        double previousByGrade = Double.NEGATIVE_INFINITY;
        for (float grade = 0.05F; grade <= 1F; grade += 0.05F) {
            final double range = rangeAt(PEAK_SPEED, grade);
            final float at = grade;
            assertTrue(range >= previousByGrade, () -> "grade " + at + " covered " + range);
            previousByGrade = range;
        }
        double previousBySpeed = Double.NEGATIVE_INFINITY;
        for (float speed = 0.1F; speed <= 2.4F; speed += 0.1F) {
            final double range = rangeAt(speed, 1F);
            final float at = speed;
            assertTrue(range >= previousBySpeed, () -> "speed " + at + " covered " + range);
            previousBySpeed = range;
        }
        // And strictly, over steps wide enough to cross a tick boundary, which is what a builder or a
        // rider would actually compare.
        assertAll(
                () -> assertTrue(rangeAt(PEAK_SPEED, 1F) > rangeAt(PEAK_SPEED, 0.5F)),
                () -> assertTrue(rangeAt(PEAK_SPEED, 0.5F) > rangeAt(PEAK_SPEED, 0.25F)),
                () -> assertTrue(rangeAt(PEAK_SPEED, 0.25F) > rangeAt(PEAK_SPEED, 0.1F)),
                () -> assertTrue(rangeAt(1.008F, 1F) > rangeAt(0.63F, 1F)),
                () -> assertTrue(rangeAt(0.63F, 1F) > rangeAt(0.42F, 1F))
        );
    }

    // ------------------------------------------------------------------ the two rails

    @Test
    @DisplayName("a crawling vehicle up the steepest ramp there is barely leaves the ground")
    void aCrawlingSteepClimbIsInvisible() {
        // The proof that replaces a minimum-speed gate. The launch is proportional to the speed, so a
        // vehicle creeping up a wall gets nothing BY ARITHMETIC rather than by a threshold somebody
        // chose — which is the same argument the drift makes for having no speed key of its own.
        final float crawling = 0.12F;
        final float launch = expression().launchSpeedBlocksPerTick(crawling, 1F);

        assertAll(
                () -> assertEquals(0.0849F, launch, 1e-3F),
                () -> assertTrue(apexAt(crawling, 1F) < 0.1D,
                        () -> "a crawl reached " + apexAt(crawling, 1F) + " blocks of apex"),
                () -> assertTrue(apexAt(0.01F, 1F) < 0.0D,
                        "and at a hundredth of a block a tick it does not clear the lag tick's own fall")
        );
    }

    @Test
    @DisplayName("and a flat-out vehicle off a flat ledge gets nothing either")
    void aFlatLedgeIsInvisibleAtEverySpeed() {
        // The other rail, and the refusal the specification costs: there is deliberately no flat-launch
        // term, because one would send every vehicle on the server off every kerb.
        for (final float speed : new float[]{0.1F, 1.008F, 2.4F, 100F}) {
            assertEquals(0F, expression().launchSpeedBlocksPerTick(speed, 0F),
                    () -> "speed " + speed + " off a flat ledge");
        }
    }

    // ------------------------------------------------------------------ the fleet

    @Test
    @DisplayName("a vehicle with no launch flies exactly the arc it flew before this existed")
    void aZeroEfficiencyFliesTodaysArcBitForBit() {
        // The whole existing fleet, driven rather than reasoned about: the same ramp, the same speed, the
        // same keys, through the same pipeline, with the efficiency the only difference.
        final BallisticFlightSim today = BallisticFlightSim.sled(0F, 0.35F);
        today.climbRamp(1.0D, 20);
        today.forceHeat(1F);
        today.forceSpeed(PEAK_SPEED);
        today.flyUntil(2.0D, FLAT_OUT, 300);

        assertAll(
                () -> assertEquals(0, today.launchCount()),
                () -> assertEquals(0.0D, today.launchSpeed()),
                () -> assertEquals(7, today.airTicks()),
                () -> assertEquals(7.056D, today.flightDistanceBlocks(), 5e-3D),
                // Including the one figure a reader might expect to differ: the grade is still CARRIED,
                // because the arithmetic runs whatever the efficiency is. What is zero is what spends it.
                () -> assertTrue(today.gradeAtTheLip() > 0.6F,
                        () -> "the grade was still learned: " + today.gradeAtTheLip())
        );
    }

    @Test
    @DisplayName("and a launching vehicle differs from it in exactly one direction")
    void theOnlyDifferenceIsUpward() {
        final BallisticFlightSim today = BallisticFlightSim.sled(0F, 0.35F);
        today.climbRamp(1.0D, 20);
        today.forceHeat(1F);
        today.forceSpeed(PEAK_SPEED);
        today.flyUntil(2.0D, FLAT_OUT, 300);

        final BallisticFlightSim launching = BallisticFlightSim.sled(1F, 0.35F);
        launching.climbRamp(1.0D, 20);
        launching.forceHeat(1F);
        launching.forceSpeed(PEAK_SPEED);
        launching.flyUntil(2.0D, FLAT_OUT, 300);

        assertAll(
                () -> assertEquals(today.speedAtTheLip(), launching.speedAtTheLip(),
                        "the horizontal is untouched by the launch, at the lip and throughout"),
                () -> assertEquals(today.gradeAtTheLip(), launching.gradeAtTheLip()),
                () -> assertTrue(launching.airTicks() > today.airTicks()),
                () -> assertTrue(launching.apexBlocks() > today.apexBlocks()),
                () -> assertTrue(launching.flightDistanceBlocks() > today.flightDistanceBlocks())
        );
    }

    // ------------------------------------------------------------------ helper

    private static double rangeAt(float speed, float grade) {
        return BallisticFlightSim.arcFrom(expression().launchSpeedBlocksPerTick(speed, grade),
                BallisticFlightSim.EARTH_GRAVITY_BLOCKS_PER_TICK_SQUARED,
                BallisticFlightSim.EARTH_AIR_DRAG, 2.0D, speed).distanceBlocks();
    }
}
