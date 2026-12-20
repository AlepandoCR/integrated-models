package pandastic.studio.models.api.locomotion;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a rig file may state about walking, and what it may not.
 *
 * <p>Every case here is a rule a rig <em>file</em> gets a diagnostic for instead of a throw. The pair
 * is the point: the loader is lenient because its input is written by a human with a text editor, and
 * this type is strict because its input is written by a programmer — so the loader has to check the same
 * rules, and these tests are what keep the two lists the same.
 */
class AuthoredGaitTest {

    @Test
    void anUnstatedGaitSaysNothingAndIsStillEnabled() {
        final AuthoredGait gait = AuthoredGait.UNSTATED;

        assertAll(
                // The contract every rig written before this section existed depends on: enabled, with
                // nothing stated, so the binding layer derives exactly what it derived then.
                () -> assertTrue(gait.isEnabled()),
                () -> assertTrue(gait.isUnstated()),
                () -> assertFalse(gait.statesRoles()),
                () -> assertEquals(0, gait.statedRoleCount()),
                () -> assertFalse(gait.statesFacing()),
                () -> assertFalse(gait.statesKneeBendSign()),
                () -> assertFalse(gait.statesQuadruped()),
                () -> assertFalse(gait.statesSegments()),
                () -> assertTrue(gait.roles().isEmpty()),
                () -> assertNull(gait.boneOf(GaitRole.TORSO)));
    }

    @Test
    void anEmptyBuilderIsIndistinguishableFromUnstated() {
        // A file that opens a gait block and writes nothing in it has said as little as a file with no
        // block, which is why isUnstated() compares fields rather than identity.
        assertTrue(AuthoredGait.builder().build().isUnstated());
    }

    @Test
    void storesBoneNamesTheWayARigMatchesThem() {
        final AuthoredGait gait = AuthoredGait.builder()
                .bone(GaitRole.TORSO, "  Body  ")
                // A renderer tag prefix, which the rig strips: the identity of a bone is its bare name.
                .bone(GaitRole.HEAD, "h_head")
                .build();

        assertAll(
                () -> assertEquals("body", gait.boneOf(GaitRole.TORSO)),
                () -> assertEquals("head", gait.boneOf(GaitRole.HEAD)),
                () -> assertEquals(2, gait.statedRoleCount()),
                () -> assertTrue(gait.statesRoles()),
                () -> assertFalse(gait.isUnstated()));
    }

    @Test
    void rolesAreIterableInRoleOrderRatherThanInTheOrderTheyWereStated() {
        final AuthoredGait gait = AuthoredGait.builder()
                .bone(GaitRole.RIGHT_THIGH, "right_leg")
                .bone(GaitRole.TORSO, "body")
                .build();

        assertEquals("[TORSO, RIGHT_THIGH]", gait.roles().keySet().toString());
    }

    @Test
    void refusesABlankBoneName() {
        final IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class,
                () -> AuthoredGait.builder().bone(GaitRole.TORSO, "   "));
        assertTrue(thrown.getMessage().contains("TORSO"), thrown::getMessage);
    }

    @Test
    void refusesTheSameRoleTwice() {
        final AuthoredGait.Builder builder = AuthoredGait.builder().bone(GaitRole.TORSO, "body");
        assertThrows(IllegalArgumentException.class, () -> builder.bone(GaitRole.TORSO, "torso"));
    }

    @Test
    void refusesTwoRolesOnOneBone() {
        final AuthoredGait.Builder builder = AuthoredGait.builder().bone(GaitRole.TORSO, "body");

        // Not a blend: locomotion writes absolute rotations, so the later write would erase the earlier
        // one and which that is depends on an ordering no file can see.
        final IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class,
                () -> builder.bone(GaitRole.HEAD, "BODY"));
        assertAll(
                () -> assertTrue(thrown.getMessage().contains("TORSO"), thrown::getMessage),
                () -> assertTrue(thrown.getMessage().contains("HEAD"), thrown::getMessage));
    }

    @Test
    void refusesASegmentWithNothingAboveIt() {
        final AuthoredGait.Builder builder = AuthoredGait.builder()
                .bone(GaitRole.LEFT_SHIN, "left_leg_joint");

        final IllegalArgumentException thrown =
                assertThrows(IllegalArgumentException.class, builder::build);
        assertTrue(thrown.getMessage().contains("LEFT_THIGH"), thrown::getMessage);
    }

    @Test
    void acceptsAnExtremityOnAOnePieceLimb() {
        // A foot's requirement is the thigh, not the shin: plenty of rigs model a thigh and a boot and
        // nothing between, and demanding a shin would refuse them.
        final AuthoredGait gait = AuthoredGait.builder()
                .bone(GaitRole.LEFT_THIGH, "left_leg")
                .bone(GaitRole.LEFT_FOOT, "left_foot")
                .build();

        assertEquals(2, gait.statedRoleCount());
    }

    @Test
    void acceptsAStatedShinWithNoSegmentLengths() {
        // Deliberately legal, and the one rule this type does NOT enforce that LocomotionBinding does:
        // the binding layer can measure the pair off the live model, and this type has no model.
        final AuthoredGait gait = AuthoredGait.builder()
                .bone(GaitRole.LEFT_THIGH, "left_leg")
                .bone(GaitRole.LEFT_SHIN, "left_leg_joint")
                .build();

        assertAll(
                () -> assertFalse(gait.statesSegments()),
                () -> assertEquals(2, gait.statedRoleCount()));
    }

    @Test
    void keepsWhatWasStatedWhenTheGaitIsDisabled() {
        // Reading a disabled gait back as "stated nothing" would hand the rig to the name convention,
        // which is the opposite of what `enabled: false` asks for.
        final AuthoredGait gait = AuthoredGait.builder()
                .enabled(false)
                .bone(GaitRole.TORSO, "body")
                .build();

        assertAll(
                () -> assertFalse(gait.isEnabled()),
                () -> assertFalse(gait.isUnstated()),
                () -> assertTrue(gait.statesRoles()));
    }

    @Test
    void acceptsAnyFiniteFacingBecauseABearingWraps() {
        assertAll(
                () -> assertEquals(450F, AuthoredGait.builder().facing(450F).build().facingDegrees()),
                () -> assertEquals(-180F, AuthoredGait.builder().facing(-180F).build().facingDegrees()),
                () -> assertTrue(AuthoredGait.builder().facing(0F).build().statesFacing(),
                        "a facing of zero is a statement, not an absent key"),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> AuthoredGait.builder().facing(Float.NaN)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> AuthoredGait.builder().facing(Float.POSITIVE_INFINITY)));
    }

    @Test
    void acceptsOnlyTheTwoKneeBendDirections() {
        assertAll(
                () -> assertEquals(1F, AuthoredGait.builder().kneeBendSign(1F).build().kneeBendSign()),
                () -> assertEquals(-1F, AuthoredGait.builder().kneeBendSign(-1F).build().kneeBendSign()),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> AuthoredGait.builder().kneeBendSign(0.5F)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> AuthoredGait.builder().kneeBendSign(0F)));
    }

    @Test
    void statesQuadrupedInBothDirections() {
        assertAll(
                // False is a real statement: a biped built out of `left_leg` and `right_leg` is exactly
                // what the name convention mistakes for the front half of a quadruped.
                () -> assertTrue(AuthoredGait.builder().quadruped(false).build().statesQuadruped()),
                () -> assertFalse(AuthoredGait.builder().quadruped(false).build().quadruped()),
                () -> assertTrue(AuthoredGait.builder().quadruped(true).build().quadruped()));
    }

    @Test
    void refusesASegmentWithNoLength() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> AuthoredGait.builder().segments(0F, 0.5F)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> AuthoredGait.builder().segments(0.5F, -0.1F)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> AuthoredGait.builder().segments(0.5F, Float.NaN)));
    }

    @Test
    void doesNotRangeCheckStatedSegmentsBecauseTheRangeIsNotItsToKnow() {
        // The range is BindingBounds, which is an operator's figure about the scale their models are
        // authored at; a rig file is portable. So a huge-but-positive pair is accepted here and checked
        // where the binding is built, which is the only place that knows the server's bounds.
        final AuthoredGait gait = AuthoredGait.builder().segments(1_000F, 1_000F).build();

        assertAll(
                () -> assertTrue(gait.statesSegments()),
                () -> assertEquals(1_000F, gait.thighLength()),
                () -> assertEquals(1_000F, gait.shinLength()));
    }
}
