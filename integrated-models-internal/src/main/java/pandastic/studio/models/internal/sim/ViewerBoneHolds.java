package pandastic.studio.models.internal.sim;

import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.api.rig.RigBone;

import java.util.UUID;

/**
 * Which bones each individual <em>viewer</em> is holding at a fixed rotation: one immutable value,
 * swapped whole, with one {@link BoneHolds} per viewer.
 *
 * <h2>What this is for, and why the per-model hold could not do it</h2>
 * {@link BoneHolds} is a statement about a model — one answer, sent to everybody who can see it. A
 * shopkeeper whose head turns toward <em>each</em> player needs forty answers from one model, which is
 * not a tuning of that seam but a different one: the per-model hold travels in the model's own
 * {@code Pose} and therefore cannot carry more than one value per bone by construction.
 *
 * <p>So this is a map rather than a second pose. The per-viewer angles compose <strong>on top of</strong>
 * everything the model's own simulation decided — the bind pose, the gait, the per-model hold and the
 * physics — for the one viewer who asked, and every other viewer sees the model exactly as they did
 * before anybody held anything. A bone held both ways is therefore the sum of the two, and that is the
 * only answer a reader can predict from the two names: a per-model hold means "this model's yoke is at
 * twelve degrees" and a per-viewer hold means "and for this player, twenty more".
 *
 * <h2>Identity is the change signal, per viewer and in aggregate</h2>
 * Exactly {@link BoneHolds}'s contract, one level up, and it has to hold at both levels or the feature
 * costs what it is supposed to save. {@link #holdingDegrees} answers <strong>{@code this}</strong> when
 * the named viewer is already holding that bone at those angles, because the inner {@link BoneHolds}
 * answers {@code this} and this class checks for that before allocating. Without it a controller pushing
 * forty players' current head angles every tick would publish a fresh value every tick, the renderer
 * would re-emit the owned subtree to all forty twenty times a second, and a shopkeeper nobody was
 * looking at would cost more than one that was.
 *
 * <p>Note the asymmetry that buys: a value whose <em>other</em> viewers changed is a new value, and the
 * render layer re-stages per viewer against a per-viewer dirty tracker — so one player turning their
 * head costs one player's packets, not forty. The identity here is what suppresses the step entirely;
 * the per-viewer dirty tracking is what bounds the step when it does happen.
 *
 * <h2>Layout</h2>
 * Two parallel arrays, the viewers' {@link UUID}s in ascending order and their holds beside them.
 * Sorted so a lookup is a binary search and so two values built from the same calls are structurally
 * identical however the calls were interleaved. Small by construction: an entry exists only for a
 * viewer somebody is actually holding a bone for.
 */
public final class ViewerBoneHolds {

    /**
     * Nobody holding anything for anybody.
     *
     * <p>An <strong>identity value</strong>, for {@link BoneHolds#NONE}'s reason: a model with no
     * per-viewer hold runs exactly the arithmetic it ran before this existed, and every operation that
     * would leave the value empty answers this instance.
     */
    public static final @NotNull ViewerBoneHolds NONE =
            new ViewerBoneHolds(new UUID[0], new BoneHolds[0]);

    /** Ascending by {@link UUID#compareTo}. Never mutated after construction. */
    private final @NotNull UUID[] viewers;

    /** One per entry of {@link #viewers}, never {@link BoneHolds#NONE} — an empty entry is removed. */
    private final @NotNull BoneHolds[] holds;

    private ViewerBoneHolds(@NotNull UUID[] viewers, @NotNull BoneHolds[] holds) {
        this.viewers = viewers;
        this.holds = holds;
    }

    /** How many viewers are holding something. */
    public int viewerCount() {
        return this.viewers.length;
    }

    /** Whether nobody is holding anything for anybody. Allocation-free; the branch every step takes. */
    public boolean isEmpty() {
        return this.viewers.length == 0;
    }

    /** The viewer of entry {@code entry}. */
    public @NotNull UUID viewerAt(int entry) {
        return this.viewers[entry];
    }

    /** What entry {@code entry}'s viewer is holding. Never empty. */
    public @NotNull BoneHolds holdsAt(int entry) {
        return this.holds[entry];
    }

    /** What {@code viewer} is holding, or {@link BoneHolds#NONE} when they are holding nothing. */
    public @NotNull BoneHolds forViewer(@NotNull UUID viewer) {
        final int found = indexOf(viewer);
        return found >= 0 ? this.holds[found] : BoneHolds.NONE;
    }

    /** Whether {@code viewer} is holding {@code bone}. Allocation-free and safe from any thread. */
    public boolean isHeld(@NotNull UUID viewer, int bone) {
        final int found = indexOf(viewer);
        return found >= 0 && this.holds[found].isHeld(bone);
    }

    /**
     * Every bone any viewer is holding, and every rig descendant of one, as a mask over rig indices.
     *
     * <h2>Why the descendants, and why the whole union rather than one viewer's</h2>
     * A bone's display transform is absolute, so turning a head moves the absolute transform of
     * everything parented under it even though those bones' own angles did not change. A per-viewer
     * packet that carried the head alone would leave a hat on the server-wide transform, standing at the
     * angle every other player sees it at.
     *
     * <p>And the mask is the <em>union</em> because it decides which bones stop travelling in the
     * renderer's own server-wide bundle. A bone that one viewer holds must leave that bundle for
     * <strong>everybody</strong>: a display entity's transform is one field per connection, the
     * server-wide packet is flushed after every frame handler has run, and it would therefore overwrite
     * a per-viewer packet sent in the same frame — every time, in the rhythm of the frame rate. One
     * writer per bone per viewer is the only arrangement that is not a race, which is the same ruling
     * {@code AnimationOwnership} already makes about the renderer's animation pass.
     *
     * <p>The cost of that is explicit and is the reason this feature has a rate key of its own: while
     * any viewer holds a bone, its subtree is delivered once per <em>viewer</em> rather than once per
     * model, including to viewers holding nothing — who receive exactly the pose they would have
     * received, through their own packet. Per-viewer dirty tracking means a subtree that is not moving
     * for a given viewer still costs that viewer nothing.
     *
     * @param rig  the rig the indices refer to; read for its parent links only
     * @param mask reused across steps by the caller, sized to {@code rig.boneCount()}. Cleared here, so
     *             a caller never has to remember to
     * @return whether any bone at all is owned, i.e. whether the caller has any per-viewer work
     */
    public boolean ownedBones(@NotNull Rig rig, boolean[] mask) {
        java.util.Arrays.fill(mask, false);
        if (isEmpty()) {
            return false;
        }
        for (final BoneHolds held : this.holds) {
            held.markHeld(mask);
        }
        // One ascending pass, which is enough because Rig guarantees a parent precedes its children.
        boolean any = false;
        for (int bone = 0; bone < mask.length; bone++) {
            final int parent = rig.bone(bone).parentIndex();
            if (parent != RigBone.NO_PARENT && mask[parent]) {
                mask[bone] = true;
            }
            any |= mask[bone];
        }
        return any;
    }

    /**
     * This value with {@code viewer} holding {@code bone} at the given angles, in degrees.
     *
     * @return a new value, or <strong>{@code this}</strong> if that viewer already holds that bone at
     *         exactly these angles. See the class note on why that identity is load-bearing
     */
    public @NotNull ViewerBoneHolds holdingDegrees(
            @NotNull UUID viewer,
            int bone,
            float pitchDegrees,
            float yawDegrees,
            float rollDegrees
    ) {
        final int found = indexOf(viewer);
        if (found >= 0) {
            final BoneHolds updated =
                    this.holds[found].holdingDegrees(bone, pitchDegrees, yawDegrees, rollDegrees);
            // The inner value answers itself for an unchanged angle, which is exactly the signal this
            // level needs: no allocation, no new identity, no emission.
            if (updated == this.holds[found]) {
                return this;
            }
            final BoneHolds[] replaced = this.holds.clone();
            replaced[found] = updated;
            return new ViewerBoneHolds(this.viewers, replaced);
        }

        final int insertAt = -found - 1;
        final UUID[] viewers = new UUID[this.viewers.length + 1];
        System.arraycopy(this.viewers, 0, viewers, 0, insertAt);
        viewers[insertAt] = viewer;
        System.arraycopy(this.viewers, insertAt, viewers, insertAt + 1,
                this.viewers.length - insertAt);

        final BoneHolds[] holds = new BoneHolds[this.holds.length + 1];
        System.arraycopy(this.holds, 0, holds, 0, insertAt);
        holds[insertAt] = BoneHolds.NONE.holdingDegrees(bone, pitchDegrees, yawDegrees, rollDegrees);
        System.arraycopy(this.holds, insertAt, holds, insertAt + 1, this.holds.length - insertAt);
        return new ViewerBoneHolds(viewers, holds);
    }

    /**
     * This value with {@code viewer} no longer holding {@code bone}.
     *
     * <p>A viewer whose last hold this was is removed outright, so {@link #isEmpty()} means what it says
     * and the render layer can drop that viewer's resources rather than keeping an entry that holds
     * nothing.
     *
     * @return a new value, {@link #NONE} if nothing else was held, or <strong>{@code this}</strong> if
     *         that viewer was not holding that bone
     */
    public @NotNull ViewerBoneHolds releasing(@NotNull UUID viewer, int bone) {
        final int found = indexOf(viewer);
        if (found < 0) {
            return this;
        }
        final BoneHolds updated = this.holds[found].releasing(bone);
        if (updated == this.holds[found]) {
            return this;
        }
        if (updated.isEmpty()) {
            return forgetting(viewer);
        }
        final BoneHolds[] replaced = this.holds.clone();
        replaced[found] = updated;
        return new ViewerBoneHolds(this.viewers, replaced);
    }

    /**
     * This value with every one of {@code viewer}'s holds dropped.
     *
     * <p>The operation a viewer's own lifetime is answered with: a player who quits, dies or stops being
     * able to see the model is forgotten with one call that names nothing else.
     *
     * @return a new value, {@link #NONE} if that viewer was the only one, or <strong>{@code this}</strong>
     *         if they were holding nothing
     */
    public @NotNull ViewerBoneHolds forgetting(@NotNull UUID viewer) {
        final int found = indexOf(viewer);
        if (found < 0) {
            return this;
        }
        if (this.viewers.length == 1) {
            return NONE;
        }
        final UUID[] viewers = new UUID[this.viewers.length - 1];
        System.arraycopy(this.viewers, 0, viewers, 0, found);
        System.arraycopy(this.viewers, found + 1, viewers, found, viewers.length - found);

        final BoneHolds[] holds = new BoneHolds[this.holds.length - 1];
        System.arraycopy(this.holds, 0, holds, 0, found);
        System.arraycopy(this.holds, found + 1, holds, found, holds.length - found);
        return new ViewerBoneHolds(viewers, holds);
    }

    /** How many bones {@code viewer} is holding. */
    public int countFor(@NotNull UUID viewer) {
        final int found = indexOf(viewer);
        return found >= 0 ? this.holds[found].count() : 0;
    }

    /**
     * {@code viewer}'s entry, or {@code -(insertion point) - 1}.
     *
     * <p>{@link java.util.Arrays#binarySearch(Object[], Object)} over a {@code UUID[]} rather than a
     * {@code HashMap}, because this value is built on a caller's thread and read on the simulation's: an
     * array of two arrays can be published by one reference store, and the copy-on-write a hash map
     * would need is the same allocation with a worse constant at these sizes.
     */
    private int indexOf(@NotNull UUID viewer) {
        return java.util.Arrays.binarySearch(this.viewers, viewer);
    }

    @Override
    public @NotNull String toString() {
        final StringBuilder text = new StringBuilder("ViewerBoneHolds[");
        for (int entry = 0; entry < this.viewers.length; entry++) {
            if (entry > 0) {
                text.append(", ");
            }
            text.append(this.viewers[entry]).append('=').append(this.holds[entry]);
        }
        return text.append(']').toString();
    }
}
