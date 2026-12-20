package pandastic.studio.models.bettermodel.tracker;

import kr.toxicity.model.api.tracker.Tracker;
import kr.toxicity.model.api.animation.AnimationIterator;
import kr.toxicity.model.api.animation.AnimationModifier;
import kr.toxicity.model.api.tracker.ModelRotation;
import kr.toxicity.model.api.tracker.ModelRotator;
import kr.toxicity.model.api.tracker.ModelScaler;
import kr.toxicity.model.api.tracker.TrackerUpdateAction;
import kr.toxicity.model.api.util.function.BonePredicate;
import kr.toxicity.model.api.bukkit.platform.BukkitAdapter;
import org.jetbrains.annotations.NotNull;
import org.bukkit.entity.Player;
import pandastic.studio.models.api.render.PoseSink;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.bettermodel.render.TrackerPoseSink;
import pandastic.studio.models.internal.binding.RenderBinding;
import pandastic.studio.models.internal.render.RenderSettingsSource;

import java.util.Objects;
import java.util.Set;

/**
 * A live BetterModel tracker and the sink writing poses onto it.
 *
 * <p>The adapter on the far side of the {@link RenderBinding} seam, and deliberately a class that cannot
 * be exercised without a server: {@code Tracker} is a sealed class permitting only the renderer's own two
 * subclasses, so an instance of it is not constructible in a test. Everything with a decision in it
 * therefore lives on the other side of the seam, in {@code integrated-models-internal}, and what is left
 * here is delegation.
 *
 * <h2>Detach and close are not the same call</h2>
 * The renderer offers no way to remove a frame handler once registered, so a sink stops emitting by
 * refusing to rather than by being unhooked — which is what {@link TrackerPoseSink#detach()} does, and
 * why "stop writing" is cheap, thread-free and separable from "release the tracker".
 *
 * <p>{@link #close()} is neither of those: it despawns the renderer's displays and removes whatever real
 * entities it created for hitboxes. It is latched on the renderer's side, so calling it twice is free —
 * but it is world mutation, which is why the binding layer routes it through its own anchor rather than
 * calling it whenever it feels like it.
 */
public final class TrackerRenderBinding implements RenderBinding {

    private final @NotNull Tracker tracker;
    private final @NotNull TrackerPoseSink sink;

    private TrackerRenderBinding(@NotNull Tracker tracker, @NotNull TrackerPoseSink sink) {
        this.tracker = tracker;
        this.sink = sink;
    }

    /**
     * Binds {@code rig} to {@code tracker}, taking ownership of the tracker.
     *
     * <p>Takes ownership in the strong sense: if the bind fails, the tracker is closed here rather than
     * handed back to the caller. A tracker that is spawned but cannot be driven is a model standing in
     * the world that nothing holds a reference to, so nothing would ever close it — and the bind failing
     * is the expected outcome of a rig whose bone names have gone stale, which is the common case rather
     * than the exotic one.
     *
     * @param settings where the sink reads its dirty epsilon from, once per emission
     * @throws IllegalStateException if the tracker renders a different model than the rig names, or any
     *                               bone is missing, ambiguous, or has no display to drive — with the
     *                               complete list of names in the message
     */
    public static @NotNull TrackerRenderBinding bind(
            @NotNull Rig rig,
            @NotNull Tracker tracker,
            @NotNull RenderSettingsSource settings
    ) {
        Objects.requireNonNull(rig, "rig");
        Objects.requireNonNull(tracker, "tracker");
        Objects.requireNonNull(settings, "settings");
        try {
            return new TrackerRenderBinding(tracker, TrackerPoseSink.bind(rig, tracker, settings));
        } catch (final RuntimeException | Error failure) {
            tracker.close();
            throw failure;
        }
    }

    @Override
    public @NotNull PoseSink sink() {
        return this.sink;
    }

    @Override
    public void detach() {
        this.sink.detach();
    }

    @Override
    public void close() {
        // Detached first even though the caller already has: this method is public and the ordering is
        // the whole point of it. The renderer latches its own close, so the second call is a no-op.
        this.sink.detach();
        this.tracker.close();
    }

    @Override
    public boolean isClosed() {
        return this.tracker.isClosed();
    }

    @Override
    public void setScale(float scale) {
        if (!Float.isFinite(scale) || scale <= 0F) {
            throw new IllegalArgumentException("scale must be finite and greater than zero");
        }
        this.tracker.scaler(ModelScaler.entity().multiply(scale));
        // Both halves, and both are needed. The scaler is what the renderer's own pass and its hitbox
        // read; the sink's multiplier is what OUR emission reads. Setting only the scaler left the
        // renderer applying the new scale and this sink writing its bind-time scale back on the next
        // emission, so the change lasted until our next frame and no longer.
        this.sink.uniformScale(scale);
    }

    /**
     * {@inheritDoc}
     *
     * <h2>Two writes, and the second one is why any pitch this engine computes has ever been seen</h2>
     * {@code Tracker} declares {@code protected ModelRotator rotator = ModelRotator.YAW} and
     * {@code Tracker.rotation()} is {@code rotator.apply(this, rotationSupplier.get())} — so the supplier
     * this method replaces is only half of the path. The other half mapped every rotation through
     * {@code Getter.of(ModelRotation::yaw)}, which is {@code new ModelRotation(0, y)}: the pitch was
     * <strong>set to zero on its way to the wire</strong>, for the whole life of this plugin. Every degree
     * of slope pitch the terrain layer has ever decided, and every degree a consumer ever asked for,
     * reached the client as nothing. {@code ModelRotator.DEFAULT} is the renderer's own as-is rotator
     * ({@code Getter.of(r -> r)}) and restores the component the supplier was already carrying.
     *
     * <h2>Here rather than at bind time, and that ordering is load-bearing</h2>
     * An {@code EntityTracker}'s constructor installs {@code rotation(bodyRotator::bodyRotation)}, whose
     * {@code x} is <strong>{@code entity.pitch()} unclamped</strong> — {@code EntityBodyRotator}'s
     * ±75° clamps are on the head and on the body <em>yaw</em>, not on the pitch. So flipping the rotator
     * in {@link #bind} would start honouring the <em>root entity's own</em> pitch for every model whose
     * rotation this engine never takes over: a vehicle whose terrain response is inert never reaches
     * {@code pushRotation}, and a decoration bound to an entity that looks up would tilt. Pairing the two
     * writes makes that unrepresentable — the rotator is only ever as-is while the supplier is ours.
     *
     * <p>Supplier first, rotator second, which matters for exactly one frame: the renderer's own pool may
     * read {@code rotation()} between the two, and in this order what it sees is the yaw-only reading of
     * <em>our</em> value, which is the behaviour this method has always had. The other order would show
     * the entity's own pitch for that frame. Both fields are plain rather than volatile on the renderer's
     * side, so the visibility guarantee the rotator gets is exactly the one the supplier has always had —
     * no new hazard, and not ours to fix.
     *
     * <p><strong>Only a live client can confirm the repair.</strong> {@code Tracker} is a sealed class
     * permitting the renderer's own two subclasses, so no test in this repository can construct one; the
     * acceptance test is the shipped sled's nose lying along a hillside, which is the one thing that has
     * never been seen.
     */
    @Override
    public void setRotation(float pitchDegrees, float yawDegrees) {
        this.tracker.rotation(() -> new ModelRotation(pitchDegrees, yawDegrees));
        this.tracker.rotator(ModelRotator.DEFAULT);
    }

    /**
     * {@inheritDoc}
     *
     * <p>Goes to the sink and not to the tracker, and that is the whole point of the method existing:
     * {@code ModelRotation} is {@code record ModelRotation(float x, float y)}, so there is no third
     * component to hand {@link #setRotation} and a roll written there would be dropped on the way to the
     * wire. The sink writes per-bone quaternions, which carry roll. The two halves of one attitude
     * therefore leave through different calls and meet on the client; see {@code BodyRoll} for the order
     * they compose in.
     */
    @Override
    public void setBodyRoll(float rollDegrees) {
        this.sink.bodyRoll(rollDegrees);
    }

    /**
     * {@inheritDoc}
     *
     * <p>Goes to the sink for {@link #setBodyRoll}'s reason, one step further: a per-viewer bone
     * transform is a per-bone transform, and the tracker has no per-viewer field to put one in — its own
     * per-player machinery would take the whole of this plugin's pose away from that player, which the
     * sink's own documentation explains. One volatile write; no thread rule of its own.
     */
    @Override
    public void viewerHolds(@NotNull pandastic.studio.models.internal.sim.ViewerBoneHolds holds) {
        this.sink.viewerHolds(holds);
    }

    @Override
    public void setTint(int rgb) {
        this.tracker.update(TrackerUpdateAction.tint(rgb));
    }

    @Override
    public void clearTint() {
        this.tracker.update(TrackerUpdateAction.previousTint());
    }

    @Override
    public void setGlow(boolean glow) {
        this.tracker.update(TrackerUpdateAction.glow(glow));
    }

    @Override
    public void setGlowColor(int rgb) {
        this.tracker.update(TrackerUpdateAction.glowColor(rgb));
    }

    @Override
    public void setGlint(boolean glint) {
        this.tracker.update(TrackerUpdateAction.enchant(glint));
    }

    @Override
    public void setBrightness(int blockLight, int skyLight) {
        this.tracker.update(TrackerUpdateAction.brightness(
                Math.clamp(blockLight, 0, 15),
                Math.clamp(skyLight, 0, 15)));
    }

    @Override
    public void setViewRange(float blocks) {
        if (!Float.isFinite(blocks) || blocks <= 0F) {
            throw new IllegalArgumentException("view range must be finite and greater than zero");
        }
        this.tracker.update(TrackerUpdateAction.viewRange(blocks));
    }

    @Override
    public void setVisible(boolean visible) {
        this.tracker.update(TrackerUpdateAction.togglePart(visible));
    }

    @Override
    public void setBoneVisible(@NotNull String boneName, boolean visible) {
        this.tracker.update(
                TrackerUpdateAction.togglePart(visible),
                BonePredicate.name(boneName).withChildren());
    }

    @Override
    public void setBoneTint(@NotNull String boneName, int rgb) {
        this.tracker.update(
                TrackerUpdateAction.tint(rgb),
                BonePredicate.name(boneName).withChildren());
    }

    /**
     * {@inheritDoc}
     *
     * <h2>NOT IDEMPOTENT, and the renderer's own semantics are why</h2>
     * {@code previousTint()} is the only thing BetterModel offers for this, and it is an
     * <strong>undo</strong> rather than a clear: {@code RenderedBone} carries a {@code tint} and a
     * {@code previousTint} field and the action swaps them. So two clears for one tint put the
     * original colour back, and a clear with nothing to clear swaps in whatever was last held.
     *
     * <p>It was found on a live server. A consumer repeated the clear to work around a lamp that
     * appeared to be sticking; the first call landed, the second undid it, and the part flickered
     * to its resting colour and returned to the tint - which reads as the tint never clearing at
     * all, and sent the search in the wrong direction entirely.
     *
     * <p>A caller that needs an idempotent reset should push the resting colour through
     * {@code setBoneTint}, which is a plain assignment. This is left as it is rather than made
     * idempotent here because the resting colour is the <em>model's</em>, not this layer's:
     * BetterModel keeps it in a private {@code INITIAL_TINT_VALUE}, and inventing a value for it
     * would silently repaint every bone some other plugin had tinted.
     */
    @Override
    public void clearBoneTint(@NotNull String boneName) {
        this.tracker.update(
                TrackerUpdateAction.previousTint(),
                BonePredicate.name(boneName).withChildren());
    }

    @Override
    public void setBoneGlow(@NotNull String boneName, boolean glow) {
        this.tracker.update(
                TrackerUpdateAction.glow(glow),
                BonePredicate.name(boneName).withChildren());
    }

    @Override
    public @NotNull Set<String> animationNames() {
        return Set.copyOf(this.tracker.renderer().animations().keySet());
    }

    @Override
    public boolean playAnimation(@NotNull String animationName, boolean loop) {
        final AnimationModifier modifier = AnimationModifier.builder()
                .type(loop ? AnimationIterator.Type.LOOP : AnimationIterator.Type.PLAY_ONCE)
                .speed(1F)
                .start(1)
                .end(0)
                .build();
        return this.tracker.animate(animationName, modifier);
    }

    /**
     * {@inheritDoc}
     *
     * <p>BetterModel calls the two durations {@code start} and {@code end} and documents them as "lerp-in
     * time" and "lerp-out time", in ticks. They are the renderer's own blend, so the clip layer's
     * configured values go straight through.
     */
    @Override
    public boolean playAnimation(
            @NotNull String animationName,
            boolean loop,
            int blendInTicks,
            int blendOutTicks
    ) {
        final AnimationModifier modifier = AnimationModifier.builder()
                .type(loop ? AnimationIterator.Type.LOOP : AnimationIterator.Type.PLAY_ONCE)
                .speed(1F)
                .start(Math.max(0, blendInTicks))
                .end(Math.max(0, blendOutTicks))
                .build();
        return this.tracker.animate(animationName, modifier);
    }

    @Override
    public boolean stopAnimation(@NotNull String animationName) {
        return this.tracker.stopAnimation(animationName);
    }

    @Override
    public boolean replaceAnimation(@NotNull String targetAnimation, @NotNull String newAnimation) {
        final AnimationModifier modifier = AnimationModifier.builder()
                .type(AnimationIterator.Type.LOOP)
                .speed(1F)
                .start(1)
                .end(0)
                .build();
        return this.tracker.replace(targetAnimation, newAnimation, modifier);
    }


    @Override
    public boolean hide(@NotNull Player player) {
        return this.tracker.hide(BukkitAdapter.adapt(player));
    }

    @Override
    public boolean show(@NotNull Player player) {
        return this.tracker.show(BukkitAdapter.adapt(player));
    }

    /** The tracker, for a caller that needs to decorate the model it is already driving. */
    public @NotNull Tracker tracker() {
        return this.tracker;
    }

    @Override
    public @NotNull String toString() {
        return "TrackerRenderBinding[" + this.tracker.name() + ", closed=" + isClosed()
                + ", emitting=" + this.sink.isActive() + "]";
    }
}
