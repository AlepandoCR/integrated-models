package pandastic.studio.models.internal.animation;

import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.animation.Keyframe;
import pandastic.studio.models.api.animation.PoseAnimation;
import pandastic.studio.models.api.animation.PoseChannel;
import pandastic.studio.models.api.animation.PoseTrack;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Renders a loaded animation as the canonical text {@code tools/pose-animation/lib/dump.js} renders it.
 *
 * <h2>This is a test device and lives in the test source set on purpose</h2>
 * Nothing the plugin ships needs this format. What needs it is the exit criterion of this whole phase, from
 * {@code docs/pose-animations.md} § 12: the Java loader and the visualiser have to agree,
 * <strong>keyframe for keyframe</strong>, on both shipped examples. An agreement nobody can run is a claim,
 * so it is pinned as a committed fixture produced by the tool and compared against the text this class
 * produces from the same YAML.
 *
 * <p>Three properties make the comparison mean something, and all three are mirrored in the tool's own
 * header:
 *
 * <ol>
 *   <li><strong>Only read state appears.</strong> No evaluated sample, no blend weight, no diagnostic prose.
 *       Those are where two implementations are allowed to differ in wording, and where a float would have to
 *       survive two different arithmetics to compare equal.</li>
 *   <li><strong>The order is canonical.</strong> Tracks in file order, channels in {@link PoseChannel}
 *       declaration order rather than in the order the file wrote them.</li>
 *   <li><strong>Floats print to a fixed six decimals.</strong> Every value here is a literal the author
 *       typed or a neutral fill, so nothing arrives having been computed — which is what makes a textual
 *       comparison of floats legitimate rather than brittle. {@code -0} is normalised to {@code 0}, because
 *       Java's formatter prints the sign and JavaScript's {@code toFixed} does not.</li>
 * </ol>
 */
final class PoseAnimationDump {

    /** Decimal places every float is printed to; see the class documentation. */
    private static final int DECIMALS = 6;

    private PoseAnimationDump() {
    }

    /**
     * The animation as canonical text, newline-terminated.
     *
     * @param animation the animation
     * @return the dump
     */
    static @NotNull String of(@NotNull PoseAnimation animation) {
        final StringBuilder dumped = new StringBuilder();
        line(dumped, "animation " + animation.getName());
        line(dumped, "rig " + animation.rigName());
        line(dumped, "model " + (animation.modelId() == null ? "-" : animation.modelId()));
        line(dumped, "duration " + animation.durationTicks());
        line(dumped, "last-keyframe " + animation.lastKeyframeTick());
        line(dumped, "loop " + animation.isLooping());
        line(dumped, "priority " + animation.priority());
        line(dumped, "blend-in " + animation.blendInTicks());
        line(dumped, "blend-out " + animation.blendOutTicks());
        line(dumped, "transitions " + animation.boneStateTransitionCount());
        line(dumped, "tracks " + animation.trackCount());

        for (final PoseTrack track : animation.tracks()) {
            line(dumped, "  track " + track.boneName() + " blend=" + track.blend().key()
                    + " channels=" + track.channels().size());
            for (final Map.Entry<PoseChannel, List<Keyframe>> entry : track.channels().entrySet()) {
                final PoseChannel channel = entry.getKey();
                final List<Keyframe> keyframes = entry.getValue();
                line(dumped, "    channel " + channel.key()
                        + (channel.isStepped() ? " stepped" : " continuous")
                        + " keyframes=" + keyframes.size());
                for (final Keyframe keyframe : keyframes) {
                    line(dumped, "      key " + render(keyframe));
                }
            }
        }
        return dumped.toString();
    }

    /** One keyframe, in the shape its channel declares. */
    private static @NotNull String render(@NotNull Keyframe keyframe) {
        return switch (keyframe) {
            case Keyframe.Vector vector -> "t=" + vector.tick() + " ease=" + vector.easing().key()
                    + " value=" + number(vector.x()) + "," + number(vector.y()) + ","
                    + number(vector.z());
            case Keyframe.Flag flag -> "t=" + flag.tick() + " value=" + flag.value();
            case Keyframe.Tint tint -> "t=" + tint.tick() + " value=" + tint.format();
        };
    }

    private static @NotNull String number(float value) {
        // Normalised so that -0 prints as 0: Java's formatter keeps the sign and JavaScript's toFixed does
        // not, and no author writes a negative zero deliberately.
        return String.format(Locale.ROOT, "%." + DECIMALS + "f", value == 0F ? 0F : value);
    }

    private static void line(@NotNull StringBuilder dumped, @NotNull String text) {
        dumped.append(text).append('\n');
    }
}
