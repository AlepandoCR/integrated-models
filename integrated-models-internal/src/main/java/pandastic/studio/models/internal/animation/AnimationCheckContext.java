package pandastic.studio.models.internal.animation;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.render.EmissionCadence;
import pandastic.studio.models.api.rig.AnimationOwnership;
import pandastic.studio.models.api.rig.Rig;

/**
 * What the checks that are <strong>not</strong> facts about the file need in order to run.
 *
 * <h2>Why these are separate from reading at all</h2>
 * Reading an animation is a pure function of its text. Everything in here is not: the emission rate is the
 * operator's, the rig is another document, and the ownership policy is either the rig's own or
 * {@code render.yml}'s. So every check that depends on one of them has to be re-evaluated on
 * <strong>every reload</strong> rather than frozen into the animation at load time — the same reason
 * {@code TrackerPoseSink.accept} resolves its ownership pair per pass instead of capturing it at bind.
 * Splitting the two means a reload of {@code render.yml} can change what the loader says about a file
 * whose text has not moved, which is the honest behaviour.
 *
 * @param emissionHz         pose updates per second, from {@code render.yml}. What decides whether a
 *                           segment is long enough to be sampled more than once
 * @param rig                the rig the animation names, if it has been loaded. {@code null} is a legal
 *                           and common state — animations are readable long before the renderer has its
 *                           assets, and the rig-dependent checks are simply skipped
 * @param animationOwnership the policy in force for {@code rig}: its own if it declares one, otherwise
 *                           {@code render.yml}'s. Resolved by the caller rather than here, because this
 *                           type must not have to know which of the two sources answered
 */
public record AnimationCheckContext(
        int emissionHz,
        @Nullable Rig rig,
        @NotNull AnimationOwnership animationOwnership
) {

    public AnimationCheckContext {
        if (emissionHz < 1 || emissionHz > EmissionCadence.CLIENT_TICK_HZ) {
            throw new IllegalArgumentException("An emission rate is within 1.."
                    + EmissionCadence.CLIENT_TICK_HZ + " Hz but was " + emissionHz
                    + "; the configuration validator refuses the same value, so reaching this means a"
                    + " caller assembled a context by hand");
        }
    }

    /**
     * How many client ticks pass between two pose emissions.
     *
     * <p>Derived, never chosen, and derived with <strong>integer</strong> division because that is exactly
     * what {@link EmissionCadence#of} does: the interpolation window is a whole number of ticks, so the
     * interval the client actually experiences is a whole number too. A segment shorter than this is
     * sampled at most once and therefore reaches the client as a step whatever its easing says.
     *
     * @return the interval, in client ticks, at least one
     */
    @Contract(pure = true)
    public int emissionIntervalTicks() {
        return Math.max(1, EmissionCadence.CLIENT_TICK_HZ / this.emissionHz);
    }

    /**
     * A context with no rig, for a caller that has only the operator's rate.
     *
     * <p>Which is every caller that reads {@code animations/} before {@code rigs/}, and every test about
     * the rate-dependent checks alone. The ownership policy is immaterial with no rig to apply it to, so it
     * takes the server-wide default's own value.
     *
     * @param emissionHz pose updates per second
     * @return the context
     */
    @Contract(value = "_ -> new", pure = true)
    public static @NotNull AnimationCheckContext withoutRig(int emissionHz) {
        return new AnimationCheckContext(emissionHz, null, AnimationOwnership.RENDERER);
    }
}
