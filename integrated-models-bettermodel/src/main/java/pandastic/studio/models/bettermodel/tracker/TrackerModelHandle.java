package pandastic.studio.models.bettermodel.tracker;

import kr.toxicity.model.api.BetterModel;
import kr.toxicity.model.api.animation.AnimationModifier;
import kr.toxicity.model.api.platform.PlatformBillboard;
import kr.toxicity.model.api.tracker.EntityTracker;
import kr.toxicity.model.api.tracker.ModelRotation;
import kr.toxicity.model.api.tracker.ModelRotator;
import kr.toxicity.model.api.tracker.ModelScaler;
import kr.toxicity.model.api.tracker.TrackerUpdateAction;
import kr.toxicity.model.api.util.function.BonePredicate;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.model.component.animation.AnimationMetadata;
import pandastic.studio.models.internal.spi.ModelHandle;

import java.util.Objects;

/**
 * A live BetterModel entity tracker, as a {@link ModelHandle}.
 *
 * <p>The adapter the component API drives, and deliberately a class that cannot be exercised without a
 * server: {@code EntityTracker} is one of the two subclasses {@code Tracker} permits, so one is not
 * constructible in a test. Everything with a decision in it therefore lives on the other side of the
 * seam — in {@code ModelImpl}, {@code ModelDecoratorImpl} and {@code ModelAnimatorImpl} — and what is
 * left here is twenty-two translations with no branch in them but the one {@link #playAnimation} needs.
 *
 * <h2>Two conventions that differ from the rig pipeline's, on purpose</h2>
 * {@link #setScale(float)} uses {@code ModelScaler.value(scale)} and
 * {@link TrackerRenderBinding#setScale(float)} uses {@code ModelScaler.entity().multiply(scale)}. The
 * first replaces whatever the entity's scale attribute would have contributed; the second composes with
 * it. Likewise the brightness here is passed through and the rig pipeline's is clamped to the protocol's
 * range. Both differences are the behaviour each path has always had, and
 * {@link ModelHandle} says why they are not reconciled.
 *
 * <h2>Threading</h2>
 * Every method touches renderer state belonging to one entity, and every caller is on the thread that
 * owns that entity — {@code ModelImpl} schedules its own work on the entity's own {@code EntityScheduler},
 * which is what makes that true on Folia. Nothing here checks it, because the check belongs where the
 * dispatch decision is made.
 */
public final class TrackerModelHandle implements ModelHandle {

    private final @NotNull EntityTracker tracker;

    /** @param tracker the live tracker rendering the model; this handle does not own its creation */
    public TrackerModelHandle(@NotNull EntityTracker tracker) {
        this.tracker = Objects.requireNonNull(tracker, "tracker");
    }

    @Override
    public void close() {
        this.tracker.close();
    }

    @Override
    public boolean isClosed() {
        return this.tracker.isClosed();
    }

    /**
     * {@inheritDoc}
     *
     * <p>Through the renderer's own channel lookup rather than by adapting the Bukkit player: a renderer
     * only knows a player whose connection it saw, and asking it is how a player it never saw becomes a
     * {@code false} rather than a null dereference.
     */
    @Override
    public boolean hide(@NotNull Player player) {
        Objects.requireNonNull(player, "player");
        return BetterModel.player(player.getUniqueId())
                .map(channelHandler -> this.tracker.hide(channelHandler.player()))
                .orElse(false);
    }

    @Override
    public boolean show(@NotNull Player player) {
        Objects.requireNonNull(player, "player");
        return BetterModel.player(player.getUniqueId())
                .map(channelHandler -> this.tracker.show(channelHandler.player()))
                .orElse(false);
    }

    @Override
    public void setScale(float scale) {
        this.tracker.scaler(ModelScaler.value(scale));
    }

    @Override
    public void setDamageTint(int rgb) {
        this.tracker.damageTintValue(rgb);
    }

    @Override
    public void setGlowColor(int rgb) {
        this.tracker.update(TrackerUpdateAction.glowColor(rgb));
    }

    @Override
    public void setGlowing(boolean glowing) {
        this.tracker.update(TrackerUpdateAction.glow(glowing));
    }

    @Override
    public void setEnchantmentGlint(boolean enchanted) {
        this.tracker.update(TrackerUpdateAction.enchant(enchanted));
    }

    @Override
    public void setBillboard(@NotNull Display.Billboard billboard) {
        final var platformBillboard = switch (billboard) {
            case Display.Billboard.FIXED -> PlatformBillboard.FIXED;
            case Display.Billboard.VERTICAL -> PlatformBillboard.VERTICAL;
            case Display.Billboard.HORIZONTAL -> PlatformBillboard.HORIZONTAL;
            case Display.Billboard.CENTER -> PlatformBillboard.CENTER;
        };

        this.tracker.update(TrackerUpdateAction.billboard(platformBillboard));
    }

    @Override
    public void setBrightness(int blockLightLevel, int skyLightLevel) {
        this.tracker.update(TrackerUpdateAction.brightness(blockLightLevel, skyLightLevel));
    }

    @Override
    public void setViewRange(float viewRange) {
        this.tracker.update(TrackerUpdateAction.viewRange(viewRange));
    }

    @Override
    public void setTint(int rgb) {
        this.tracker.update(TrackerUpdateAction.tint(rgb));
    }

    /**
     * {@inheritDoc}
     *
     * <p>{@code previousTint()} is the only thing BetterModel offers, and it swaps a bone's {@code tint}
     * and {@code previousTint} fields rather than resetting either — see
     * {@link TrackerRenderBinding#clearBoneTint} for the full account and for how that one reached a live
     * server. The two paths deliberately behave the same way here; a difference between them would be a
     * second contract nobody could discover.
     */
    @Override
    public void clearTint() {
        this.tracker.update(TrackerUpdateAction.previousTint());
    }

    @Override
    public void setVisible(boolean visible) {
        this.tracker.update(TrackerUpdateAction.togglePart(visible));
    }

    @Override
    public void setBoneVisible(@NotNull String boneName, boolean visible) {
        Objects.requireNonNull(boneName, "boneName");
        this.tracker.update(
                TrackerUpdateAction.togglePart(visible),
                BonePredicate.name(boneName).withChildren());
    }

    @Override
    public void setBoneTint(@NotNull String boneName, int rgb) {
        Objects.requireNonNull(boneName, "boneName");
        this.tracker.update(
                TrackerUpdateAction.tint(rgb),
                BonePredicate.name(boneName).withChildren());
    }

    /** {@inheritDoc} <p>{@link #clearTint()}'s undo semantics, per bone. See there. */
    @Override
    public void clearBoneTint(@NotNull String boneName) {
        Objects.requireNonNull(boneName, "boneName");
        this.tracker.update(
                TrackerUpdateAction.previousTint(),
                BonePredicate.name(boneName).withChildren());
    }

    /**
     * {@inheritDoc}
     *
     * <p>{@code TrackerUpdateAction.glow(false)} is {@code Glow.FALSE}, whose {@code test} is
     * {@code bone.applyAtDisplay(predicate, display -> display.glow(false))} — a plain assignment that
     * arms {@code forceUpdate(true)} exactly as {@code Glow.TRUE} does. So one call takes an outline off
     * however many turned it on, which is the opposite of the tint two methods up.
     *
     * <p>{@code withChildren()} because a lamp is usually a parent of the geometry that lights up, and
     * because it is what the rig pipeline's namesake does: a consumer switching between the two paths
     * must not get a different subtree.
     */
    @Override
    public void setBoneGlowing(@NotNull String boneName, boolean glowing) {
        Objects.requireNonNull(boneName, "boneName");
        this.tracker.update(
                TrackerUpdateAction.glow(glowing),
                BonePredicate.name(boneName).withChildren());
    }

    /**
     * {@inheritDoc}
     *
     * <h2>The rotator goes with the supplier, for {@link TrackerRenderBinding#setRotation}'s reason</h2>
     * A tracker's default {@code ModelRotator.YAW} maps every rotation through
     * {@code new ModelRotation(0, y)}, so the pitch a caller supplies here was discarded on its way to
     * the wire exactly as it was on the rig pipeline's path. That argument is written out once, on
     * {@link TrackerRenderBinding#setRotation}; this is the same two writes in the same order.
     *
     * <h2>Widened deliberately, and the blast radius is one method rather than every model</h2>
     * Nothing in this engine ever hands the component API a pitch today — a creature or a decoration only
     * ever receives a yaw — so this changes no model this build produces. What it changes is what the
     * <em>published</em> {@code Model.setRotation(pitch, yaw)} means: before, a consumer passing a pitch
     * got silence, which is the shape this project refuses. Confined to this method rather than set when
     * the handle is built, because until a caller replaces the supplier the tracker's own is
     * {@code EntityBodyRotator}, whose {@code x} is the entity's unclamped pitch — so an as-is rotator
     * installed at construction would tilt every model in the component API with the entity under it.
     */
    @Override
    public void setRotation(float pitchDegrees, float yawDegrees) {
        this.tracker.rotation(() -> new ModelRotation(pitchDegrees, yawDegrees));
        this.tracker.rotator(ModelRotator.DEFAULT);
    }

    /**
     * {@inheritDoc}
     *
     * <p>Four requests, four of the renderer's own overloads, chosen the way the component API has always
     * chosen them: no metadata and no callback is the bare {@code animate}; a callback with no metadata
     * pairs it with {@code AnimationModifier.DEFAULT}, because the overload that takes a callback has no
     * form without a modifier.
     */
    @Override
    public boolean playAnimation(
            @NotNull String animationId,
            @Nullable AnimationMetadata metadata,
            @Nullable Runnable onEnd
    ) {
        Objects.requireNonNull(animationId, "animationId");
        if (onEnd == null) {
            return metadata == null
                    ? this.tracker.animate(animationId)
                    : this.tracker.animate(animationId, AnimationModifiers.of(metadata));
        }
        final AnimationModifier modifier = metadata == null
                ? AnimationModifier.DEFAULT
                : AnimationModifiers.of(metadata);
        return this.tracker.animate(animationId, modifier, onEnd);
    }

    @Override
    public boolean stopAnimation(@NotNull String animationId) {
        Objects.requireNonNull(animationId, "animationId");
        return this.tracker.stopAnimation(animationId);
    }

    @Override
    public @NotNull String toString() {
        return "TrackerModelHandle[" + this.tracker.name() + ", closed=" + isClosed() + "]";
    }
}
