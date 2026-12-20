package pandastic.studio.models.internal.vehicle;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The attitude's own validation and its two compatibility shapes.
 *
 * <p>Small, and worth having for one reason: this record is the thing carried between two steps, so every
 * figure in it is read by the step after the one that wrote it. A component that could be negative or
 * {@code NaN} would be a drift transient that never expires, with the symptom appearing minutes later on
 * a vehicle nobody was watching.
 */
class TerrainAttitudeTest {

    @Test
    void theShorterFormsSupplyTheIdentities() {
        final TerrainAttitude fourArgument = new TerrainAttitude(4F, -2F, 0.5F, 0.25F);
        final TerrainAttitude fiveArgument = new TerrainAttitude(4F, -2F, 0.5F, 0.25F, 65.0D);

        assertAll(
                () -> assertEquals(0F, fourArgument.driftFlipTicksRemaining()),
                () -> assertEquals(0F, fourArgument.driftOvershoot()),
                () -> assertTrue(Double.isNaN(fourArgument.climbTargetY())),
                () -> assertEquals(0F, fiveArgument.driftFlipTicksRemaining()),
                () -> assertEquals(0F, fiveArgument.driftOvershoot()),
                () -> assertEquals(65.0D, fiveArgument.climbTargetY()),
                () -> assertEquals(0F, TerrainAttitude.LEVEL.driftFlipTicksRemaining()),
                () -> assertEquals(0F, TerrainAttitude.LEVEL.driftOvershoot())
        );
    }

    @Test
    void aNegativeOrUnrepresentableTransientIsRefused() {
        assertAll(
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> transient_(-1F, 0F)).getMessage().contains("countdown")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> transient_(0F, -0.5F)).getMessage().contains("countdown")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> transient_(Float.NaN, 0F)).getMessage().contains("finite")),
                () -> assertTrue(assertThrows(IllegalArgumentException.class,
                        () -> transient_(0F, Float.POSITIVE_INFINITY)).getMessage()
                        .contains("finite"))
        );
    }

    @Test
    void aNegativeZeroTransientIsFoldedLikeEveryOtherComponent() {
        // A record's generated equality compares floats bitwise, so a transient that decayed to -0.0
        // would be unequal to the settled attitude it is indistinguishable from — and the step after it
        // would see a changed attitude where nothing changed.
        final TerrainAttitude folded = transient_(-0.0F, -0.0F);

        assertAll(
                () -> assertEquals(0F, folded.driftFlipTicksRemaining()),
                () -> assertEquals(0F, folded.driftOvershoot()),
                () -> assertEquals(new TerrainAttitude(0F, 0F, 0F, 0F), folded)
        );
    }

    @Test
    void withoutClimbKeepsBothTransients() {
        // They are about how the model is being animated rather than about where it is, so a vehicle
        // relocated mid-drift keeps easing into the lean it was easing into.
        final TerrainAttitude drifting = new TerrainAttitude(18F, 0F, 0.5F, 0.25F, 65.0D, 2F, 0.22F);
        final TerrainAttitude relocated = drifting.withoutClimb();

        assertAll(
                () -> assertEquals(2F, relocated.driftFlipTicksRemaining()),
                () -> assertEquals(0.22F, relocated.driftOvershoot()),
                () -> assertEquals(18F, relocated.bankDegrees()),
                () -> assertEquals(0F, relocated.climbRemainingBlocks()),
                () -> assertTrue(Double.isNaN(relocated.climbTargetY()))
        );
    }

    @Test
    void levelIgnoresTheTransients() {
        // An overshoot still decaying on a model that has already blended flat describes a model that is
        // level, so the predicate is about the two angles and the climb.
        final TerrainAttitude flatButAnimating =
                new TerrainAttitude(0F, 0F, 0F, 0F, TerrainAttitude.NO_TARGET, 2F, 0.22F);

        assertTrue(flatButAnimating.isLevel());
    }

    // ------------------------------------------------------------------ the carried grade

    @Test
    void everyCompatibilityFormRemembersNoGrade() {
        // Zero is the additive identity and a launch off a zero grade is exactly nothing by arithmetic,
        // so every caller that scripts an attitude rather than carrying one forward behaves as it did.
        assertAll(
                () -> assertEquals(0F, new TerrainAttitude(1F, 2F, 0.5F, 0.25F).ascendingGrade()),
                () -> assertEquals(0F,
                        new TerrainAttitude(1F, 2F, 0.5F, 0.25F, 65.0D).ascendingGrade()),
                () -> assertEquals(0F,
                        new TerrainAttitude(1F, 2F, 0.5F, 0.25F, 65.0D, 2F, 0.22F).ascendingGrade()),
                () -> assertEquals(0F, TerrainAttitude.LEVEL.ascendingGrade())
        );
    }

    @Test
    void aNegativeGradeIsRefusedWithTheExistingMessageShape() {
        // The same sentence the climb's two numbers are refused with, and for the same reason: a vehicle
        // going downhill falls under the server's own gravity rather than being lowered or launched.
        final IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class,
                () -> new TerrainAttitude(0F, 0F, 0F, 0F, TerrainAttitude.NO_TARGET, 0F, 0F, -0.1F));

        assertAll(
                () -> assertTrue(thrown.getMessage().contains("rise"), thrown.getMessage()),
                () -> assertTrue(thrown.getMessage().contains("run"), thrown.getMessage()),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new TerrainAttitude(0F, 0F, 0F, 0F, TerrainAttitude.NO_TARGET,
                                0F, 0F, Float.NaN))
        );
    }

    @Test
    void negativeZeroIsFoldedForTheGradeToo() {
        // A record's generated equality compares floats bitwise, so a grade that blended to -0.0 would be
        // unequal to one that is zero while being indistinguishable from it arithmetically.
        final TerrainAttitude folded =
                new TerrainAttitude(0F, 0F, 0F, 0F, TerrainAttitude.NO_TARGET, 0F, 0F, -0.0F);

        assertAll(
                () -> assertEquals(0F, folded.ascendingGrade()),
                () -> assertEquals(TerrainAttitude.LEVEL, folded),
                () -> assertEquals(Float.floatToIntBits(0F),
                        Float.floatToIntBits(folded.ascendingGrade()))
        );
    }

    @Test
    void withoutClimbClearsTheGradeWhileKeepingBothAnglesAndBothTransients() {
        // With the climb and for the same reason rather than for the angles': a grade describes terrain
        // the vehicle has LEFT, so a ramp remembered across a relocation would launch it off whatever it
        // arrived on. And it is exactly right at the one call site, because the platform's asynchronous
        // teleport hands the entity a zero velocity — there is no arc on the far side to feed.
        final TerrainAttitude onARamp =
                new TerrainAttitude(18F, -12F, 0.5F, 0.25F, 65.0D, 2F, 0.22F, 0.8F);
        final TerrainAttitude relocated = onARamp.withoutClimb();

        assertAll(
                () -> assertEquals(0F, relocated.ascendingGrade()),
                () -> assertEquals(18F, relocated.bankDegrees()),
                () -> assertEquals(-12F, relocated.pitchDegrees()),
                () -> assertEquals(2F, relocated.driftFlipTicksRemaining()),
                () -> assertEquals(0.22F, relocated.driftOvershoot()),
                () -> assertEquals(0F, relocated.climbRemainingBlocks())
        );
    }

    @Test
    void levelIgnoresTheGrade() {
        // The same reading the transients get rather than a second exception: a vehicle on a ramp is not
        // level because of its PITCH, which is already in the answer.
        final TerrainAttitude flatButRemembering =
                new TerrainAttitude(0F, 0F, 0F, 0F, TerrainAttitude.NO_TARGET, 0F, 0F, 1F);

        assertTrue(flatButRemembering.isLevel());
    }

    private static TerrainAttitude transient_(float flipTicksRemaining, float overshoot) {
        return new TerrainAttitude(0F, 0F, 0F, 0F, TerrainAttitude.NO_TARGET,
                flipTicksRemaining, overshoot);
    }
}
