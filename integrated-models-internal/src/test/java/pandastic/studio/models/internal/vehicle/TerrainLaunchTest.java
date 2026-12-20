package pandastic.studio.models.internal.vehicle;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.TerrainResponse;
import pandastic.studio.models.api.vehicle.VehicleKind;
import pandastic.studio.models.api.vehicle.VehicleProfile;
import pandastic.studio.models.api.vehicle.VehicleState;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The step a vehicle leaves a ramp: the climb cancelled, the launch produced, and neither of them twice.
 *
 * <h2>The assertion no existing test in this package could make</h2>
 * {@code allThreeClimbNumbersAreCancelled} is it, and it is worth knowing why. Until 2.1.0 a climb in
 * flight was deliberately left running — the class note said "an unknown column ahead arms nothing and
 * cancels nothing", which is right about a column nobody could read and wrong about ground that has gone
 * away. {@code TerrainSample.baseY()} is refreshed every step, so as the vehicle fell the gap between the
 * climb's absolute target and the vehicle's real y <strong>grew</strong>, and {@code commandedRise}
 * therefore wrote {@code min(gap, stepHeightBlocks)} for the rest of the plan: up to a block and a half of
 * upward shove per step, by an amount that depended on where in the climb the ground happened to vanish.
 *
 * <p>So the first four tests below are a repair with a feature attached rather than the other way round,
 * and the one that pins {@code rise()} as an exact {@code 0.0D} on every airborne step is the one that
 * stops it coming back.
 *
 * <h2>And the other trap, which is the one a reader will reach for</h2>
 * The natural way to stop a climb in flight is to add a grounded term to the caller's
 * {@code climbPermitted}. That is a trap: a <em>withheld</em> permission preserves all three climb numbers
 * by design, so the flight would freeze its absolute target and the servo would make up the whole
 * difference on the landing step. {@code aStepWhoseWriteIsARelocationLaunchesNothingAndStillClearsTheGrade}
 * is the assertion that documents the difference between the two paths.
 */
class TerrainLaunchTest {

    /** A vehicle doing one block a tick, which makes {@code E · speed · sinθ} exactly {@code sinθ}. */
    private static final @NotNull VehicleState ROLLING = new VehicleState(1F, 0F, 0F);

    /** {@code sin 45°}: what a saturated grade redirects. */
    private static final float SIN_45 = 0.70710678F;

    /** A profile that climbs, noses up and launches the whole of what the angle permits. */
    private static @NotNull VehicleProfile launcher() {
        return VehicleFixtures.launchProfile(VehicleKind.GROUND,
                VehicleFixtures.launching(0F, 24F, 1F, 4, 1F, 1F));
    }

    /** An attitude carrying {@code grade} and nothing else. */
    private static @NotNull TerrainAttitude onARampOf(float grade) {
        return new TerrainAttitude(0F, 0F, 0F, 0F, TerrainAttitude.NO_TARGET, 0F, 0F, grade);
    }

    /** An attitude mid-climb up a block, aiming at an absolute y, carrying {@code grade}. */
    private static @NotNull TerrainAttitude midClimb(float grade) {
        return new TerrainAttitude(0F, 0F, 0.75F, 0.25F, 65.0D, 0F, 0F, grade);
    }

    /** A reading of the lip: supported underneath, nothing at all in the column ahead. */
    private static @NotNull TerrainSample theLip() {
        final TerrainSample sample = new TerrainSample();
        sample.set(64.0D, 64.0D, true, TerrainSample.NO_SURFACE);
        return sample;
    }

    private static @NotNull TerrainSolver.Motion step(
            @NotNull VehicleProfile profile,
            @NotNull TerrainAttitude attitude,
            float ticks,
            boolean climbPermitted,
            boolean airborne
    ) {
        return TerrainSolver.respond(attitude, theLip(), profile, ROLLING, ROLLING, ticks,
                climbPermitted, airborne);
    }

    // ------------------------------------------------------------------ the launch itself

    @Test
    void theLaunchIsTheCarriedGradeAndNotThisStepsReading() {
        // The one thing the probe cannot supply. TerrainSample.rise() is exactly zero at a lip, because
        // the column ahead holds no surface — so a launch read forward on the launch step is nothing at
        // all, whatever ramp the vehicle just came up. The carried value is the ramp.
        final TerrainSolver.Motion saturated = step(launcher(), onARampOf(1F), 1F, true, true);
        final TerrainSolver.Motion gentle = step(launcher(), onARampOf(0.25F), 1F, true, true);
        final TerrainSolver.Motion remembersNothing =
                step(launcher(), TerrainAttitude.LEVEL, 1F, true, true);

        assertAll(
                () -> assertEquals(SIN_45, saturated.launchSpeedBlocksPerTick(), 1e-6D),
                () -> assertEquals(0.242536D, gentle.launchSpeedBlocksPerTick(), 1e-6D),
                () -> assertEquals(0.0D, remembersNothing.launchSpeedBlocksPerTick(),
                        "and a flat ledge is exactly zero rather than almost zero")
        );
    }

    @Test
    void itCannotFireTwiceBecauseTheStepThatSpendsTheGradeClearsIt() {
        // No latch, no timeout, no "was grounded" field. Two consecutive airborne steps produce exactly
        // one non-zero launch, and the second produces an exact zero rather than a decayed one.
        final VehicleProfile profile = launcher();
        final TerrainSolver.Motion first = step(profile, onARampOf(1F), 1F, true, true);
        final TerrainSolver.Motion second = step(profile, first.next(), 1F, true, true);
        final TerrainSolver.Motion third = step(profile, second.next(), 1F, true, true);

        assertAll(
                () -> assertTrue(first.hasLaunch()),
                () -> assertFalse(second.hasLaunch()),
                () -> assertFalse(third.hasLaunch()),
                () -> assertEquals(0.0D, second.launchSpeedBlocksPerTick()),
                () -> assertEquals(0.0D, third.launchSpeedBlocksPerTick())
        );
    }

    @Test
    void aFlatLedgeLaunchesExactlyNothingHoweverFastTheVehicleIs() {
        // Driving off a cliff at full speed produces no jump, which is deliberately not in scope: a
        // flat-launch term would send every vehicle on the server off every kerb, and a ramp is what
        // makes a jump. Asserted as an exact zero because that is what "no gate and no threshold" means.
        final VehicleState flatOut = new VehicleState(2F, 0F, 0F);
        final TerrainSolver.Motion motion = TerrainSolver.respond(TerrainAttitude.LEVEL, theLip(),
                launcher(), flatOut, flatOut, 1F, true, true);

        assertEquals(0.0D, motion.launchSpeedBlocksPerTick());
    }

    @Test
    void aZeroTickStepLaunchesNothingAndAdvancesNothing() {
        final TerrainSolver.Motion nothing = step(launcher(), midClimb(1F), 0F, true, true);

        assertAll(
                () -> assertEquals(0.0D, nothing.launchSpeedBlocksPerTick()),
                () -> assertEquals(0.0D, nothing.rise()),
                () -> assertEquals(0.75F, nothing.next().climbRemainingBlocks(),
                        "no time has passed, so the climb is exactly where it was"),
                () -> assertEquals(1F, nothing.next().ascendingGrade(),
                        "and so is the grade")
        );
    }

    // ------------------------------------------------------------------ the climb is cancelled

    @Test
    void allThreeClimbNumbersAreCancelledOnTheAirborneStep() {
        // The assertion no existing test could make: a climb armed on the ground and caught mid-flight is
        // CANCELLED rather than suspended. Frozen, its absolute target would be a world y from before
        // the flight and the servo would make up the whole difference on the landing step.
        final TerrainSolver.Motion flying = step(launcher(), midClimb(1F), 1F, true, true);

        assertAll(
                () -> assertFalse(flying.next().isClimbing()),
                () -> assertEquals(0F, flying.next().climbRemainingBlocks()),
                () -> assertEquals(0F, flying.next().climbPerTickBlocks()),
                () -> assertTrue(Double.isNaN(flying.next().climbTargetY()),
                        "and the absolute target is the documented absence of one"),
                () -> assertEquals(0F, flying.next().ascendingGrade())
        );
    }

    @Test
    void theRiseIsExactlyZeroOnEveryAirborneStep() {
        // The float that pins the deleted defect. Up to a block and a half a step was reaching the world
        // through this value for the whole of 1.x and the first half of 2.1.0, and mayCarryRise permitted
        // it because the resultant was well inside the local-step threshold.
        final VehicleProfile profile = launcher();
        TerrainAttitude attitude = midClimb(1F);

        for (int tick = 0; tick < 6; tick++) {
            final TerrainSolver.Motion flying = step(profile, attitude, 1F, true, true);
            final int which = tick;
            assertEquals(0.0D, flying.rise(), () -> "airborne step " + which + " wrote a rise");
            assertFalse(flying.hasRise());
            attitude = flying.next();
        }
    }

    @Test
    void aGroundedStepOverTheSameAttitudeStillClimbsExactlyAsItAlwaysDid() {
        // The control for the four above: the cancel is the airborne branch's and nothing else has moved.
        final TerrainSolver.Motion grounded = step(launcher(), midClimb(1F), 1F, true, false);

        assertAll(
                () -> assertTrue(grounded.next().isClimbing()),
                () -> assertEquals(0.5F, grounded.next().climbRemainingBlocks(), 1e-6F),
                () -> assertEquals(0.25F, grounded.next().climbPerTickBlocks(), 1e-6F),
                () -> assertEquals(65.0D, grounded.next().climbTargetY()),
                () -> assertEquals(0.0D, grounded.launchSpeedBlocksPerTick(),
                        "and it launches nothing, because it is not in the air")
        );
    }

    // ------------------------------------------------------------------ the relocation permission

    @Test
    void aStepWhoseWriteIsARelocationLaunchesNothingAndStillClearsTheGrade() {
        // The platform's asynchronous teleport passes a zero velocity, so a launch written across one is
        // discarded — which is why the launch takes exactly the permission the rise already takes. And
        // the grade is cleared anyway, because a launch fired later would be a shove mid-fall.
        final TerrainSolver.Motion refused = step(launcher(), midClimb(1F), 1F, false, true);

        assertAll(
                () -> assertEquals(0.0D, refused.launchSpeedBlocksPerTick()),
                () -> assertFalse(refused.hasLaunch()),
                () -> assertEquals(0F, refused.next().ascendingGrade()),
                // And the cancel still happens, which is the half that differs from the grounded
                // withheld-permission path: there, all three climb numbers are PRESERVED.
                () -> assertFalse(refused.next().isClimbing()),
                () -> assertTrue(Double.isNaN(refused.next().climbTargetY()))
        );
    }

    @Test
    void aGroundedStepWithTheSamePermissionWithheldPreservesTheClimbInstead() {
        // The trap, stated as a test so the two paths cannot be confused. This is why the airborne branch
        // lives inside the response rather than being a grounded term added to climbPermitted.
        final TerrainSolver.Motion withheld = step(launcher(), midClimb(1F), 1F, false, false);

        assertAll(
                () -> assertTrue(withheld.next().isClimbing()),
                () -> assertEquals(0.75F, withheld.next().climbRemainingBlocks()),
                () -> assertEquals(0.25F, withheld.next().climbPerTickBlocks()),
                () -> assertEquals(65.0D, withheld.next().climbTargetY()),
                () -> assertEquals(0.0D, withheld.rise())
        );
    }

    // ------------------------------------------------------------------ the identity

    @Test
    void aZeroEfficiencyIsBitIdenticalOnAnAirborneStepExceptForTheCancel() {
        // The MotorBackCompatTest shape, and the one place it cannot be a complete identity: the climb
        // cancel is a REPAIR rather than part of the feature, so it applies to a vehicle that does not
        // launch as well. Everything a launch itself produces is an exact zero.
        final VehicleProfile launching = launcher();
        final VehicleProfile ported = VehicleFixtures.terrainProfile(VehicleKind.GROUND,
                new TerrainResponse(0F, 24F, 0F, 1F, 4, 1F));

        final TerrainSolver.Motion launchingStep = step(launching, midClimb(1F), 1F, true, true);
        final TerrainSolver.Motion portedStep = step(ported, midClimb(1F), 1F, true, true);

        assertAll(
                () -> assertEquals(launchingStep.bankDegrees(), portedStep.bankDegrees()),
                () -> assertEquals(launchingStep.pitchDegrees(), portedStep.pitchDegrees()),
                () -> assertEquals(launchingStep.rise(), portedStep.rise()),
                () -> assertEquals(0.0D, portedStep.launchSpeedBlocksPerTick()),
                () -> assertEquals(launchingStep.next(), portedStep.next(),
                        "and the whole carried attitude agrees, including the cleared grade")
        );
    }

    @Test
    void theAnglesKeepBlendingThroughTheArc() {
        // slopeTarget already answers zero for an unsupported sample, so the model blends level through a
        // flight for free rather than holding the nose-up angle the ramp gave it. A ballistic nose-over
        // is deliberately out of scope; this is what happens instead, pinned so that a future one knows
        // what it is replacing.
        final VehicleProfile profile = launcher();
        TerrainAttitude attitude = new TerrainAttitude(0F, -20F, 0F, 0F, TerrainAttitude.NO_TARGET,
                0F, 0F, 1F);

        final TerrainSolver.Motion first = step(profile, attitude, 1F, true, true);

        assertAll(
                () -> assertEquals(0F, first.pitchDegrees(),
                        "the blend is one in this fixture, so level arrives in a single step"),
                () -> assertEquals(0F, first.next().pitchDegrees())
        );
    }

    @Test
    void aKindWithNoSurfaceToLeaveIsNeverHandedAnAirborneStepAndCannotLaunchIfItIs() {
        // Belt to the stepper's braces. The caller's predicate is followsSlope() && offGround, so a flyer
        // is never told true — but even if it were, its slope pitch and therefore its grade are zero by
        // kind, so there is nothing to redirect.
        final VehicleProfile flyer = VehicleFixtures.launchProfile(VehicleKind.FLYER,
                VehicleFixtures.launching(12F, 0F, 0F, 1, 1F, 1F));

        // THE DEFENCE IS ONE PREDICATE IN ONE PLACE, and this test used to suggest there were two.
        // launchSpeedBlocksPerTick does not consult the kind at all — hand it a grade and an airborne
        // step and it answers — so what protects a flyer is entirely VehicleStepper.isAirborne, whose
        // first term is followsSlope(). The second layer this test appeared to show was an accident of
        // the carry: a flyer's sample has nothing ahead, so the blend used to decay a fabricated grade
        // toward zero within a step, and the lip now holds it instead. Nothing a flyer can reach
        // changed; what changed is that the accident is gone and the real guard is named.
        //
        // So the reachable claim is tested from the only attitude a flyer can be in, and the guard
        // itself is VehicleStepperTest's (theAirborneFactIsTheKindAndTheObservationAndNothingElse).
        final TerrainSolver.Motion fromLevel = TerrainSolver.respond(TerrainAttitude.LEVEL, theLip(),
                flyer, ROLLING, ROLLING, 1F, true, false);

        assertAll(
                () -> assertEquals(0F, fromLevel.next().ascendingGrade(),
                        "a kind that does not follow a slope learns no grade"),
                () -> assertEquals(0.0D, fromLevel.launchSpeedBlocksPerTick(),
                        "and with no grade there is nothing to redirect, whatever it is told"),
                () -> assertEquals(0.0D, TerrainSolver.respond(TerrainAttitude.LEVEL, theLip(), flyer,
                                ROLLING, ROLLING, 1F, true, true).launchSpeedBlocksPerTick(),
                        "including on the airborne step it can never actually be handed")
        );
    }

    // ------------------------------------------------------------------ the compatible signature

    @Test
    void theSevenArgumentFormIsTheGroundedOne() {
        // Which is what keeps all fifty existing respond call sites in this module describing the
        // grounded path rather than testing a new default.
        final VehicleProfile profile = launcher();
        final TerrainSolver.Motion explicit = TerrainSolver.respond(midClimb(1F), theLip(), profile,
                ROLLING, ROLLING, 1F, true, false);
        final TerrainSolver.Motion compatible = TerrainSolver.respond(midClimb(1F), theLip(), profile,
                ROLLING, ROLLING, 1F, true);

        assertAll(
                () -> assertEquals(explicit.bankDegrees(), compatible.bankDegrees()),
                () -> assertEquals(explicit.pitchDegrees(), compatible.pitchDegrees()),
                () -> assertEquals(explicit.rise(), compatible.rise()),
                () -> assertEquals(explicit.launchSpeedBlocksPerTick(),
                        compatible.launchSpeedBlocksPerTick()),
                () -> assertEquals(explicit.next(), compatible.next())
        );
    }

    @Test
    void theFourArgumentMotionFormCarriesNoLaunch() {
        final TerrainSolver.Motion ported =
                new TerrainSolver.Motion(1F, 2F, 0.25D, TerrainAttitude.LEVEL);

        assertAll(
                () -> assertEquals(0.0D, ported.launchSpeedBlocksPerTick()),
                () -> assertFalse(ported.hasLaunch()),
                () -> assertTrue(ported.hasRise()),
                () -> assertEquals(0.0D, TerrainSolver.Motion.unchanged(TerrainAttitude.LEVEL)
                        .launchSpeedBlocksPerTick())
        );
    }

    @Test
    void aNegativeLaunchIsRefused() {
        // A downward launch is the platform's gravity's job, which is the rise's own rule applied to the
        // other component. Refused rather than folded, because a negative one is a caller's bug.
        assertAll(
                () -> assertTrue(org.junit.jupiter.api.Assertions.assertThrows(
                        IllegalArgumentException.class,
                        () -> new TerrainSolver.Motion(0F, 0F, 0.0D, -0.5D, TerrainAttitude.LEVEL))
                        .getMessage().contains("upward speed")),
                () -> assertTrue(org.junit.jupiter.api.Assertions.assertThrows(
                        IllegalArgumentException.class,
                        () -> new TerrainSolver.Motion(0F, 0F, 0.0D, Double.NaN,
                                TerrainAttitude.LEVEL))
                        .getMessage().contains("finite"))
        );
    }
}
