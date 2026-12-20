package pandastic.studio.models.api.animation;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * How a track's {@code rotate} channel combines with the base pose.
 *
 * <h2>It governs the rotate channel and nothing else</h2>
 * A {@code scale} is a multiplier on the bone's bind scale and nothing else writes that multiplier, so
 * {@link #ADD} and {@link #REPLACE} would be the same operation there; the stepped channels are not
 * angles at all. A track that declares {@link #REPLACE} with no rotate channel therefore gets a warning
 * from the loader, because the mode it asked for reaches nothing.
 *
 * <h2>{@link #ADD} is the default because its mistake points at itself</h2>
 * The wrong choice is silent either way, so the tie-break is which failure is diagnosable. A wrong
 * {@code add} reads as "the motion is offset from where I drew it", which is visible on a model and
 * obvious in a plot. A wrong {@code replace} reads as "the gait silently stopped on this limb", which
 * looks like a defect in the walk cycle rather than in the animation. Default to the one that accuses
 * the animation.
 *
 * <p>Because the two are indistinguishable from the file alone, the loader also <em>names the bones at
 * risk</em>: a rotate track on a bone the rig's gait drives gets a diagnostic quoting the role and both
 * modes, in whichever direction looks suspicious. It cannot tell an overlay from a pose; the author can.
 *
 * @see PoseTrack#blend()
 */
public enum BlendMode {

    /**
     * {@code pose[bone] += weight · value} — an overlay that rides on top of whatever else wrote the
     * bone. Right for a breath, a lean, a flinch, a twitch.
     */
    ADD("add"),

    /**
     * {@code pose[bone] = lerp(pose[bone], value, weight)} — the animation owns the bone's pose while it
     * plays, so the stride on that limb stops and the authored angle is the angle. Right for an attack or
     * a gesture.
     *
     * <p>This is the mode that makes the stage's position in the step load-bearing: locomotion writes
     * <strong>absolutely</strong>, so only a layer running after it can take a bone away from the gait at
     * all. It is also why a one-shot's own tail is faded rather than ending at its last keyframe — what a
     * {@code replace} track hands back to on retirement is the base pose, and the gait is not at zero.
     */
    REPLACE("replace");

    /** How many modes there are, for a caller sizing an array. */
    public static final int COUNT = values().length;

    private final @NotNull String key;

    BlendMode(@NotNull String key) {
        this.key = key;
    }

    /**
     * The spelling a file uses.
     *
     * @return the key, lower-cased
     */
    public @NotNull String key() {
        return this.key;
    }

    /**
     * Whether this mode takes the bone away from whatever wrote it first.
     *
     * @return {@code true} for {@link #REPLACE}
     */
    public boolean isAbsolute() {
        return this == REPLACE;
    }

    /**
     * The mode {@code name} spells, or {@code null} if it spells none.
     *
     * <p>{@code null} rather than a fallback, and the caller makes it an error, for {@link Easing#parse}'s
     * reason: the mode decides whether a limb keeps walking, so a typo resolved to the default would hand
     * the author a file that means the opposite of what they wrote on one of its two lines.
     *
     * @param name the spelling, in any case
     * @return the mode, or {@code null}
     */
    @Contract(pure = true)
    public static @Nullable BlendMode parse(@Nullable String name) {
        if (name == null) {
            return null;
        }
        final String canonical = name.trim().toLowerCase(Locale.ROOT).replace("-", "").replace("_", "");
        for (final BlendMode mode : values()) {
            if (mode.key.equals(canonical)) {
                return mode;
            }
        }
        return null;
    }

    /**
     * Every spelling, for a diagnostic that has to say what was expected.
     *
     * @return the keys, comma-separated, in declaration order
     */
    @Contract(pure = true)
    public static @NotNull String keys() {
        return ADD.key + ", " + REPLACE.key;
    }
}
