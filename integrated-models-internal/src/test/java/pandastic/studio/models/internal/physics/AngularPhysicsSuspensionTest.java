package pandastic.studio.models.internal.physics;

import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.physics.PhysicsDriver;
import pandastic.studio.models.api.physics.PhysicsState;
import pandastic.studio.models.api.physics.PhysicsTuning;
import pandastic.studio.models.api.pose.Pose;
import pandastic.studio.models.api.rig.AxisLimits;
import pandastic.studio.models.api.rig.PhysicsKind;
import pandastic.studio.models.api.rig.PhysicsProfile;
import pandastic.studio.models.api.rig.ProfileBounds;
import pandastic.studio.models.api.rig.ProfileDefaults;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.api.rig.RigBounds;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Suspending and resuming one bone's physics, in the solver's own package because the suspension is
 * per-entry state on {@link AngularPhysicsState} and the baseline it keeps while suspended is not
 * visible from the public surface.
 *
 * <h2>What is being defended</h2>
 * The owner's ruling: a bone something is holding has no independent physics, and when it is let go the
 * physics resumes <em>from where the bone is</em>. Both halves have a failure mode that looks fine in a
 * screenshot and wrong in motion — a spring fighting a commanded angle, and a bone that kicks the
 * instant a consumer lets go of it.
 */
class AngularPhysicsSuspensionTest {

    private static final float TICK_SECONDS = 1F / 20F;
    private static final int BODY = 0;
    private static final int YOKE = 1;

    private static final PhysicsTuning CALIBRATED = PhysicsTuning.builder()
            .stiffnessToRate(260F)
            .dampingToRate(120F)
            .gravityToRate(40F)
            .windToRadians(60F)
            .turnToSpeed(2F)
            .substepRateHz(60)
            .maxSubsteps(4)
            .restEpsilonRadians(1.0E-5F)
            .build();

    private static final ProfileBounds PROFILE_BOUNDS =
            new ProfileBounds(0.05F, 10F, 4F, 4F, 2F, 1.7F, 45F);

    private static final ProfileDefaults PROFILE_DEFAULTS = new ProfileDefaults(
            0.08F, 0.015F, 0.6F, 1F, 1F,
            0.25F, 0F, 0.25F, 0.25F,
            0F, -1F, 0F);

    private static final RigBounds RIG_BOUNDS = new RigBounds(256);

    /** Twelve degrees, the sort of angle a steering input produces. */
    private static final float TWELVE_DEGREES = (float) Math.toRadians(12D);

    private final AngularPhysicsSolver solver = new AngularPhysicsSolver(CALIBRATED);

    /** The sled's yoke: a spring with yaw to play in, and limits a hold can be pushed outside of. */
    private static PhysicsProfile yoke() {
        return PhysicsProfile.builder(PhysicsKind.SPRING, PROFILE_BOUNDS, PROFILE_DEFAULTS)
                .stiffness(0.26F)
                .damping(0.07F)
                .gravity(0F)
                .mass(1.4F)
                .wind(0F)
                .limits(AxisLimits.ofDegrees(-6F, 6F, -10F, 10F, -5F, 5F))
                .build();
    }

    private static Rig sled() {
        return Rig.builder("sled", "sled", RIG_BOUNDS, PROFILE_BOUNDS)
                .root("body")
                .bone("yoke", "body", yoke())
                .build();
    }

    /** One step, with the chassis at {@code bodyYaw} and the yoke commanded or not. */
    private void step(Rig rig, PhysicsState state, Pose pose, float bodyYaw, Float commandedYaw) {
        pose.reset();
        pose.set(BODY, 0F, bodyYaw, 0F);
        if (commandedYaw != null) {
            state.suspend(YOKE);
            pose.add(YOKE, 0F, commandedYaw, 0F);
        }
        this.solver.solve(rig, state, pose, TICK_SECONDS, PhysicsDriver.STILL);
    }

    @Test
    void aSuspendedBoneContributesNothingToThePose() {
        final Rig rig = sled();
        final PhysicsState state = this.solver.createState(rig);
        final Pose pose = new Pose(rig.boneCount());

        // Excite it first, so there is a real offset for the suspension to have to drop.
        step(rig, state, pose, 0.3F, null);
        assertTrue(Math.abs(pose.yaw(YOKE)) > 0.01F, "the spring is deflected, got " + pose.yaw(YOKE));

        step(rig, state, pose, 0.3F, TWELVE_DEGREES);

        assertAll(
                () -> assertTrue(state.isSuspended(YOKE)),
                () -> assertEquals(TWELVE_DEGREES, pose.yaw(YOKE), 1.0E-6F,
                        "the pose must carry the commanded angle and nothing else"),
                () -> assertEquals(0F, pose.pitch(YOKE), "every axis of the bone is suspended"),
                () -> assertTrue(state.isAtRest(), "a held bone is not motion"));
    }

    @Test
    void aBoneWithNoPhysicsCannotBeSuspendedAndSaysSo() {
        final Rig rig = sled();
        final PhysicsState state = this.solver.createState(rig);

        assertAll(
                () -> assertFalse(state.suspend(BODY),
                        "the chassis carries no profile, so there was nothing to suspend"),
                () -> assertFalse(state.isSuspended(BODY)),
                () -> assertFalse(state.resumeFrom(BODY, 1F, 1F, 1F)),
                // Index-tolerant: the holding layer addresses rig bones and must not have to range-check.
                () -> assertFalse(state.suspend(-1)),
                () -> assertFalse(state.suspend(999)),
                () -> assertFalse(state.isSuspended(999)));
    }

    @Test
    void suspendingIsIdempotentSoItCanBeAssertedEveryStep() {
        final Rig rig = sled();
        final PhysicsState state = this.solver.createState(rig);
        final Pose pose = new Pose(rig.boneCount());

        for (int tick = 0; tick < 40; tick++) {
            step(rig, state, pose, 0.3F, TWELVE_DEGREES);
        }

        assertEquals(TWELVE_DEGREES, pose.yaw(YOKE), 1.0E-6F,
                "forty suspensions in a row must leave the bone exactly where the command put it");
    }

    @Test
    void resumingContinuesFromTheCommandedAngleWithNoVelocity() {
        final Rig rig = sled();
        final PhysicsState state = this.solver.createState(rig);
        final Pose pose = new Pose(rig.boneCount());

        step(rig, state, pose, 0F, TWELVE_DEGREES);
        assertTrue(state.resumeFrom(YOKE, 0F, TWELVE_DEGREES, 0F));

        step(rig, state, pose, 0F, null);
        final float first = pose.yaw(YOKE);

        assertAll(
                () -> assertFalse(state.isSuspended(YOKE)),
                // Continuous: one tick of this spring's own decay — about a fifth of the angle at
                // omega 6.9 rad/s and zeta 0.43 — rather than a jump back to the rest pose. A band
                // rather than a tolerance, because the exact figure is the integrator's business; what
                // is being pinned is that the bone is still near where the hand left it and moving
                // toward rest. A snap lands at zero and a kick lands negative, and both are excluded.
                () -> assertTrue(first > TWELVE_DEGREES / 2F, "it must resume near the held angle, got "
                        + first),
                () -> assertTrue(first < TWELVE_DEGREES, "and be relaxing, not growing, got " + first));

        for (int tick = 0; tick < 500; tick++) {
            step(rig, state, pose, 0F, null);
        }
        assertAll(
                () -> assertEquals(0F, pose.yaw(YOKE), 1.0E-3F, "then it settles like any other spring"),
                () -> assertTrue(state.isAtRest()));
    }

    @Test
    void aReleaseAfterTheParentTurnedUnderTheHoldDoesNotKick() {
        // The baseline sync, which is the only reason a suspended entry is visited by the solver at all.
        // The chassis turns a third of a radian while the yoke is held; a frozen baseline would apply
        // that whole turn to the yoke in one substep the moment it resumed.
        final Rig rig = sled();
        final PhysicsState state = this.solver.createState(rig);
        final Pose pose = new Pose(rig.boneCount());

        for (int tick = 0; tick < 10; tick++) {
            step(rig, state, pose, 0F, TWELVE_DEGREES);
        }
        for (int tick = 0; tick < 10; tick++) {
            step(rig, state, pose, 0.33F, TWELVE_DEGREES);
        }

        state.resumeFrom(YOKE, 0F, TWELVE_DEGREES, 0F);
        step(rig, state, pose, 0.33F, null);

        final float resumed = pose.yaw(YOKE);
        // A frozen baseline would subtract the whole 0.33 rad turn from the 0.21 rad hold in one
        // substep, putting the bone on the far side of its rest pose — negative, and then clamped
        // against the opposite limit. Staying in the upper half of the held angle is the statement.
        assertTrue(resumed > TWELVE_DEGREES / 2F,
                "the yoke must resume from where the hand left it rather than being carried by the"
                        + " ancestor's whole turn at once; got " + resumed);
        assertTrue(resumed < TWELVE_DEGREES, "and be relaxing toward rest, got " + resumed);
    }

    @Test
    void aCommandedAngleOutsideTheBonesLimitsIsClampedWhenThePhysicsTakesItBack() {
        // The limits bound the SPRING, not a commanded angle, so the hold itself reaches the client in
        // full — it travels in the pose, which this state never sees. What is clamped is the offset the
        // physics resumes from, because the first substep's own clamp would otherwise do it one step
        // later, as a snap.
        final Rig rig = sled();
        final PhysicsState state = this.solver.createState(rig);
        final Pose pose = new Pose(rig.boneCount());
        final float beyondTheLimit = (float) Math.toRadians(45D);

        step(rig, state, pose, 0F, beyondTheLimit);
        assertEquals(beyondTheLimit, pose.yaw(YOKE), 1.0E-6F,
                "the hold is not clamped: the authored limits describe the spring's travel");

        state.resumeFrom(YOKE, 0F, beyondTheLimit, 0F);
        step(rig, state, pose, 0F, null);

        final float resumed = pose.yaw(YOKE);
        assertTrue(resumed <= (float) Math.toRadians(10D) + 1.0E-6F,
                "the resumed offset has to be inside the bone's ten-degree yaw limit, got " + resumed);
        assertTrue(resumed > 0F, "and on the side the hold left it, got " + resumed);
    }

    @Test
    void resetClearsEverySuspension() {
        // Which is why the holding layer asserts the suspension every step: a reload rebuilds the state,
        // and a transition-only call would hand a held control back to its spring.
        final Rig rig = sled();
        final PhysicsState state = this.solver.createState(rig);

        assertTrue(state.suspend(YOKE));
        state.reset();

        assertFalse(state.isSuspended(YOKE),
                "a reset state describes a model at its authored rest with nothing known about it");
    }
}
