package pandastic.studio.models.internal.sim;

import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.animation.BlendMode;
import pandastic.studio.models.api.animation.Easing;
import pandastic.studio.models.api.animation.Keyframe;
import pandastic.studio.models.api.animation.PoseAnimation;
import pandastic.studio.models.api.animation.PoseChannel;
import pandastic.studio.models.api.pose.Pose;
import pandastic.studio.models.api.rig.Rig;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the animation stage computes: the curve, the weight, the two blend modes and the layering between
 * several animations.
 *
 * <h2>The stage is driven directly, with no simulation around it</h2>
 * Everything here is pure arithmetic over a {@link Pose}, so the ordering story — after locomotion, before
 * the solver, with the physics still live — is pinned by {@code ModelSimulationAnimationTest} instead. The
 * split is deliberate: a suite that asserted both would not be able to say which half a failure was in.
 *
 * <h2>Angles are compared in radians with a tolerance, except where exactness is the claim</h2>
 * The format speaks degrees and a {@code Pose} holds radians, so every expectation here is
 * {@code toRadians(...)}. A tolerance is right for anything reached through an interpolation, and wrong for
 * the two places this layer promises an exact value: a {@code replace} at full weight must land on the angle
 * its author wrote, and a bone nobody animated must be bit-identical. Both are asserted with no tolerance.
 */
class AnimationStageTest {

    private static final String RIG_NAME = "krampus";

    private static final int BODY = 0;
    private static final int HEAD = 1;
    private static final int ARM = 2;
    private static final int HAND = 3;

    private static final Rig RIG = SimFixtures.rig(RIG_NAME, "krampus")
            .root("body")
            .bone("head", "body", null)
            .bone("arm", "body", null)
            .bone("hand", "arm", null)
            .build();

    private final AnimationHolder holder = new AnimationHolder(() -> AnimationFixtures.BOUNDS
            .maxConcurrentAnimations());
    private final AnimationFixtures.RecordingBoneStates states =
            new AnimationFixtures.RecordingBoneStates();
    private final Pose pose = new Pose(RIG.boneCount());

    private AnimationStage stage = new AnimationStage(RIG);

    /**
     * Advances one step of {@code ticks} ticks, resetting the pose first the way the simulation does.
     *
     * <p>Seconds, because that is what the stage measures and what the loop hands it. {@code ticks / 20F}
     * followed by the stage's own {@code × 20F} round-trips exactly for every value used here, which is why
     * the phase assertions below can be stated in whole ticks.
     */
    private void step(float ticks) {
        this.pose.reset();
        this.stage.advance(this.holder.drain(), this.pose, ticks / 20F);
        final Set<String> report = this.stage.reportIfChanged();
        if (report != null) {
            this.holder.report(report);
        }
    }

    /** Advances {@code count} one-tick steps, which is what a 20 Hz loop would do. */
    private void stepTicks(int count) {
        for (int tick = 0; tick < count; tick++) {
            step(1F);
        }
    }

    private static float degrees(int bone, Pose pose) {
        return (float) Math.toDegrees(pose.pitch(bone));
    }

    // ------------------------------------------------------------------ the curve

    @Test
    void aChannelHoldsItsFirstValueBeforeItsFirstKeyframe() {
        this.holder.play(AnimationFixtures.animation("late", RIG_NAME)
                .track(AnimationFixtures.rotate("arm", BlendMode.ADD,
                        AnimationFixtures.at(5, 40F, 0F, 0F),
                        AnimationFixtures.at(10, 40F, 0F, 0F)))
                .build());

        step(0F);

        assertEquals(40F, degrees(ARM, this.pose), 0.01F,
                "a channel whose first keyframe is at t=5 holds that value before it, because inventing a"
                        + " ramp from zero would be a pose the author never wrote");
    }

    @Test
    void aChannelHoldsItsLastValueForTheTailADeclaredDurationAdds() {
        // The shipped ear twitch's shape: the motion ends long before the duration does, and the span
        // between them is the stillness the author asked for without a redundant keyframe saying so.
        this.holder.play(AnimationFixtures.animation("twitch", RIG_NAME)
                .duration(40)
                .track(AnimationFixtures.rotate("head", BlendMode.ADD,
                        AnimationFixtures.at(0, 0F, 0F, 0F),
                        AnimationFixtures.at(8, 12F, 0F, 0F)))
                .build());

        stepTicks(20);

        assertEquals(12F, degrees(HEAD, this.pose), 0.01F,
                "past the last keyframe the channel holds, so the tail is still rather than returning");
    }

    @Test
    void aLinearSegmentIsHalfWayAtHalfWay() {
        this.holder.play(AnimationFixtures.sweep("sweep", RIG_NAME, "arm", 10, 100F));

        stepTicks(5);

        assertEquals(50F, degrees(ARM, this.pose), 0.01F);
    }

    /**
     * The easing belongs to the keyframe the segment <em>ends</em> at.
     *
     * <p>Read off the start instead, the same word would mean "leaving" on one keyframe and "arriving" on
     * the next — so this asserts both directions: {@code ease-in} on the ending keyframe bends the curve,
     * and the identical easing on the <em>first</em> keyframe does nothing at all.
     */
    @Test
    void theEasingIsReadOffTheKeyframeASegmentEndsAt() {
        final float onTheEnd = afterFiveTicks(AnimationFixtures.animation("eased", RIG_NAME)
                .track(AnimationFixtures.rotate("arm", BlendMode.ADD,
                        AnimationFixtures.at(0, 0F, 0F, 0F),
                        AnimationFixtures.at(10, Easing.EASE_IN, 100F, 0F, 0F)))
                .build());
        final float onTheStart = afterFiveTicks(AnimationFixtures.animation("front", RIG_NAME)
                .track(AnimationFixtures.rotate("arm", BlendMode.ADD,
                        AnimationFixtures.at(0, Easing.EASE_IN, 0F, 0F, 0F),
                        AnimationFixtures.at(10, 100F, 0F, 0F)))
                .build());

        assertAll(
                () -> assertEquals(25F, onTheEnd, 0.01F, "u squared at the half-way point is a quarter"),
                () -> assertEquals(50F, onTheStart, 0.01F,
                        "the same easing on the keyframe the segment LEAVES changes nothing, which is what"
                                + " makes the first keyframe's easing meaningless rather than ambiguous"));
    }

    /** Runs {@code animation} for five ticks on a stage and holder of its own, and reads the arm. */
    private static float afterFiveTicks(PoseAnimation animation) {
        final AnimationHolder holder =
                new AnimationHolder(() -> AnimationFixtures.BOUNDS.maxConcurrentAnimations());
        final AnimationStage stage = new AnimationStage(RIG);
        final Pose pose = new Pose(RIG.boneCount());
        holder.play(animation);
        for (int tick = 0; tick < 5; tick++) {
            pose.reset();
            stage.advance(holder.drain(), pose, 1F / 20F);
        }
        return degrees(ARM, pose);
    }

    @Test
    void stepHoldsTheSegmentsStartValueForItsWholeLength() {
        this.holder.play(AnimationFixtures.animation("snap", RIG_NAME)
                .track(AnimationFixtures.rotate("arm", BlendMode.ADD,
                        AnimationFixtures.at(0, 10F, 0F, 0F),
                        AnimationFixtures.at(10, Easing.STEP, 90F, 0F, 0F)))
                .build());

        stepTicks(9);
        final float beforeTheJump = degrees(ARM, this.pose);
        stepTicks(1);

        assertAll(
                () -> assertEquals(10F, beforeTheJump, 0.01F,
                        "a step easing holds the start value for the whole segment, which is what an author"
                                + " writes when they want a snap rather than getting one by accident"),
                () -> assertEquals(90F, degrees(ARM, this.pose), 0.01F));
    }

    // ------------------------------------------------------------------ the blend weight

    @Test
    void anAddContributionIsScaledByTheBlendInRamp() {
        this.holder.play(AnimationFixtures.animation("ramped", RIG_NAME)
                .blendInTicks(4)
                .duration(40)
                .track(AnimationFixtures.rotate("arm", BlendMode.ADD,
                        AnimationFixtures.at(0, 80F, 0F, 0F)))
                .build());

        stepTicks(1);
        final float quarter = degrees(ARM, this.pose);
        stepTicks(1);
        final float half = degrees(ARM, this.pose);
        stepTicks(2);
        final float whole = degrees(ARM, this.pose);

        assertAll(
                () -> assertEquals(20F, quarter, 0.01F),
                () -> assertEquals(40F, half, 0.01F),
                () -> assertEquals(80F, whole, 0.01F,
                        "the ramp reaches full weight at blendInTicks and stays there"));
    }

    /**
     * A one-shot's own tail is faded, which was <strong>not</strong> the first answer.
     *
     * <p>The argument against is that an author's last keyframe <em>is</em> the ending, so fading over it
     * compresses the motion they drew. True of an {@code add} track and false of a {@code replace} one,
     * which hands back to the base pose rather than to zero — so fading is the only hand-off continuous for
     * both modes. The visualiser established it before a line of Java existed, and this is the assertion
     * that would fail if somebody restored the first reading.
     */
    @Test
    void aOneShotsOwnTailIsFadedOut() {
        this.holder.play(AnimationFixtures.animation("slam", RIG_NAME)
                .blendOutTicks(4)
                .track(AnimationFixtures.rotate("arm", BlendMode.ADD,
                        AnimationFixtures.at(0, 90F, 0F, 0F),
                        AnimationFixtures.at(20, 90F, 0F, 0F)))
                .build());

        stepTicks(16);
        final float full = degrees(ARM, this.pose);
        stepTicks(2);
        final float fading = degrees(ARM, this.pose);

        assertAll(
                () -> assertEquals(90F, full, 0.01F, "full weight until the tail begins"),
                () -> assertEquals(45F, fading, 0.01F,
                        "two ticks into a four-tick tail is half weight, on the animation's own last"
                                + " keyframe value"));
    }

    @Test
    void aLoopNeverFadesUntilSomebodyStopsIt() {
        this.holder.play(AnimationFixtures.animation("breathe", RIG_NAME)
                .loop(true)
                .blendOutTicks(4)
                .track(AnimationFixtures.rotate("body", BlendMode.ADD,
                        AnimationFixtures.at(0, 6F, 0F, 0F),
                        AnimationFixtures.at(20, 6F, 0F, 0F)))
                .build());

        stepTicks(19);
        final float nearTheEnd = degrees(BODY, this.pose);
        stepTicks(2);

        assertAll(
                () -> assertEquals(6F, nearTheEnd, 0.01F,
                        "a loop has no ending to fade to, so the tail of its duration is not one"),
                () -> assertEquals(6F, degrees(BODY, this.pose), 0.01F),
                () -> assertFalse(this.stage.isSettled(), "and it is still playing after the wrap"));
    }

    @Test
    void aStopBlendsOutOverTheAnimationsOwnRamp() {
        this.holder.play(AnimationFixtures.animation("hold", RIG_NAME)
                .loop(true)
                .blendOutTicks(4)
                .track(AnimationFixtures.rotate("arm", BlendMode.ADD,
                        AnimationFixtures.at(0, 60F, 0F, 0F),
                        AnimationFixtures.at(20, 60F, 0F, 0F)))
                .build());
        stepTicks(5);

        this.holder.stop("hold");
        stepTicks(1);
        final float threeQuarters = degrees(ARM, this.pose);
        stepTicks(2);
        final float quarter = degrees(ARM, this.pose);
        stepTicks(1);

        assertAll(
                () -> assertEquals(45F, threeQuarters, 0.01F),
                () -> assertEquals(15F, quarter, 0.01F),
                () -> assertTrue(this.stage.isSettled(),
                        "and it is retired once the ramp has run, not before"),
                () -> assertEquals(0F, this.pose.pitch(ARM),
                        "a retired animation writes nothing at all"));
    }

    @Test
    void aStopOfAnAnimationWithNoRampWritesNothingOnTheStepItArrives() {
        this.holder.play(AnimationFixtures.animation("abrupt", RIG_NAME)
                .loop(true)
                .track(AnimationFixtures.rotate("arm", BlendMode.ADD,
                        AnimationFixtures.at(0, 60F, 0F, 0F),
                        AnimationFixtures.at(20, 60F, 0F, 0F)))
                .build());
        stepTicks(3);
        assertEquals(60F, degrees(ARM, this.pose), 0.01F);

        this.holder.stop("abrupt");
        stepTicks(1);

        assertAll(
                () -> assertEquals(0F, this.pose.pitch(ARM),
                        "an animation with no declared ramp is retired before the pose is written, so stop"
                                + " means stop rather than meaning one more step at zero weight"),
                () -> assertTrue(this.stage.isSettled()));
    }

    // ------------------------------------------------------------------ the blend modes

    @Test
    void anAddTrackSumsOntoWhateverWroteTheBoneFirst() {
        this.holder.play(AnimationFixtures.pose("lean", RIG_NAME)
                .track(AnimationFixtures.rotate("arm", BlendMode.ADD,
                        AnimationFixtures.at(0, 10F, 0F, 0F)))
                .build());

        this.pose.reset();
        this.pose.set(ARM, (float) Math.toRadians(30D), 0F, 0F);
        this.stage.advance(this.holder.drain(), this.pose, 0F);

        assertEquals(40F, degrees(ARM, this.pose), 0.01F,
                "an overlay rides on top of the gait rather than replacing it");
    }

    /**
     * A {@code replace} erases the base pose on its own bone and on no other.
     *
     * <p>Which is the instruction a boss attack needs and is unrepresentable from anywhere but after
     * locomotion. The second half of the assertion is the one that matters: the <em>sibling</em> bone the
     * gait also wrote keeps its stride, so a replace stops one limb walking rather than the model.
     */
    /**
     * A {@code replace} erases the base pose on its own bone, on no other, and lands <em>exactly</em> on the
     * authored angle.
     *
     * <p>The angles are not arbitrary. A base of −45° with an authored −105° is one of the whole-degree
     * pairs for which {@code a + (b − a) * 1F} misses {@code b} by an ulp in single precision, so this is
     * what pins {@code AnimationStage.mix}'s upper guard: with the guard removed the first assertion fails
     * and nothing else in the suite does. The first version of this test used 30° and −95°, which happen to
     * round back exactly, and it passed against the naive expression — a reminder that an exactness claim is
     * only pinned by values chosen to break it.
     */
    @Test
    void aReplaceTrackTakesItsOwnBoneAwayFromTheBasePoseAndNoOther() {
        this.holder.play(AnimationFixtures.pose("strike", RIG_NAME)
                .track(AnimationFixtures.rotate("arm", BlendMode.REPLACE,
                        AnimationFixtures.at(0, -105F, 0F, 0F)))
                .build());

        this.pose.reset();
        this.pose.set(ARM, (float) Math.toRadians(-45D), 0F, 0F);
        this.pose.set(HEAD, (float) Math.toRadians(7D), 0F, 0F);
        this.stage.advance(this.holder.drain(), this.pose, 0F);

        assertAll(
                () -> assertEquals((float) Math.toRadians(-105D), this.pose.pitch(ARM),
                        "a replace at full weight lands EXACTLY on the authored angle, which is a statement a"
                                + " consumer may assert and would otherwise be false for most rig angles"),
                () -> assertEquals((float) Math.toRadians(7D), this.pose.pitch(HEAD),
                        "and the bone it does not name is bit-identical"));
    }

    @Test
    void twoAddTracksOnOneBoneSum() {
        this.holder.play(AnimationFixtures.pose("one", RIG_NAME)
                .track(AnimationFixtures.rotate("arm", BlendMode.ADD,
                        AnimationFixtures.at(0, 10F, 0F, 0F)))
                .build());
        this.holder.play(AnimationFixtures.pose("two", RIG_NAME)
                .track(AnimationFixtures.rotate("arm", BlendMode.ADD,
                        AnimationFixtures.at(0, 25F, 0F, 0F)))
                .build());

        step(0F);

        assertEquals(35F, degrees(ARM, this.pose), 0.01F,
                "every add contribution sums: commutative, order-free, and needing no priority at all");
    }

    @Test
    void theHighestPriorityReplaceWinsAndAnAddStillSumsOnTopOfIt() {
        this.holder.play(AnimationFixtures.pose("low", RIG_NAME)
                .priority(1)
                .track(AnimationFixtures.rotate("arm", BlendMode.REPLACE,
                        AnimationFixtures.at(0, 10F, 0F, 0F)))
                .build());
        this.holder.play(AnimationFixtures.pose("high", RIG_NAME)
                .priority(9)
                .track(AnimationFixtures.rotate("arm", BlendMode.REPLACE,
                        AnimationFixtures.at(0, -40F, 0F, 0F)))
                .build());
        this.holder.play(AnimationFixtures.pose("overlay", RIG_NAME)
                .priority(5)
                .track(AnimationFixtures.rotate("arm", BlendMode.ADD,
                        AnimationFixtures.at(0, 3F, 0F, 0F)))
                .build());

        step(0F);

        assertEquals(-37F, degrees(ARM, this.pose), 0.01F,
                "at most one replace wins per bone — the highest priority, not the last played — and the"
                        + " overlay sums on top of the winner whatever its own priority is");
    }

    @Test
    void aTieBetweenTwoReplacesGoesToTheLaterStart() {
        this.holder.play(AnimationFixtures.pose("first", RIG_NAME)
                .track(AnimationFixtures.rotate("arm", BlendMode.REPLACE,
                        AnimationFixtures.at(0, 10F, 0F, 0F)))
                .build());
        this.holder.play(AnimationFixtures.pose("second", RIG_NAME)
                .track(AnimationFixtures.rotate("arm", BlendMode.REPLACE,
                        AnimationFixtures.at(0, 70F, 0F, 0F)))
                .build());

        step(0F);

        assertEquals(70F, degrees(ARM, this.pose), 0.01F,
                "equal priorities are broken by the later start, which is the newer instruction");
    }

    @Test
    void aBoneNoTrackNamesIsNotWrittenAtAll() {
        this.holder.play(AnimationFixtures.sweep("sweep", RIG_NAME, "arm", 10, 90F));

        this.pose.reset();
        this.pose.set(HAND, 0.125F, -0.25F, 0.5F);
        this.stage.advance(this.holder.drain(), this.pose, 0.25F);

        assertAll(
                () -> assertEquals(0.125F, this.pose.pitch(HAND)),
                () -> assertEquals(-0.25F, this.pose.yaw(HAND)),
                () -> assertEquals(0.5F, this.pose.roll(HAND),
                        "not one float of an unanimated bone is touched, which is what makes the stage free"
                                + " for the bones an animation does not name — note the hand is a CHILD of"
                                + " the animated arm, so this is also the statement that the stage does not"
                                + " propagate down the hierarchy; the renderer's dirty tracking does"));
    }

    @Test
    void aTrackNamingABoneTheRigDoesNotHaveIsSkippedRatherThanRefused() {
        this.holder.play(AnimationFixtures.pose("mismatched", RIG_NAME)
                .track(AnimationFixtures.rotate("tail", BlendMode.ADD,
                        AnimationFixtures.at(0, 45F, 0F, 0F)))
                .track(AnimationFixtures.rotate("arm", BlendMode.ADD,
                        AnimationFixtures.at(0, 15F, 0F, 0F)))
                .build());

        step(0F);

        assertAll(
                () -> assertEquals(15F, degrees(ARM, this.pose), 0.01F,
                        "the tracks that do resolve still play: the loader has already reported the one that"
                                + " does not, and throwing here would be on the simulation thread"),
                () -> assertFalse(this.stage.isSettled()));
    }

    // ------------------------------------------------------------------ lifecycle

    @Test
    void aOneShotRetiresAtItsDurationAndTheStageSettles() {
        this.holder.play(AnimationFixtures.sweep("sweep", RIG_NAME, "arm", 10, 90F));

        // Ten ticks reaches the duration and writes the author's last keyframe; the eleventh retires. That
        // one step of grace is what stops a one-shot's closing pose being skipped outright — see
        // AnimationStage.LiveAnimation#ended, which a sampling test in this suite found the need for.
        stepTicks(10);
        final boolean playingBefore = !this.stage.isSettled();
        stepTicks(1);

        assertAll(
                () -> assertTrue(playingBefore,
                        "still live on the step its phase reaches the duration"),
                () -> assertTrue(this.stage.isSettled()),
                () -> assertEquals(0, this.stage.liveCount()),
                () -> assertEquals(Set.of(), this.holder.playing(),
                        "and the retirement is reported back, so a consumer polling"
                                + " playingPoseAnimations() sees it end without asking anything else"));
    }

    @Test
    void aLoopWrapsBackToItsFirstKeyframe() {
        this.holder.play(AnimationFixtures.animation("cycle", RIG_NAME)
                .loop(true)
                .track(AnimationFixtures.rotate("arm", BlendMode.ADD,
                        AnimationFixtures.at(0, 0F, 0F, 0F),
                        AnimationFixtures.at(10, 100F, 0F, 0F)))
                .build());

        stepTicks(5);
        final float firstPass = degrees(ARM, this.pose);
        stepTicks(10);

        assertAll(
                () -> assertEquals(50F, firstPass, 0.01F),
                () -> assertEquals(50F, degrees(ARM, this.pose), 0.01F,
                        "fifteen ticks into a ten-tick loop is five ticks in, not the end held for ever"),
                () -> assertFalse(this.stage.isSettled()));
    }

    /**
     * Playing something already playing <strong>restarts</strong> it.
     *
     * <p>The one behaviour this seam deliberately does not share with a bone hold, whose whole contract is
     * that an unchanged hold publishes nothing. A boss whose attack fires while the previous swing is still
     * finishing wants the second swing; dropping it would be "the attack does nothing", which is the failure
     * the format's own blend-mode default is chosen to avoid.
     */
    @Test
    void playingSomethingAlreadyPlayingRestartsIt() {
        final PoseAnimation sweep = AnimationFixtures.sweep("sweep", RIG_NAME, "arm", 20, 100F);
        this.holder.play(sweep);
        stepTicks(10);
        assertEquals(50F, degrees(ARM, this.pose), 0.01F);

        this.holder.play(sweep);
        stepTicks(2);

        assertAll(
                () -> assertEquals(10F, degrees(ARM, this.pose), 0.01F,
                        "the phase is back near zero rather than carrying on from halfway"),
                () -> assertEquals(1, this.stage.liveCount(),
                        "and it is one animation, not two under one name"));
    }

    @Test
    void theStageReportsNothingWhenItsMembershipDidNotChange() {
        this.holder.play(AnimationFixtures.animation("steady", RIG_NAME)
                .loop(true)
                .track(AnimationFixtures.rotate("arm", BlendMode.ADD,
                        AnimationFixtures.at(0, 5F, 0F, 0F),
                        AnimationFixtures.at(20, 5F, 0F, 0F)))
                .build());
        step(1F);
        final Set<String> first = this.holder.playing();

        step(1F);
        step(1F);

        assertAll(
                () -> assertEquals(Set.of("steady"), first),
                () -> assertSame(first, this.holder.playing(),
                        "a steadily playing model neither allocates a set nor republishes the reference,"
                                + " which is what lets a consumer read playingPoseAnimations() every tick"));
    }

    // ------------------------------------------------------------------ the stepped channels

    @Test
    void aGlowChannelIsAssertedWhileTheAnimationIsLiveAndReleasedWhenItRetires() {
        this.stage = new AnimationStage(RIG, this.states);
        this.holder.play(AnimationFixtures.animation("flash", RIG_NAME)
                .duration(20)
                .track(AnimationFixtures.flags("head", PoseChannel.GLOW,
                        new Keyframe.Flag(0, true)))
                .build());

        stepTicks(1);
        final List<String> afterFirst = List.copyOf(this.states.calls());
        // Twenty more: the twentieth reaches the duration and is still live, the twenty-first retires.
        stepTicks(20);

        assertAll(
                () -> assertEquals(List.of("glow(head,true)"), afterFirst,
                        "one update on the transition, and the blend-in has nothing to say about a boolean"),
                () -> assertEquals(List.of("glow(head,true)", "glow(head,false)"), this.states.calls(),
                        "and the release is an ASSIGNMENT of the neutral value, because nothing here can"
                                + " read back what the renderer had before"));
    }

    @Test
    void aSteppedChannelCostsOneUpdatePerTransitionAndNotOnePerStep() {
        this.stage = new AnimationStage(RIG, this.states);
        this.holder.play(AnimationFixtures.animation("blink", RIG_NAME)
                .loop(true)
                .track(AnimationFixtures.flags("head", PoseChannel.VISIBLE,
                        new Keyframe.Flag(0, true),
                        new Keyframe.Flag(10, false),
                        new Keyframe.Flag(20, true)))
                .build());

        stepTicks(30);

        assertEquals(
                List.of("visible(head,true)", "visible(head,false)", "visible(head,true)",
                        "visible(head,false)"),
                this.states.calls(),
                "thirty steps of a twenty-tick cycle is four updates, not thirty: a stepped channel is sent"
                        + " when its value changes and on no other step. Four rather than five because the"
                        + " keyframe at t=20 is never sampled — the phase wraps to zero there — which is"
                        + " also why the file's own closing keyframe repeats its opening value");
    }

    @Test
    void theHighestPriorityLiveAnimationWinsASteppedChannelOutright() {
        this.stage = new AnimationStage(RIG, this.states);
        this.holder.play(AnimationFixtures.animation("dim", RIG_NAME)
                .priority(2)
                .duration(20)
                .track(AnimationFixtures.flags("head", PoseChannel.GLOW, new Keyframe.Flag(0, false)))
                .build());
        this.holder.play(AnimationFixtures.animation("bright", RIG_NAME)
                .priority(7)
                .duration(20)
                .track(AnimationFixtures.flags("head", PoseChannel.GLOW, new Keyframe.Flag(0, true)))
                .build());

        stepTicks(1);

        assertEquals(List.of("glow(head,true)"), this.states.calls(),
                "there is no mix of glowing and not glowing, so the highest priority takes it outright and"
                        + " the loser sends nothing at all");
    }

    /**
     * A stepped channel is in force from the first step, through a blend-in it ignores, and its rotation on
     * the same track is not.
     *
     * <p>Both halves on one track, because that is where getting it wrong would hide: a weight applied to
     * the boolean would read as "the glow arrives late", which looks like lag rather than like a defect.
     */
    @Test
    void aSteppedChannelIgnoresTheBlendWeightAndTheRotationBesideItDoesNot() {
        this.stage = new AnimationStage(RIG, this.states);
        this.holder.play(AnimationFixtures.animation("both", RIG_NAME)
                .blendInTicks(4)
                .duration(20)
                .track(AnimationFixtures.rotateAndFlags("head", BlendMode.ADD,
                        List.of(AnimationFixtures.at(0, 80F, 0F, 0F)),
                        PoseChannel.GLOW,
                        List.of(new Keyframe.Flag(0, true))))
                .build());

        stepTicks(1);

        assertAll(
                () -> assertEquals(List.of("glow(head,true)"), this.states.calls()),
                () -> assertEquals(20F, degrees(HEAD, this.pose), 0.01F,
                        "while the rotation on the very same track is at a quarter of its amplitude"));
    }

    @Test
    void aStageWithNoSinkWritesTheRotationAndSendsNothing() {
        this.holder.play(AnimationFixtures.animation("both", RIG_NAME)
                .duration(20)
                .track(AnimationFixtures.rotateAndFlags("head", BlendMode.ADD,
                        List.of(AnimationFixtures.at(0, 30F, 0F, 0F)),
                        PoseChannel.GLOW,
                        List.of(new Keyframe.Flag(0, true))))
                .build());

        stepTicks(2);

        assertAll(
                () -> assertEquals(30F, degrees(HEAD, this.pose), 0.01F),
                () -> assertEquals(List.of(), this.states.calls(),
                        "a model whose rendering cannot take a per-bone state still animates; the channel"
                                + " is simply unreachable, which is better than a sink that drops it"));
    }

    /**
     * {@link AnimationStage#reset()} forgets what it asserted and sends nothing.
     *
     * <p>Releasing instead would send a transition to whatever renderer handle is current, which on a rebind
     * is the wrong one; believing the old assertion would leave the state unasserted for ever. Forgetting
     * re-asserts on the next step, which is the safe direction and costs one redundant update after a
     * calibration reload that did not replace the handle.
     */
    @Test
    void resettingForgetsTheAssertedStatesWithoutSendingAnythingAndReAssertsOnTheNextStep() {
        this.stage = new AnimationStage(RIG, this.states);
        this.holder.play(AnimationFixtures.animation("lamp", RIG_NAME)
                .loop(true)
                .track(AnimationFixtures.flags("head", PoseChannel.GLOW,
                        new Keyframe.Flag(0, true),
                        new Keyframe.Flag(20, true)))
                .build());
        stepTicks(1);
        this.states.clear();

        this.stage.reset();
        final List<String> afterReset = List.copyOf(this.states.calls());
        stepTicks(1);

        assertAll(
                () -> assertEquals(List.of(), afterReset, "a reset is silent"),
                () -> assertEquals(List.of("glow(head,true)"), this.states.calls(),
                        "and the next step asserts it again, so a rebound handle is not left without it"));
    }
}
