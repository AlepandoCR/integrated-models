package pandastic.studio.models.internal.sim;

import org.jetbrains.annotations.NotNull;

import java.util.concurrent.atomic.AtomicReference;

/**
 * The one place a consumer hands a commanded bone rotation to the simulation thread.
 *
 * <p>The sibling of {@link DriverHolder}, one layer up: that one carries what the <em>world</em> is doing
 * to a model, this one carries what a <em>plugin</em> has decided a bone should do. Both exist so the
 * simulation thread never has to go looking for state it may not touch, and both publish an immutable
 * value whole rather than a field at a time.
 *
 * <h2>Why an {@code AtomicReference} where {@link DriverHolder} uses a plain volatile</h2>
 * Because this one reads before it writes. A driver sample replaces everything that came before it, so
 * last writer wins is the correct semantic and a volatile store carries it. A hold is a change to
 * <em>part</em> of a value — one bone of several — so publishing it means reading the current value,
 * deriving a new one and storing it, and two threads holding two different bones with a plain store would
 * lose one of them. The compare-and-set loop below is what makes "hold the yoke" and "hold the throttle"
 * from two callers both survive.
 *
 * <p>The loop is written out rather than expressed as {@code updateAndGet}, for two reasons: the
 * no-change case has to be detectable, and it must return <em>without storing anything</em>, because a
 * store of an equal-but-distinct value would be a spurious change signal. See {@link BoneHolds} for why
 * that signal is identity and why a redundant one costs a full rig emission.
 *
 * <h2>It outlives a binding on purpose</h2>
 * The holder belongs to the model, not to the model's simulation, so a hold set before a deferred
 * {@code spawn()} is in force by the time the first step runs, and a hold survives a configuration
 * reload that rebuilt the solver state. Nothing here knows whether the model is spawned; deciding that a
 * hold is refused is the model's own job, because only the model knows it has stopped.
 */
public final class BoneHoldHolder {

    /**
     * Defaults to {@link BoneHolds#NONE} rather than to null, so a simulation stepping before anything
     * was ever held reads an empty value instead of needing a null check in the hot path — and reads the
     * same <em>instance</em> every step, which is what keeps a model nobody is holding at rest.
     */
    private final @NotNull AtomicReference<BoneHolds> published = new AtomicReference<>(BoneHolds.NONE);

    /** What is held right now. One read per simulation step; never once per bone. */
    public @NotNull BoneHolds current() {
        return this.published.get();
    }

    /**
     * Holds {@code bone} at the given angles, in degrees.
     *
     * <p>Safe from any thread. Publishes nothing when the bone is already held at exactly these angles,
     * which is what makes it free to call unconditionally every tick.
     *
     * @return whether this changed what is published, i.e. whether the simulation has anything new to do
     */
    public boolean hold(int bone, float pitchDegrees, float yawDegrees, float rollDegrees) {
        while (true) {
            final BoneHolds previous = this.published.get();
            final BoneHolds updated =
                    previous.holdingDegrees(bone, pitchDegrees, yawDegrees, rollDegrees);
            if (updated == previous) {
                return false;
            }
            if (this.published.compareAndSet(previous, updated)) {
                return true;
            }
        }
    }

    /**
     * Lets go of {@code bone}.
     *
     * @return whether a hold was in force for it
     */
    public boolean release(int bone) {
        while (true) {
            final BoneHolds previous = this.published.get();
            final BoneHolds updated = previous.releasing(bone);
            if (updated == previous) {
                return false;
            }
            if (this.published.compareAndSet(previous, updated)) {
                return true;
            }
        }
    }

    /**
     * Lets go of every held bone.
     *
     * <p>One swap rather than one per bone, so the simulation sees every release in the same step and
     * seeds every resumed spring from the same pose.
     *
     * @return how many holds were released
     */
    public int releaseAll() {
        while (true) {
            final BoneHolds previous = this.published.get();
            if (previous.isEmpty()) {
                return 0;
            }
            if (this.published.compareAndSet(previous, BoneHolds.NONE)) {
                return previous.count();
            }
        }
    }

    /** Whether {@code bone} is held. Allocation-free and safe from any thread. */
    public boolean isHeld(int bone) {
        return this.published.get().isHeld(bone);
    }

    /** How many bones are held. */
    public int count() {
        return this.published.get().count();
    }
}
