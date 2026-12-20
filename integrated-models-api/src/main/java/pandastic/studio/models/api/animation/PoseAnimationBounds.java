package pandastic.studio.models.api.animation;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.render.EmissionCadence;

/**
 * The limits a {@link PoseAnimation} is built within, and the budget a model's live animations share.
 *
 * <h2>Three of the four are input-sanity ceilings; one is a per-step cost</h2>
 * {@link #maxTracksPerAnimation()} and {@link #maxKeyframesPerChannel()} bound <em>what a file may say</em>
 * and nothing reads them to decide how a bone moves, which is the fourth legitimate-literal category in
 * this project's own sense — they exist to catch a generated file and a misplaced digit.
 * {@link #maxBoneStateTransitionsPerSecond()} is the same shape with a sharper consequence, since a
 * stepped transition is one dispatch onto the owner's region thread plus one renderer metadata update.
 * {@link #maxConcurrentAnimations()} is the one that bounds real per-step work: the stage walks every live
 * animation's every track every step, so that figure times the track ceiling is the step's worst case.
 *
 * <h2>The transition rate is refused at load, never throttled at runtime</h2>
 * A throttle silently drops an author's glow and leaves them with a file that means something it does not
 * do; a load-time refusal names the file. It is checkable at load precisely because it is a
 * <strong>static property of the text</strong> — a transition count divided by a duration — which is the
 * {@code maxDriftTurnMultiplier} shape, <em>"a profile asking for more is refused by name"</em>.
 *
 * @param maxTracksPerAnimation         how many bones one animation may name
 * @param maxKeyframesPerChannel        how many keyframes one channel of one track may carry
 * @param maxConcurrentAnimations       how many animations may be live on one model at once
 * @param maxBoneStateTransitionsPerSecond how often, averaged over its own duration, one animation may
 *                                      change a stepped channel. Averaged rather than peak because the
 *                                      cost being bounded is a sustained one and because a peak would
 *                                      refuse a legitimate two-frame flash
 */
public record PoseAnimationBounds(
        int maxTracksPerAnimation,
        int maxKeyframesPerChannel,
        int maxConcurrentAnimations,
        int maxBoneStateTransitionsPerSecond
) {

    /**
     * Server ticks in one second, which is what converts a duration in ticks into the rate this type
     * bounds.
     *
     * <p>Taken from {@link EmissionCadence#CLIENT_TICK_HZ} rather than written again, because the two are
     * the same fact — the tick the client consumes its pending-update flags on — and a second copy of a
     * protocol constant is how two layers come to disagree about one.
     */
    public static final int TICKS_PER_SECOND = EmissionCadence.CLIENT_TICK_HZ;

    public PoseAnimationBounds {
        requireAtLeastOne("maxTracksPerAnimation", maxTracksPerAnimation);
        requireAtLeastOne("maxKeyframesPerChannel", maxKeyframesPerChannel);
        requireAtLeastOne("maxConcurrentAnimations", maxConcurrentAnimations);
        if (maxBoneStateTransitionsPerSecond < 0) {
            // Zero is legal and means "no stepped channel may change", which is a coherent thing for an
            // operator to want; a negative is not a stricter version of that, it is a ceiling no file can
            // satisfy including one with no stepped channel at all.
            throw new IllegalArgumentException("maxBoneStateTransitionsPerSecond must be at or above 0"
                    + " but was " + maxBoneStateTransitionsPerSecond);
        }
    }

    /**
     * How often, per second, an animation of {@code durationTicks} changing a stepped channel
     * {@code transitions} times would ask the renderer for a metadata update.
     *
     * <p>Declared here rather than in the loader so that the figure a diagnostic quotes and the figure the
     * refusal is computed from are the same expression. The duration is the animation's own, not the
     * emission interval: an attack that fires four transitions in 44 ticks is asking for 1.8 a second,
     * however often it is played.
     *
     * @param transitions  how many times a stepped channel changes value across the whole animation
     * @param durationTicks the animation's duration, which is at least one tick
     * @return the average rate, in transitions per second
     */
    @Contract(pure = true)
    public static float transitionsPerSecond(int transitions, int durationTicks) {
        if (durationTicks < 1) {
            throw new IllegalArgumentException(
                    "An animation lasts at least one tick, so a rate over " + durationTicks
                            + " ticks is not a rate");
        }
        return (float) transitions * TICKS_PER_SECOND / (float) durationTicks;
    }

    /**
     * Whether an animation of {@code durationTicks} may change a stepped channel {@code transitions} times.
     *
     * @param transitions   how many transitions the file declares in total
     * @param durationTicks the animation's duration
     * @return {@code true} when the average rate is within {@link #maxBoneStateTransitionsPerSecond()}
     */
    @Contract(pure = true)
    public boolean permitsTransitions(int transitions, int durationTicks) {
        return transitionsPerSecond(transitions, durationTicks)
                <= (float) this.maxBoneStateTransitionsPerSecond;
    }

    private static void requireAtLeastOne(@NotNull String key, int value) {
        if (value < 1) {
            throw new IllegalArgumentException(key + " must be at least 1 but was " + value);
        }
    }
}
