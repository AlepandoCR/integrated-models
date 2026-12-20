package pandastic.studio.models.internal.animation;

import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.animation.PoseAnimationBounds;

/**
 * Everything {@link PoseAnimationLoader} needs from configuration in order to <em>read</em> a file, as one
 * immutable snapshot.
 *
 * <p>A value rather than a source, for {@link pandastic.studio.models.internal.rig.RigLoadSettings}' reason:
 * a load is a single bounded operation, so taking the snapshot once at the entry point means one file is
 * never read half against one set of ceilings and half against another. A caller reloading animations after
 * a configuration reload simply loads them again with the new snapshot.
 *
 * <h2>What is deliberately not in here</h2>
 * The emission rate and the rig. Both are inputs to {@link AnimationCheckContext} instead, because neither
 * is a fact about the file: the rate is the operator's and the rig is another document, so every check that
 * depends on them has to be re-evaluated on a reload rather than frozen at load. That is the same reason
 * {@code TrackerPoseSink.accept} resolves its ownership pair per pass instead of capturing it at bind.
 *
 * @param bounds        the ceilings every loaded animation is built within
 * @param blendInTicks  the ramp an animation inherits when it declares none, from {@code animation.yml}
 * @param blendOutTicks the same for the ramp down. Longer than the ramp up by default, because the
 *                      hand-off is the visible half: a {@code replace} track fades to the gait's own live
 *                      angle, and the gait is moving while it does
 */
public record AnimationLoadSettings(
        @NotNull PoseAnimationBounds bounds,
        int blendInTicks,
        int blendOutTicks
) {

    public AnimationLoadSettings {
        requireRamp("blendInTicks", blendInTicks);
        requireRamp("blendOutTicks", blendOutTicks);
    }

    private static void requireRamp(@NotNull String key, int ticks) {
        if (ticks < 0) {
            throw new IllegalArgumentException(
                    key + " is a number of ticks at or above zero but was " + ticks);
        }
    }
}
