package pandastic.studio.models.internal.animation;

import org.bukkit.configuration.ConfigurationSection;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.animation.BlendMode;
import pandastic.studio.models.api.animation.Easing;
import pandastic.studio.models.api.animation.Keyframe;
import pandastic.studio.models.api.animation.PoseAnimation;
import pandastic.studio.models.api.animation.PoseAnimationBounds;
import pandastic.studio.models.api.animation.PoseChannel;
import pandastic.studio.models.api.animation.PoseTrack;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads one pose-animation file. Single use, not thread-safe: it accumulates diagnostics into a field so
 * that every method can complain without threading a collector through a dozen signatures.
 *
 * <p>Split out of {@link PoseAnimationLoader} for the reason {@code RigFileReader} is split out of
 * {@code RigLoader}: the public surface stays a handful of entry points and a format description, and the
 * per-file state has somewhere to live that is not a static.
 *
 * <h2>Two tiers of severity, and they are not the rig loader's two</h2>
 * A rig clamps a bad coefficient and keeps the bone, because the rig is the thing whose loss costs the
 * seats, the physics and the gait. An animation has nothing to clamp: every value in it either is the
 * motion or selects behaviour. So the split here is <em>structure against surprise</em> —
 *
 * <ul>
 *   <li><strong>Error</strong> for a file that means nothing until it is fixed: no rig, no track, a channel
 *       with no keyframes, a keyframe with no tick, an unknown easing or blend mode, two keyframes at one
 *       tick, keyframes out of order, a duration below the last keyframe, a scale at or below zero.</li>
 *   <li><strong>Warning</strong> for a file that loads and will not look the way it reads: an unknown key,
 *       an easing on a stepped channel, a {@code replace} with no rotate channel, a {@code loop} that is not
 *       a boolean.</li>
 * </ul>
 *
 * <p>The one place that borrows the rig loader's drop-and-warn is the <em>track</em> ceiling, and for the
 * rig loader's own reason: a track is independent of the other tracks, so one file declaring too many must
 * not cost the ones that fit. The <em>keyframe</em> ceiling is an error instead, because truncating a curve
 * changes the motion rather than removing an independent part of it — and a channel with more than a
 * hundred-odd keyframes was generated, not authored, so refusing it by name is what its author needs.
 *
 * <h2>Two sharp edges of Bukkit's YAML layer, both inherited</h2>
 * A key with <em>no value</em> is removed before the loader sees it, so a track written as a bare
 * {@code head:} simply does not exist — write {@code head: {}} if you mean an empty one, and it will then be
 * refused for declaring no channel, which is the message you want. And a key containing a {@code .} is split
 * into nested sections, so a bone name cannot contain one; such a name degrades to an unknown-key warning
 * rather than to silence.
 */
final class PoseAnimationFileReader {

    private static final Set<String> TOP_LEVEL_KEYS = Set.of(
            "name", "rig", "model", "duration", "loop", "priority", "blendinticks", "blendoutticks",
            "tracks");
    private static final String TOP_LEVEL_HELP =
            "name, rig, model, duration, loop, priority, blend-in-ticks, blend-out-ticks, tracks";

    /** The keys a track accepts: {@code blend} plus every channel, derived from the enum. */
    private static final Set<String> TRACK_KEYS = trackKeys();

    /** The spellings a {@code tint} keyframe accepts for "no colour". */
    private static final Set<String> TINT_CLEARED = Set.of("none", "clear");

    /** {@code #rrggbb}, with the hash optional because a quoted key makes it noise either way. */
    private static final Pattern TINT_HEX = Pattern.compile("#?([0-9a-fA-F]{6})");

    private final @NotNull String source;
    private final @NotNull String fallbackName;
    private final @NotNull AnimationLoadSettings settings;
    private final @NotNull List<PoseAnimationDiagnostic> diagnostics = new ArrayList<>();

    /**
     * @param source       the file name, which every diagnostic quotes
     * @param fallbackName the name to use when the file declares none
     * @param settings     the one snapshot this whole read is performed against, so a reload cannot land
     *                     between two tracks of a file and judge the second against ceilings the first was
     *                     not judged by
     */
    PoseAnimationFileReader(
            @NotNull String source,
            @NotNull String fallbackName,
            @NotNull AnimationLoadSettings settings
    ) {
        this.source = source;
        this.fallbackName = fallbackName;
        this.settings = settings;
    }

    /** Reads the whole animation. */
    @NotNull PoseAnimationLoadResult read(@NotNull ConfigurationSection root) {
        final Block top = block(root, TOP_LEVEL_KEYS, TOP_LEVEL_HELP, null, "the animation file");

        final String rig = text(top, "rig");
        if (rig == null) {
            // Hard, and reported rather than returned on: an animation names bones, and a bone name only
            // means something against a rig. There is no default less wrong than refusing — guessing the
            // rig from the file name would bind a boss attack to whatever skeleton happened to share it.
            // The read continues so that a file missing its rig key still reports its other problems in
            // one pass, which is what a human fixing it wants.
            error(null, "has no 'rig' key, so its bone names name nothing."
                    + " Add `rig: <the rig file this is written against>`.");
        }

        final String name = textOr(top, "name", this.fallbackName);
        final String model = text(top, "model");

        final Object rawTracks = top.get("tracks");
        if (!(rawTracks instanceof ConfigurationSection trackEntries)) {
            error(null, rawTracks == null
                    ? "has no 'tracks' section, so it animates nothing."
                    : "has a 'tracks' key that is not a mapping of bone name to channels (got "
                            + describe(rawTracks) + ").");
            return PoseAnimationLoadResult.failure(this.diagnostics);
        }

        final List<PoseTrack> tracks = readTracks(trackEntries);
        if (tracks.isEmpty()) {
            error(null, "has no usable track.");
            return PoseAnimationLoadResult.failure(this.diagnostics);
        }

        int lastKeyframe = 0;
        for (final PoseTrack track : tracks) {
            lastKeyframe = Math.max(lastKeyframe, track.lastKeyframeTick());
        }
        final int duration = readDuration(top, lastKeyframe);
        final boolean loop = readLoop(top);
        final int priority = readPriority(top);
        final int blendIn = readTicks(top, "blendinticks", this.settings.blendInTicks());
        final int blendOut = readTicks(top, "blendoutticks", this.settings.blendOutTicks());

        if (duration >= 1) {
            checkTransitionRate(tracks, duration);
        }
        if (hasErrors()) {
            return PoseAnimationLoadResult.failure(this.diagnostics);
        }

        try {
            final PoseAnimation.Builder builder =
                    PoseAnimation.builder(name, rig == null ? this.fallbackName : rig,
                            this.settings.bounds())
                            .model(model)
                            .duration(duration)
                            .loop(loop)
                            .priority(priority)
                            .blendInTicks(blendIn)
                            .blendOutTicks(blendOut);
            for (final PoseTrack track : tracks) {
                builder.track(track);
            }
            return PoseAnimationLoadResult.success(builder.build(), this.diagnostics);
        } catch (final IllegalArgumentException refused) {
            // Backstop, like RigFileReader's: every rule the api enforces is checked above with a message
            // naming the key, so reaching this means the two disagree about what is legal.
            error(null, "was refused by the animation builder after loading: " + refused.getMessage()
                    + ". This is a loader defect, not a file one.");
            return PoseAnimationLoadResult.failure(this.diagnostics);
        }
    }

    // ------------------------------------------------------------------------------------------
    // Playback
    // ------------------------------------------------------------------------------------------

    /**
     * The duration in force: the declared one, or the last keyframe.
     *
     * <p>A declared duration may only <strong>extend</strong>, and the span past the last keyframe holds
     * that keyframe's value — which is the only reason to declare one. Below the last keyframe is an error
     * naming both numbers rather than a clamp, because the file would then contain motion that can never
     * play and trimming it would make the author's own last pose unreachable with nothing to point at.
     */
    private int readDuration(@NotNull Block top, int lastKeyframe) {
        final Object raw = top.get("duration");
        if (raw == null) {
            if (lastKeyframe < 1) {
                error(null, "lasts no time at all: every keyframe is at t=0 and no duration is declared."
                        + " A one-frame animation is a pose; hold the bone instead.");
            }
            return lastKeyframe;
        }
        final Integer declared = asWholeNumber(raw);
        if (declared == null || declared < 1) {
            error(null, "has a 'duration' that is not a whole number of ticks of at least one (got "
                    + describe(raw) + ").");
            return lastKeyframe;
        }
        if (declared < lastKeyframe) {
            error(null, "has a 'duration' of " + declared + " ticks but its last keyframe is at t="
                    + lastKeyframe + ". Everything past the duration can never play, so either raise the"
                    + " duration or remove the keyframes past it.");
            return lastKeyframe;
        }
        return declared;
    }

    /**
     * Whether it loops.
     *
     * <p>Strictly a boolean, which is <em>stricter</em> than the rig format's own flags (those accept the
     * strings {@code "true"} and {@code "false"} as well). The asymmetry is deliberate: whether an animation
     * ever ends is the difference between an attack and a boss stuck mid-swing, so a quoted boolean is
     * worth a warning rather than a quiet reading. It still falls back to {@code false} rather than
     * refusing the file, because a one-shot is the safe reading of an ambiguous one.
     */
    private boolean readLoop(@NotNull Block top) {
        final Object raw = top.get("loop");
        if (raw == null) {
            return false;
        }
        if (raw instanceof Boolean value) {
            return value;
        }
        warn(null, "has a '" + top.spelled("loop") + "' that is not true or false (got " + describe(raw)
                + "); read as false, so it plays once. Write it unquoted.");
        return false;
    }

    /** Which animation wins when two want the same bone. Any whole number is a priority. */
    private int readPriority(@NotNull Block top) {
        final Object raw = top.get("priority");
        if (raw == null) {
            return 0;
        }
        final Integer declared = asWholeNumber(raw);
        if (declared == null) {
            error(null, "has a 'priority' that is not a whole number (got " + describe(raw) + ").");
            return 0;
        }
        return declared;
    }

    /** One of the two blend ramps, in ticks, falling back to {@code animation.yml}'s own default. */
    private int readTicks(@NotNull Block top, @NotNull String key, int fallback) {
        final Object raw = top.get(key);
        if (raw == null) {
            return fallback;
        }
        final Integer declared = asWholeNumber(raw);
        if (declared == null || declared < 0) {
            error(null, "has a '" + top.spelled(key) + "' that is not a whole number of ticks at or above"
                    + " zero (got " + describe(raw) + ").");
            return fallback;
        }
        return declared;
    }

    /**
     * Refuses a file whose stepped channels would change faster than the operator permits.
     *
     * <p>Refused <strong>by name</strong> rather than throttled at runtime, which is
     * {@code maxDriftTurnMultiplier}'s shape: a throttle silently drops an author's glow and leaves them
     * with a file that means something it does not do, while a load-time refusal names the file and the
     * figure. It is checkable here at all because the rate is a static property of the text.
     */
    private void checkTransitionRate(@NotNull List<PoseTrack> tracks, int duration) {
        int transitions = 0;
        for (final PoseTrack track : tracks) {
            transitions += track.steppedTransitionCount();
        }
        final PoseAnimationBounds bounds = this.settings.bounds();
        if (bounds.permitsTransitions(transitions, duration)) {
            return;
        }
        error(null, "changes a stepped channel (glow, visible or tint) " + transitions + " times in "
                + duration + " ticks, which is "
                + PoseAnimationBounds.transitionsPerSecond(transitions, duration)
                + " a second: past the " + bounds.maxBoneStateTransitionsPerSecond()
                + " this server permits. Each one is a dispatch onto the owner's region thread plus a"
                + " renderer metadata update, so this is refused rather than throttled - a throttle would"
                + " drop one of your transitions and say nothing. Spread them out, or raise"
                + " maxBoneStateTransitionsPerSecond in animation.yml.");
    }

    // ------------------------------------------------------------------------------------------
    // Tracks
    // ------------------------------------------------------------------------------------------

    /** Every track the file declares, in file order, past the ceiling dropped with a warning. */
    private @NotNull List<PoseTrack> readTracks(@NotNull ConfigurationSection entries) {
        final List<PoseTrack> tracks = new ArrayList<>();
        final Map<String, String> spelledAs = new LinkedHashMap<>();
        final int ceiling = this.settings.bounds().maxTracksPerAnimation();

        for (final Map.Entry<String, Object> entry : entries.getValues(false).entrySet()) {
            final String spelling = entry.getKey();
            if (spelling.isBlank()) {
                error(null, "declares a track with a blank bone name.");
                continue;
            }
            final PoseTrack track = readTrack(spelling, entry.getValue());
            if (track == null) {
                continue;
            }
            final String previous = spelledAs.putIfAbsent(track.boneKey(), spelling);
            if (previous != null) {
                // Hard: the two declarations are one bone carrying two sets of keyframes, and picking
                // either is a guess about which the author meant. Bone names are matched the way the rig
                // matches them, so this can happen between two spellings that do not look alike.
                error("track '" + spelling + "'", "collides with '" + previous + "': bone names are"
                        + " matched the way the rig matches them, so these are the same bone declared"
                        + " twice, and the loader cannot know which of the two you meant.");
                continue;
            }
            if (tracks.size() >= ceiling) {
                // Dropped rather than fatal, which is the rig loader's rule for a bone past the ceiling: a
                // track is independent of the others, so a generated file must not cost the ones that fit.
                warn("track '" + spelling + "'", "is past the " + ceiling + "-track ceiling this server"
                        + " configures; it and any track after it are dropped.");
                break;
            }
            tracks.add(track);
        }
        return tracks;
    }

    /** One track, or {@code null} if it could not be read as one. */
    private @Nullable PoseTrack readTrack(@NotNull String bone, @Nullable Object raw) {
        final String where = "track '" + bone + "'";
        if (!(raw instanceof ConfigurationSection section)) {
            error(where, "is not a mapping of channel to keyframes (got " + describe(raw)
                    + "). Known channels: " + PoseChannel.keys() + ".");
            return null;
        }

        final Block track = block(section, TRACK_KEYS, "blend, " + PoseChannel.keys(), where, where);

        BlendMode blend = BlendMode.ADD;
        final String blendSpelling = text(track, "blend");
        if (blendSpelling != null) {
            final BlendMode parsed = BlendMode.parse(blendSpelling);
            if (parsed == null) {
                // Hard for `kind:`'s reason: the mode decides whether a limb keeps walking, so a typo
                // resolved to the default would hand the author a file meaning the opposite of what they
                // wrote on one of its two lines.
                error(where, "has `blend: " + blendSpelling + "`, which names no blend mode."
                        + " Known modes: " + BlendMode.keys() + ".");
                return null;
            }
            blend = parsed;
        }

        final Map<PoseChannel, List<Keyframe>> channels = new EnumMap<>(PoseChannel.class);
        int declared = 0;
        for (final PoseChannel channel : PoseChannel.values()) {
            final Object rawChannel = track.get(channel.key());
            if (rawChannel == null) {
                continue;
            }
            declared++;
            final List<Keyframe> keyframes = readChannel(rawChannel, channel, bone);
            if (keyframes != null) {
                channels.put(channel, keyframes);
            }
        }

        if (channels.isEmpty()) {
            if (declared == 0) {
                error(where, "declares no channel, so it moves nothing. Give it a " + PoseChannel.keys()
                        + " channel, or delete it.");
            }
            // When channels WERE declared and every one of them failed, the per-channel errors already say
            // why; repeating "declares no channel" here would be a second complaint about the first one and
            // would send a reader looking for a missing key that is not missing.
            return null;
        }

        if (blend == BlendMode.REPLACE && !channels.containsKey(PoseChannel.ROTATE)) {
            warn(where, "declares `blend: replace` but has no rotate channel. The blend mode decides how a"
                    + " rotation combines with the base pose and reaches nothing else: a scale is a"
                    + " multiplier on the bind scale and the stepped channels are not angles at all.");
        }

        try {
            return new PoseTrack(bone, blend, channels);
        } catch (final IllegalArgumentException refused) {
            // Backstop: emptiness, ordering and keyframe shape are all checked above with a message naming
            // the channel, so reaching this means the reader and PoseTrack disagree about what is legal.
            error(where, "was refused by the api after loading (" + refused.getMessage() + "); it is"
                    + " dropped. This is a loader defect, not a file one.");
            return null;
        }
    }

    // ------------------------------------------------------------------------------------------
    // Channels
    // ------------------------------------------------------------------------------------------

    /** One channel's keyframes in ascending order, or {@code null} if the channel could not be read. */
    private @Nullable List<Keyframe> readChannel(
            @NotNull Object raw,
            @NotNull PoseChannel channel,
            @NotNull String bone
    ) {
        final String where = "track '" + bone + "', channel '" + channel.key() + "'";
        if (!(raw instanceof List<?> entries)) {
            error(where, "is not a list of keyframes (got " + describe(raw) + "). Write it as"
                    + " `- { t: 0, ... }` lines.");
            return null;
        }
        if (entries.isEmpty()) {
            error(where, "has no keyframes, so it says nothing. Remove it or give it one.");
            return null;
        }
        final int ceiling = this.settings.bounds().maxKeyframesPerChannel();
        if (entries.size() > ceiling) {
            // An error rather than a truncation, unlike the track ceiling: dropping the tail of a curve
            // changes the motion rather than removing an independent part of it, and a channel this long
            // was generated rather than authored.
            error(where, "declares " + entries.size() + " keyframes, past the " + ceiling
                    + " this server permits. Truncating a curve would change the motion rather than"
                    + " trimming it, so the file is refused instead; raise maxKeyframesPerChannel in"
                    + " animation.yml if this is intentional.");
            return null;
        }

        final List<Keyframe> keyframes = new ArrayList<>(entries.size());
        for (int index = 0; index < entries.size(); index++) {
            final Object entry = entries.get(index);
            final String at = where + ", keyframe " + index;
            if (!(entry instanceof Map<?, ?> fields)) {
                error(at, "is not a mapping (got " + describe(entry) + ").");
                continue;
            }
            final Keyframe keyframe = channel.isStepped()
                    ? readSteppedKeyframe(fields, channel, at)
                    : readContinuousKeyframe(fields, channel, at);
            if (keyframe != null) {
                keyframes.add(keyframe);
            }
        }
        if (keyframes.isEmpty()) {
            return null;
        }

        for (int index = 1; index < keyframes.size(); index++) {
            final int current = keyframes.get(index).tick();
            final int previous = keyframes.get(index - 1).tick();
            if (current == previous) {
                error(where, "has two keyframes at t=" + current + "; a channel holds one value at a"
                        + " time, so the second is unreachable.");
                return null;
            }
            if (current < previous) {
                error(where, "has t=" + current + " after t=" + previous + " in the file but earlier in"
                        + " time; keyframes are read in file order and have to ascend.");
                return null;
            }
        }
        return keyframes;
    }

    /**
     * One keyframe of {@code rotate} or {@code scale}.
     *
     * <p>Every axis the keyframe does not name takes the channel's neutral value — zero for a rotation, one
     * for a scale. A keyframe is a <strong>pose of its channel, not a patch on the previous one</strong>:
     * "hold the previous value" would make a channel's meaning depend on keyframe order in a way nothing on
     * screen could show, and would force a channel that only moves pitch to mention yaw and roll on every
     * line in order to say it is not moving them.
     */
    private @Nullable Keyframe readContinuousKeyframe(
            @NotNull Map<?, ?> fields,
            @NotNull PoseChannel channel,
            @NotNull String where
    ) {
        final String[] axes = axisKeys(channel);
        final Set<String> known = new LinkedHashSet<>(List.of("t", "ease", "value"));
        known.addAll(List.of(axes));
        final Block keyframe = block(fields, known, "t, ease, value, " + channel.axisNames(),
                where, where);

        final Integer tick = readTick(keyframe, where);
        if (tick == null) {
            return null;
        }
        final Easing easing = readEasing(keyframe, where);
        if (easing == null) {
            return null;
        }

        final float[] components = new float[axes.length];
        final Object named = keyframe.get("value");
        if (named != null) {
            if (!readValueForm(named, channel, components, where)) {
                return null;
            }
            for (final String axis : axes) {
                if (keyframe.has(axis)) {
                    error(where, "names both 'value' and '" + keyframe.spelled(axis)
                            + "'; use one form or the other.");
                    return null;
                }
            }
        } else {
            for (int axis = 0; axis < axes.length; axis++) {
                final Object raw = keyframe.get(axes[axis]);
                if (raw == null) {
                    components[axis] = channel.neutral();
                    continue;
                }
                final Float value = asFloat(raw);
                if (value == null || !Float.isFinite(value)) {
                    error(where, "has a '" + keyframe.spelled(axes[axis]) + "' that is not a finite"
                            + " number (got " + describe(raw) + ").");
                    return null;
                }
                components[axis] = value;
            }
        }

        if (channel == PoseChannel.SCALE && !positiveScale(components)) {
            // The renderer clamps a display's scale at zero before sending it, so a zero or negative
            // component is not a small bone - it is a bone that has gone, or a mirrored one.
            error(where, "has a scale component at or below zero (" + vector(components) + "); a zero"
                    + " scale makes the bone vanish, which is what the 'visible' channel is for.");
            return null;
        }

        return new Keyframe.Vector(tick, easing, components[0], components[1], components[2]);
    }

    /**
     * Reads the {@code value:} form of a continuous keyframe: one number for every axis, or one per axis.
     *
     * @return whether it could be read
     */
    private boolean readValueForm(
            @NotNull Object raw,
            @NotNull PoseChannel channel,
            float[] components,
            @NotNull String where
    ) {
        final Float uniform = raw instanceof List<?> ? null : asFloat(raw);
        if (uniform != null && Float.isFinite(uniform)) {
            // One number means every axis, which is what `scale: 1.2` obviously means.
            Arrays.fill(components, uniform.floatValue());
            return true;
        }
        if (raw instanceof List<?> list && list.size() == components.length) {
            for (int axis = 0; axis < components.length; axis++) {
                final Float value = asFloat(list.get(axis));
                if (value == null || !Float.isFinite(value)) {
                    error(where, "has a 'value' holding something that is not a finite number (got "
                            + describe(list.get(axis)) + ").");
                    return false;
                }
                components[axis] = value;
            }
            return true;
        }
        error(where, "has a 'value' that is neither one finite number nor " + components.length
                + " of them (" + channel.axisNames() + "); got " + describe(raw) + ".");
        return false;
    }

    /** One keyframe of {@code glow}, {@code visible} or {@code tint}. The value is the whole keyframe. */
    private @Nullable Keyframe readSteppedKeyframe(
            @NotNull Map<?, ?> fields,
            @NotNull PoseChannel channel,
            @NotNull String where
    ) {
        final Block keyframe = block(fields, Set.of("t", "value", "ease"), "t, value", where, where);
        if (keyframe.has("ease")) {
            warn(where, "declares 'ease' on the stepped channel '" + channel.key() + "'; a glow, a"
                    + " visibility and a tint are renderer state changes the client cannot interpolate,"
                    + " so the easing reaches nothing.");
        }

        final Integer tick = readTick(keyframe, where);
        if (tick == null) {
            return null;
        }
        final Object raw = keyframe.get("value");
        if (channel == PoseChannel.TINT) {
            final Integer rgb = readTint(raw);
            if (rgb == null) {
                error(where, "has a 'value' that is neither '#rrggbb' nor 'none' (got " + describe(raw)
                        + "). Quote the colour: an unquoted #ff5a2b is a YAML comment, so the key would"
                        + " arrive with no value at all.");
                return null;
            }
            return new Keyframe.Tint(tick, rgb);
        }
        if (!(raw instanceof Boolean value)) {
            error(where, "has a 'value' that is not true or false (got " + describe(raw) + ").");
            return null;
        }
        return new Keyframe.Flag(tick, value);
    }

    /** A keyframe's tick: a whole number of ticks at or above zero, or {@code null} with the error filed. */
    private @Nullable Integer readTick(@NotNull Block keyframe, @NotNull String where) {
        final Object raw = keyframe.get("t");
        final Integer tick = asWholeNumber(raw);
        if (tick == null || tick < 0) {
            error(where, "has a 't' that is not a whole number of ticks at or above zero (got "
                    + describe(raw) + "). The keyframe grid is integral even though the evaluation is"
                    + " continuous.");
            return null;
        }
        return tick;
    }

    /**
     * The easing of the segment ending at this keyframe, defaulting to {@link Easing#LINEAR}.
     *
     * <p>An unknown spelling is an <strong>error</strong> rather than a fallback, which is {@code kind:}'s
     * rule in the rig format: an easing changes what the file <em>means</em>, so quietly substituting
     * linear would leave the author believing a curve is in force that is not.
     */
    private @Nullable Easing readEasing(@NotNull Block keyframe, @NotNull String where) {
        final String spelling = text(keyframe, "ease");
        if (spelling == null) {
            return Easing.LINEAR;
        }
        final Easing easing = Easing.parse(spelling);
        if (easing == null) {
            error(where, "has `ease: " + spelling + "`, which names no easing. Known easings: "
                    + Easing.keys() + ".");
            return null;
        }
        return easing;
    }

    /** {@code 0xRRGGBB}, {@link Keyframe.Tint#NONE}, or {@code null} for a value that is neither. */
    private static @Nullable Integer readTint(@Nullable Object raw) {
        if (!(raw instanceof String text)) {
            // Deliberately not lenient about a number: a bare 123456 in a tint channel is far more likely
            // to be an unquoted colour the YAML layer ate the hash of than a decimal colour.
            return null;
        }
        final String trimmed = text.trim().toLowerCase(Locale.ROOT);
        if (TINT_CLEARED.contains(trimmed)) {
            return Keyframe.Tint.NONE;
        }
        final Matcher matched = TINT_HEX.matcher(trimmed);
        return matched.matches() ? Integer.parseInt(matched.group(1), 16) : null;
    }

    // ------------------------------------------------------------------------------------------
    // Reading primitives
    // ------------------------------------------------------------------------------------------

    /**
     * One block of the file, keyed canonically, with unknown and repeated keys already reported.
     *
     * <p>The same device {@code RigFileReader.Block} is, and deliberately a second small copy rather than a
     * shared type: the original is private to a class in another package, the two formats do not accept the
     * same severities for the same mistakes, and extracting it would move a type out from under the rig
     * loader for the benefit of one caller. If a third format ever wants it, that is the moment to lift it.
     */
    private @NotNull Block block(
            @NotNull ConfigurationSection section,
            @NotNull Set<String> known,
            @NotNull String help,
            @Nullable String where,
            @NotNull String what
    ) {
        return blockOf(section.getValues(false), known, help, where, what);
    }

    /**
     * The same, for a mapping that is not a {@link ConfigurationSection}.
     *
     * <p>Which is what every keyframe is: the configuration layer wraps only the mappings it can address by
     * path, so a mapping nested inside a YAML list arrives as a plain {@link Map}. Keys are rendered through
     * {@link String#valueOf} because YAML permits a number or a boolean as a key, and an unknown-key warning
     * quoting {@code 3} is more use than a class cast.
     */
    private @NotNull Block block(
            @NotNull Map<?, ?> section,
            @NotNull Set<String> known,
            @NotNull String help,
            @Nullable String where,
            @NotNull String what
    ) {
        final Map<String, Object> raw = LinkedHashMap.newLinkedHashMap(section.size());
        for (final Map.Entry<?, ?> entry : section.entrySet()) {
            raw.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return blockOf(raw, known, help, where, what);
    }

    /** The shared body of both overloads: canonicalise, report what nothing reads, keep the rest. */
    private @NotNull Block blockOf(
            @NotNull Map<String, Object> section,
            @NotNull Set<String> known,
            @NotNull String help,
            @Nullable String where,
            @NotNull String what
    ) {
        final Map<String, Object> values = new LinkedHashMap<>();
        final Map<String, String> spelling = new LinkedHashMap<>();

        for (final Map.Entry<String, Object> entry : section.entrySet()) {
            final String key = canonical(entry.getKey());
            if (!known.contains(key)) {
                // A typo'd key is the quietest failure in a configuration format: the author's value is
                // simply never read, and everything else works.
                warn(where, "has an unknown key '" + entry.getKey() + "' in " + what + "; ignored."
                        + " Known keys here: " + help + ".");
                continue;
            }
            if (values.put(key, entry.getValue()) != null) {
                warn(where, "sets '" + entry.getKey() + "' in " + what + " more than once (keys are"
                        + " matched ignoring case, '-' and '_'); the last one wins.");
            }
            spelling.put(key, entry.getKey());
        }
        return new Block(values, spelling);
    }

    /** A trimmed, non-empty string value, or {@code null} if the key is absent or blank. */
    private static @Nullable String text(@NotNull Block block, @NotNull String key) {
        final Object raw = block.get(key);
        if (raw == null) {
            return null;
        }
        final String text = raw.toString().trim();
        return text.isEmpty() ? null : text;
    }

    /** The same, with a fallback for the one key whose absence is answered from the file name. */
    private static @NotNull String textOr(
            @NotNull Block block,
            @NotNull String key,
            @NotNull String fallback
    ) {
        final String text = text(block, key);
        return text == null ? fallback : text;
    }

    /**
     * A number that is a whole number of ticks, or {@code null}.
     *
     * <p>Accepts {@code 10} and {@code 10.0} and refuses {@code 10.5}, because the YAML layer decides which
     * of the first two an author's digits become and the author cannot see which. The fractional case is
     * refused rather than rounded: the keyframe grid is integral, and a {@code t: 10.5} rounded to 10 would
     * put two keyframes on one tick, which this format calls an error two checks later.
     */
    private static @Nullable Integer asWholeNumber(@Nullable Object raw) {
        if (raw instanceof Integer value) {
            return value;
        }
        if (raw instanceof Number number) {
            final double value = number.doubleValue();
            if (!Double.isFinite(value) || value != Math.rint(value)
                    || value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
                return null;
            }
            return (int) value;
        }
        if (raw instanceof String text) {
            try {
                return Integer.valueOf(text.trim());
            } catch (final NumberFormatException notANumber) {
                return null;
            }
        }
        return null;
    }

    /** Numbers, and strings that are numbers. Anything else is {@code null}. */
    private static @Nullable Float asFloat(@Nullable Object raw) {
        if (raw instanceof Number number) {
            return number.floatValue();
        }
        if (raw instanceof String text) {
            try {
                return Float.parseFloat(text.trim());
            } catch (final NumberFormatException notANumber) {
                return null;
            }
        }
        return null;
    }

    private static boolean positiveScale(float[] components) {
        for (final float component : components) {
            if (!(component > 0F)) {
                return false;
            }
        }
        return true;
    }

    /** Lower-cased with separators stripped, so one option key has one meaning however it is typed. */
    private static @NotNull String canonical(@NotNull String key) {
        return key.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "").trim();
    }

    /** The canonical axis keys of a continuous channel, in component order. */
    private static @NotNull String[] axisKeys(@NotNull PoseChannel channel) {
        return switch (channel) {
            case ROTATE -> new String[]{"pitch", "yaw", "roll"};
            case SCALE -> new String[]{"x", "y", "z"};
            // Unreachable: only a continuous channel reaches this, and both are handled above.
            case GLOW, VISIBLE, TINT -> new String[0];
        };
    }

    /** The keys a track accepts, derived from the channels themselves. */
    private static @NotNull Set<String> trackKeys() {
        final Set<String> keys = new LinkedHashSet<>();
        keys.add("blend");
        for (final PoseChannel channel : PoseChannel.values()) {
            keys.add(canonical(channel.key()));
        }
        return Set.copyOf(keys);
    }

    private static @NotNull String describe(@Nullable Object raw) {
        if (raw == null) {
            return "nothing";
        }
        if (raw instanceof ConfigurationSection || raw instanceof Map<?, ?>) {
            return "a mapping";
        }
        if (raw instanceof List<?> list) {
            return "a list of " + list.size();
        }
        return "'" + raw + "'";
    }

    private static @NotNull String vector(float[] values) {
        final StringBuilder rendered = new StringBuilder("[");
        for (int axis = 0; axis < values.length; axis++) {
            if (axis > 0) {
                rendered.append(", ");
            }
            rendered.append(values[axis]);
        }
        return rendered.append(']').toString();
    }

    private void warn(@Nullable String where, @NotNull String message) {
        this.diagnostics.add(PoseAnimationDiagnostic.warning(this.source, where, message));
    }

    private void error(@Nullable String where, @NotNull String message) {
        this.diagnostics.add(PoseAnimationDiagnostic.error(this.source, where, message));
    }

    private boolean hasErrors() {
        for (final PoseAnimationDiagnostic diagnostic : this.diagnostics) {
            if (diagnostic.isError()) {
                return true;
            }
        }
        return false;
    }

    /** A block's values keyed canonically, remembering how the author spelled each key. */
    private record Block(
            @NotNull Map<String, Object> values,
            @NotNull Map<String, String> spelling
    ) {

        boolean has(@NotNull String key) {
            return this.values.containsKey(key);
        }

        @Nullable Object get(@NotNull String key) {
            return this.values.get(key);
        }

        /** The author's spelling of {@code key}, for a message they can search their file for. */
        @NotNull String spelled(@NotNull String key) {
            return this.spelling.getOrDefault(key, key);
        }
    }
}
