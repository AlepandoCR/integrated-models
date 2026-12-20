package pandastic.studio.models.api.vehicle;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The launch expression, and the two things about it that every bound elsewhere rests on.
 *
 * <h2>What this suite is for</h2>
 * {@link TerrainResponse#launchSpeedBlocksPerTick} is the one place in this project where a vehicle's
 * speed becomes a <em>velocity</em>, and three separate decisions elsewhere are justified by properties of
 * this one method rather than by anything in their own files:
 *
 * <ul>
 *   <li>{@code vehicle.yml} owes <strong>one</strong> new cross-key check instead of four, because
 *       {@code v₀ ≤ launchEfficiency · speed} and the speed product is already checked;</li>
 *   <li>{@code VehicleMove} keeps its vertical component meaning only a climb's rise, because a launch
 *       can never be large enough to need one — it is never a displacement at all;</li>
 *   <li>and {@code TerrainResponse.isInert()} has to name the efficiency, because a profile that only
 *       launches would otherwise never read the ground.</li>
 * </ul>
 *
 * Each of those is asserted here rather than left as prose, and the last one is the
 * {@code driftBankDegrees} trap paid a second time.
 */
class TerrainResponseLaunchTest {

    /** Ceilings wide enough for any response here, and wide enough to permit a launch at all. */
    private static final @NotNull TerrainBounds LAUNCHING_BOUNDS =
            new TerrainBounds(30F, 25F, 20F, 1F, 8, 0.05F, 1F);

    /** {@code sin 45°}, which is what a grade of one gives. Stated once, as the expectation. */
    private static final float SIN_45 = 0.70710678F;

    /** A response that does nothing but launch, which is the shape the inert trap is about. */
    private static @NotNull TerrainResponse launching(float efficiency, float gradeBlend) {
        return new TerrainResponse(0F, 0F, 0F, 0F, 1, 1F, 0F, 1F, 0F, 0, efficiency, gradeBlend);
    }

    // ------------------------------------------------------------------ the three exact zeroes

    @Test
    void aZeroEfficiencyLaunchesExactlyNothingAtEverySpeedAndEveryGrade() {
        final TerrainResponse off = launching(0F, 0.5F);

        assertAll(
                () -> assertEquals(0F, off.launchSpeedBlocksPerTick(1.008F, 1F)),
                () -> assertEquals(0F, off.launchSpeedBlocksPerTick(100F, 1F)),
                () -> assertEquals(0F, off.launchSpeedBlocksPerTick(0.42F, 0.25F)),
                // Including for an input a caller driving this directly could produce, where the
                // arithmetic alone would give NaN rather than zero.
                () -> assertEquals(0F, off.launchSpeedBlocksPerTick(Float.NaN, 1F)),
                () -> assertEquals(0F, off.launchSpeedBlocksPerTick(Float.POSITIVE_INFINITY, 1F))
        );
    }

    @Test
    void aFlatOrDescendingLedgeLaunchesExactlyNothing() {
        final TerrainResponse full = launching(1F, 0.5F);

        assertAll(
                () -> assertEquals(0F, full.launchSpeedBlocksPerTick(1.008F, 0F),
                        "driving off a flat ledge at full speed is the case this zero is for"),
                () -> assertEquals(0F, full.launchSpeedBlocksPerTick(1.008F, -0.5F),
                        "and a downhill is where the server's own gravity takes over"),
                () -> assertEquals(0F, full.launchSpeedBlocksPerTick(1.008F, -1F))
        );
    }

    @Test
    void aStandstillLaunchesExactlyNothing() {
        final TerrainResponse full = launching(1F, 0.5F);

        assertAll(
                () -> assertEquals(0F, full.launchSpeedBlocksPerTick(0F, 1F)),
                () -> assertEquals(0F, full.launchSpeedBlocksPerTick(-0F, 1F),
                        "negative zero is a standstill too")
        );
    }

    // ------------------------------------------------------------------ the figure itself

    @Test
    void aFullyEfficientFortyFiveDegreeRampRedirectsTheSineOfFortyFive() {
        final TerrainResponse full = launching(1F, 0.5F);

        assertAll(
                () -> assertEquals(SIN_45, full.launchSpeedBlocksPerTick(1F, 1F), 1e-6F),
                // The shipped sled's own peak, which is the headline figure of the whole feature.
                () -> assertEquals(0.712764F, full.launchSpeedBlocksPerTick(1.008F, 1F), 1e-5F),
                // And the two shallower ramps a builder can build, as rise over run.
                () -> assertEquals(0.244476F, full.launchSpeedBlocksPerTick(1.008F, 0.25F), 1e-5F),
                () -> assertEquals(0.450791F, full.launchSpeedBlocksPerTick(1.008F, 0.5F), 1e-5F)
        );
    }

    @Test
    void theEfficiencyScalesItLinearly() {
        final float speed = 1.008F;

        assertAll(
                () -> assertEquals(0.712764F * 0.5F,
                        launching(0.5F, 0.5F).launchSpeedBlocksPerTick(speed, 1F), 1e-5F),
                () -> assertEquals(0.712764F * 0.25F,
                        launching(0.25F, 0.5F).launchSpeedBlocksPerTick(speed, 1F), 1e-5F)
        );
    }

    @Test
    void aReversingVehicleLaunchesAsHardAsAForwardOne() {
        // The magnitude, deliberately: a sled shoved backwards up a ramp leaves it the same way a sled
        // driven forwards does, and the sign of the forward speed says nothing about which way is up.
        final TerrainResponse full = launching(1F, 0.5F);

        assertEquals(full.launchSpeedBlocksPerTick(0.42F, 1F),
                full.launchSpeedBlocksPerTick(-0.42F, 1F));
    }

    @Test
    void itIsMonotoneInTheGradeAndInTheSpeed() {
        final TerrainResponse full = launching(1F, 0.5F);

        float previous = -1F;
        for (float grade = 0.05F; grade <= 1F; grade += 0.05F) {
            final float launch = full.launchSpeedBlocksPerTick(1F, grade);
            assertTrue(launch > previous,
                    "grade " + grade + " launched " + launch + " against " + previous);
            previous = launch;
        }
        float previousBySpeed = -1F;
        for (float speed = 0.05F; speed <= 2F; speed += 0.05F) {
            final float launch = full.launchSpeedBlocksPerTick(speed, 0.5F);
            assertTrue(launch > previousBySpeed,
                    "speed " + speed + " launched " + launch + " against " + previousBySpeed);
            previousBySpeed = launch;
        }
    }

    // ------------------------------------------------------------------ the two bounds

    @Test
    void theGradeIsClampedAtTheSteepestThingABlockGridExpresses() {
        // Not a tuning failure and not a tuning decision: forty-five degrees is the steepest grade two
        // adjacent columns can describe, so anything above it is the wall the slope pitch already
        // refuses to nose up at. A 1.5-block face therefore launches exactly as a 45-degree ramp does.
        final TerrainResponse full = launching(1F, 0.5F);
        final float atTheClamp = full.launchSpeedBlocksPerTick(1.008F, TerrainResponse.MAX_GRADE);

        assertAll(
                () -> assertEquals(atTheClamp, full.launchSpeedBlocksPerTick(1.008F, 1.5F)),
                () -> assertEquals(atTheClamp, full.launchSpeedBlocksPerTick(1.008F, 15F)),
                () -> assertEquals(atTheClamp,
                        full.launchSpeedBlocksPerTick(1.008F, Float.MAX_VALUE))
        );
    }

    @Test
    void theLaunchIsNeverMoreThanTheEfficiencyTimesTheSpeed() {
        // THE inequality: it is what makes every existing speed product in vehicle.yml bound the launch
        // too, which is why the file owes one new check rather than four. Swept rather than spot-checked,
        // because the whole of section 3.4 of the specification rests on it.
        for (float efficiency = 0F; efficiency <= 1F; efficiency += 0.1F) {
            final TerrainResponse response = launching(Math.min(1F, efficiency), 0.5F);
            for (float speed = 0F; speed <= 3F; speed += 0.17F) {
                for (float grade = 0F; grade <= 4F; grade += 0.31F) {
                    final float launch = response.launchSpeedBlocksPerTick(speed, grade);
                    final float ceiling = Math.min(1F, efficiency) * speed;
                    assertTrue(launch <= ceiling + 1e-6F,
                            "E=" + efficiency + " v=" + speed + " g=" + grade
                                    + " launched " + launch + " above " + ceiling);
                    assertTrue(launch >= 0F, "a launch is never negative");
                }
            }
        }
    }

    // ------------------------------------------------------------------ validation

    @Test
    void anEfficiencyOutsideTheUnitRangeIsRefusedByName() {
        assertAll(
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> launching(-0.01F, 0.5F)).getMessage().contains("launchEfficiency")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> launching(1.01F, 0.5F)).getMessage().contains("launchEfficiency")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> launching(Float.NaN, 0.5F)).getMessage().contains("launchEfficiency")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> launching(Float.POSITIVE_INFINITY, 0.5F))
                        .getMessage().contains("launchEfficiency")),
                // One is legal and is the physical maximum of the term.
                () -> assertEquals(1F, launching(1F, 0.5F).launchEfficiency())
        );
    }

    @Test
    void aGradeBlendOutsideTheHalfOpenUnitRangeIsRefusedByName() {
        assertAll(
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> launching(1F, 0F)).getMessage().contains("launchGradeBlendPerTick"),
                        "zero would mean the vehicle never learns the grade it is on"),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> launching(1F, -0.1F))
                        .getMessage().contains("launchGradeBlendPerTick")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> launching(1F, 1.01F))
                        .getMessage().contains("launchGradeBlendPerTick")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> launching(1F, Float.NaN))
                        .getMessage().contains("launchGradeBlendPerTick")),
                // One is legal and snaps, which makes a single slab launch as hard as a staircase.
                () -> assertEquals(1F, launching(1F, 1F).launchGradeBlendPerTick())
        );
    }

    // ------------------------------------------------------------------ the inert trap

    @Test
    void aResponseThatOnlyLaunchesIsNotInert() {
        // SECTION 1.9, the named trap, and the reason this assertion exists at all: isInert() is computed
        // once when a vehicle is built and decides whether that vehicle ever reads the ground again. A
        // launch-only profile judged inert would have a permanently zero grade and would never jump,
        // with nothing anywhere to point at. That is exactly what driftBankDegrees cost this project
        // once already.
        assertAll(
                () -> assertFalse(launching(1F, 0.5F).isInert(),
                        "every angle zero and the efficiency set is a vehicle that does something"),
                () -> assertFalse(launching(0.01F, 0.5F).isInert()),
                () -> assertTrue(launching(0F, 0.5F).isInert(),
                        "and with the efficiency off it is inert again"),
                () -> assertTrue(TerrainResponse.NONE.isInert()),
                // The blend is deliberately absent from the predicate, which is the same proof the three
                // drift shape terms carry: a blend is the shape of a launch and cannot produce one.
                () -> assertTrue(launching(0F, 1F).isInert(),
                        "a blend of one with no efficiency still writes not one float")
        );
    }

    // ------------------------------------------------------------------ the operator's ceiling

    @Test
    void anEfficiencyAboveTheServersCeilingIsRefusedByName() {
        final TerrainBounds narrow = new TerrainBounds(30F, 25F, 20F, 1F, 8, 0.05F, 0.5F);
        final TerrainResponse greedy = launching(0.75F, 0.5F);

        assertAll(
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> greedy.requireWithin(narrow))
                        .getMessage().contains("launchEfficiency")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> greedy.requireWithin(narrow)).getMessage().contains("0.5")),
                // At the ceiling exactly it passes, which is what makes the shipped pairing legal.
                () -> launching(0.5F, 0.5F).requireWithin(narrow),
                () -> launching(1F, 0.5F).requireWithin(LAUNCHING_BOUNDS)
        );
    }

    @Test
    void theGradeBlendIsBoundedByNothingAndThatIsDeliberate() {
        // A proof rather than an omission: the blend is in (0, 1] by construction, and no value of it can
        // raise a launch above what the efficiency already permits. So the slowest and the fastest
        // possible run-up are both accepted by the narrowest bounds that admit a launch at all.
        final TerrainBounds narrow = new TerrainBounds(30F, 25F, 20F, 1F, 8, 0.05F, 0.1F);

        assertAll(
                () -> launching(0.1F, 1F).requireWithin(narrow),
                () -> launching(0.1F, 0.0001F).requireWithin(narrow)
        );
    }

    // ------------------------------------------------------------------ compatibility

    @Test
    void everyCompatibilityFormLaunchesExactlyNothing() {
        // The MotorBackCompatTest shape. A consumer that has never heard of the term gets a vehicle that
        // behaves exactly as it did, and that is asserted of every constructor the api still offers.
        final TerrainResponse six = new TerrainResponse(14F, 30F, 0F, 1F, 4, 0.18F);
        final TerrainResponse ten = new TerrainResponse(14F, 30F, 0F, 1F, 4, 0.18F, 28F, 0.38F,
                0.22F, 3);

        assertAll(
                () -> assertEquals(0F, six.launchEfficiency()),
                () -> assertEquals(0F, ten.launchEfficiency()),
                () -> assertEquals(0F, TerrainResponse.NONE.launchEfficiency()),
                () -> assertEquals(0F, TerrainResponse.banking(30F, 0.25F).launchEfficiency()),
                () -> assertEquals(0F, six.launchSpeedBlocksPerTick(1.008F, 1F)),
                () -> assertEquals(0F, ten.launchSpeedBlocksPerTick(1.008F, 1F)),
                () -> assertEquals(0F, TerrainResponse.NONE.launchSpeedBlocksPerTick(100F, 1F))
        );
    }

    @Test
    void theTenArgumentFormPassesTheAngleBlendThroughAsTheRunUp() {
        // A pass-through rather than a sentinel, which is this file's own established trick: zero is not
        // a legal rate, and a caller that later turns the efficiency up through this form gets the
        // vehicle's own settling rate rather than a value the validator would refuse.
        final TerrainResponse ten = new TerrainResponse(14F, 30F, 0F, 1F, 4, 0.18F, 28F, 0.38F,
                0.22F, 3);
        final TerrainResponse six = new TerrainResponse(14F, 30F, 0F, 1F, 4, 0.18F);

        assertAll(
                () -> assertEquals(0.18F, ten.launchGradeBlendPerTick()),
                () -> assertEquals(ten.angleBlendPerTick(), ten.launchGradeBlendPerTick()),
                () -> assertEquals(0.18F, six.launchGradeBlendPerTick()),
                () -> assertEquals(six.angleBlendPerTick(), six.launchGradeBlendPerTick()),
                () -> assertEquals(1F, TerrainResponse.NONE.launchGradeBlendPerTick(),
                        "the inert response snaps, which is what its blend already does")
        );
    }

    @Test
    void theTenArgumentFormIsOtherwiseComponentForComponentWhatItWas() {
        // The delegation itself, so that a future edit to it cannot quietly reorder two of the ten.
        final TerrainResponse ten = new TerrainResponse(14F, 30F, 7F, 1.25F, 4, 0.18F, 28F, 0.38F,
                0.22F, 3);

        assertAll(
                () -> assertEquals(14F, ten.bankDegrees()),
                () -> assertEquals(30F, ten.slopePitchDegrees()),
                () -> assertEquals(7F, ten.accelerationPitchDegrees()),
                () -> assertEquals(1.25F, ten.stepHeightBlocks()),
                () -> assertEquals(4, ten.stepDurationTicks()),
                () -> assertEquals(0.18F, ten.angleBlendPerTick()),
                () -> assertEquals(28F, ten.driftBankDegrees()),
                () -> assertEquals(0.38F, ten.driftAngleBlendPerTick()),
                () -> assertEquals(0.22F, ten.driftEntryOvershoot()),
                () -> assertEquals(3, ten.driftFlipTicks())
        );
    }

    @Test
    void theInertResponseIsStillTheSameObject() {
        // NONE is a constant and consumers compare against it; growing the record must not have made it
        // something a caller builds.
        assertSame(TerrainResponse.NONE, TerrainResponse.NONE);
        assertEquals(TerrainResponse.NONE, new TerrainResponse(0F, 0F, 0F, 0F, 1, 1F));
    }
}
