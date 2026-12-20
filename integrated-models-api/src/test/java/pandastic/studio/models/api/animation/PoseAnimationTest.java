package pandastic.studio.models.api.animation;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The animation value types: what they refuse, and the two facts the boss framework asks of them.
 *
 * <p>The api types <strong>throw</strong> where a file is reported on, which is this project's standing
 * split: a programmatic caller handing a builder a duration shorter than its own last keyframe has a bug
 * and the stack trace is the fastest way to it, while a file is written by a human and gets a diagnostic.
 * Both behaviours are deliberate and they are not in conflict.
 */
class PoseAnimationTest {

    private static final PoseAnimationBounds BOUNDS = new PoseAnimationBounds(64, 128, 8, 8);

    private static PoseTrack rotation(String bone, BlendMode blend, int... ticks) {
        final Map<PoseChannel, List<Keyframe>> channels = new EnumMap<>(PoseChannel.class);
        final Keyframe[] keyframes = new Keyframe[ticks.length];
        for (int index = 0; index < ticks.length; index++) {
            keyframes[index] = new Keyframe.Vector(ticks[index], Easing.LINEAR, index, 0F, 0F);
        }
        channels.put(PoseChannel.ROTATE, List.of(keyframes));
        return new PoseTrack(bone, blend, channels);
    }

    @Nested
    @DisplayName("Easing")
    class Easings {

        @Test
        @DisplayName("every curve is exact at both ends, and step holds the start value throughout")
        void everyCurveIsExactAtBothEnds() {
            for (final Easing easing : Easing.values()) {
                assertEquals(0F, easing.apply(0F), () -> easing + " starts at zero");
                if (easing != Easing.STEP) {
                    assertEquals(1F, easing.apply(1F), () -> easing + " arrives at one");
                }
            }
            assertEquals(0F, Easing.STEP.apply(0.99F),
                    "step holds the segment's start value for its whole length, then jumps");
        }

        @Test
        @DisplayName("the curves bend the way their names say")
        void theCurvesBendTheWayTheirNamesSay() {
            assertEquals(0.5F, Easing.LINEAR.apply(0.5F));
            assertEquals(0.25F, Easing.EASE_IN.apply(0.5F), "starts slowly");
            assertEquals(0.75F, Easing.EASE_OUT.apply(0.5F), "arrives slowly");
            assertEquals(0.5F, Easing.EASE_IN_OUT.apply(0.5F), "symmetric about the middle");
            assertTrue(Easing.EASE_IN.apply(0.25F) < 0.25F);
            assertTrue(Easing.EASE_OUT.apply(0.25F) > 0.25F);
        }

        @Test
        @DisplayName("progress outside the segment is clamped, never extrapolated")
        void progressOutsideTheSegmentIsClamped() {
            // Extrapolating would be a silent overshoot, which is exactly what this enum declines to offer:
            // an overshoot on a bone angle can leave the rig's own AxisLimits and be clamped into a hitch
            // the file does not describe.
            assertEquals(0F, Easing.EASE_OUT.apply(-1F));
            assertEquals(1F, Easing.EASE_IN.apply(2F));
        }

        @Test
        @DisplayName("an unknown spelling parses to nothing, so a caller can make it an error")
        void anUnknownSpellingParsesToNothing() {
            assertSame(Easing.EASE_IN_OUT, Easing.parse("ease-in-out"));
            assertSame(Easing.EASE_IN_OUT, Easing.parse("EASE_IN_OUT"), "separators and case are free");
            assertSame(Easing.EASE_IN_OUT, Easing.parse("easeinout"));
            assertEquals(null, Easing.parse("bouncy"));
            assertEquals(null, Easing.parse(null));
            assertTrue(Easing.keys().contains("ease-in-out"));
        }
    }

    @Nested
    @DisplayName("BlendMode and PoseChannel")
    class Vocabulary {

        @Test
        @DisplayName("add is not absolute and replace is, which is the whole of the distinction")
        void addIsNotAbsoluteAndReplaceIs() {
            assertFalse(BlendMode.ADD.isAbsolute());
            assertTrue(BlendMode.REPLACE.isAbsolute());
            assertSame(BlendMode.REPLACE, BlendMode.parse("REPLACE"));
            assertEquals(null, BlendMode.parse("overlay"));
        }

        @Test
        @DisplayName("the neutral of a rotation is zero and of a scale is one")
        void theNeutralsDiffer() {
            assertEquals(0F, PoseChannel.ROTATE.neutral());
            assertEquals(1F, PoseChannel.SCALE.neutral(),
                    "a scale is a MULTIPLIER, so its neutral is one and not zero");
            assertEquals(3, PoseChannel.ROTATE.axisCount());
            assertEquals(3, PoseChannel.SCALE.axisCount());
            assertEquals(0, PoseChannel.GLOW.axisCount(), "a stepped channel carries no components");
        }

        @Test
        @DisplayName("exactly the three renderer state changes are stepped")
        void exactlyThreeChannelsAreStepped() {
            assertFalse(PoseChannel.ROTATE.isStepped());
            assertFalse(PoseChannel.SCALE.isStepped());
            assertTrue(PoseChannel.GLOW.isStepped());
            assertTrue(PoseChannel.VISIBLE.isStepped());
            assertTrue(PoseChannel.TINT.isStepped());
        }

        @Test
        @DisplayName("there is no move channel, which is the owner's ruling and a hard invariant")
        void thereIsNoMoveChannel() {
            assertEquals(null, PoseChannel.parse("move"),
                    "a pose is rotation-only: a bone that leaves its pivot detaches from its parent");
            assertEquals(null, PoseChannel.parse("position"));
            assertEquals(5, PoseChannel.COUNT);
        }
    }

    @Nested
    @DisplayName("Keyframe")
    class Keyframes {

        @Test
        @DisplayName("a negative tick is refused, because a keyframe before the start is never reached")
        void aNegativeTickIsRefused() {
            assertThrows(IllegalArgumentException.class,
                    () -> new Keyframe.Vector(-1, Easing.LINEAR, 0F, 0F, 0F));
            assertThrows(IllegalArgumentException.class, () -> new Keyframe.Flag(-1, true));
            assertThrows(IllegalArgumentException.class, () -> new Keyframe.Tint(-1, 0));
        }

        @Test
        @DisplayName("a component that is not a number is refused at load rather than on another thread")
        void aNonFiniteComponentIsRefused() {
            assertThrows(IllegalArgumentException.class,
                    () -> new Keyframe.Vector(0, Easing.LINEAR, Float.NaN, 0F, 0F));
            assertThrows(IllegalArgumentException.class,
                    () -> new Keyframe.Vector(0, Easing.LINEAR, 0F, Float.POSITIVE_INFINITY, 0F));
        }

        @Test
        @DisplayName("a stepped keyframe always reports STEP, because a glow cannot be 30% on")
        void aSteppedKeyframeAlwaysReportsStep() {
            assertSame(Easing.STEP, new Keyframe.Flag(0, true).easing());
            assertSame(Easing.STEP, new Keyframe.Tint(0, 0xFF0000).easing());
        }

        @Test
        @DisplayName("a tint is a packed colour or the none sentinel, and prints the way a file writes it")
        void aTintIsAPackedColourOrNone() {
            assertEquals("#ff5a2b", new Keyframe.Tint(0, 0xFF5A2B).format());
            assertEquals("#000000", new Keyframe.Tint(0, 0).format(), "black is a colour, not a clear");
            assertEquals("none", new Keyframe.Tint(0, Keyframe.Tint.NONE).format());
            assertTrue(new Keyframe.Tint(0, Keyframe.Tint.NONE).isNone());
            assertFalse(new Keyframe.Tint(0, 0).isNone());
            assertThrows(IllegalArgumentException.class,
                    () -> new Keyframe.Tint(0, Keyframe.Tint.MAX_RGB + 1));
            assertThrows(IllegalArgumentException.class, () -> new Keyframe.Tint(0, -2));
        }

        @Test
        @DisplayName("components are addressable by axis, and nothing beyond the third is")
        void componentsAreAddressableByAxis() {
            final Keyframe.Vector vector = new Keyframe.Vector(0, Easing.LINEAR, 1F, 2F, 3F);
            assertEquals(1F, vector.component(0));
            assertEquals(2F, vector.component(1));
            assertEquals(3F, vector.component(2));
            assertThrows(IndexOutOfBoundsException.class, () -> vector.component(3));
        }
    }

    @Nested
    @DisplayName("PoseTrack")
    class Tracks {

        @Test
        @DisplayName("a track with no channel moves nothing and is refused")
        void aTrackWithNoChannelIsRefused() {
            assertThrows(IllegalArgumentException.class,
                    () -> new PoseTrack("head", BlendMode.ADD, Map.of()));
        }

        @Test
        @DisplayName("keyframes have to ascend, and two at one tick are refused")
        void keyframesHaveToAscend() {
            final Map<PoseChannel, List<Keyframe>> descending = new EnumMap<>(PoseChannel.class);
            descending.put(PoseChannel.ROTATE, List.of(
                    new Keyframe.Vector(8, Easing.LINEAR, 0F, 0F, 0F),
                    new Keyframe.Vector(4, Easing.LINEAR, 0F, 0F, 0F)));
            assertThrows(IllegalArgumentException.class,
                    () -> new PoseTrack("head", BlendMode.ADD, descending));

            final Map<PoseChannel, List<Keyframe>> duplicated = new EnumMap<>(PoseChannel.class);
            duplicated.put(PoseChannel.ROTATE, List.of(
                    new Keyframe.Vector(4, Easing.LINEAR, 0F, 0F, 0F),
                    new Keyframe.Vector(4, Easing.LINEAR, 1F, 0F, 0F)));
            assertThrows(IllegalArgumentException.class,
                    () -> new PoseTrack("head", BlendMode.ADD, duplicated));
        }

        @Test
        @DisplayName("a keyframe of the wrong shape for its channel is unrepresentable")
        void aKeyframeOfTheWrongShapeIsRefused() {
            final Map<PoseChannel, List<Keyframe>> mixed = new EnumMap<>(PoseChannel.class);
            mixed.put(PoseChannel.GLOW, List.of(new Keyframe.Vector(0, Easing.LINEAR, 0F, 0F, 0F)));
            assertThrows(IllegalArgumentException.class,
                    () -> new PoseTrack("head", BlendMode.ADD, mixed));

            final Map<PoseChannel, List<Keyframe>> crossed = new EnumMap<>(PoseChannel.class);
            crossed.put(PoseChannel.TINT, List.of(new Keyframe.Flag(0, true)));
            assertThrows(IllegalArgumentException.class,
                    () -> new PoseTrack("head", BlendMode.ADD, crossed));
        }

        @Test
        @DisplayName("the bone key is the rig's normalisation, which keeps separators")
        void theBoneKeyIsTheRigsNormalisation() {
            final PoseTrack track = rotation("Right_Arm", BlendMode.ADD, 0, 8);
            assertEquals("Right_Arm", track.boneName());
            assertEquals("right_arm", track.boneKey(),
                    "lower-cased and tag-stripped, but the underscore KEPT: a bone name has to match a"
                            + " bone in a model this plugin does not own");
        }

        @Test
        @DisplayName("the first stepped keyframe counts and a repeat of a value does not")
        void transitionsAreCountedWhereSomethingIsSent() {
            final Map<PoseChannel, List<Keyframe>> channels = new EnumMap<>(PoseChannel.class);
            channels.put(PoseChannel.GLOW, List.of(
                    new Keyframe.Flag(0, false),
                    new Keyframe.Flag(4, true),
                    new Keyframe.Flag(8, true),
                    new Keyframe.Flag(12, false)));
            channels.put(PoseChannel.ROTATE, List.of(
                    new Keyframe.Vector(0, Easing.LINEAR, 0F, 0F, 0F),
                    new Keyframe.Vector(12, Easing.LINEAR, 1F, 0F, 0F)));
            final PoseTrack track = new PoseTrack("head", BlendMode.ADD, channels);
            assertEquals(3, track.steppedTransitionCount(),
                    "the first is a statement because the channel takes force when the animation does;"
                            + " t=8 repeats t=4 and sends nothing; the rotation is not stepped at all");
        }

        @Test
        @DisplayName("channels iterate in declaration order whatever order they were put in")
        void channelsIterateInDeclarationOrder() {
            final Map<PoseChannel, List<Keyframe>> channels = new EnumMap<>(PoseChannel.class);
            channels.put(PoseChannel.TINT, List.of(new Keyframe.Tint(0, 0)));
            channels.put(PoseChannel.ROTATE, List.of(
                    new Keyframe.Vector(0, Easing.LINEAR, 0F, 0F, 0F)));
            channels.put(PoseChannel.GLOW, List.of(new Keyframe.Flag(0, true)));
            assertEquals(List.of(PoseChannel.ROTATE, PoseChannel.GLOW, PoseChannel.TINT),
                    List.copyOf(new PoseTrack("head", BlendMode.ADD, channels).channels().keySet()));
        }
    }

    @Nested
    @DisplayName("PoseAnimation")
    class Animations {

        @Test
        @DisplayName("the duration is derived from the last keyframe unless it is declared")
        void theDurationIsDerivedUnlessDeclared() {
            final PoseAnimation derived = PoseAnimation.builder("twitch", "krampus", BOUNDS)
                    .track(rotation("ears", BlendMode.ADD, 0, 26))
                    .build();
            assertEquals(26, derived.durationTicks());
            assertEquals(26, derived.lastKeyframeTick());

            final PoseAnimation extended = PoseAnimation.builder("twitch", "krampus", BOUNDS)
                    .duration(90)
                    .track(rotation("ears", BlendMode.ADD, 0, 26))
                    .build();
            assertEquals(90, extended.durationTicks(), "a declared duration may extend");
            assertEquals(26, extended.lastKeyframeTick(), "and the gap is where it holds");
        }

        @Test
        @DisplayName("a duration below the last keyframe is refused, because that motion can never play")
        void aShortDurationIsRefused() {
            final PoseAnimation.Builder builder = PoseAnimation.builder("twitch", "krampus", BOUNDS)
                    .duration(10)
                    .track(rotation("ears", BlendMode.ADD, 0, 26));
            assertThrows(IllegalArgumentException.class, builder::build);
            assertThrows(IllegalArgumentException.class,
                    () -> PoseAnimation.builder("x", "krampus", BOUNDS).duration(0));
        }

        @Test
        @DisplayName("an animation with no track, no name or no rig is refused")
        void anEmptyAnimationIsRefused() {
            assertThrows(IllegalArgumentException.class,
                    () -> PoseAnimation.builder("x", "krampus", BOUNDS).build());
            assertThrows(IllegalArgumentException.class,
                    () -> PoseAnimation.builder(" ", "krampus", BOUNDS));
            assertThrows(IllegalArgumentException.class,
                    () -> PoseAnimation.builder("x", " ", BOUNDS));
        }

        @Test
        @DisplayName("an animation whose every keyframe is at t=0 lasts no time at all")
        void aZeroLengthAnimationIsRefused() {
            final PoseAnimation.Builder builder = PoseAnimation.builder("x", "krampus", BOUNDS)
                    .track(rotation("ears", BlendMode.ADD, 0));
            assertThrows(IllegalArgumentException.class, builder::build);
        }

        @Test
        @DisplayName("one bone cannot carry two tracks, because nothing can choose between them")
        void oneBoneCannotCarryTwoTracks() {
            final PoseAnimation.Builder builder = PoseAnimation.builder("x", "krampus", BOUNDS)
                    .track(rotation("head", BlendMode.ADD, 0, 8));
            assertThrows(IllegalArgumentException.class,
                    () -> builder.track(rotation("h_head", BlendMode.REPLACE, 0, 8)));
        }

        @Test
        @DisplayName("the ceilings are the operator's and the builder is where they are enforced")
        void theCeilingsAreEnforced() {
            final PoseAnimationBounds narrow = new PoseAnimationBounds(1, 2, 8, 8);
            final PoseAnimation.Builder builder = PoseAnimation.builder("x", "krampus", narrow)
                    .track(rotation("head", BlendMode.ADD, 0, 8));
            assertThrows(IllegalArgumentException.class,
                    () -> builder.track(rotation("body", BlendMode.ADD, 0, 8)));
            assertThrows(IllegalArgumentException.class,
                    () -> PoseAnimation.builder("x", "krampus", narrow)
                            .track(rotation("head", BlendMode.ADD, 0, 4, 8)));
        }

        @Test
        @DisplayName("a negative blend ramp is refused; zero means no ramp at all")
        void aNegativeRampIsRefused() {
            assertThrows(IllegalArgumentException.class,
                    () -> PoseAnimation.builder("x", "krampus", BOUNDS).blendInTicks(-1));
            assertEquals(0, PoseAnimation.builder("x", "krampus", BOUNDS)
                    .blendOutTicks(0)
                    .track(rotation("head", BlendMode.ADD, 0, 8))
                    .build()
                    .blendOutTicks());
        }

        @Test
        @DisplayName("a track is found the way the rig finds a bone")
        void aTrackIsFoundTheWayTheRigFindsABone() {
            final PoseAnimation animation = PoseAnimation.builder("x", "krampus", BOUNDS)
                    .track(rotation("Right_Arm", BlendMode.REPLACE, 0, 8))
                    .build();
            assertTrue(animation.track("right_arm").isPresent());
            assertTrue(animation.track("RIGHT_ARM").isPresent());
            assertTrue(animation.track("rightarm").isEmpty(), "separators are not stripped");
        }

        @Test
        @DisplayName("the two readers the boss framework asked for cannot disagree with each other")
        void theTwoReadersCannotDisagree() {
            // A loaded animation always lasts at least one tick, which is what makes -1 an unambiguous
            // "no such animation" and lets one call answer both "how long" and "does it exist".
            final PoseAnimation animation = PoseAnimation.builder("slam", "krampus", BOUNDS)
                    .loop(false)
                    .track(rotation("head", BlendMode.ADD, 0, 44))
                    .build();
            assertTrue(animation.durationTicks() >= 1);
            assertTrue(PoseAnimation.UNKNOWN_LENGTH_TICKS < 1,
                    "the sentinel has to be outside every legal answer");
            assertFalse(animation.isLooping());
        }

        @Test
        @DisplayName("a file that would chatter is refused by the builder too, not only by the loader")
        void aChatteringAnimationIsRefused() {
            final Map<PoseChannel, List<Keyframe>> channels = new EnumMap<>(PoseChannel.class);
            channels.put(PoseChannel.GLOW, List.of(
                    new Keyframe.Flag(0, true),
                    new Keyframe.Flag(1, false),
                    new Keyframe.Flag(2, true),
                    new Keyframe.Flag(3, false)));
            final PoseAnimation.Builder builder = PoseAnimation.builder("flash", "krampus", BOUNDS)
                    .track(new PoseTrack("head", BlendMode.ADD, channels));
            // Four transitions in three ticks is 26.7 a second, well past the ceiling of eight.
            assertThrows(IllegalArgumentException.class, builder::build);
        }
    }

    @Nested
    @DisplayName("PoseAnimationBounds")
    class Bounds {

        @Test
        @DisplayName("the three counts need at least one, and the transition rate may be zero")
        void theCountsNeedAtLeastOne() {
            assertThrows(IllegalArgumentException.class, () -> new PoseAnimationBounds(0, 1, 1, 0));
            assertThrows(IllegalArgumentException.class, () -> new PoseAnimationBounds(1, 0, 1, 0));
            assertThrows(IllegalArgumentException.class, () -> new PoseAnimationBounds(1, 1, 0, 0));
            assertThrows(IllegalArgumentException.class, () -> new PoseAnimationBounds(1, 1, 1, -1));
            // Zero is a coherent thing to want: it forbids the stepped channels server-wide.
            assertFalse(new PoseAnimationBounds(1, 1, 1, 0).permitsTransitions(1, 20));
            assertTrue(new PoseAnimationBounds(1, 1, 1, 0).permitsTransitions(0, 20));
        }

        @Test
        @DisplayName("the rate is averaged over the animation's own duration, in ticks per second")
        void theRateIsAveragedOverTheDuration() {
            assertEquals(20, PoseAnimationBounds.TICKS_PER_SECOND,
                    "the same tick the client consumes its pending-update flags on");
            assertEquals(1F, PoseAnimationBounds.transitionsPerSecond(1, 20));
            assertEquals(10F, PoseAnimationBounds.transitionsPerSecond(10, 20));
            assertEquals(2F, PoseAnimationBounds.transitionsPerSecond(2, 20));
            assertThrows(IllegalArgumentException.class,
                    () -> PoseAnimationBounds.transitionsPerSecond(1, 0));
        }
    }
}
