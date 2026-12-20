package pandastic.studio.models.internal.sim;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.animation.BlendMode;
import pandastic.studio.models.api.animation.Keyframe;
import pandastic.studio.models.api.animation.PoseAnimation;
import pandastic.studio.models.api.animation.PoseAnimationBounds;
import pandastic.studio.models.api.animation.PoseChannel;
import pandastic.studio.models.api.animation.PoseTrack;
import pandastic.studio.models.api.pose.Pose;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.api.rig.RotationAxis;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;

/**
 * The hand-authored animations live on one model: what each one is doing right now, and what that writes
 * into the pose.
 *
 * <p>The sibling of {@link LocomotionStage}, one layer in: that one is a <em>derived</em> motion a solver
 * computes from the owner's speed, this one is a motion somebody drew. A stage belongs to exactly one
 * simulation — it owns the phase of every playing animation, so sharing one between two models would have
 * them animate in lockstep.
 *
 * <h2>Where in the step this belongs, which is chosen twice over</h2>
 * After locomotion and the head view, before the bone holds and the solver.
 *
 * <p><strong>After locomotion</strong>, because locomotion writes <em>absolute</em> values. Put the animation
 * before it and every bone the gait drives has its authored angle erased, silently, and the only symptom is
 * "the attack does nothing on the limbs that matter". It is also what makes {@link BlendMode#REPLACE}
 * expressible at all: a replace track erases the gait's write <em>for that bone only</em>, which is precisely
 * what a boss attack needs and which is unrepresentable from anywhere else in the step.
 *
 * <p><strong>Before the solver</strong>, because that is the feature's whole reason for existing. The solver
 * reads a bone's <em>ancestors'</em> pose rotations to decide how far that bone was carried, so an animated
 * shoulder swings the cloth hanging off it only if the shoulder's angle is in the pose when {@code solve}
 * runs. Put this after the solver and <em>"mantendrían la reacción física del rig al ambiente"</em> is
 * deleted: a boss could swing its arm without its sleeve moving.
 *
 * <h2>Physics stays live on an animated bone — enforced by where the value is read</h2>
 * The opposite of what a bone hold does, and not by a flag. A hold is a hand gripping a control, so the
 * gripped bone has no independent motion and {@link BoneHolds#applyTo(Pose, pandastic.studio.models.api.physics.PhysicsState)}
 * suspends it. An animation is the model moving <em>itself</em>, and the swing is exactly the thing the
 * sleeve, the beard and the skirts should react to. So this class writes the pose through
 * {@link BoneHolds#addTo(Pose)}'s shape: {@link #advance} takes a {@link Pose} and <strong>no</strong>
 * {@code PhysicsState}, so a future contributor who decides an animated bone ought to stop wobbling cannot
 * express it without changing a signature.
 *
 * <h2>Layering, and why the live list is kept sorted</h2>
 * Several animations may play at once. Every {@code add} rotation sums — commutative, order-free, no
 * arbitration — while at most one {@code replace} wins per bone, the highest {@code priority}, a tie going to
 * the later start because that is the newer instruction; an {@code add} then sums on top of it. A stepped
 * channel is won outright by the highest-priority live animation declaring it, which is the only sane rule
 * for a boolean.
 *
 * <p>Both of those are "the highest wins", so {@link #live} is held sorted ascending by
 * {@code (priority, start)} and every contested write is simply <em>last writer wins</em>. That removes four
 * parallel arrays of priorities and sequence numbers from the per-step path, at the cost of an insertion sort
 * on a list of at most {@code maxConcurrentAnimations} entries — which happens when an animation starts,
 * i.e. on an event rather than on a step.
 *
 * <h2>Allocation-free per step, which is contractual here</h2>
 * The step is the one piece of this plugin that runs at the substep rate for every bound model on the server
 * from a single task, so {@code SimulationStepAllocationTest} pins it at less than one object. Three things
 * in here are shaped by that and would otherwise be written the obvious way: a track's bone index is resolved
 * against the rig <strong>once, when the animation starts</strong>, never per step through
 * {@code Rig.indexOf} (which normalises a string); the accumulators are flat arrays reused across steps and
 * cleared by a generation stamp rather than by a fill; and every walk over a {@code List} is indexed, because
 * an iterator is an object.
 *
 * <p>The arrays are allocated the first time something plays rather than in the constructor. A server with
 * hundreds of decorations that never animate would otherwise carry ten arrays per model for a feature none of
 * them uses.
 *
 * <h2>What this deliberately does not read</h2>
 * {@link PoseChannel#SCALE} and {@link PoseChannel#TINT}. Neither is set to a neutral value standing in for
 * an implementation — they are simply not reached, which is the {@code MotorResponse} overheat lesson: a term
 * nobody can find is worse than one that is absent. A scale needs a published per-bone multiplier array and
 * its own dirty epsilon beside the pose, and a tint needs a per-bone depth because the backend's clear is an
 * <em>undo</em> rather than a reset, which would be two counts of one stack shared with a consumer's own
 * {@code setBoneTint}. Both are named in {@code docs/pose-animations.md} as later phases.
 */
public final class AnimationStage {

    /**
     * Server ticks in one second.
     *
     * <p>Borrowed from {@link PoseAnimationBounds#TICKS_PER_SECOND}, which is
     * {@code EmissionCadence.CLIENT_TICK_HZ}, rather than written again: the keyframe grid is in ticks and
     * the step measures seconds, so this is the one conversion between them and a second copy of a protocol
     * constant is how two layers come to disagree about one.
     */
    private static final float TICKS_PER_SECOND = PoseAnimationBounds.TICKS_PER_SECOND;

    /**
     * Radians per degree.
     *
     * <p>A <strong>mathematical fact</strong>, the same one {@link BoneHolds} carries: the format speaks
     * degrees because every published angle in this api does, and a pose is radians because that is what a
     * trigonometric function takes. The conversion happens once, here.
     */
    private static final float DEGREES_TO_RADIANS = (float) (Math.PI / 180.0);

    /** Where a bone's {@link PoseChannel#GLOW} state lives in the stepped arrays. Structure, not tuning. */
    private static final int GLOW_SLOT = 0;

    /** Where a bone's {@link PoseChannel#VISIBLE} state lives. */
    private static final int VISIBLE_SLOT = 1;

    /** How many stepped states this stage drives per bone: a cardinality, in {@code RotationAxis.COUNT}'s sense. */
    private static final int STEPPED_SLOTS = 2;

    /** {@link #asserted}'s "the stage is not driving this slot" value. */
    private static final byte UNASSERTED = 0;

    /** {@link #asserted}'s "driving it, currently false" value. */
    private static final byte ASSERTED_FALSE = 1;

    /** {@link #asserted}'s "driving it, currently true" value. */
    private static final byte ASSERTED_TRUE = 2;

    /**
     * The stamp value a cleared accumulator carries.
     *
     * <p>Negative, and {@link #generation} is only ever positive, so a stamp can never collide with a
     * generation across the reset {@link #nextGeneration()} performs on overflow.
     */
    private static final int CLEARED = -1;

    private final @NotNull Rig rig;

    /**
     * Where a stepped channel's transitions go, or {@code null} for a model whose rendering cannot take one.
     *
     * <p>Resolved once, in the constructor, which is also what keeps the stepped arrays unallocated for a
     * simulation that could never send a transition anyway.
     */
    private final @Nullable BoneStateSink boneStates;

    /**
     * Every animation playing, sorted ascending by {@code (priority, start)} so that a contested write is
     * last-writer-wins. See the class note.
     */
    private final @NotNull List<LiveAnimation> live = new ArrayList<>();

    /** Three components, reused by every sample. One array, never a returned value. */
    private final float[] sampled = new float[RotationAxis.COUNT];

    /** Monotonic, so a restart sorts after everything that was already playing at its priority. */
    private long sequence;

    /**
     * Which step the accumulators below were last written on, which is what clears them without a fill.
     *
     * <p>Starts at zero and is pre-incremented, so the first generation is one and a zero-filled stamp array
     * never reads as current.
     */
    private int generation;

    /** Whether {@link #live}'s membership changed since the last {@link #reportIfChanged()}. */
    private boolean liveChanged;

    // ---- allocated on the first start; see the class note on why not in the constructor ----

    private float @Nullable [] addRadians;
    private int @Nullable [] addStamp;
    private float @Nullable [] replaceRadians;
    private float @Nullable [] replaceWeight;
    private int @Nullable [] replaceStamp;
    private int @Nullable [] touched;

    private int @Nullable [] steppedStamp;
    private boolean @Nullable [] steppedValue;
    private int @Nullable [] stagedSlots;
    private byte @Nullable [] asserted;
    private int @Nullable [] assertedSlots;

    private int assertedCount;

    /**
     * A stage for {@code rig} that cannot send a stepped channel.
     *
     * @param rig the rig whose bones its animations' track names resolve against
     */
    public AnimationStage(@NotNull Rig rig) {
        this(rig, null);
    }

    /**
     * A stage for {@code rig} whose stepped channels reach {@code boneStates}.
     *
     * @param rig        the rig whose bones its animations' track names resolve against. A track naming a
     *                   bone this rig does not have is skipped rather than refused, because the loader has
     *                   already reported it and a throw here would be on the simulation thread
     * @param boneStates where {@code glow} and {@code visible} transitions go, or {@code null} for a model
     *                   whose rendering cannot take a per-bone state. {@code null} and
     *                   {@link BoneStateSink#DISCARDING} differ: the second allocates the bookkeeping and
     *                   performs the resolution, which is what a test asserting "no transition was sent"
     *                   needs
     */
    public AnimationStage(@NotNull Rig rig, @Nullable BoneStateSink boneStates) {
        this.rig = Objects.requireNonNull(rig, "rig");
        this.boneStates = boneStates;
    }

    /**
     * Applies {@code requests}, advances every playing animation and writes the result into {@code pose}.
     *
     * <p>Takes no {@code PhysicsState}, and that is the enforcement rather than a convenience. See the class
     * note.
     *
     * @param requests     the instructions drained from the holder, exactly once, this step
     * @param pose         the step's pose, already carrying the base pose locomotion wrote
     * @param deltaSeconds seconds since the previous step, as the simulation measured them
     */
    public void advance(@NotNull AnimationRequests requests, @NotNull Pose pose, float deltaSeconds) {
        apply(requests);
        if (!this.live.isEmpty()) {
            advancePhases(deltaSeconds * TICKS_PER_SECOND);
        }
        if (this.live.isEmpty() && this.assertedCount == 0) {
            // Nothing playing and nothing owed: not one float of the pose is written and the sink is not
            // called, so the step of a model nobody is animating is unchanged to the bit.
            return;
        }
        nextGeneration();
        if (!this.live.isEmpty()) {
            writeRotations(pose);
        }
        if (this.boneStates != null) {
            resolveBoneStates(this.boneStates);
        }
    }

    /**
     * Whether nothing is playing.
     *
     * <p>The third term on {@link ModelSimulation}'s rest conjunction, and the whole of this layer's
     * integration with emission. {@code false} for <em>every</em> step on which any animation is live,
     * including one whose keyframes are flat for a stretch and one that is fading out: a live animation is
     * motion by definition, and the alternative — gating on whether the animation's own output moved — would
     * need a fourth epsilon in a fourth unit.
     *
     * <p>Leave this term out of the gate and a playing animation is computed every step and emitted on none
     * of them, because a resting model returns from {@code step} before the sink is ever called. That is the
     * {@code holdsDirty} defect's exact shape, one layer over.
     *
     * <p>Note this layer needs <strong>no pending-emission term</strong>, which looks like an omission and is
     * not: an animation's <em>end</em> is a pose change, so the dirty tracker sees it, and the animation
     * having made {@code atRest} false while it played is what cleared {@code restEmitted} — so the step that
     * discovers rest is the step that emits. A hold needs its own term because a held bone is an angle
     * standing still; an animation is not.
     *
     * @return whether the stage has settled
     */
    public boolean isSettled() {
        return this.live.isEmpty();
    }

    /** How many animations are playing, including ones that are blending out. */
    public int liveCount() {
        return this.live.size();
    }

    /**
     * Whether the animation keyed {@code key} is playing here.
     *
     * <p>A diagnostic and a test hook. A consumer asks {@link AnimationHolder#isPlaying(String)} instead,
     * which also accounts for instructions this stage has not drained yet.
     *
     * @param key the animation's key
     * @return whether this stage has it live
     */
    public boolean isLive(@NotNull String key) {
        return indexOf(key) >= 0;
    }

    /**
     * The keys this stage has live, when its membership changed since this was last asked.
     *
     * <p>{@code null} rather than an equal set when nothing changed, so a steadily playing model neither
     * allocates nor republishes. The caller hands a non-null answer to {@link AnimationHolder#report(Set)}.
     *
     * @return the live keys, or {@code null}
     */
    public @Nullable Set<String> reportIfChanged() {
        if (!this.liveChanged) {
            return null;
        }
        this.liveChanged = false;
        if (this.live.isEmpty()) {
            return Set.of();
        }
        final Set<String> keys = LinkedHashSet.newLinkedHashSet(this.live.size());
        for (int index = 0; index < this.live.size(); index++) {
            keys.add(this.live.get(index).key);
        }
        return Set.copyOf(keys);
    }

    /**
     * Forgets which stepped states this stage believes it asserted, <strong>without releasing them</strong>.
     *
     * <h2>Two halves, and the second is the one that is easy to get wrong</h2>
     * The playing animations and their phases are <em>kept</em>, which is {@link BoneHoldHolder}'s rule: a
     * calibration reload rebuilds the solver state and must not restart a boss's attack, and the holder that
     * carries the instruction belongs to the model rather than to the simulation. Whether an animation should
     * survive a <em>rebind</em> is an open question in {@code docs/pose-animations.md} §11; it does not arise
     * here, because a rebind builds a new simulation and therefore a new stage.
     *
     * <p>The asserted bone states are forgotten, and nothing is sent. A rebind hands the model a new renderer
     * handle that never received the glow this stage thinks it set, so believing otherwise would leave the
     * state unasserted for ever; releasing instead would send a transition to whatever handle is current,
     * which on a rebind is the wrong one. Forgetting re-asserts on the next step, which costs one redundant
     * renderer update after a reload that did not replace the handle and is the safe direction of the two.
     */
    public void reset() {
        if (this.assertedCount > 0) {
            final byte[] asserted = Objects.requireNonNull(this.asserted);
            final int[] assertedSlots = Objects.requireNonNull(this.assertedSlots);
            for (int index = 0; index < this.assertedCount; index++) {
                asserted[assertedSlots[index]] = UNASSERTED;
            }
            this.assertedCount = 0;
        }
    }

    // ------------------------------------------------------------------ instructions

    private void apply(@NotNull AnimationRequests requests) {
        for (int index = 0; index < requests.pendingCount(); index++) {
            final AnimationRequests.Request request = requests.requestAt(index);
            if (request instanceof AnimationRequests.Request.Play play) {
                start(play);
            } else {
                stop(request.key());
            }
        }
    }

    /**
     * Starts {@code play}, replacing any entry already under its name.
     *
     * <p>A restart rather than a no-op, which is the one behaviour this seam does not share with a bone hold:
     * a boss whose attack fires while the previous swing is still finishing wants the second swing. The entry
     * is rebuilt rather than rewound because a play may also carry a different priority or — after a reload —
     * a different {@link PoseAnimation} under the same name, and rebuilding makes all three one path.
     */
    private void start(@NotNull AnimationRequests.Request.Play play) {
        final String key = play.key();
        final int found = indexOf(key);
        if (found >= 0) {
            this.live.remove(found);
        }
        allocate();
        insert(new LiveAnimation(this.rig, play.animation(), play.priority(), ++this.sequence, key));
        this.liveChanged = true;
    }

    /**
     * Stops the animation keyed {@code key}, blending out over its own {@code blendOutTicks}.
     *
     * <p>An animation with no ramp is retired <em>here</em>, before the pose is written, so a stop means the
     * step it arrived on writes nothing for it. A second stop of something already stopping does not restart
     * the ramp.
     */
    private void stop(@NotNull String key) {
        final int found = indexOf(key);
        if (found < 0) {
            return;
        }
        final LiveAnimation stopping = this.live.get(found);
        if (stopping.animation.blendOutTicks() <= 0) {
            this.live.remove(found);
            this.liveChanged = true;
            return;
        }
        if (!stopping.stopping) {
            stopping.stopping = true;
            stopping.rampOutTicks = 0F;
        }
    }

    /** Advances every phase and retires whatever ended. Iterates backwards so a removal skips nothing. */
    private void advancePhases(float elapsedTicks) {
        for (int index = this.live.size() - 1; index >= 0; index--) {
            if (!this.live.get(index).advance(elapsedTicks)) {
                this.live.remove(index);
                this.liveChanged = true;
            }
        }
    }

    private int indexOf(@NotNull String key) {
        for (int index = 0; index < this.live.size(); index++) {
            if (this.live.get(index).key.equals(key)) {
                return index;
            }
        }
        return -1;
    }

    /** Inserts keeping {@link #live} ascending by {@code (priority, start)}. */
    private void insert(@NotNull LiveAnimation started) {
        int position = this.live.size();
        while (position > 0 && sortsAfter(this.live.get(position - 1), started)) {
            position--;
        }
        this.live.add(position, started);
    }

    private static boolean sortsAfter(@NotNull LiveAnimation existing, @NotNull LiveAnimation started) {
        return existing.priority > started.priority
                || (existing.priority == started.priority && existing.sequence > started.sequence);
    }

    // ------------------------------------------------------------------ the rotate channel

    private void writeRotations(@NotNull Pose pose) {
        final float[] addRadians = Objects.requireNonNull(this.addRadians);
        final int[] addStamp = Objects.requireNonNull(this.addStamp);
        final float[] replaceRadians = Objects.requireNonNull(this.replaceRadians);
        final float[] replaceWeight = Objects.requireNonNull(this.replaceWeight);
        final int[] replaceStamp = Objects.requireNonNull(this.replaceStamp);
        final int[] touched = Objects.requireNonNull(this.touched);
        final int generation = this.generation;
        int touchedCount = 0;

        for (int index = 0; index < this.live.size(); index++) {
            final LiveAnimation entry = this.live.get(index);
            final float weight = entry.weight();
            final List<PoseTrack> tracks = entry.animation.tracks();
            for (int position = 0; position < tracks.size(); position++) {
                final int bone = entry.bones[position];
                if (bone < 0) {
                    continue;
                }
                final PoseTrack track = tracks.get(position);
                final List<Keyframe> keyframes = track.channel(PoseChannel.ROTATE);
                if (keyframes == null) {
                    continue;
                }
                sample(keyframes, entry.phaseTicks, this.sampled);
                final int slot = bone * RotationAxis.COUNT;
                final boolean fresh = addStamp[bone] != generation && replaceStamp[bone] != generation;
                if (track.blend() == BlendMode.ADD) {
                    // The weight scales the contribution, so an add track's fade costs it nothing: fading a
                    // tail already at the channel's neutral value leaves it there.
                    final float pitch = this.sampled[0] * weight * DEGREES_TO_RADIANS;
                    final float yaw = this.sampled[1] * weight * DEGREES_TO_RADIANS;
                    final float roll = this.sampled[2] * weight * DEGREES_TO_RADIANS;
                    if (addStamp[bone] == generation) {
                        addRadians[slot] += pitch;
                        addRadians[slot + 1] += yaw;
                        addRadians[slot + 2] += roll;
                    } else {
                        addStamp[bone] = generation;
                        addRadians[slot] = pitch;
                        addRadians[slot + 1] = yaw;
                        addRadians[slot + 2] = roll;
                    }
                } else {
                    // Last writer wins, because the list ascends by (priority, start). The weight is kept
                    // beside the target rather than applied to it: a replace mixes toward the BASE pose, and
                    // the base is not zero — which is the whole reason a one-shot's own tail is faded.
                    replaceStamp[bone] = generation;
                    replaceRadians[slot] = this.sampled[0] * DEGREES_TO_RADIANS;
                    replaceRadians[slot + 1] = this.sampled[1] * DEGREES_TO_RADIANS;
                    replaceRadians[slot + 2] = this.sampled[2] * DEGREES_TO_RADIANS;
                    replaceWeight[bone] = weight;
                }
                if (fresh) {
                    touched[touchedCount++] = bone;
                }
            }
        }

        for (int index = 0; index < touchedCount; index++) {
            final int bone = touched[index];
            final int slot = bone * RotationAxis.COUNT;
            // Replace first, add second: the replace takes the bone away from the gait and the overlay then
            // sums on top of it. Reversed, the absolute write would erase the overlay.
            if (replaceStamp[bone] == generation) {
                final float weight = replaceWeight[bone];
                pose.set(bone,
                        mix(pose.pitch(bone), replaceRadians[slot], weight),
                        mix(pose.yaw(bone), replaceRadians[slot + 1], weight),
                        mix(pose.roll(bone), replaceRadians[slot + 2], weight));
            }
            if (addStamp[bone] == generation) {
                pose.add(bone, addRadians[slot], addRadians[slot + 1], addRadians[slot + 2]);
            }
        }
    }

    /**
     * The three components of a continuous channel at {@code phase} ticks, into {@code out}.
     *
     * <p>Before the first keyframe and past the last, the channel <strong>holds</strong> that keyframe's
     * value. Holding is the only answer that makes a {@code duration} longer than the last keyframe mean
     * anything — which is how a looping animation gets a tail of stillness without a redundant keyframe —
     * and the only one that does not invent a pose the author never wrote.
     *
     * <p>The easing is read off the keyframe a segment <em>ends</em> at, which is how an animator says "ease
     * into this pose". {@link pandastic.studio.models.api.animation.Easing#STEP} needs no branch of its own:
     * it returns a progress of zero, and {@link #mix} at zero is the segment's start value, which is exactly
     * "hold the start until the next keyframe replaces it".
     */
    private static void sample(@NotNull List<Keyframe> keyframes, float phase, float[] out) {
        final Keyframe first = keyframes.getFirst();
        if (phase <= first.tick()) {
            write(first, out);
            return;
        }
        final Keyframe last = keyframes.getLast();
        if (phase >= last.tick()) {
            write(last, out);
            return;
        }
        int index = 1;
        while (index < keyframes.size() && keyframes.get(index).tick() <= phase) {
            index++;
        }
        // Both casts are safe by construction: PoseTrack refuses a channel whose keyframes are not all of
        // the shape that channel declares, so a continuous channel holds nothing but vectors.
        final Keyframe.Vector from = (Keyframe.Vector) keyframes.get(index - 1);
        final Keyframe.Vector to = (Keyframe.Vector) keyframes.get(index);
        final float eased = to.easing().apply((phase - from.tick()) / (float) (to.tick() - from.tick()));
        out[0] = mix(from.x(), to.x(), eased);
        out[1] = mix(from.y(), to.y(), eased);
        out[2] = mix(from.z(), to.z(), eased);
    }

    private static void write(@NotNull Keyframe keyframe, float[] out) {
        final Keyframe.Vector vector = (Keyframe.Vector) keyframe;
        out[0] = vector.x();
        out[1] = vector.y();
        out[2] = vector.z();
    }

    /**
     * Linear interpolation that is <strong>exact at both ends</strong>.
     *
     * <p>{@code a + (b - a) * 1F} is not always {@code b} in single precision — measured over whole-degree
     * pairs, a base pose of −45° and an authored angle of −105° is one of many that misses by one ulp. The
     * magnitude is around {@code 7e-6} degrees and nothing on a screen could ever show it, so this guard is
     * not about the picture: it is about the <em>claim</em>. A {@code replace} track at full weight is
     * documented to put the bone at the angle its author wrote, which is a statement a consumer may assert
     * and a test may pin bit for bit, and it would otherwise be false for most of the angles a rig uses.
     * The visualiser's own {@code mix} is written the same way, which is part of what lets the two agree.
     *
     * <p>The lower guard is belt and braces rather than load-bearing — {@code (b - a) * 0F} is a zero and
     * {@code a + ±0F} is {@code a} — but it is what makes {@code Easing#STEP} obviously, rather than
     * incidentally, a hold of the segment's start value.
     */
    private static float mix(float from, float to, float progress) {
        if (progress <= 0F) {
            return from;
        }
        if (progress >= 1F) {
            return to;
        }
        return from + (to - from) * progress;
    }

    // ------------------------------------------------------------------ the stepped channels

    /**
     * Sends whatever {@code glow} and {@code visible} transitions this step owes, and releases a bone no live
     * animation drives any more.
     *
     * <p>Runs even when nothing is live, because that is the step a release is owed on.
     */
    private void resolveBoneStates(@NotNull BoneStateSink sink) {
        final int[] steppedStamp = Objects.requireNonNull(this.steppedStamp);
        final boolean[] steppedValue = Objects.requireNonNull(this.steppedValue);
        final int[] stagedSlots = Objects.requireNonNull(this.stagedSlots);
        final byte[] asserted = Objects.requireNonNull(this.asserted);
        final int[] assertedSlots = Objects.requireNonNull(this.assertedSlots);
        final int generation = this.generation;
        int stagedCount = 0;

        for (int index = 0; index < this.live.size(); index++) {
            final LiveAnimation entry = this.live.get(index);
            if (!entry.stepped) {
                continue;
            }
            final List<PoseTrack> tracks = entry.animation.tracks();
            for (int position = 0; position < tracks.size(); position++) {
                final int bone = entry.bones[position];
                if (bone < 0) {
                    continue;
                }
                final PoseTrack track = tracks.get(position);
                stagedCount = stage(track, PoseChannel.GLOW, bone * STEPPED_SLOTS + GLOW_SLOT,
                        entry.phaseTicks, generation, stagedCount);
                stagedCount = stage(track, PoseChannel.VISIBLE, bone * STEPPED_SLOTS + VISIBLE_SLOT,
                        entry.phaseTicks, generation, stagedCount);
            }
        }

        // Released first, so a bone handed from one animation to another in the same step is not released
        // after it was re-asserted.
        for (int index = this.assertedCount - 1; index >= 0; index--) {
            final int slot = assertedSlots[index];
            if (steppedStamp[slot] == generation) {
                continue;
            }
            send(sink, slot, neutralOf(slot));
            asserted[slot] = UNASSERTED;
            assertedSlots[index] = assertedSlots[this.assertedCount - 1];
            this.assertedCount--;
        }

        for (int index = 0; index < stagedCount; index++) {
            final int slot = stagedSlots[index];
            final boolean desired = steppedValue[slot];
            final byte want = desired ? ASSERTED_TRUE : ASSERTED_FALSE;
            if (asserted[slot] == want) {
                continue;
            }
            if (asserted[slot] == UNASSERTED) {
                assertedSlots[this.assertedCount++] = slot;
            }
            asserted[slot] = want;
            send(sink, slot, desired);
        }
    }

    /** Stages one channel of one track, last writer winning, and returns the new staged count. */
    private int stage(
            @NotNull PoseTrack track,
            @NotNull PoseChannel channel,
            int slot,
            float phase,
            int generation,
            int stagedCount
    ) {
        final List<Keyframe> keyframes = track.channel(channel);
        if (keyframes == null) {
            return stagedCount;
        }
        final int[] steppedStamp = Objects.requireNonNull(this.steppedStamp);
        final boolean[] steppedValue = Objects.requireNonNull(this.steppedValue);
        int staged = stagedCount;
        if (steppedStamp[slot] != generation) {
            steppedStamp[slot] = generation;
            Objects.requireNonNull(this.stagedSlots)[staged++] = slot;
        }
        steppedValue[slot] = sampleFlag(keyframes, phase);
        return staged;
    }

    /**
     * The value of a stepped channel at {@code phase}: the last keyframe at or before it, holding the first
     * one's value before that.
     *
     * <p>A stepped channel ignores the blend weight entirely, because a boolean has no fade — it is in force
     * for as long as the animation is <em>live</em>, from the first step, through the blend-in, which has
     * nothing to say about it.
     */
    private static boolean sampleFlag(@NotNull List<Keyframe> keyframes, float phase) {
        Keyframe.Flag current = (Keyframe.Flag) keyframes.getFirst();
        for (int index = 1; index < keyframes.size(); index++) {
            final Keyframe.Flag candidate = (Keyframe.Flag) keyframes.get(index);
            if (candidate.tick() > phase) {
                break;
            }
            current = candidate;
        }
        return current.value();
    }

    private void send(@NotNull BoneStateSink sink, int slot, boolean value) {
        final String bone = this.rig.bone(slot / STEPPED_SLOTS).name();
        if (slot % STEPPED_SLOTS == GLOW_SLOT) {
            sink.setBoneGlow(bone, value);
        } else {
            sink.setBoneVisible(bone, value);
        }
    }

    private static boolean neutralOf(int slot) {
        return slot % STEPPED_SLOTS == GLOW_SLOT
                ? BoneStateSink.NEUTRAL_GLOW
                : BoneStateSink.NEUTRAL_VISIBLE;
    }

    // ------------------------------------------------------------------ bookkeeping

    /**
     * Moves the stamp the accumulators are cleared by.
     *
     * <p>The overflow branch is what makes the comparison exact for ever rather than for the first one-point-one
     * years of uptime: at {@link Integer#MAX_VALUE} the counter would wrap into the range the stamps hold, so
     * one bone per wrap would read as already-written and accumulate onto a stale value for one step. Resetting
     * to {@link #CLEARED}, which the counter never takes, removes the question instead of bounding it.
     */
    private void nextGeneration() {
        if (this.generation == Integer.MAX_VALUE) {
            this.generation = 0;
            Arrays.fill(Objects.requireNonNull(this.addStamp), CLEARED);
            Arrays.fill(Objects.requireNonNull(this.replaceStamp), CLEARED);
            if (this.steppedStamp != null) {
                Arrays.fill(this.steppedStamp, CLEARED);
            }
        }
        this.generation++;
    }

    /** Allocates the accumulators the first time anything plays. See the class note. */
    private void allocate() {
        if (this.addRadians != null) {
            return;
        }
        final int bones = this.rig.boneCount();
        this.addRadians = new float[bones * RotationAxis.COUNT];
        this.addStamp = new int[bones];
        this.replaceRadians = new float[bones * RotationAxis.COUNT];
        this.replaceWeight = new float[bones];
        this.replaceStamp = new int[bones];
        this.touched = new int[bones];
        if (this.boneStates != null) {
            final int slots = bones * STEPPED_SLOTS;
            this.steppedStamp = new int[slots];
            this.steppedValue = new boolean[slots];
            this.stagedSlots = new int[slots];
            this.asserted = new byte[slots];
            this.assertedSlots = new int[slots];
        }
    }

    @Override
    public @NotNull String toString() {
        return "AnimationStage[" + this.rig.getName() + ", " + this.live.size() + " live]";
    }

    /**
     * One playing animation: where it is, how loud it is, and which rig bone each of its tracks drives.
     *
     * <p>Mutable and owned by the stage. The bone indices are resolved <strong>once, here</strong>, which is
     * what keeps the per-step path free of {@code Rig.indexOf} and therefore free of a string normalisation
     * per track per step.
     */
    private static final class LiveAnimation {

        private final @NotNull PoseAnimation animation;
        private final @NotNull String key;
        private final int priority;
        private final long sequence;

        /** One rig bone index per track, parallel to {@code animation.tracks()}; {@code -1} for a bone the rig lacks. */
        private final int[] bones;

        /** Whether any track declares a channel {@link AnimationStage#resolveBoneStates} would send. */
        private final boolean stepped;

        /** Where the channels are read, wrapped for a loop and clamped at the duration for a one-shot. */
        private float phaseTicks;

        /** How far into the blend-in, clamped at {@code blendInTicks} so it cannot grow without bound. */
        private float rampInTicks;

        private boolean stopping;

        /** How far into the blend-out of a stop; meaningless until {@link #stopping}. */
        private float rampOutTicks;

        /**
         * Whether a one-shot's phase has reached its duration, so the <em>next</em> step retires it.
         *
         * <p>One step of grace, and it is not slack: without it the author's <strong>last keyframe is never
         * written</strong>. The phase is clamped at the duration, so "retire once the phase reaches it" and
         * "retire once the phase passes it" are the same step — and an animation whose closing pose is its
         * last keyframe, with no blend-out to fade it, would hand back to the base pose having never shown
         * the pose it was drawn to end on. The visualiser's own {@code isLive} is {@code elapsed <= duration}
         * for this reason and a sampling test caught the disagreement.
         *
         * <p>Deliberately <em>not</em> mirrored on the stop path, where this layer retires on the step the
         * ramp completes rather than one after. The difference is that a stopped animation's extra step
         * carries a weight of exactly zero by construction — it writes nothing and would only delay a
         * stepped channel's release — whereas a one-shot's carries the author's own value.
         */
        private boolean ended;

        LiveAnimation(
                @NotNull Rig rig,
                @NotNull PoseAnimation animation,
                int priority,
                long sequence,
                @NotNull String key
        ) {
            this.animation = animation;
            this.key = key;
            this.priority = priority;
            this.sequence = sequence;
            final List<PoseTrack> tracks = animation.tracks();
            this.bones = new int[tracks.size()];
            boolean stepped = false;
            for (int position = 0; position < tracks.size(); position++) {
                final PoseTrack track = tracks.get(position);
                final OptionalInt resolved = rig.indexOf(track.boneName());
                this.bones[position] = resolved.orElse(-1);
                stepped |= track.has(PoseChannel.GLOW) || track.has(PoseChannel.VISIBLE);
            }
            this.stepped = stepped;
        }

        /**
         * Advances by {@code elapsedTicks} and answers whether this animation is still playing.
         *
         * <p>A looping phase is taken modulo the duration rather than decremented in a loop, so a step that
         * covers many cycles — the first one after a stall — costs the same as any other. The span between
         * the last keyframe and the duration <em>holds</em>, so a loop's tail of stillness comes out of the
         * sampler rather than out of a special case here.
         *
         * @return whether it is still live
         */
        boolean advance(float elapsedTicks) {
            if (this.ended) {
                return false;
            }
            final int duration = this.animation.durationTicks();
            this.phaseTicks += elapsedTicks;
            if (this.animation.isLooping()) {
                if (this.phaseTicks >= duration) {
                    this.phaseTicks %= duration;
                }
            } else if (this.phaseTicks >= duration) {
                this.phaseTicks = duration;
                this.ended = true;
            }
            final int blendIn = this.animation.blendInTicks();
            if (this.rampInTicks < blendIn) {
                this.rampInTicks = Math.min(blendIn, this.rampInTicks + elapsedTicks);
            }
            if (this.stopping) {
                this.rampOutTicks += elapsedTicks;
                return this.rampOutTicks < this.animation.blendOutTicks();
            }
            return true;
        }

        /**
         * This animation's weight, in {@code [0, 1]}.
         *
         * <p>The ramp up runs from the instant it started; the ramp down runs to the instant it is
         * <em>retired</em>, which is {@code blendOutTicks} after a stop and the last {@code blendOutTicks} of
         * the duration for a one-shot. The smaller of the two wins, so an animation whose two ramps are
         * longer than its own duration never reaches full weight — which the loader warns about, because the
         * motion then never plays at the amplitude it was drawn at.
         *
         * <p>A one-shot's own tail is faded and that was <strong>not</strong> the first answer. The argument
         * against — an author's last keyframe <em>is</em> the ending, so fading over it compresses the motion
         * they drew — is true of an {@code add} track and false of a {@code replace} one: that writes the bone
         * absolutely, so what it hands back to on retirement is the base pose, and the gait is not at zero.
         * Fading the contribution toward the base is the only hand-off continuous for both modes.
         */
        float weight() {
            final int blendIn = this.animation.blendInTicks();
            final float in = blendIn <= 0 ? 1F : Math.clamp(this.rampInTicks / blendIn, 0F, 1F);
            final int blendOut = this.animation.blendOutTicks();
            if (this.stopping) {
                // A stop with no declared ramp is retired by stop(...) before the pose is written, so this
                // is reached only by a stop that arrived on an earlier step of a zero-ramp animation —
                // which cannot happen — and by a defensive reading of the same thing.
                return blendOut <= 0
                        ? 0F
                        : Math.min(in, Math.clamp((blendOut - this.rampOutTicks) / blendOut, 0F, 1F));
            }
            if (blendOut <= 0 || this.animation.isLooping()) {
                return in;
            }
            return Math.min(in,
                    Math.clamp((this.animation.durationTicks() - this.phaseTicks) / blendOut, 0F, 1F));
        }
    }
}
