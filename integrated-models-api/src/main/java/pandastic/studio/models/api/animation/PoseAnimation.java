package pandastic.studio.models.api.animation;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.rig.Rig;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * One hand-authored animation: what each of a rig's bones does, over a whole number of ticks.
 *
 * <h2>What this is not</h2>
 * It is <strong>not</strong> one of the model's own {@code .bbmodel} clips. Those are the renderer's, are
 * resolved inside an asset this plugin does not own, and are reached through
 * {@code Model.playAnimation(String)}. A pose animation is this engine's own writer: it travels in the
 * {@link pandastic.studio.models.api.pose.Pose}, beside the gait, the bone holds and the physics, and is
 * arbitrated against the renderer's clips by {@link pandastic.studio.models.api.rig.AnimationOwnership}
 * exactly as the physics already is — no new policy, no new key, no new mechanism. The two vocabularies
 * are kept apart on purpose: one method deciding whether {@code "slam"} names a clip or a file, on a model
 * that may have both, is the two-writer defect reinvented a layer up.
 *
 * <h2>Rotation-only, and physics stays live</h2>
 * There is no translation channel; see {@link PoseChannel}. And an animated bone's physics is
 * <strong>not</strong> suspended, which is the opposite of what a bone hold does and is the feature's
 * whole reason for existing: a creature swinging its arm has not stopped being a physical object, and the
 * swing is exactly what the sleeve, the beard and the skirts should react to. That rule is enforced by
 * where the value is read rather than by a flag — the stage writes the pose through an apply method that
 * takes no {@code PhysicsState}, so a future contributor cannot suspend an animated bone without changing
 * a signature.
 *
 * <h2>Duration is derived unless declared, and declaring it may only extend</h2>
 * Absent, it is the largest keyframe tick across every channel of every track. Declared, it must be at or
 * above that, and the span past the last keyframe <strong>holds</strong> the last value — which is the only
 * reason to declare one, and a good one: a 90-tick idle whose motion ends at tick 26 stands still for the
 * other 64 without a redundant keyframe saying so. A duration <em>below</em> the last keyframe is refused
 * rather than clamped, because the file would then contain motion that can never play and trimming it
 * would make the author's own last pose unreachable with nothing to point at.
 *
 * <p>Immutable, validated at construction, and with <strong>zero platform imports</strong> — which is what
 * keeps this layer legal to run off the server tick and cheap to re-check with a grep, exactly as
 * {@code rig}, {@code pose}, {@code physics}, {@code math}, {@code render} and {@code locomotion} already
 * are. A consumer can therefore build one programmatically for a procedural boss, as it can build a
 * {@link Rig}.
 */
public final class PoseAnimation {

    /**
     * The answer {@code poseAnimationLengthTicks} gives for a name nothing is loaded under.
     *
     * <p>Negative on purpose, and the whole reason the length reader doubles as an existence check: a real
     * animation lasts at least one tick, so {@code -1} cannot collide with an answer about one that exists
     * and the two questions can never disagree.
     */
    public static final int UNKNOWN_LENGTH_TICKS = -1;

    private final @NotNull String name;
    private final @NotNull String rigName;
    private final @Nullable String modelId;
    private final int durationTicks;
    private final int lastKeyframeTick;
    private final boolean loop;
    private final int priority;
    private final int blendInTicks;
    private final int blendOutTicks;
    private final @NotNull List<PoseTrack> tracks;
    private final @NotNull Map<String, Integer> trackIndexByBoneKey;

    private PoseAnimation(@NotNull Builder builder) {
        this.name = builder.name;
        this.rigName = builder.rigName;
        this.modelId = builder.modelId;
        this.durationTicks = builder.resolvedDuration();
        this.lastKeyframeTick = builder.lastKeyframeTick();
        this.loop = builder.loop;
        this.priority = builder.priority;
        this.blendInTicks = builder.blendInTicks;
        this.blendOutTicks = builder.blendOutTicks;
        this.tracks = List.copyOf(builder.tracks);
        final Map<String, Integer> index = LinkedHashMap.newLinkedHashMap(this.tracks.size());
        for (int position = 0; position < this.tracks.size(); position++) {
            index.put(this.tracks.get(position).boneKey(), position);
        }
        this.trackIndexByBoneKey = Map.copyOf(index);
    }

    /**
     * A builder for an animation called {@code name}, written against the rig called {@code rigName}.
     *
     * @param name      this animation's own id, which is what a consumer plays it by
     * @param rigName   the rig its bone names are written against. Required, because a bone name means
     *                  nothing without a skeleton and guessing one from the file name would bind a boss
     *                  attack to whatever skeleton happened to share it
     * @param bounds    the ceilings this animation is built within
     * @return a builder
     */
    @Contract(value = "_, _, _ -> new", pure = true)
    public static @NotNull Builder builder(
            @NotNull String name,
            @NotNull String rigName,
            @NotNull PoseAnimationBounds bounds
    ) {
        return new Builder(name, rigName, bounds);
    }

    /** This animation's own identifier, which is what a consumer plays it by. */
    public @NotNull String getName() {
        return this.name;
    }

    /** The rig whose bones this animation's track names are written against. */
    public @NotNull String rigName() {
        return this.rigName;
    }

    /**
     * The model this animation asserts its rig drives, or {@code null} if it asserts nothing.
     *
     * <p>An optional assertion rather than a second source of truth: the rig is what names the model, and
     * a mismatch between the two is reported as an error by whoever holds both.
     */
    public @Nullable String modelId() {
        return this.modelId;
    }

    /**
     * How long one play-through lasts, in ticks.
     *
     * <p>Always at least one, which is what lets {@link #UNKNOWN_LENGTH_TICKS} be an unambiguous "no such
     * animation" for a reader that answers both questions with one number.
     */
    public int durationTicks() {
        return this.durationTicks;
    }

    /**
     * The last tick any keyframe names, which is at or below {@link #durationTicks()}.
     *
     * <p>Worth having beside the duration because the gap between them is where the animation
     * <em>holds</em>, and an author reading a report wants to see that the stillness they asked for is the
     * stillness they got.
     */
    public int lastKeyframeTick() {
        return this.lastKeyframeTick;
    }

    /**
     * Whether playing it runs it again when it ends.
     *
     * <p>A property of the <strong>file</strong> and deliberately not of the play call, for the reason
     * there is no weight parameter either: whether a motion is a cycle or a gesture is an authoring
     * decision. That is also what makes "an attack clip that loops is a boss stuck mid-swing" refusable by
     * name at bind rather than discovered in an arena.
     */
    public boolean isLooping() {
        return this.loop;
    }

    /**
     * Which animation wins when two want the same bone.
     *
     * <p>Every {@code add} rotation sums regardless, so priority only arbitrates a {@link BlendMode#REPLACE}
     * and a stepped channel. It is deliberately <strong>not</strong> a configuration key: a priority is a
     * consumer's instruction, not an operator's calibration — the bone hold's own argument.
     */
    public int priority() {
        return this.priority;
    }

    /** Ticks over which this animation's weight ramps up from the instant it starts. */
    public int blendInTicks() {
        return this.blendInTicks;
    }

    /**
     * Ticks over which this animation's weight ramps down to the instant it is retired.
     *
     * <p>Applied to a one-shot's own tail as well as to an early stop, which was <em>not</em> the first
     * answer and is the single best piece of evidence that the visualiser earns its place. The argument
     * that it should not be — an author's last keyframe <em>is</em> the ending, so fading over it
     * compresses the motion they drew — is true of an {@link BlendMode#ADD} track and false of a
     * {@link BlendMode#REPLACE} one: that writes the bone absolutely, so what it hands back to on
     * retirement is the base pose, and the gait is not at zero. Fading the contribution toward the base is
     * the only hand-off continuous for both modes, and it costs an {@code add} track nothing, since fading
     * a tail already at the channel's neutral value leaves it there.
     */
    public int blendOutTicks() {
        return this.blendOutTicks;
    }

    /** Every track, in the order the file declared them. */
    public @NotNull List<PoseTrack> tracks() {
        return this.tracks;
    }

    /** How many bones this animation names. */
    public int trackCount() {
        return this.tracks.size();
    }

    /**
     * The track driving {@code boneName}, matched the way the rig matches a bone name.
     *
     * @param boneName the bone, in any spelling the rig would accept
     * @return the track, or empty
     */
    @Contract(pure = true)
    public @NotNull Optional<PoseTrack> track(@NotNull String boneName) {
        final Integer position = this.trackIndexByBoneKey.get(Rig.normalise(boneName.trim()));
        return position == null ? Optional.empty() : Optional.of(this.tracks.get(position));
    }

    /**
     * How many renderer state changes one play-through asks for, across every track.
     *
     * @return the total, zero for an animation that drives no stepped channel
     * @see PoseTrack#steppedTransitionCount()
     */
    @Contract(pure = true)
    public int boneStateTransitionCount() {
        int transitions = 0;
        for (final PoseTrack track : this.tracks) {
            transitions += track.steppedTransitionCount();
        }
        return transitions;
    }

    /**
     * That total as a rate, which is what an operator's ceiling is expressed in.
     *
     * @return transitions per second, averaged over this animation's own duration
     */
    @Contract(pure = true)
    public float boneStateTransitionsPerSecond() {
        return PoseAnimationBounds.transitionsPerSecond(
                boneStateTransitionCount(), this.durationTicks);
    }

    @Override
    public @NotNull String toString() {
        return "PoseAnimation[" + this.name + " on rig " + this.rigName + ", " + this.durationTicks
                + " ticks, " + this.tracks.size() + " track(s)" + (this.loop ? ", looping]" : "]");
    }

    /**
     * Assembles an animation and refuses one that could not play.
     *
     * <p>Not thread-safe, and it does not need to be: one builder belongs to one file.
     */
    public static final class Builder {

        /** The value of {@link #duration} meaning "derive it from the last keyframe". */
        private static final int DERIVED = -1;

        private final @NotNull String name;
        private final @NotNull String rigName;
        private final @NotNull PoseAnimationBounds bounds;
        private final @NotNull List<PoseTrack> tracks = new ArrayList<>();
        private @Nullable String modelId;
        private int duration = DERIVED;
        private boolean loop;
        private int priority;
        private int blendInTicks;
        private int blendOutTicks;

        private Builder(
                @NotNull String name,
                @NotNull String rigName,
                @NotNull PoseAnimationBounds bounds
        ) {
            if (name.isBlank()) {
                throw new IllegalArgumentException("An animation needs a name: it is what it is played by");
            }
            if (rigName.isBlank()) {
                throw new IllegalArgumentException(
                        "An animation needs a rig: its bone names name nothing without one");
            }
            this.name = name;
            this.rigName = rigName;
            this.bounds = bounds;
        }

        /** The model this animation asserts its rig drives. Optional. */
        @Contract(value = "_ -> this", mutates = "this")
        public @NotNull Builder model(@Nullable String modelId) {
            this.modelId = modelId == null || modelId.isBlank() ? null : modelId;
            return this;
        }

        /**
         * Declares the duration, which may only extend past the last keyframe.
         *
         * @param durationTicks the duration, at least one tick
         */
        @Contract(value = "_ -> this", mutates = "this")
        public @NotNull Builder duration(int durationTicks) {
            if (durationTicks < 1) {
                throw new IllegalArgumentException("A declared duration is at least one tick but was "
                        + durationTicks + "; omit it to derive it from the last keyframe");
            }
            this.duration = durationTicks;
            return this;
        }

        /** Whether it runs again when it ends. */
        @Contract(value = "_ -> this", mutates = "this")
        public @NotNull Builder loop(boolean loop) {
            this.loop = loop;
            return this;
        }

        /** Which animation wins when two want the same bone. */
        @Contract(value = "_ -> this", mutates = "this")
        public @NotNull Builder priority(int priority) {
            this.priority = priority;
            return this;
        }

        /** Ticks over which the weight ramps up from the start. */
        @Contract(value = "_ -> this", mutates = "this")
        public @NotNull Builder blendInTicks(int ticks) {
            this.blendInTicks = requireRamp("blendInTicks", ticks);
            return this;
        }

        /** Ticks over which the weight ramps down to retirement. */
        @Contract(value = "_ -> this", mutates = "this")
        public @NotNull Builder blendOutTicks(int ticks) {
            this.blendOutTicks = requireRamp("blendOutTicks", ticks);
            return this;
        }

        /**
         * Adds one bone's track.
         *
         * <p>Refuses a second track for the same bone rather than merging or replacing: the two carry two
         * sets of keyframes for one bone, and picking either is a guess about which the author meant.
         *
         * @param track the track
         */
        @Contract(value = "_ -> this", mutates = "this")
        public @NotNull Builder track(@NotNull PoseTrack track) {
            for (final PoseTrack existing : this.tracks) {
                if (existing.boneKey().equals(track.boneKey())) {
                    throw new IllegalArgumentException("Animation '" + this.name + "' declares the bone '"
                            + track.boneName() + "' twice (it collides with '" + existing.boneName()
                            + "'); bone names are matched the way the rig matches them, so these are one"
                            + " bone with two sets of keyframes");
                }
            }
            for (final Map.Entry<PoseChannel, List<Keyframe>> entry : track.channels().entrySet()) {
                if (entry.getValue().size() > this.bounds.maxKeyframesPerChannel()) {
                    throw new IllegalArgumentException("Track '" + track.boneName() + "' channel '"
                            + entry.getKey().key() + "' declares " + entry.getValue().size()
                            + " keyframes, past the " + this.bounds.maxKeyframesPerChannel()
                            + " this server permits");
                }
            }
            if (this.tracks.size() >= this.bounds.maxTracksPerAnimation()) {
                throw new IllegalArgumentException("Animation '" + this.name + "' declares more than the "
                        + this.bounds.maxTracksPerAnimation() + " tracks this server permits");
            }
            this.tracks.add(track);
            return this;
        }

        /**
         * Validates and builds.
         *
         * @return the animation
         * @throws IllegalArgumentException if it declares no track, if a declared duration is shorter than
         *                                  its own last keyframe, or if its stepped channels would change
         *                                  faster than the operator permits
         */
        public @NotNull PoseAnimation build() {
            if (this.tracks.isEmpty()) {
                throw new IllegalArgumentException(
                        "Animation '" + this.name + "' declares no track, so it animates nothing");
            }
            final int lastKey = lastKeyframeTick();
            if (this.duration != DERIVED && this.duration < lastKey) {
                throw new IllegalArgumentException("Animation '" + this.name + "' declares a duration of "
                        + this.duration + " ticks but its last keyframe is at t=" + lastKey
                        + "; everything past the duration can never play");
            }
            if (resolvedDuration() < 1) {
                throw new IllegalArgumentException("Animation '" + this.name + "' lasts no time at all:"
                        + " every keyframe is at t=0 and no duration is declared. A one-frame animation is"
                        + " a pose; hold the bone instead");
            }
            final PoseAnimation built = new PoseAnimation(this);
            final int transitions = built.boneStateTransitionCount();
            if (!this.bounds.permitsTransitions(transitions, built.durationTicks())) {
                throw new IllegalArgumentException("Animation '" + this.name + "' changes a stepped"
                        + " channel " + transitions + " times in " + built.durationTicks() + " ticks, which"
                        + " is " + built.boneStateTransitionsPerSecond() + " a second, past the "
                        + this.bounds.maxBoneStateTransitionsPerSecond() + " this server permits");
            }
            return built;
        }

        /** The duration in force: the declared one, or the last keyframe. */
        private int resolvedDuration() {
            return this.duration == DERIVED ? lastKeyframeTick() : this.duration;
        }

        /** The largest keyframe tick across every channel of every track. */
        private int lastKeyframeTick() {
            int last = 0;
            for (final PoseTrack track : this.tracks) {
                last = Math.max(last, track.lastKeyframeTick());
            }
            return last;
        }

        private static int requireRamp(@NotNull String key, int ticks) {
            if (ticks < 0) {
                // Zero is legal and means "no ramp", which an author may want for a cycle that starts at
                // its own rest pose. Negative is not a shorter ramp; it is a weight that starts above one.
                throw new IllegalArgumentException(key + " is a number of ticks at or above zero but was "
                        + ticks);
            }
            return ticks;
        }
    }
}
