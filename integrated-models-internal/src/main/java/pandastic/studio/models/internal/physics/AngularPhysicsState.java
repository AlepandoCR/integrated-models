package pandastic.studio.models.internal.physics;

import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.physics.PhysicsState;
import pandastic.studio.models.api.physics.PhysicsTuning;
import pandastic.studio.models.api.rig.PhysicsKind;
import pandastic.studio.models.api.rig.PhysicsProfile;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.api.rig.RigBone;
import pandastic.studio.models.api.rig.RotationAxis;

import java.util.ArrayList;
import java.util.List;

/**
 * Flat per-entry storage for {@link AngularPhysicsSolver}, plus everything derivable from the rig's
 * shape, computed once here so the solver's inner loop does no lookups.
 *
 * <h2>Indexed by physics entry, not by bone</h2>
 * A rig's simulated bones are usually a minority of its bones, so storing three floats per <em>bone</em>
 * would waste most of the arrays and, worse, scatter the hot data. Everything here is indexed by entry
 * {@code 0..entryCount}, with {@link #boneOf} mapping back to a pose index.
 *
 * <h2>Bound to one tuning at construction</h2>
 * The constructor stability-checks every profile against the step size the {@link PhysicsTuning} carries,
 * so a state is only valid for a solver built from that same snapshot. That is the reason tuning is
 * injected into the solver's constructor rather than passed per call: a reload has to rebuild both, and
 * making the state's validity structural beats documenting a rule a caller can forget. The only value
 * retained past construction is {@link PhysicsTuning#restEpsilonRadians()}, which {@link #isAtRest()}
 * needs; everything else is consumed here and then belongs to the solver.
 *
 * <h2>No allocation after construction</h2>
 * Every array is sized once and every scratch buffer is a field. The solver runs on a shared worker at
 * tens of hertz across every model on the server; allocating per step there is the difference between
 * invisible and a tenured-generation problem.
 */
final class AngularPhysicsState implements PhysicsState {

    /** Angular offset per entry per axis, radians. The thing the solver integrates. */
    final float[] angle;

    /** Angular velocity per entry per axis, radians per second. Always zero for {@link PhysicsKind#DRAG}. */
    final float[] velocity;

    /** The driver rotation seen last substep, so the next one can difference it. */
    final float[] parentPrevious;

    /** Per-entry per-axis lower bound, already in radians and already including a cloth cone. */
    final float[] limitMin;

    /** Per-entry per-axis upper bound. */
    final float[] limitMax;

    /** Pose bone index of each entry. */
    private final int[] bone;

    /**
     * Entry index keyed by pose bone index, {@code -1} for a bone this state does not simulate.
     *
     * <p>Kept past construction — where it is built for the chain walk — because
     * {@link #suspend(int)} and {@link #resumeFrom(int, float, float, float)} are addressed by
     * <em>pose</em> bone index: the layer that holds a bone knows the rig, not this state's entry
     * numbering. A scan of {@link #bone} per call would be correct too, but the map is already paid for.
     */
    private final int[] entryOfBone;

    /**
     * Per entry: whether something outside the physics is holding this bone.
     *
     * <p>Set by {@link #suspend(int)} and read by the solver, which skips a suspended entry's
     * integration while still keeping its {@link #parentPrevious} baseline current. Cleared by
     * {@link #resumeFrom} and by {@link #reset()} — the latter because a reset state describes a model
     * at its authored rest with nothing known about it, and inventing a suspension there would mean a
     * rebuilt state silently kept a hold the layer that owns holds would never be asked about again.
     */
    private final boolean[] suspended;

    /** Pose bone indices whose rotations carry each entry. */
    private final int[][] ancestors;

    /** Entry index of the nearest simulated ancestor, or -1. Drives chains within a single substep. */
    private final int[] chainParent;

    /** The rig author's per-bone coefficients, per entry. */
    private final PhysicsProfile[] profiles;

    /** Scratch for one entry's drag torque. Reused; never escapes. */
    final float[] windScratch = new float[RotationAxis.COUNT];

    /** Leftover wall time not yet consumed by a substep. */
    float accumulator;

    /** Largest angular change observed in the last {@code solve}, for {@link #isAtRest()}. */
    private float lastMaxChange;

    private final int entryCount;

    /** Per-substep angular change below which a bone counts as having stopped moving. */
    private final float restEpsilonRadians;

    AngularPhysicsState(@NotNull Rig rig, @NotNull PhysicsTuning tuning) {
        this.restEpsilonRadians = tuning.restEpsilonRadians();

        final int[] entries = rig.physicsBoneIndices();
        this.entryCount = entries.length;

        final int width = this.entryCount * RotationAxis.COUNT;
        this.angle = new float[width];
        this.velocity = new float[width];
        this.parentPrevious = new float[width];
        this.limitMin = new float[width];
        this.limitMax = new float[width];
        this.bone = entries;
        this.ancestors = new int[this.entryCount][];
        this.chainParent = new int[this.entryCount];
        this.profiles = new PhysicsProfile[this.entryCount];
        this.suspended = new boolean[this.entryCount];

        // Entry index keyed by pose bone index, so a bone's nearest simulated ancestor is one walk up
        // the parent chain rather than a scan. -1 for bones that are not simulated.
        final int[] entryOfBone = new int[rig.boneCount()];
        java.util.Arrays.fill(entryOfBone, -1);
        for (int entry = 0; entry < this.entryCount; entry++) {
            entryOfBone[entries[entry]] = entry;
        }
        this.entryOfBone = entryOfBone;

        for (int entry = 0; entry < this.entryCount; entry++) {
            final int boneIndex = entries[entry];
            final RigBone rigBone = rig.bone(boneIndex);
            final PhysicsProfile profile = rigBone.physics();
            if (profile == null) {
                throw new IllegalStateException(
                        "Rig reported bone " + boneIndex + " as simulated but it carries no profile");
            }
            AngularPhysicsSolver.requireStable(tuning, profile, rig, rigBone);
            this.profiles[entry] = profile;

            final int slot = entry * RotationAxis.COUNT;
            for (int axis = 0; axis < RotationAxis.COUNT; axis++) {
                final RotationAxis rotationAxis = RotationAxis.at(axis);
                this.limitMin[slot + axis] = profile.limits().min(rotationAxis);
                this.limitMax[slot + axis] = profile.limits().max(rotationAxis);
            }

            final List<Integer> chain = new ArrayList<>();
            int walker = rigBone.parentIndex();
            int nearestSimulated = -1;
            while (walker != RigBone.NO_PARENT) {
                chain.add(walker);
                if (nearestSimulated < 0 && entryOfBone[walker] >= 0) {
                    nearestSimulated = entryOfBone[walker];
                }
                walker = rig.bone(walker).parentIndex();
            }
            final int[] ancestorIndices = new int[chain.size()];
            for (int i = 0; i < ancestorIndices.length; i++) {
                ancestorIndices[i] = chain.get(i);
            }
            this.ancestors[entry] = ancestorIndices;
            this.chainParent[entry] = nearestSimulated;
        }
    }

    /** How many bones this state simulates. */
    int entryCount() {
        return this.entryCount;
    }

    /** Pose bone index of {@code entry}. */
    int boneOf(int entry) {
        return this.bone[entry];
    }

    /** Pose bone indices carrying {@code entry}. */
    int[] ancestorsOf(int entry) {
        return this.ancestors[entry];
    }

    /** Entry index of {@code entry}'s nearest simulated ancestor, or -1. */
    int chainParentOf(int entry) {
        return this.chainParent[entry];
    }

    /** The rig author's coefficients for {@code entry}. */
    @NotNull PhysicsProfile profileOf(int entry) {
        return this.profiles[entry];
    }

    /** Records the largest angular change of a completed solve. */
    void recordMaxChange(float maxChange) {
        this.lastMaxChange = maxChange;
    }

    /** Whether entry {@code entry} is suspended. Entry-indexed, for the solver's inner loop. */
    boolean isEntrySuspended(int entry) {
        return this.suspended[entry];
    }

    @Override
    public void reset() {
        java.util.Arrays.fill(this.angle, 0F);
        java.util.Arrays.fill(this.velocity, 0F);
        java.util.Arrays.fill(this.parentPrevious, 0F);
        java.util.Arrays.fill(this.suspended, false);
        this.accumulator = 0F;
        this.lastMaxChange = 0F;
    }

    /**
     * {@inheritDoc}
     *
     * <p>Zeroes the entry's offset and velocity on the way in, so the pose carries only what the layer
     * holding the bone wrote. Doing it here rather than letting the solver decay it is what makes the
     * hold absolute: the bone goes where the hand put it, not to the hand's angle plus whatever the
     * spring happened to have wound up.
     *
     * <p>Idempotent — a second call on an already suspended entry re-zeroes two values that are already
     * zero and returns, which is what lets the caller assert the suspension every step.
     */
    @Override
    public boolean suspend(int boneIndex) {
        final int entry = entryOf(boneIndex);
        if (entry < 0) {
            return false;
        }
        this.suspended[entry] = true;
        final int slot = entry * RotationAxis.COUNT;
        for (int axis = 0; axis < RotationAxis.COUNT; axis++) {
            this.angle[slot + axis] = 0F;
            this.velocity[slot + axis] = 0F;
        }
        return true;
    }

    /**
     * {@inheritDoc}
     *
     * <p>The angle is clamped into the entry's own limits, which were resolved at construction and
     * already include whatever cone a cloth profile carries. A non-finite seed is treated as zero rather
     * than refused: the caller is the api layer, which has already rejected a {@code NaN} on the calling
     * thread, so anything arriving here is a defect further in and the recoverable answer is the rest
     * pose rather than a poisoned state.
     */
    @Override
    public boolean resumeFrom(int boneIndex, float pitchRadians, float yawRadians, float rollRadians) {
        final int entry = entryOf(boneIndex);
        if (entry < 0) {
            return false;
        }
        this.suspended[entry] = false;
        final int slot = entry * RotationAxis.COUNT;
        seed(slot, pitchRadians);
        seed(slot + 1, yawRadians);
        seed(slot + 2, rollRadians);
        return true;
    }

    @Override
    public boolean isSuspended(int boneIndex) {
        final int entry = entryOf(boneIndex);
        return entry >= 0 && this.suspended[entry];
    }

    /** One axis of a resumed entry: continuous angle, no velocity, inside the authored limits. */
    private void seed(int index, float radians) {
        final float seeded = Float.isFinite(radians) ? radians : 0F;
        this.angle[index] = Math.clamp(seeded, this.limitMin[index], this.limitMax[index]);
        // Zero, never preserved. A velocity stored before a hold describes motion that was interrupted,
        // and a spring resumed with it kicks in a direction nothing commanded. See PhysicsState.
        this.velocity[index] = 0F;
    }

    /**
     * Entry index of pose bone {@code boneIndex}, or {@code -1}.
     *
     * <p>Index-tolerant on purpose: the holding layer addresses bones of the <em>rig</em>, and a bone the
     * rig declares outside this state's range — or no rig bone at all — is simply not simulated, which is
     * an answer rather than an error.
     */
    private int entryOf(int boneIndex) {
        if (boneIndex < 0 || boneIndex >= this.entryOfBone.length) {
            return -1;
        }
        return this.entryOfBone[boneIndex];
    }

    @Override
    public boolean isAtRest() {
        return this.lastMaxChange < this.restEpsilonRadians;
    }
}
