package pandastic.studio.models.api.animation;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * What one track of a pose animation may drive on its bone.
 *
 * <h2>There is no {@code move}, and it is refused rather than approximated</h2>
 * The owner's brief asked for one — <em>"permite por hueso, mover, rotar, escalar…"</em> — and settled it
 * in the next sentence: <em>"las animaciones deben respetar su pivote."</em> A
 * {@link pandastic.studio.models.api.pose.Pose} in this engine is rotation-only by a hard invariant whose
 * entire reason is that a bone which leaves its pivot detaches from its parent in the renderer and reads
 * as a broken model. A bone's absolute position is composed from the <em>rest</em> skeleton, so a
 * translation channel would have to either write the position directly — detaching the bone — or move the
 * parent, which moves everything. What replaces it: rotate the parent, which is what a hinge does, or
 * re-pivot the bone in Blockbench so the rotation produces the motion that was wanted.
 *
 * <h2>Continuous against stepped is the client's distinction, not a taste</h2>
 * {@link #ROTATE} and {@link #SCALE} ride in the bone's display transform, which the client interpolates
 * between two packets; the other three are renderer <em>state</em> changes, delivered once per transition
 * and never interpolated, because there is no mix of "glowing" and "not glowing". That is why easing is
 * meaningless on a stepped channel and why a stepped channel costs one update per transition rather than
 * one per emission.
 *
 * <h2>The declaration order is canonical</h2>
 * Everything that walks a track's channels — the loader, a diagnostic, the stage, the visualiser's dump —
 * walks them in {@code values()} order rather than in the order the file happened to write them. A channel
 * order that followed the file would make two files saying the same thing produce two different reports,
 * and the agreement between this loader and {@code tools/pose-animation} is asserted on exactly that text.
 */
public enum PoseChannel {

    /**
     * Three angles in <strong>degrees</strong>, about the bone's own pivot. Interpolated.
     *
     * <p>Degrees because every other published angle in this api is in degrees; the
     * {@link pandastic.studio.models.api.pose.Pose} is in radians and the conversion happens once, in the
     * stage. Axes a keyframe does not name are {@link #neutral()}, i.e. zero.
     */
    ROTATE("rotate", false, 3, 0F),

    /**
     * A <strong>multiplier</strong> on the bone's bind scale, one component per axis. Interpolated.
     *
     * <p>Admissible — and this is evidence rather than hope — because the emission path already writes an
     * absolute three-vector per bone built from the bone's authored scale times a uniform multiplier, so
     * an animated per-bone multiplier is one more factor on a line that already exists. It respects the
     * pivot by construction, because a display's scale is applied about the display's own origin and the
     * geometry is authored with the pivot at that origin.
     *
     * <p>Two honest limitations. It does <strong>not move the bone's children</strong>: a child's position
     * is composed from the rest skeleton, so scaling a forearm grows the forearm's cubes and leaves the
     * hand where it was — a punch, not a limb that lengthens. And it does not travel in the {@code Pose},
     * which stays rotation-only as a statement and not merely as a fact; the multiplier is published
     * beside it.
     *
     * <p>A component at or below zero is refused: the renderer clamps a display's scale at zero before
     * sending it, so a zero is not a small bone but a bone that has gone, and {@link #VISIBLE} is the
     * channel that says so.
     */
    SCALE("scale", false, 3, 1F),

    /** Whether the bone is outlined. Stepped: one renderer update per transition. */
    GLOW("glow", true, 0, 0F),

    /** Whether the bone is drawn at all. Stepped: one renderer update per transition. */
    VISIBLE("visible", true, 0, 0F),

    /**
     * The bone's colour, as {@code #rrggbb} or {@code none}. Stepped.
     *
     * <p>The one channel that is not free on the shipped backend: a clear is an <em>undo</em> there rather
     * than a reset, so the stage has to keep a per-bone tint depth and pop before every push. The honest
     * consequence, which no load-time check can see: a consumer calling {@code setBoneTint} on a bone this
     * channel is driving is a two-writer conflict with no arbitration, because the stage's depth and the
     * consumer's pushes are two counts of one stack.
     */
    TINT("tint", true, 0, 0F);

    /** How many channels there are, for a caller sizing an array. */
    public static final int COUNT = values().length;

    private final @NotNull String key;
    private final boolean stepped;
    private final int axisCount;
    private final float neutral;

    PoseChannel(@NotNull String key, boolean stepped, int axisCount, float neutral) {
        this.key = key;
        this.stepped = stepped;
        this.axisCount = axisCount;
        this.neutral = neutral;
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
     * Whether this channel is a renderer state change rather than part of the display transform.
     *
     * @return {@code true} for {@link #GLOW}, {@link #VISIBLE} and {@link #TINT}
     */
    public boolean isStepped() {
        return this.stepped;
    }

    /**
     * How many numbers one keyframe of this channel carries, or zero for a stepped channel.
     *
     * @return the component count
     */
    public int axisCount() {
        return this.axisCount;
    }

    /**
     * The value an axis takes when a keyframe does not name it: zero for a rotation, one for a scale.
     *
     * <p>A keyframe is a <strong>pose of its channel, not a patch on the previous one</strong>. "Hold the
     * previous value" would make a channel's meaning depend on keyframe order in a way nothing on screen
     * could show, and a channel that only ever moves pitch would then have to mention yaw and roll on
     * every line to say it is not moving them.
     *
     * @return the neutral value, meaningless for a stepped channel
     */
    public float neutral() {
        return this.neutral;
    }

    /**
     * The axis names one keyframe of this channel accepts, in component order.
     *
     * @return {@code pitch, yaw, roll} for a rotation, {@code x, y, z} for a scale, empty when stepped
     */
    @Contract(pure = true)
    public @NotNull String axisNames() {
        return switch (this) {
            case ROTATE -> "pitch, yaw, roll";
            case SCALE -> "x, y, z";
            case GLOW, VISIBLE, TINT -> "";
        };
    }

    /**
     * The channel {@code name} spells, or {@code null} if it spells none.
     *
     * @param name the spelling, in any case
     * @return the channel, or {@code null}
     */
    @Contract(pure = true)
    public static @Nullable PoseChannel parse(@Nullable String name) {
        if (name == null) {
            return null;
        }
        final String canonical = name.trim().toLowerCase(Locale.ROOT).replace("-", "").replace("_", "");
        for (final PoseChannel channel : values()) {
            if (channel.key.equals(canonical)) {
                return channel;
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
        final StringBuilder joined = new StringBuilder();
        for (final PoseChannel channel : values()) {
            if (!joined.isEmpty()) {
                joined.append(", ");
            }
            joined.append(channel.key);
        }
        return joined.toString();
    }
}
