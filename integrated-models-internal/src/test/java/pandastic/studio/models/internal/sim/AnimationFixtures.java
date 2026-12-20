package pandastic.studio.models.internal.sim;

import pandastic.studio.models.api.animation.BlendMode;
import pandastic.studio.models.api.animation.Easing;
import pandastic.studio.models.api.animation.Keyframe;
import pandastic.studio.models.api.animation.PoseAnimation;
import pandastic.studio.models.api.animation.PoseAnimationBounds;
import pandastic.studio.models.api.animation.PoseChannel;
import pandastic.studio.models.api.animation.PoseTrack;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * The animations the stage tests are built from.
 *
 * <p>Hand-built rather than loaded: this package is about the stage's arithmetic and its position in the
 * step, so a file would put a parser between the assertion and the thing being asserted. The loader has its
 * own suites, and the agreement between the loader and {@code tools/pose-animation} has its own fixture.
 */
final class AnimationFixtures {

    /**
     * The shipped ceilings.
     *
     * <p>Stock, deliberately, and the opposite of {@code SimFixtures}' rule: these three bound what a file
     * may <em>say</em> and nothing here reads them to decide how a bone moves, so an unusual value would
     * only make the fixtures harder to read. The one bound anything in this package actually consults is the
     * concurrency ceiling, and the test about it supplies its own.
     */
    static final PoseAnimationBounds BOUNDS = new PoseAnimationBounds(64, 128, 8, 8);

    private AnimationFixtures() {
    }

    /**
     * How long a {@link #pose} holds for.
     *
     * <p>Long enough that no test about layering or blend modes reaches an ending it did not ask about, and
     * short enough to read. A pose has to declare <em>some</em> duration: the api refuses an animation whose
     * every keyframe is at {@code t: 0} and which declares none, because that is a pose rather than a motion
     * and holding the bone is what expresses it.
     */
    static final int HELD_TICKS = 20;

    /** A builder for an animation called {@code name} written against the rig called {@code rig}. */
    static PoseAnimation.Builder animation(String name, String rig) {
        return PoseAnimation.builder(name, rig, BOUNDS);
    }

    /** A builder for a static pose, held for {@link #HELD_TICKS}. */
    static PoseAnimation.Builder pose(String name, String rig) {
        return animation(name, rig).duration(HELD_TICKS);
    }

    /** A rotation keyframe with a linear approach. */
    static Keyframe.Vector at(int tick, float pitch, float yaw, float roll) {
        return new Keyframe.Vector(tick, Easing.LINEAR, pitch, yaw, roll);
    }

    /** A rotation keyframe with a chosen approach. */
    static Keyframe.Vector at(int tick, Easing easing, float pitch, float yaw, float roll) {
        return new Keyframe.Vector(tick, easing, pitch, yaw, roll);
    }

    /** A rotate track on {@code bone}. */
    static PoseTrack rotate(String bone, BlendMode blend, Keyframe.Vector... keyframes) {
        return track(bone, blend, PoseChannel.ROTATE, List.of(keyframes));
    }

    /** A stepped track on {@code bone}, in whichever of the two boolean channels. */
    static PoseTrack flags(String bone, PoseChannel channel, Keyframe.Flag... keyframes) {
        return track(bone, BlendMode.ADD, channel, List.of(keyframes));
    }

    /** A track carrying two channels, which is what makes "the rotation moves and the glow does not" real. */
    static PoseTrack rotateAndFlags(
            String bone,
            BlendMode blend,
            List<Keyframe> rotation,
            PoseChannel channel,
            List<Keyframe> flags
    ) {
        final Map<PoseChannel, List<Keyframe>> channels = new EnumMap<>(PoseChannel.class);
        channels.put(PoseChannel.ROTATE, rotation);
        channels.put(channel, flags);
        return new PoseTrack(bone, blend, channels);
    }

    private static PoseTrack track(
            String bone,
            BlendMode blend,
            PoseChannel channel,
            List<Keyframe> keyframes
    ) {
        final Map<PoseChannel, List<Keyframe>> channels = new EnumMap<>(PoseChannel.class);
        channels.put(channel, keyframes);
        return new PoseTrack(bone, blend, channels);
    }

    /**
     * A one-shot that takes {@code bone} from zero to {@code degrees} of pitch over {@code ticks}, with no
     * ramps at either end.
     *
     * <p>No ramps because a test about sampling must not have a blend weight multiplying the figure it is
     * asserting; the tests about the ramps declare them explicitly.
     */
    static PoseAnimation sweep(String name, String rig, String bone, int ticks, float degrees) {
        return animation(name, rig)
                .track(rotate(bone, BlendMode.ADD, at(0, 0F, 0F, 0F), at(ticks, degrees, 0F, 0F)))
                .build();
    }

    /** Records every transition a stage sends, with its value, in order. */
    static final class RecordingBoneStates implements BoneStateSink {

        private final List<String> calls = new ArrayList<>();

        @Override
        public void setBoneGlow(String bone, boolean glow) {
            this.calls.add("glow(" + bone + "," + glow + ")");
        }

        @Override
        public void setBoneVisible(String bone, boolean visible) {
            this.calls.add("visible(" + bone + "," + visible + ")");
        }

        /**
         * Every call, with its argument rendered in.
         *
         * <p>The argument is part of the entry on purpose: a stub that recorded only the method name would
         * pass a regression in which the stage sent {@code true} where it computed {@code false}, which is
         * exactly the gap the glow phase of this project closed in the appearance doubles.
         */
        List<String> calls() {
            return this.calls;
        }

        void clear() {
            this.calls.clear();
        }
    }
}
