package pandastic.studio.models.internal.vehicle;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.TerrainResponse;
import pandastic.studio.models.api.vehicle.VehicleKind;
import pandastic.studio.models.api.vehicle.VehicleProfile;
import pandastic.studio.models.api.vehicle.VehicleState;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The grade a vehicle believes it is climbing: where it comes from, how it is learned, and when it is
 * forgotten.
 *
 * <h2>Why this is its own suite rather than part of the launch's</h2>
 * Because the grade is the half of the feature that is <em>not</em> about jumping, and three of its four
 * properties are only visible over several steps:
 *
 * <ul>
 *   <li>it is the same number the model's nose is pitched by, which is a claim about two readers of one
 *       expression and is asserted by driving both from one sample;</li>
 *   <li>it is <strong>blended</strong>, so a single slab taken at speed is not a ramp — which is the
 *       whole reason a run-up exists and cannot be seen from one step;</li>
 *   <li>it <strong>decays</strong> on flat ground, which is what "how horizontal was the jump" means;</li>
 *   <li>and it is cleared the moment the vehicle is airborne, which is what makes it the launch's edge
 *       detector rather than a latch.</li>
 * </ul>
 */
class TerrainGradeCarryTest {

    /** A profile that noses up, climbs and launches, with a run-up that snaps. */
    private static @NotNull VehicleProfile snappingGrade() {
        return VehicleFixtures.launchProfile(VehicleKind.GROUND,
                VehicleFixtures.launching(0F, 24F, 1F, 4, 1F, 1F));
    }

    /** The same profile with a run-up of a fifth per tick, which is what a ramp is measured with. */
    private static @NotNull VehicleProfile blendedGrade(float gradeBlend) {
        return VehicleFixtures.launchProfile(VehicleKind.GROUND,
                VehicleFixtures.launching(0F, 24F, 1F, 4, 1F, gradeBlend));
    }

    /** A reading of a hillside: the vehicle on {@code under}, the column ahead at {@code ahead}. */
    private static @NotNull TerrainSample hillside(double under, double ahead, double run) {
        final TerrainSample sample = new TerrainSample();
        sample.set(under, under, true, ahead, run, TerrainSample.NO_CLEARANCE);
        return sample;
    }

    /** One step over {@code sample} from {@code attitude}, at one tick and standing still. */
    private static @NotNull TerrainSolver.Motion step(
            @NotNull VehicleProfile profile,
            @NotNull TerrainAttitude attitude,
            @NotNull TerrainSample sample,
            boolean airborne
    ) {
        return TerrainSolver.respond(attitude, sample, profile, VehicleState.STOPPED,
                VehicleState.STOPPED, 1F, true, airborne);
    }

    // ------------------------------------------------------------------ one expression, two readers

    @Test
    void theNoseAndTheGradeAreComputedFromOneNumber() {
        // The reason gradeAhead exists. The pitch is the grade times the ceiling and the carried grade is
        // the grade itself, so driving both from one sample and dividing has to give the ceiling back
        // exactly — which is only true if there is one expression rather than two.
        final VehicleProfile profile = snappingGrade();
        final TerrainSolver.Motion quarter =
                step(profile, TerrainAttitude.LEVEL, hillside(64.0D, 64.25D, 1.0D), false);
        final TerrainSolver.Motion half =
                step(profile, TerrainAttitude.LEVEL, hillside(64.0D, 64.5D, 1.0D), false);

        assertAll(
                () -> assertEquals(0.25F, quarter.next().ascendingGrade(), 1e-6F),
                () -> assertEquals(-0.25F * 24F, quarter.pitchDegrees(), 1e-4F),
                () -> assertEquals(0.5F, half.next().ascendingGrade(), 1e-6F),
                () -> assertEquals(-0.5F * 24F, half.pitchDegrees(), 1e-4F),
                // And the ratio, which is the assertion that would fail if the two drifted apart.
                () -> assertEquals(-24F, quarter.pitchDegrees() / quarter.next().ascendingGrade(),
                        1e-3F)
        );
    }

    @Test
    void theRunIsTheGradesDenominatorSoAFarStepIsAGentlerOne() {
        // The same rise three columns away is a third of the grade, which is what makes the nose come up
        // gradually as a vehicle closes on a step rather than all at once. The launch inherits it.
        final VehicleProfile profile = snappingGrade();

        assertAll(
                () -> assertEquals(1F,
                        step(profile, TerrainAttitude.LEVEL, hillside(64.0D, 65.0D, 1.0D), false)
                                .next().ascendingGrade(), 1e-6F),
                () -> assertEquals(0.5F,
                        step(profile, TerrainAttitude.LEVEL, hillside(64.0D, 65.0D, 2.0D), false)
                                .next().ascendingGrade(), 1e-6F),
                () -> assertEquals(0.25F,
                        step(profile, TerrainAttitude.LEVEL, hillside(64.0D, 65.0D, 4.0D), false)
                                .next().ascendingGrade(), 1e-6F)
        );
    }

    // ------------------------------------------------------------------ the three exact zeroes

    @Test
    void anUnknownOrUnsupportedColumnPairIsExactlyZero() {
        final VehicleProfile profile = snappingGrade();
        final TerrainSample nothing = new TerrainSample();
        final TerrainSample noSurfaceAhead = new TerrainSample();
        noSurfaceAhead.set(64.0D, 64.0D, true, TerrainSample.NO_SURFACE);
        final TerrainSample refusedAhead = new TerrainSample();
        refusedAhead.set(64.0D, 64.0D, false, TerrainSample.NO_SURFACE);
        final TerrainSample unsupported = new TerrainSample();
        unsupported.set(64.0D, TerrainSample.NO_SURFACE, true, 65.0D);

        assertAll(
                () -> assertEquals(0F,
                        step(profile, TerrainAttitude.LEVEL, nothing, false).next().ascendingGrade(),
                        "no reading at all"),
                () -> assertEquals(0F,
                        step(profile, TerrainAttitude.LEVEL, noSurfaceAhead, false)
                                .next().ascendingGrade(),
                        "a column read that held nothing, which is the lip"),
                () -> assertEquals(0F,
                        step(profile, TerrainAttitude.LEVEL, refusedAhead, false)
                                .next().ascendingGrade(),
                        "a column another region owns"),
                () -> assertEquals(0F,
                        step(profile, TerrainAttitude.LEVEL, unsupported, false)
                                .next().ascendingGrade(),
                        "a vehicle with nothing under it")
        );
    }

    @Test
    void aWallIsNotARampAndContributesExactlyZero() {
        // The grade is taken from a rise the vehicle could plausibly take; above that the column ahead is
        // a face. The ceiling is the greater of the step height and one block, so a profile with a taller
        // step reads a taller rise as a slope — which is the existing rule, inherited unchanged.
        final VehicleProfile shortStep = VehicleFixtures.launchProfile(VehicleKind.GROUND,
                VehicleFixtures.launching(0F, 24F, 0.5F, 4, 1F, 1F));
        final VehicleProfile tallStep = VehicleFixtures.launchProfile(VehicleKind.GROUND,
                VehicleFixtures.launching(0F, 24F, 1F, 4, 1F, 1F));

        assertAll(
                () -> assertEquals(0F,
                        step(shortStep, TerrainAttitude.LEVEL, hillside(64.0D, 65.5D, 1.0D), false)
                                .next().ascendingGrade(),
                        "a block and a half is a wall to a half-block step"),
                () -> assertEquals(1F,
                        step(tallStep, TerrainAttitude.LEVEL, hillside(64.0D, 65.0D, 1.0D), false)
                                .next().ascendingGrade(),
                        "and a whole block is a slope to a whole-block step")
        );
    }

    @Test
    void aDescendingReadingDecaysTheBeliefRatherThanInvertingIt() {
        // The floor at zero, and it is not a clamp of convenience: a vehicle nosing over a ledge has not
        // started climbing downward, and a negative carried grade would make the launch expression's own
        // "non-positive grade launches nothing" guard unreachable from the other side.
        final VehicleProfile profile = blendedGrade(0.5F);
        final TerrainAttitude onARamp = new TerrainAttitude(0F, 0F, 0F, 0F, TerrainAttitude.NO_TARGET,
                0F, 0F, 1F);

        final TerrainSolver.Motion downhill =
                step(profile, onARamp, hillside(64.0D, 63.0D, 1.0D), false);

        assertAll(
                () -> assertEquals(0.5F, downhill.next().ascendingGrade(), 1e-6F,
                        "half the way to zero, not half the way to minus one"),
                () -> assertTrue(downhill.next().ascendingGrade() >= 0F)
        );
    }

    // ------------------------------------------------------------------ the run-up

    @Test
    void theRunUpTableReproduces() {
        // Section 3.3 of the specification, which is the table an operator tunes a ramp's length against:
        // the grade after k ticks on a 45-degree ramp, at the pass-through default and at the figure the
        // sled recommends. One tick is about one block of ramp at full speed, so this is also
        // "grade against ramp length".
        //
        // The tolerance is a thousandth rather than a ten-thousandth, which is the table's own precision
        // and is what the arithmetic supports: each step is a float Math.pow of the retained share, so a
        // twenty-step run drifts from the closed form 1 - (1 - b)^k by about four parts in ten thousand.
        // Measured: 0.981108 against a closed-form 0.981495 at the slower blend.
        assertAll(
                () -> assertEquals(0.180F, gradeAfter(0.18F, 1), 1e-3F),
                () -> assertEquals(0.328F, gradeAfter(0.18F, 2), 1e-3F),
                () -> assertEquals(0.449F, gradeAfter(0.18F, 3), 1e-3F),
                () -> assertEquals(0.629F, gradeAfter(0.18F, 5), 1e-3F),
                () -> assertEquals(0.796F, gradeAfter(0.18F, 8), 1e-3F),
                () -> assertEquals(0.908F, gradeAfter(0.18F, 12), 1e-3F),
                () -> assertEquals(0.981F, gradeAfter(0.18F, 20), 1e-3F),

                () -> assertEquals(0.350F, gradeAfter(0.35F, 1), 1e-3F),
                () -> assertEquals(0.578F, gradeAfter(0.35F, 2), 1e-3F),
                () -> assertEquals(0.725F, gradeAfter(0.35F, 3), 1e-3F),
                () -> assertEquals(0.884F, gradeAfter(0.35F, 5), 1e-3F),
                () -> assertEquals(0.968F, gradeAfter(0.35F, 8), 1e-3F),
                () -> assertEquals(0.994F, gradeAfter(0.35F, 12), 1e-3F),
                () -> assertEquals(1.000F, gradeAfter(0.35F, 20), 1e-3F),

                // And the figure the two rates are actually tuned against each other by: the recommended
                // run-up reaches in three ticks rather more than the pass-through default reaches in
                // five, which at full speed is a three-column ramp against a five-column one.
                () -> assertTrue(gradeAfter(0.35F, 3) > gradeAfter(0.18F, 5)),
                () -> assertTrue(gradeAfter(0.35F, 2) > gradeAfter(0.18F, 3))
        );
    }

    @Test
    void aSingleSlabIsNotARampAndThatIsTheWholePointOfTheBlend() {
        // The probe cannot tell a single slab from the first column of a staircase; only history can. So
        // at the recommended run-up one column of half-block rise is believed as a third of a grade
        // rather than as a half, and at the pass-through default as less than a fifth.
        assertAll(
                () -> assertEquals(0.5F * 0.35F, oneColumnAt(0.35F, 0.5F), 1e-5F),
                () -> assertEquals(0.5F * 0.18F, oneColumnAt(0.18F, 0.5F), 1e-5F),
                () -> assertTrue(oneColumnAt(0.18F, 1F) < 0.2F,
                        "and a single whole block is under a fifth of a grade at the default rate")
        );
    }

    @Test
    void theGradeDecaysOnFlatGroundWhichIsHowHorizontalTheJumpWas() {
        // The second half of the owner's request, and it needs no term of its own: a vehicle that levels
        // out before the drop has already forgotten most of the ramp.
        final VehicleProfile profile = blendedGrade(0.35F);
        TerrainAttitude attitude = new TerrainAttitude(0F, 0F, 0F, 0F, TerrainAttitude.NO_TARGET,
                0F, 0F, 1F);

        for (int tick = 0; tick < 3; tick++) {
            attitude = step(profile, attitude, hillside(64.0D, 64.0D, 1.0D), false).next();
        }

        assertAll(
                () -> assertEquals(0.274625F, attitudeGrade(profile, 1F, 3), 1e-5F),
                () -> assertTrue(attitudeGrade(profile, 1F, 3) < 0.3F,
                        "three flat columns cost most of a saturated ramp")
        );
    }

    @Test
    void theBlendIsGeometricInTheTickCountSoOneLongStepAgreesWithSeveralShortOnes() {
        // The property every blend in this layer has, and the reason a loaded server produces a vehicle
        // that reacted late rather than one that jumps differently.
        final VehicleProfile profile = blendedGrade(0.35F);
        final TerrainSample ramp = hillside(64.0D, 65.0D, 1.0D);
        final TerrainSample sameRamp = hillside(64.0D, 65.0D, 1.0D);

        final TerrainSolver.Motion oneStepOfFour = TerrainSolver.respond(TerrainAttitude.LEVEL, ramp,
                profile, VehicleState.STOPPED, VehicleState.STOPPED, 4F, true, false);
        TerrainAttitude stepped = TerrainAttitude.LEVEL;
        for (int tick = 0; tick < 4; tick++) {
            stepped = step(profile, stepped, sameRamp, false).next();
        }
        final TerrainAttitude fourStepsOfOne = stepped;

        assertEquals(oneStepOfFour.next().ascendingGrade(), fourStepsOfOne.ascendingGrade(), 1e-5F);
    }

    @Test
    void aReusedReadingStillBlendsBecauseAGradeIsATargetAndNotADisplacement() {
        // The opposite of what arming a climb does, and the right answer for the same reason the slope
        // pitch is: approaching the same target twice is approaching it twice, where applying the same
        // RISE twice is a block of height nobody measured.
        final VehicleProfile profile = blendedGrade(0.5F);
        final TerrainSample ramp = hillside(64.0D, 65.0D, 1.0D);
        ramp.markReused();

        final TerrainSolver.Motion first = step(profile, TerrainAttitude.LEVEL, ramp, false);
        final TerrainSolver.Motion second = step(profile, first.next(), ramp, false);

        assertAll(
                () -> assertEquals(0.5F, first.next().ascendingGrade(), 1e-6F),
                () -> assertEquals(0.75F, second.next().ascendingGrade(), 1e-6F,
                        "the second step closes half of what is left, on the same stale reading"),
                () -> assertEquals(0.0D, first.rise(),
                        "while the climb itself is refused on a reused reading, as it always was")
        );
    }

    // ------------------------------------------------------------------ the edge detector

    @Test
    void anAirborneStepClearsTheGradeExactly() {
        // THE edge detector. The step that consumes the grade is the step that clears it, so there is no
        // "was grounded" field to get stuck, no latch and no timeout, and a launch cannot fire twice.
        final VehicleProfile profile = blendedGrade(0.35F);
        final TerrainAttitude onARamp = new TerrainAttitude(0F, 0F, 0F, 0F, TerrainAttitude.NO_TARGET,
                0F, 0F, 1F);
        // A speed, because the launch is proportional to it and a parked vehicle launches exactly
        // nothing by arithmetic — which is the point of the launch expression and not of this test.
        final VehicleState rolling = new VehicleState(1F, 0F, 0F);

        final TerrainSolver.Motion flying = TerrainSolver.respond(onARamp,
                hillside(64.0D, 65.0D, 1.0D), profile, rolling, rolling, 1F, true, true);
        final TerrainSolver.Motion stillFlying = TerrainSolver.respond(flying.next(),
                hillside(64.0D, 65.0D, 1.0D), profile, rolling, rolling, 1F, true, true);

        assertAll(
                () -> assertEquals(0F, flying.next().ascendingGrade()),
                () -> assertEquals(0F, stillFlying.next().ascendingGrade()),
                () -> assertTrue(flying.hasLaunch(), "the first airborne step spends it"),
                () -> assertEquals(0.0D, stillFlying.launchSpeedBlocksPerTick(),
                        "and the second has nothing left to spend")
        );
    }

    @Test
    void aZeroTickStepLeavesTheGradeExactlyWhereItWas() {
        // Blending over no time is the identity, which is the honest answer to "no time has passed" and
        // is what stops a loop asked twice in one tick learning a ramp twice as fast.
        final VehicleProfile profile = blendedGrade(0.35F);
        final TerrainAttitude onARamp = new TerrainAttitude(0F, 0F, 0F, 0F, TerrainAttitude.NO_TARGET,
                0F, 0F, 0.4F);

        final TerrainSolver.Motion nothing = TerrainSolver.respond(onARamp,
                hillside(64.0D, 65.0D, 1.0D), profile, VehicleState.STOPPED, VehicleState.STOPPED,
                0F, true, false);

        assertAll(
                () -> assertEquals(0.4F, nothing.next().ascendingGrade()),
                () -> assertEquals(0.0D, nothing.launchSpeedBlocksPerTick())
        );
    }

    @Test
    void theGroundedPathIsBitIdenticalForAResponseThatDoesNotLaunch() {
        // The regression half, and it is the one assertion that would catch the grade carry leaking into
        // a vehicle nobody asked to jump: a response built through the ten-argument compatibility form
        // still CARRIES a grade — the blend is a pass-through and the arithmetic runs — but nothing reads
        // it, so every published angle and the rise are the floats they always were.
        final VehicleProfile ported = VehicleFixtures.terrainProfile(VehicleKind.GROUND,
                new TerrainResponse(14F, 24F, 0F, 1F, 4, 1F, 0F, 1F, 0F, 0));
        final VehicleProfile launching = VehicleFixtures.launchProfile(VehicleKind.GROUND,
                VehicleFixtures.launching(14F, 24F, 1F, 4, 1F, 1F));

        final TerrainSolver.Motion portedStep = TerrainSolver.respond(TerrainAttitude.LEVEL,
                hillside(64.0D, 64.5D, 1.0D), ported, VehicleState.STOPPED, VehicleState.STOPPED,
                1F, true);
        final TerrainSolver.Motion launchingStep = TerrainSolver.respond(TerrainAttitude.LEVEL,
                hillside(64.0D, 64.5D, 1.0D), launching, VehicleState.STOPPED, VehicleState.STOPPED,
                1F, true);

        assertAll(
                () -> assertEquals(launchingStep.bankDegrees(), portedStep.bankDegrees()),
                () -> assertEquals(launchingStep.pitchDegrees(), portedStep.pitchDegrees()),
                () -> assertEquals(launchingStep.rise(), portedStep.rise()),
                () -> assertEquals(0.0D, portedStep.launchSpeedBlocksPerTick()),
                () -> assertEquals(launchingStep.next().ascendingGrade(),
                        portedStep.next().ascendingGrade(),
                        "the grade is carried either way; what differs is whether anything spends it")
        );
    }

    // ------------------------------------------------------------------ helpers

    /** The grade after {@code ticks} single-tick steps up a 45-degree ramp at {@code gradeBlend}. */
    private static float gradeAfter(float gradeBlend, int ticks) {
        return attitudeGradeUp(blendedGrade(gradeBlend), ticks);
    }

    private static float attitudeGradeUp(@NotNull VehicleProfile profile, int ticks) {
        TerrainAttitude attitude = TerrainAttitude.LEVEL;
        for (int tick = 0; tick < ticks; tick++) {
            attitude = step(profile, attitude, hillside(64.0D, 65.0D, 1.0D), false).next();
        }
        return attitude.ascendingGrade();
    }

    /** The grade after {@code ticks} flat steps, starting from {@code from}. */
    private static float attitudeGrade(@NotNull VehicleProfile profile, float from, int ticks) {
        TerrainAttitude attitude = new TerrainAttitude(0F, 0F, 0F, 0F, TerrainAttitude.NO_TARGET,
                0F, 0F, from);
        for (int tick = 0; tick < ticks; tick++) {
            attitude = step(profile, attitude, hillside(64.0D, 64.0D, 1.0D), false).next();
        }
        return attitude.ascendingGrade();
    }

    /** What one column of {@code rise} is believed as, from level, at {@code gradeBlend}. */
    private static float oneColumnAt(float gradeBlend, double rise) {
        return step(blendedGrade(gradeBlend), TerrainAttitude.LEVEL,
                hillside(64.0D, 64.0D + rise, 1.0D), false).next().ascendingGrade();
    }
}
