package pandastic.studio.models.api.animation;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.rig.Rig;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Everything one animation says about one bone.
 *
 * <h2>The bone name is kept twice, and both are load-bearing</h2>
 * {@link #boneName()} is the author's own spelling, which is what a diagnostic has to quote so they can
 * search their file for it. {@link #boneKey()} is {@link Rig#normalise(String)}'s form, which is what the
 * rig keys on — lower-cased, with renderer tag prefixes stripped and <strong>separators kept</strong>.
 * Note that is deliberately <em>stricter</em> than the canonicalisation this format applies to its own
 * keys, where {@code blend-in-ticks} and {@code blendInTicks} are one key: a key is ours to interpret,
 * while a bone name has to match a bone in a model this plugin does not own.
 *
 * <h2>Channels iterate in {@link PoseChannel} declaration order, never in the file's</h2>
 * The map is an {@link EnumMap}, so a walk over a track is canonical. Two files saying the same thing in
 * two orders therefore produce the same report, which is the property the agreement between this loader
 * and {@code tools/pose-animation} is asserted on.
 *
 * <p>Immutable and validated: every channel carries at least one keyframe, the keyframes of a channel
 * strictly ascend in time, and a channel's keyframes are all of the shape that channel declares. What this
 * type does <em>not</em> check is anything that needs configuration — the per-channel keyframe ceiling is
 * {@link PoseAnimationBounds}' and is enforced by {@link PoseAnimation.Builder}, because a bound is the
 * operator's and a track is the file's.
 *
 * @param boneName the bone this track drives, in the author's own spelling
 * @param blend    how its {@link PoseChannel#ROTATE} channel combines with the base pose, and nothing else
 * @param channels its channels, each with at least one keyframe and all of them strictly ascending in
 *                 time. Copied into an {@link EnumMap} at construction, so a walk over a track is in
 *                 {@link PoseChannel} declaration order rather than in the file's
 */
public record PoseTrack(
        @NotNull String boneName,
        @NotNull BlendMode blend,
        @NotNull Map<PoseChannel, List<Keyframe>> channels
) {

    public PoseTrack {
        if (boneName.isBlank()) {
            throw new IllegalArgumentException("A track names a bone, so its name cannot be blank");
        }
        if (channels.isEmpty()) {
            throw new IllegalArgumentException(
                    "Track '" + boneName + "' declares no channel, so it moves nothing");
        }
        final Map<PoseChannel, List<Keyframe>> copied = new EnumMap<>(PoseChannel.class);
        for (final Map.Entry<PoseChannel, List<Keyframe>> entry : channels.entrySet()) {
            final PoseChannel channel = entry.getKey();
            final List<Keyframe> keyframes = List.copyOf(entry.getValue());
            requireKeyframes(boneName, channel, keyframes);
            copied.put(channel, keyframes);
        }
        channels = Collections.unmodifiableMap(copied);
    }

    /**
     * The form the rig matches this track's bone on.
     *
     * <p>Derived rather than stored, so it cannot disagree with {@link #boneName()} — and derived through
     * the rig's own method rather than reproduced, so it cannot disagree with how a rig file's bones were
     * keyed either.
     *
     * @return the normalised bone key
     */
    @Contract(pure = true)
    public @NotNull String boneKey() {
        return Rig.normalise(this.boneName.trim());
    }

    /**
     * The keyframes of {@code channel}, or {@code null} if this track does not declare it.
     *
     * <p>Nullable rather than empty, because "declares no glow channel" and "declares a glow channel with
     * nothing in it" are different statements and only the first is representable: a channel with no
     * keyframes is refused at load, naming the channel, since it says nothing and would otherwise read as
     * a state this layer is asserting.
     *
     * @param channel the channel to look up
     * @return its keyframes in ascending tick order, or {@code null}
     */
    @Contract(pure = true)
    public @Nullable List<Keyframe> channel(@NotNull PoseChannel channel) {
        return this.channels.get(channel);
    }

    /**
     * Whether this track drives {@code channel}.
     *
     * @param channel the channel to ask about
     * @return {@code true} when it carries keyframes for it
     */
    @Contract(pure = true)
    public boolean has(@NotNull PoseChannel channel) {
        return this.channels.containsKey(channel);
    }

    /**
     * Whether this track writes a rotation, which is the only channel {@link #blend()} reaches.
     *
     * @return {@code true} when it declares {@link PoseChannel#ROTATE}
     */
    @Contract(pure = true)
    public boolean rotates() {
        return has(PoseChannel.ROTATE);
    }

    /**
     * The last tick any of this track's channels names.
     *
     * @return the largest keyframe tick, which is at or above zero
     */
    @Contract(pure = true)
    public int lastKeyframeTick() {
        int last = 0;
        for (final List<Keyframe> keyframes : this.channels.values()) {
            last = Math.max(last, keyframes.getLast().tick());
        }
        return last;
    }

    /**
     * How many renderer state changes this track asks for across one play-through.
     *
     * <h2>What counts, exactly, and why the first keyframe does</h2>
     * One per keyframe at which the value in force <em>changes</em>. The first keyframe of a stepped
     * channel always counts, because a stepped channel takes force when the animation becomes live and
     * the stage has to assert it — otherwise a {@code visible: false} at {@code t: 0} would never be
     * applied at all. A keyframe repeating the previous value counts for nothing, because nothing is sent
     * for it; the shipped boss example has one such keyframe, which is how it is known to be free.
     *
     * <p>Averaged over the duration by {@link PoseAnimationBounds#transitionsPerSecond(int, int)}, this is
     * what {@link PoseAnimationBounds#maxBoneStateTransitionsPerSecond()} refuses a file by.
     *
     * @return the number of stepped-channel updates, zero for a track that drives none
     */
    @Contract(pure = true)
    public int steppedTransitionCount() {
        int transitions = 0;
        for (final Map.Entry<PoseChannel, List<Keyframe>> entry : this.channels.entrySet()) {
            if (!entry.getKey().isStepped()) {
                continue;
            }
            final List<Keyframe> keyframes = entry.getValue();
            // The first is always a statement; every later one only counts if it says something new.
            transitions++;
            for (int index = 1; index < keyframes.size(); index++) {
                if (!sameValue(keyframes.get(index - 1), keyframes.get(index))) {
                    transitions++;
                }
            }
        }
        return transitions;
    }

    /** Whether two stepped keyframes carry the same value, so that the second sends nothing. */
    private static boolean sameValue(@NotNull Keyframe previous, @NotNull Keyframe current) {
        if (previous instanceof Keyframe.Flag before && current instanceof Keyframe.Flag after) {
            return before.value() == after.value();
        }
        if (previous instanceof Keyframe.Tint before && current instanceof Keyframe.Tint after) {
            return before.rgb() == after.rgb();
        }
        // Unreachable: a channel's keyframes are all of one shape, which the constructor enforces.
        return false;
    }

    /** Refuses a channel whose keyframes are empty, misordered or of the wrong shape. */
    private static void requireKeyframes(
            @NotNull String boneName,
            @NotNull PoseChannel channel,
            @NotNull List<Keyframe> keyframes
    ) {
        final String where = "track '" + boneName + "', channel '" + channel.key() + "'";
        if (keyframes.isEmpty()) {
            throw new IllegalArgumentException(where + " has no keyframes, so it says nothing");
        }
        for (int index = 0; index < keyframes.size(); index++) {
            final Keyframe keyframe = keyframes.get(index);
            final boolean shaped = channel.isStepped()
                    ? (channel == PoseChannel.TINT
                            ? keyframe instanceof Keyframe.Tint
                            : keyframe instanceof Keyframe.Flag)
                    : keyframe instanceof Keyframe.Vector;
            if (!shaped) {
                throw new IllegalArgumentException(where + " carries a "
                        + keyframe.getClass().getSimpleName() + " keyframe, which is not the shape that"
                        + " channel declares");
            }
            if (index > 0 && keyframe.tick() <= keyframes.get(index - 1).tick()) {
                throw new IllegalArgumentException(where + " has t=" + keyframe.tick()
                        + " at or before the previous keyframe's t=" + keyframes.get(index - 1).tick()
                        + "; a channel holds one value at a time, so its keyframes have to ascend");
            }
        }
    }
}
