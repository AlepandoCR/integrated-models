package pandastic.studio.models.internal.sim;

import org.jetbrains.annotations.NotNull;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The one place a consumer hands a <em>per-viewer</em> commanded bone rotation to the layer that emits
 * it.
 *
 * <p>{@link BoneHoldHolder}'s sibling, one axis across: that one carries "this model's yoke is at twelve
 * degrees", this one carries "and for this player, the head is turned twenty more". Same discipline for
 * the same reasons — an {@link AtomicReference} rather than a volatile because publishing one viewer's
 * angle is a read-modify-write of a value about several viewers, and a compare-and-set loop written out
 * rather than {@code updateAndGet} because the no-change case has to return <strong>without storing
 * anything</strong>: an equal-but-distinct value would be a spurious change signal, and one of those
 * costs the owned subtree a re-emission to every viewer. See {@link ViewerBoneHolds} for why.
 *
 * <h2>It outlives a binding, and the model is what answers whether a hold is refused</h2>
 * Owned by the model rather than by its renderer binding, exactly as {@link BoneHoldHolder} is, so a
 * hold set before a deferred {@code spawn()} is in force by the first emission and a hold survives a
 * configuration reload. Nothing here knows whether the model is spawned; that is the model's own
 * judgement because only the model has it.
 *
 * <h2>Who forgets a viewer</h2>
 * Two halves, each at the layer that has the information, and the division is deliberate:
 *
 * <ul>
 *   <li><strong>This value</strong> is forgotten by {@link #forget(UUID)}, whose caller is the platform
 *       telling us the player is gone — a quit. That is the only event that makes an entry here dead
 *       rather than merely currently-unused, and without it a long-lived model accumulates one entry per
 *       player who has ever been held, for ever.</li>
 *   <li><strong>The renderer's per-viewer resources</strong> — transformers, dirty baselines, buffers —
 *       are forgotten by the emission pass, which drops any viewer the renderer no longer reports as
 *       able to see the model. That covers a quit as well, and also a world change, a teleport out of
 *       range and per-viewer culling, none of which is an event this layer can see and all of which
 *       stop the packet being worth sending. It needs no listener at all, which is why the half that
 *       does is the smaller one.</li>
 * </ul>
 */
public final class ViewerBoneHoldHolder {

    /**
     * Defaults to {@link ViewerBoneHolds#NONE} rather than to null, so an emission pass that runs before
     * anything was ever held reads an empty value — and reads the same <em>instance</em> every pass,
     * which is what keeps a model nobody is holding bit-for-bit as cheap as it was before this existed.
     */
    private final @NotNull AtomicReference<ViewerBoneHolds> published =
            new AtomicReference<>(ViewerBoneHolds.NONE);

    /** What is held right now, for everybody. One read per emission pass; never one per viewer. */
    public @NotNull ViewerBoneHolds current() {
        return this.published.get();
    }

    /**
     * Holds {@code bone} at the given angles for {@code viewer} alone, in degrees.
     *
     * <p>Safe from any thread. Publishes nothing when that viewer already holds that bone at exactly
     * these angles, which is what makes it free to call unconditionally every tick for every player.
     *
     * @return whether this changed what is published
     */
    public boolean hold(
            @NotNull UUID viewer,
            int bone,
            float pitchDegrees,
            float yawDegrees,
            float rollDegrees
    ) {
        while (true) {
            final ViewerBoneHolds previous = this.published.get();
            final ViewerBoneHolds updated =
                    previous.holdingDegrees(viewer, bone, pitchDegrees, yawDegrees, rollDegrees);
            if (updated == previous) {
                return false;
            }
            if (this.published.compareAndSet(previous, updated)) {
                return true;
            }
        }
    }

    /**
     * Lets go of {@code bone} for {@code viewer}.
     *
     * @return whether a hold was in force for that viewer and bone
     */
    public boolean release(@NotNull UUID viewer, int bone) {
        while (true) {
            final ViewerBoneHolds previous = this.published.get();
            final ViewerBoneHolds updated = previous.releasing(viewer, bone);
            if (updated == previous) {
                return false;
            }
            if (this.published.compareAndSet(previous, updated)) {
                return true;
            }
        }
    }

    /**
     * Lets go of every bone held for {@code viewer}.
     *
     * <p>One swap rather than one per bone, so the emission pass sees every release in the same step.
     *
     * @return how many of that viewer's holds were released
     */
    public int forget(@NotNull UUID viewer) {
        while (true) {
            final ViewerBoneHolds previous = this.published.get();
            final int held = previous.countFor(viewer);
            if (held == 0) {
                return 0;
            }
            if (this.published.compareAndSet(previous, previous.forgetting(viewer))) {
                return held;
            }
        }
    }

    /** Whether {@code viewer} is holding {@code bone}. Allocation-free and safe from any thread. */
    public boolean isHeld(@NotNull UUID viewer, int bone) {
        return this.published.get().isHeld(viewer, bone);
    }

    /** How many viewers are holding something. */
    public int viewerCount() {
        return this.published.get().viewerCount();
    }
}
