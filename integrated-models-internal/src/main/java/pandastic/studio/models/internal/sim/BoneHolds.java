package pandastic.studio.models.internal.sim;

import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.physics.PhysicsState;
import pandastic.studio.models.api.pose.Pose;
import pandastic.studio.models.api.rig.RotationAxis;

import java.util.Arrays;

/**
 * Which bones a consumer is holding at a fixed rotation, and at what angles: one immutable value, swapped
 * whole.
 *
 * <h2>Why a value and not a mutable per-bone array</h2>
 * The angles are decided on whichever thread owns the caller — a vehicle's control step, an input
 * handler, a plugin's own task — and read by the simulation thread once per step. That is the same
 * boundary {@link DriverHolder} crosses, and it is crossed the same way: a reference store to a fully
 * built value, so a reader that sees the new reference sees every angle in it and sees them all from the
 * same call.
 *
 * <p>A {@code volatile float[]} with per-element writes would publish the array reference safely and then
 * say nothing at all about the elements, so a reader could see a pitch from this call beside a yaw from
 * the last — a bone briefly at an angle nobody commanded. The memory-model argument for when that is or
 * is not visible is not one worth having per bone; a value swapped atomically has no such question in it.
 *
 * <h2>Identity is the change signal, so an unchanged hold must return the very same value</h2>
 * {@link ModelSimulation} compares the published value against the one it last applied <strong>by
 * identity</strong> and treats a difference as "a hold moved, so emit even if everything else is at
 * rest". That is what gets a held structural bone — one with no physics and no clip, which nothing else
 * would ever mark dirty — onto the wire at all.
 *
 * <p>Which makes the <em>allocation</em> pattern here part of the contract, exactly as it is for a
 * settings source. {@link #holdingDegrees} answers {@code this} when the bone is already held at those
 * angles, and {@link #releasing} answers {@code this} when the bone is not held. Without that, a
 * controller pushing its current yoke angle every tick — the normal shape of a vehicle controller —
 * would publish a fresh value every tick, the simulation would never see rest, and a stationary sled
 * would pay a full rig emission twenty times a second forever. The deduplication is not an optimisation;
 * it is what keeps the rest gate meaningful.
 *
 * <p>The comparison is exact float equality, not an epsilon, and that is right for the same reason:
 * "nobody called me again" is the thing being detected, not "nothing much changed". A controller
 * integrating an angle produces a different float every tick while it is turning, which is motion and
 * ought to be emitted.
 *
 * <h2>Layout</h2>
 * Two parallel arrays: the held bones' pose indices in ascending order, and three radians each. Sorted so
 * a lookup is a binary search and so the simulation's per-step walk touches the bones in the same order
 * the pose and the dirty tracker do. Radians, because that is what a {@link Pose} holds — the conversion
 * from the degrees the published api speaks happens once, here, on the thread that called the setter, so
 * the simulation does no trigonometry and the two threads agree about nothing but a reference.
 */
public final class BoneHolds {

    /**
     * Nothing held.
     *
     * <p>An <strong>identity value</strong>, which is why it is a constant rather than configuration: a
     * model nobody is holding is a model whose simulation runs exactly the arithmetic it ran before holds
     * existed. {@link #isEmpty()} is the branch every step takes, and every operation that would leave
     * nothing held answers this instance, so the common case neither allocates nor changes identity.
     */
    public static final @NotNull BoneHolds NONE = new BoneHolds(new int[0], new float[0]);

    /**
     * Radians per degree.
     *
     * <p>A <strong>mathematical fact</strong>, the same one {@link pandastic.studio.models.internal.render.BodyRoll}
     * carries: the published api speaks degrees because the server measures rotations in degrees, and a
     * pose is radians because that is what a trigonometric function takes. Nothing about it is tunable.
     */
    private static final float DEGREES_TO_RADIANS = (float) (Math.PI / 180.0);

    /** Pose bone indices, ascending. Never mutated after construction. */
    private final int[] bones;

    /** Three radians per entry of {@link #bones}, laid out {@code [pitch, yaw, roll]}. */
    private final float[] radians;

    private BoneHolds(int[] bones, float[] radians) {
        this.bones = bones;
        this.radians = radians;
    }

    /** How many bones are held. */
    public int count() {
        return this.bones.length;
    }

    /** Whether nothing at all is held. */
    public boolean isEmpty() {
        return this.bones.length == 0;
    }

    /** The pose bone index of entry {@code entry}. */
    public int boneAt(int entry) {
        return this.bones[entry];
    }

    /** Entry {@code entry}'s held pitch, in radians. */
    public float pitchAt(int entry) {
        return this.radians[entry * RotationAxis.COUNT];
    }

    /** Entry {@code entry}'s held yaw, in radians. */
    public float yawAt(int entry) {
        return this.radians[entry * RotationAxis.COUNT + 1];
    }

    /** Entry {@code entry}'s held roll, in radians. */
    public float rollAt(int entry) {
        return this.radians[entry * RotationAxis.COUNT + 2];
    }

    /** Whether {@code bone} is held. Allocation-free. */
    public boolean isHeld(int bone) {
        return Arrays.binarySearch(this.bones, bone) >= 0;
    }

    /**
     * This value with {@code bone} held at the given angles, in degrees.
     *
     * @return a new value, or <strong>{@code this}</strong> if the bone is already held at exactly these
     *         angles. See the class note on why that identity is load-bearing rather than thrifty
     */
    public @NotNull BoneHolds holdingDegrees(
            int bone,
            float pitchDegrees,
            float yawDegrees,
            float rollDegrees
    ) {
        final float pitch = pitchDegrees * DEGREES_TO_RADIANS;
        final float yaw = yawDegrees * DEGREES_TO_RADIANS;
        final float roll = rollDegrees * DEGREES_TO_RADIANS;

        final int found = Arrays.binarySearch(this.bones, bone);
        if (found >= 0) {
            final int slot = found * RotationAxis.COUNT;
            if (this.radians[slot] == pitch
                    && this.radians[slot + 1] == yaw
                    && this.radians[slot + 2] == roll) {
                return this;
            }
            final float[] replaced = this.radians.clone();
            replaced[slot] = pitch;
            replaced[slot + 1] = yaw;
            replaced[slot + 2] = roll;
            return new BoneHolds(this.bones, replaced);
        }

        // -(insertion point) - 1, which is where the bone belongs to keep the array ascending.
        final int insertAt = -found - 1;
        final int[] bones = new int[this.bones.length + 1];
        System.arraycopy(this.bones, 0, bones, 0, insertAt);
        bones[insertAt] = bone;
        System.arraycopy(this.bones, insertAt, bones, insertAt + 1, this.bones.length - insertAt);

        final int head = insertAt * RotationAxis.COUNT;
        final float[] angles = new float[this.radians.length + RotationAxis.COUNT];
        System.arraycopy(this.radians, 0, angles, 0, head);
        angles[head] = pitch;
        angles[head + 1] = yaw;
        angles[head + 2] = roll;
        System.arraycopy(this.radians, head, angles, head + RotationAxis.COUNT,
                this.radians.length - head);
        return new BoneHolds(bones, angles);
    }

    /**
     * This value with {@code bone} no longer held.
     *
     * @return a new value, {@link #NONE} if it held nothing else, or <strong>{@code this}</strong> if the
     *         bone was not held
     */
    public @NotNull BoneHolds releasing(int bone) {
        final int found = Arrays.binarySearch(this.bones, bone);
        if (found < 0) {
            return this;
        }
        if (this.bones.length == 1) {
            return NONE;
        }

        final int[] bones = new int[this.bones.length - 1];
        System.arraycopy(this.bones, 0, bones, 0, found);
        System.arraycopy(this.bones, found + 1, bones, found, bones.length - found);

        final int head = found * RotationAxis.COUNT;
        final float[] angles = new float[this.radians.length - RotationAxis.COUNT];
        System.arraycopy(this.radians, 0, angles, 0, head);
        System.arraycopy(this.radians, head + RotationAxis.COUNT, angles, head, angles.length - head);
        return new BoneHolds(bones, angles);
    }

    /**
     * Writes every held angle onto {@code pose} and suspends the physics of every held bone.
     *
     * <h2>Where in a step this belongs, and why it adds</h2>
     * After locomotion and before the solver. Locomotion writes absolute values and establishes the base
     * pose; a hold is a third writer on top of it and <strong>adds</strong>, so it replaces neither the
     * gait nor — one layer further out — the bind pose or a composed clip. A held bone of a model that is
     * also walking therefore walks and carries the hold, rather than the hold erasing the stride.
     *
     * <p>It has to be in the pose before the solver runs, not after, because the solver reads a bone's
     * <em>ancestors'</em> pose rotations to decide how far that bone was carried. A held yoke's children
     * are carried by the turn exactly as they would be if an animation had turned it, which is the whole
     * point of being in the pose rather than being folded in at the renderer.
     *
     * <p>Allocation-free, and a no-op for {@link #NONE} — the step of a model nobody is holding is
     * unchanged to the bit, because not one float of the pose is written and not one method on the state
     * is called.
     *
     * @param pose  the step's pose, already reset and already carrying the base pose
     * @param state the solver state whose held bones are to stop being integrated
     */
    public void applyTo(@NotNull Pose pose, @NotNull PhysicsState state) {
        for (int entry = 0; entry < this.bones.length; entry++) {
            final int bone = this.bones[entry];
            final int slot = entry * RotationAxis.COUNT;
            pose.add(bone, this.radians[slot], this.radians[slot + 1], this.radians[slot + 2]);
            // Asserted every step rather than on the transition into a hold: a reload rebuilds the
            // state, and PhysicsState#reset clears every suspension, so a transition-only call would
            // silently hand a held bone back to its spring on the next calibration change.
            state.suspend(bone);
        }
    }

    /**
     * Writes every held angle onto {@code pose} and <strong>touches no physics state at all</strong>.
     *
     * <h2>Why this exists beside {@link #applyTo(Pose, PhysicsState)} rather than being it</h2>
     * This is the form a <em>per-viewer</em> hold is applied in, and the difference between the two
     * methods is the whole physics decision that feature had to make. A {@link PhysicsState} is one per
     * <em>model</em>, not one per viewer: suspending a bone's spring because one of forty players is
     * holding it would stop that bone moving for the other thirty-nine, and seeding the spring from the
     * released angle on release would seed it from whichever viewer happened to let go last. So a
     * per-viewer hold composes <em>over</em> the simulated pose — physics, gait and all — for the one
     * viewer who asked, and the model's own secondary motion carries on underneath it for everybody.
     *
     * <p>Which is enforced by <em>where the value is read</em> rather than by a flag somebody could get
     * wrong: there is no {@link PhysicsState} parameter here, so no per-viewer code path can reach
     * {@code suspend} even by accident. The same shape as a drift costing no speed because
     * {@code driftSide()} is read on exactly one line.
     *
     * <p>Allocation-free, and a no-op for {@link #NONE}.
     *
     * @param pose a pose already carrying everything the model's own simulation decided
     */
    public void addTo(@NotNull Pose pose) {
        for (int entry = 0; entry < this.bones.length; entry++) {
            final int slot = entry * RotationAxis.COUNT;
            pose.add(this.bones[entry], this.radians[slot], this.radians[slot + 1],
                    this.radians[slot + 2]);
        }
    }

    /**
     * Whether any bone this value holds is at or below {@code bone} in {@code mask} terms — i.e. feeds
     * {@code mask[bone] |= isHeld(bone)} for every held bone.
     *
     * <p>Here rather than at the call site so the arrays stay private. The caller completes the mask by
     * propagating it down the hierarchy, which rig order makes a single ascending pass.
     *
     * @param mask one boolean per rig bone, already sized by the caller
     */
    public void markHeld(boolean[] mask) {
        for (final int bone : this.bones) {
            if (bone < mask.length) {
                mask[bone] = true;
            }
        }
    }

    /**
     * Hands every bone {@code previous} held and {@code current} does not back to its own physics,
     * seeded with the angle the hold left it at.
     *
     * <p>The release half of the contract, and the reason the previous value has to be kept at all. The
     * angle comes from {@code previous} because that is the last thing that was in the pose for that
     * bone: resuming from the zero the suspended state carried would move the bone from the held angle to
     * its rest pose in one step. See {@link PhysicsState#resumeFrom} for why the velocity is zero.
     *
     * <p>Both arrays are ascending, so this is one merge pass rather than a lookup per bone, and it
     * allocates nothing.
     *
     * @param previous what was held when the step before this one ran
     * @param current  what is held now
     * @param state    the solver state to seed
     * @return how many bones were handed back, including bones the state does not simulate
     */
    public static int resumeReleased(
            @NotNull BoneHolds previous,
            @NotNull BoneHolds current,
            @NotNull PhysicsState state
    ) {
        int released = 0;
        int ahead = 0;
        for (int entry = 0; entry < previous.bones.length; entry++) {
            final int bone = previous.bones[entry];
            while (ahead < current.bones.length && current.bones[ahead] < bone) {
                ahead++;
            }
            if (ahead < current.bones.length && current.bones[ahead] == bone) {
                continue;
            }
            final int slot = entry * RotationAxis.COUNT;
            state.resumeFrom(
                    bone,
                    previous.radians[slot],
                    previous.radians[slot + 1],
                    previous.radians[slot + 2]);
            released++;
        }
        return released;
    }

    @Override
    public @NotNull String toString() {
        final StringBuilder text = new StringBuilder("BoneHolds[");
        for (int entry = 0; entry < this.bones.length; entry++) {
            if (entry > 0) {
                text.append(", ");
            }
            final int slot = entry * RotationAxis.COUNT;
            text.append(this.bones[entry]).append("=(")
                    .append(this.radians[slot]).append(", ")
                    .append(this.radians[slot + 1]).append(", ")
                    .append(this.radians[slot + 2]).append(')');
        }
        return text.append(']').toString();
    }
}
