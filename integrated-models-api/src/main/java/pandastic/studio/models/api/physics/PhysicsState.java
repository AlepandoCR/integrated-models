package pandastic.studio.models.api.physics;

import pandastic.studio.models.api.rig.Rig;

/**
 * The per-rig-instance memory a {@link PhysicsSolver} carries between steps: angular offsets,
 * velocities, and whatever the solver precomputed from the {@link Rig}.
 *
 * <p>Opaque by design. A state is created by the solver that will consume it, belongs to exactly one
 * rig instance, and is never shared between two — including between two models that happen to use the
 * same rig definition.
 *
 * <p>Not thread-safe. Like {@link pandastic.studio.models.api.pose.Pose}, a state is owned by the
 * thread stepping it.
 */
public interface PhysicsState {

    /**
     * Returns every bone to rest and clears all velocity.
     *
     * <p>Note this snaps. Blending out over a few steps is the right behaviour when physics is being
     * disabled for a live model, because a settling bone reads as the model relaxing whereas a reset
     * one reads as a glitch; that blend belongs to the layer that decides to stop simulating, not here.
     */
    void reset();

    /**
     * Whether the simulation has stopped changing.
     *
     * <p>This is the bandwidth lever, not a diagnostic. A bone whose transform did not change needs no
     * packet, and in a resting rig that is every bone — so "at rest" is the difference between a
     * decorative model costing nothing and costing its full bone count forever.
     *
     * <p>Note that at rest is <em>not</em> the same as at zero: a bone whose limits were tightened —
     * a cloth strip resting against its collision cone, say — settles against a bound rather than at
     * its authored angle. The property worth asserting is that the state stops changing, never that it
     * reaches a particular value.
     */
    boolean isAtRest();

    /**
     * Stops simulating one bone, because something outside the physics is holding it.
     *
     * <h2>Why the state and not the solver</h2>
     * Suspension is <em>per model</em> memory that has to survive between steps, which is exactly what a
     * state is and exactly what a solver is not: a solver is immutable and shared by every model on the
     * server, so a parameter on {@code solve} would have to be re-supplied every step by every caller and
     * could not be remembered across one. It also keeps
     * {@link PhysicsSolver#solve(pandastic.studio.models.api.rig.Rig, PhysicsState, pandastic.studio.models.api.pose.Pose, float, PhysicsDriver)}'s
     * signature alone.
     *
     * <h2>What a suspended bone does</h2>
     * Its angular offset and its velocity are dropped to zero and stay there, so the bone contributes
     * nothing to the pose and the layer that is holding it is the only thing writing it — a hand on the
     * wheel beats the spring. The solver must keep the bone's inherited-rotation baseline current while
     * it is suspended, or the first substep after it resumes will see every degree its ancestors turned
     * during the hold arrive at once, as a kick.
     *
     * <p>Idempotent, so a caller may assert the suspension every step rather than tracking transitions —
     * which it should, because {@link #reset()} clears every suspension.
     *
     * <p>Defaults to doing nothing and saying so. A solver that cannot suspend a bone keeps integrating
     * it, which degrades to secondary motion riding on top of a commanded angle rather than to a failure;
     * the commanded angle itself still reaches the bone, because it travels in the pose rather than in
     * here.
     *
     * @param boneIndex the <em>pose</em> bone index, not an index into whatever this state stores
     * @return whether this state simulates that bone and has suspended it. {@code false} for a bone the
     *         rig gives no physics, which is not a failure: there was nothing to suspend
     */
    default boolean suspend(int boneIndex) {
        return false;
    }

    /**
     * Starts simulating one bone again, continuing from the angle it is currently at.
     *
     * <h2>Why the angle is an argument</h2>
     * Because the physics has to resume from where the bone <em>is</em>, and while it was suspended the
     * bone was somewhere this state knows nothing about: the angle lived in the pose, written by whoever
     * held it. Resuming from the zero this state kept would move the bone from the held angle to its rest
     * pose in one step — a snap, at exactly the moment a consumer let go, which is the one moment the
     * motion is being watched.
     *
     * <p>So the held angle is handed over as the state's new offset. The velocity is set to zero rather
     * than preserved from before the hold: a velocity stored before a hold describes motion that was
     * interrupted, and a spring resumed with it kicks in a direction nothing commanded. Zero velocity and
     * a continuous angle is the only pair that produces the release everybody expects — the bone eases
     * back to rest from where the hand left it.
     *
     * <p>The seeded angle is clamped into whatever per-axis limits the rig author gave the bone, because
     * everything else in this state already is: seeding outside them would be undone by the first
     * substep's own clamp, as a snap one step later instead of none.
     *
     * <p>Defaults to doing nothing and saying so, for the same reason {@link #suspend(int)} does.
     *
     * @param boneIndex    the <em>pose</em> bone index
     * @param pitchRadians the angle the bone is at about its local X axis, in radians
     * @param yawRadians   the angle about its local Y axis
     * @param rollRadians  the angle about its local Z axis
     * @return whether this state simulates that bone and has resumed it
     */
    default boolean resumeFrom(
            int boneIndex,
            float pitchRadians,
            float yawRadians,
            float rollRadians
    ) {
        return false;
    }

    /**
     * Whether {@link #suspend(int)} is in force for {@code boneIndex}.
     *
     * <p>A diagnostic and what a test asserts on; nothing in the pipeline reads it to decide anything.
     *
     * @param boneIndex the <em>pose</em> bone index
     * @return whether that bone is suspended
     */
    default boolean isSuspended(int boneIndex) {
        return false;
    }
}
