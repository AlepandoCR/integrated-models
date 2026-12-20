package pandastic.studio.models.internal.sim;

import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.animation.PoseAnimation;

import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntSupplier;

/**
 * The one place a consumer hands a pose animation to the simulation thread, and the one place the stage
 * hands back what it is playing.
 *
 * <p>The third seam of {@link DriverHolder}'s and {@link BoneHoldHolder}'s shape: the driver carries what the
 * <em>world</em> is doing to a model, a hold carries what a plugin has decided one <em>bone</em> should do,
 * and this carries what a plugin has decided the <em>whole model</em> should do. All three exist so the
 * simulation thread never goes looking for state it may not touch, and all three publish an immutable value
 * whole rather than a field at a time.
 *
 * <h2>Why an {@code AtomicReference} and not a volatile</h2>
 * {@link BoneHoldHolder}'s reason, one level up: a play is a change to <em>part</em> of a value — one entry of
 * several — so publishing it means reading the current value, deriving a new one and storing it, and two
 * plugins starting two animations with a plain store would lose one of them. Unlike a hold, though, the
 * no-change case is not detectable and must not be: a {@code play} of something already playing is a restart,
 * which is a real instruction, so every play publishes. See {@link AnimationRequests} for why that is right
 * here and wrong there.
 *
 * <h2>The concurrency ceiling is enforced at the door, not by the stage</h2>
 * {@code animation.yml}'s {@code maxConcurrentAnimations} is read <strong>here</strong>, on the thread that
 * called {@code play}, and an animation past it is refused with {@code false} rather than accepted and
 * silently dropped a step later. Three things follow and each is the reason:
 *
 * <ul>
 *   <li>the published api's {@code boolean} becomes a real answer — "this did not start", synchronously,
 *       which the stage could never report because it answers nobody;</li>
 *   <li>the stage needs no ceiling at all, so no per-step configuration read was added to the hot path and
 *       nothing in {@link SimulationSettings} moved — enforced by where the value is read, which is the same
 *       defence a drift costing no speed has;</li>
 *   <li>lowering the ceiling on a reload affects the <em>next</em> play and kills nothing already playing,
 *       which is right: stopping a boss mid-swing because an operator edited a budget is a half-applied
 *       change nobody asked for.</li>
 * </ul>
 *
 * <p>The ceiling is counted against {@link AnimationRequests#projectedCount()} rather than the stage's
 * reported set, so it also holds for a model whose simulation has not stepped yet. Restarting something
 * already playing consumes no slot, because it occupies the one it already has.
 *
 * <h2>It outlives a binding on purpose</h2>
 * {@link BoneHoldHolder}'s rule verbatim: the holder belongs to the model rather than to the model's
 * simulation, so an animation played before a deferred {@code spawn()} is in force on the first step and
 * survives the state rebuild a calibration reload causes. Nothing here knows whether the model is spawned;
 * refusing a play on a dead model is the model's own job, because only the model knows it has stopped.
 */
public final class AnimationHolder {

    /**
     * Defaults to {@link AnimationRequests#NONE} rather than to null, so a simulation stepping before
     * anything was ever played reads an empty value instead of needing a null check in the hot path — and
     * reads the same <em>instance</em> every step, which is what keeps a model nobody is animating free.
     */
    private final @NotNull AtomicReference<AnimationRequests> published =
            new AtomicReference<>(AnimationRequests.NONE);

    /**
     * How many animations may be live on this model at once.
     *
     * <p>A supplier rather than a value, because it is configuration and configuration is hot-reloadable.
     * Read once per {@code play} — an event — and never from a step, which is why this layer owes no
     * once-per-step snapshot discipline of its own.
     */
    private final @NotNull IntSupplier maxConcurrent;

    /**
     * @param maxConcurrent {@code animation.yml}'s {@code maxConcurrentAnimations}, read on every
     *                      {@code play}. A production caller hands it the live configuration snapshot's
     *                      animation bounds; there is deliberately no default, because a ceiling written as a
     *                      literal here is the defect this project calls one
     */
    public AnimationHolder(@NotNull IntSupplier maxConcurrent) {
        this.maxConcurrent = Objects.requireNonNull(maxConcurrent, "maxConcurrent");
    }

    /** What is pending and what is playing, as one value. One read per simulation step. */
    public @NotNull AnimationRequests current() {
        return this.published.get();
    }

    /**
     * Plays {@code animation} at its own declared priority.
     *
     * @param animation the animation
     * @return whether it was accepted; {@code false} only when this model is already at its concurrency
     *         ceiling and this animation is not one of the ones occupying it
     */
    public boolean play(@NotNull PoseAnimation animation) {
        return play(animation, animation.priority());
    }

    /**
     * Plays {@code animation}, overriding the priority its file declares.
     *
     * <p>Safe from any thread. An animation already playing is <strong>restarted</strong>: its phase returns
     * to zero and its blend-in runs again. That is deliberate and is the one behaviour this seam does not
     * share with a bone hold — a boss whose attack fires while the previous swing is still finishing wants
     * the second swing, and dropping it would be "the attack does nothing", which is the failure the whole
     * format's blend-mode default is chosen to avoid.
     *
     * @param animation the animation
     * @param priority  which animation wins when two want one bone absolutely
     * @return whether it was accepted
     */
    public boolean play(@NotNull PoseAnimation animation, int priority) {
        Objects.requireNonNull(animation, "animation");
        final String key = AnimationRequests.key(animation.getName());
        final AnimationRequests.Request request =
                new AnimationRequests.Request.Play(animation, priority);
        while (true) {
            final AnimationRequests pending = this.published.get();
            if (!pending.isPlaying(key) && pending.projectedCount() >= this.maxConcurrent.getAsInt()) {
                return false;
            }
            if (this.published.compareAndSet(pending, pending.with(request))) {
                return true;
            }
        }
    }

    /**
     * Stops the animation called {@code name}, which blends out over its own {@code blendOutTicks}.
     *
     * <p>Answers from the projection rather than from the stage, for {@link AnimationRequests}' stated
     * reason: an animation played a moment ago has not reached the stage yet and stopping it has to work
     * anyway.
     *
     * @param name the animation's name, in any case
     * @return whether it was playing, or about to be
     */
    public boolean stop(@NotNull String name) {
        final String key = AnimationRequests.key(name);
        while (true) {
            final AnimationRequests pending = this.published.get();
            if (!pending.isPlaying(key)) {
                return false;
            }
            if (this.published.compareAndSet(pending,
                    pending.with(new AnimationRequests.Request.Stop(key)))) {
                return true;
            }
        }
    }

    /**
     * Stops everything this model is playing.
     *
     * <p>Blends out rather than snapping, which is the open question {@code docs/pose-animations.md} §11
     * records — {@code releaseAllBoneRotations()} snaps because a hold's release is a hand letting go,
     * whereas an animation's stop has a declared ramp and ignoring it would make "stop everything" mean
     * something "stop this one" does not. One instruction per name, published in one swap, so the stage sees
     * every stop in the same step.
     *
     * @return how many animations were stopped
     */
    public int stopAll() {
        while (true) {
            final AnimationRequests pending = this.published.get();
            final Set<String> playing = pending.playingKeys();
            if (playing.isEmpty()) {
                return 0;
            }
            AnimationRequests updated = pending;
            for (final String key : playing) {
                updated = updated.with(new AnimationRequests.Request.Stop(key));
            }
            if (this.published.compareAndSet(pending, updated)) {
                return playing.size();
            }
        }
    }

    /**
     * Whether the animation called {@code name} is playing.
     *
     * @param name the animation's name, in any case
     * @return whether it is playing or about to be
     */
    public boolean isPlaying(@NotNull String name) {
        return this.published.get().isPlaying(AnimationRequests.key(name));
    }

    /**
     * Every animation playing on this model, keyed the way the library keys its names.
     *
     * <p>Allocation-free and identity-stable while nothing changes, so a consumer may read it every tick.
     *
     * @return an unmodifiable set of keys
     */
    public @NotNull Set<String> playing() {
        return this.published.get().playingKeys();
    }

    /** How many animations are playing. */
    public int count() {
        return this.published.get().projectedCount();
    }

    /**
     * Takes every pending instruction, leaving the live set advanced as though the stage had applied them.
     *
     * <p>Called <strong>once</strong> per step, by identity, for the reason the driver sample and the bone
     * holds are: a set read twice could start an animation after the pose was written, so the pose and the
     * published set would disagree about the same step.
     *
     * <p>Stores nothing when there is nothing pending, which is the overwhelmingly common case and is what
     * keeps the step allocation-free.
     *
     * @return the value that was in force, whose instructions the caller now owns
     */
    public @NotNull AnimationRequests drain() {
        while (true) {
            final AnimationRequests pending = this.published.get();
            if (pending.isEmpty()) {
                return pending;
            }
            if (this.published.compareAndSet(pending, pending.drained())) {
                return pending;
            }
        }
    }

    /**
     * Publishes what the stage actually has live, correcting the drain's projection.
     *
     * <p>Where a retirement and a refusal are accounted for. Called only when the stage's own set has
     * changed, so a steadily playing model does not replace the published reference every step; a report
     * equal to what is already published stores nothing either way.
     *
     * @param playing the keys the stage has live
     */
    public void report(@NotNull Set<String> playing) {
        while (true) {
            final AnimationRequests pending = this.published.get();
            final AnimationRequests updated = pending.reporting(playing);
            if (updated == pending) {
                return;
            }
            if (this.published.compareAndSet(pending, updated)) {
                return;
            }
        }
    }
}
