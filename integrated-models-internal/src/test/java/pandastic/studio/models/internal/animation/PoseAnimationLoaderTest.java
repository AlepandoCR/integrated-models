package pandastic.studio.models.internal.animation;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.animation.BlendMode;
import pandastic.studio.models.api.animation.Easing;
import pandastic.studio.models.api.animation.Keyframe;
import pandastic.studio.models.api.animation.PoseAnimation;
import pandastic.studio.models.api.animation.PoseAnimationBounds;
import pandastic.studio.models.api.animation.PoseChannel;
import pandastic.studio.models.api.animation.PoseTrack;
import pandastic.studio.models.api.locomotion.AuthoredGait;
import pandastic.studio.models.api.locomotion.GaitRole;
import pandastic.studio.models.api.rig.AnimationOwnership;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.internal.config.ConfigSnapshot;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The pose-animation format, one rule per test.
 *
 * <p>{@code RigLoaderTest}'s model: every document here is written to exercise exactly one rule, and
 * nothing in it reads a file an operator will be handed — {@link ShippedAnimationsTest} and
 * {@link PoseAnimationToolAgreementTest} own that. The ceilings are deliberately loose
 * ({@link AnimationFixtures#loose()}) except in the two nested classes that are about a ceiling, so that a
 * test fails for the rule it names and not for a limit it reached on the way.
 *
 * <h2>Two things here that the shipped examples cannot cover</h2>
 * Both were found by mutating the loader and watching the agreement test stay green, which is worth
 * recording because it bounds what that test proves. The shipped files never write a continuous keyframe
 * that <em>names some axes and omits others</em> — they use either one named axis or the {@code value:}
 * form — so the neutral fill of an omitted scale component is unexercised there, and
 * {@link Keyframes#anOmittedScaleComponentIsOneAndAnOmittedRotationIsZero()} is what pins it. Likewise no
 * shipped file carries a redundant stepped keyframe on the boundary that makes it free, which
 * {@link Stepped#aKeyframeRepeatingTheValueCostsNothing()} covers.
 */
class PoseAnimationLoaderTest {

    private static final String SOURCE = "test.yml";

    /** The smallest file that means anything, used as the base every test varies one line of. */
    private static final String MINIMAL = """
            rig: krampus
            tracks:
              head:
                rotate:
                  - { t: 0,  pitch: 0 }
                  - { t: 10, pitch: 20 }
            """;

    private static @NotNull PoseAnimationLoadResult read(@NotNull String yaml) {
        return PoseAnimationLoader.loadText(SOURCE, yaml, AnimationFixtures.loose());
    }

    private static @NotNull PoseAnimation readOrThrow(@NotNull String yaml) {
        return read(yaml).animationOrThrow();
    }

    /** Every message of a result, joined, so an assertion can look for the key that is at fault. */
    private static @NotNull String messages(@NotNull PoseAnimationLoadResult result) {
        final StringBuilder joined = new StringBuilder();
        for (final PoseAnimationDiagnostic diagnostic : result.diagnostics()) {
            joined.append(diagnostic.format()).append('\n');
        }
        return joined.toString();
    }

    private static void assertRefused(
            @NotNull PoseAnimationLoadResult result,
            @NotNull String mentioning
    ) {
        assertFalse(result.isSuccess(), () -> "expected a refusal but it loaded: " + messages(result));
        assertTrue(messages(result).contains(mentioning),
                () -> "no error mentioned '" + mentioning + "': " + messages(result));
    }

    private static void assertWarned(
            @NotNull PoseAnimationLoadResult result,
            @NotNull String mentioning
    ) {
        assertTrue(result.isSuccess(), () -> "expected it to load: " + messages(result));
        assertTrue(messages(result).contains(mentioning),
                () -> "no warning mentioned '" + mentioning + "': " + messages(result));
    }

    @Test
    @DisplayName("the minimal file loads, and everything it does not say takes its default")
    void theMinimalFileLoads() {
        final PoseAnimationLoadResult result = read(MINIMAL);
        assertTrue(result.diagnostics().isEmpty(), () -> "expected silence: " + messages(result));
        final PoseAnimation animation = result.animationOrThrow();
        assertEquals("test", animation.getName(), "the name falls back to the file's base name");
        assertEquals("krampus", animation.rigName());
        assertEquals(null, animation.modelId(), "the model assertion is optional");
        assertEquals(10, animation.durationTicks(), "the duration is derived from the last keyframe");
        assertEquals(10, animation.lastKeyframeTick());
        assertFalse(animation.isLooping(), "a file that says nothing plays once");
        assertEquals(0, animation.priority());
        assertEquals(3, animation.blendInTicks(), "animation.yml's own default");
        assertEquals(4, animation.blendOutTicks(), "animation.yml's own default, one longer");
        assertEquals(1, animation.trackCount());
        assertEquals(BlendMode.ADD, animation.tracks().getFirst().blend(), "add is the default");
    }

    @Test
    @DisplayName("a file with no rig is refused, because its bone names name nothing")
    void aFileWithNoRigIsRefused() {
        assertRefused(read("""
                tracks:
                  head:
                    rotate:
                      - { t: 0, pitch: 0 }
                """), "'rig'");
    }

    @Test
    @DisplayName("a file with no tracks is refused")
    void aFileWithNoTracksIsRefused() {
        assertRefused(read("rig: krampus\n"), "'tracks'");
    }

    @Test
    @DisplayName("a track with no channel is refused, naming the channels there are")
    void aTrackWithNoChannelIsRefused() {
        assertRefused(read("""
                rig: krampus
                tracks:
                  head:
                    blend: add
                """), "declares no channel");
    }

    @Test
    @DisplayName("unparseable YAML is reported as unparseable, not as a missing key")
    void unparseableYamlSaysSo() {
        assertRefused(read("rig: krampus\ntracks:\n  head:\n   - : :\n"), "not readable YAML");
    }

    @Test
    @DisplayName("a key is canonicalised the way the rig format canonicalises its own")
    void keysAreCanonicalised() {
        final PoseAnimation animation = readOrThrow("""
                rig: krampus
                blend_in_ticks: 5
                blendOutTicks: 6
                tracks:
                  head:
                    rotate:
                      - { t: 0, pitch: 0 }
                      - { t: 8, pitch: 1 }
                """);
        assertEquals(5, animation.blendInTicks());
        assertEquals(6, animation.blendOutTicks());
    }

    @Test
    @DisplayName("an unknown top-level key is a warning, because its value is simply never read")
    void anUnknownTopLevelKeyWarns() {
        assertWarned(read("""
                rig: krampus
                speed: 2
                tracks:
                  head:
                    rotate:
                      - { t: 0, pitch: 0 }
                      - { t: 8, pitch: 1 }
                """), "unknown key 'speed'");
    }

    @Test
    @DisplayName("two spellings of one bone are refused rather than merged")
    void twoSpellingsOfOneBoneAreRefused() {
        // Rig.normalise strips a renderer tag prefix, so `h_head` and `head` are one bone with two sets of
        // keyframes - which is the collision a reader cannot resolve by guessing.
        assertRefused(read("""
                rig: krampus
                tracks:
                  head:
                    rotate:
                      - { t: 0, pitch: 0 }
                      - { t: 8, pitch: 1 }
                  h_head:
                    rotate:
                      - { t: 0, pitch: 0 }
                      - { t: 8, pitch: 2 }
                """), "collides with");
    }

    @Test
    @DisplayName("a bone key is the rig's normalisation, which keeps separators")
    void aBoneKeyIsTheRigsNormalisation() {
        final PoseAnimation animation = readOrThrow("""
                rig: krampus
                tracks:
                  Right_Arm:
                    rotate:
                      - { t: 0, pitch: 0 }
                      - { t: 8, pitch: 1 }
                """);
        final PoseTrack track = animation.tracks().getFirst();
        assertEquals("Right_Arm", track.boneName(), "the author's spelling is kept for diagnostics");
        assertEquals("right_arm", track.boneKey(), "lower-cased, and the underscore KEPT");
        assertTrue(animation.track("RIGHT_ARM").isPresent(), "matched the way the rig matches it");
    }

    @Nested
    @DisplayName("playback")
    class Playback {

        @Test
        @DisplayName("a declared duration may extend past the last keyframe, and then it holds")
        void aDeclaredDurationMayExtend() {
            final PoseAnimation animation = readOrThrow("""
                    rig: krampus
                    duration: 90
                    tracks:
                      head:
                        rotate:
                          - { t: 0,  pitch: 0 }
                          - { t: 26, pitch: 9 }
                    """);
            assertEquals(90, animation.durationTicks());
            assertEquals(26, animation.lastKeyframeTick(),
                    "the gap between the two is where the animation stands still");
        }

        @Test
        @DisplayName("a duration below the last keyframe is refused, naming both numbers")
        void aShortDurationIsRefused() {
            final PoseAnimationLoadResult result = read("""
                    rig: krampus
                    duration: 5
                    tracks:
                      head:
                        rotate:
                          - { t: 0,  pitch: 0 }
                          - { t: 26, pitch: 9 }
                    """);
            assertRefused(result, "t=26");
            assertTrue(messages(result).contains("5 ticks"), "and the duration it was given");
        }

        @Test
        @DisplayName("an animation whose every keyframe is at t=0 lasts no time at all")
        void aZeroLengthAnimationIsRefused() {
            assertRefused(read("""
                    rig: krampus
                    tracks:
                      head:
                        rotate:
                          - { t: 0, pitch: 9 }
                    """), "lasts no time at all");
        }

        @Test
        @DisplayName("loop is strictly a boolean, and a quoted one is a warning rather than a reading")
        void loopIsStrictlyABoolean() {
            assertTrue(readOrThrow(MINIMAL + "loop: true\n").isLooping());
            final PoseAnimationLoadResult quoted = read(MINIMAL + "loop: 'true'\n");
            assertWarned(quoted, "not true or false");
            assertFalse(quoted.animationOrThrow().isLooping(),
                    "a one-shot is the safe reading of an ambiguous one");
        }

        @Test
        @DisplayName("a priority that is not a whole number is refused")
        void aFractionalPriorityIsRefused() {
            assertRefused(read(MINIMAL + "priority: 1.5\n"), "'priority'");
            assertEquals(-3, readOrThrow(MINIMAL + "priority: -3\n").priority(),
                    "any whole number is a priority, including a negative one");
        }

        @Test
        @DisplayName("a negative blend ramp is refused; zero is legal and means no ramp")
        void aNegativeRampIsRefused() {
            assertRefused(read(MINIMAL + "blend-in-ticks: -1\n"), "blend-in-ticks");
            assertEquals(0, readOrThrow(MINIMAL + "blend-out-ticks: 0\n").blendOutTicks());
        }
    }

    @Nested
    @DisplayName("keyframes")
    class Keyframes {

        @Test
        @DisplayName("a keyframe with no tick is refused")
        void aKeyframeWithNoTickIsRefused() {
            assertRefused(read("""
                    rig: krampus
                    tracks:
                      head:
                        rotate:
                          - { pitch: 0 }
                          - { t: 8, pitch: 1 }
                    """), "'t'");
        }

        @Test
        @DisplayName("a fractional tick is refused rather than rounded")
        void aFractionalTickIsRefused() {
            assertRefused(read("""
                    rig: krampus
                    tracks:
                      head:
                        rotate:
                          - { t: 0,    pitch: 0 }
                          - { t: 10.5, pitch: 1 }
                    """), "'t'");
        }

        @Test
        @DisplayName("a tick written as 10.0 is the same tick as 10")
        void anIntegralDoubleTickIsATick() {
            final PoseAnimation animation = readOrThrow("""
                    rig: krampus
                    tracks:
                      head:
                        rotate:
                          - { t: 0,    pitch: 0 }
                          - { t: 10.0, pitch: 1 }
                    """);
            assertEquals(10, animation.lastKeyframeTick(),
                    "the YAML layer decides which of the two an author's digits become");
        }

        @Test
        @DisplayName("two keyframes at one tick are refused, because the second is unreachable")
        void twoKeyframesAtOneTickAreRefused() {
            assertRefused(read("""
                    rig: krampus
                    tracks:
                      head:
                        rotate:
                          - { t: 0, pitch: 0 }
                          - { t: 8, pitch: 1 }
                          - { t: 8, pitch: 2 }
                    """), "two keyframes at t=8");
        }

        @Test
        @DisplayName("keyframes out of ascending order are refused")
        void descendingKeyframesAreRefused() {
            assertRefused(read("""
                    rig: krampus
                    tracks:
                      head:
                        rotate:
                          - { t: 0,  pitch: 0 }
                          - { t: 12, pitch: 1 }
                          - { t: 8,  pitch: 2 }
                    """), "earlier in time");
        }

        @Test
        @DisplayName("an omitted scale component is ONE and an omitted rotation is ZERO")
        void anOmittedScaleComponentIsOneAndAnOmittedRotationIsZero() {
            // The path the shipped examples never take: they name one axis on a rotation and use the
            // `value:` form on a scale, so an omitted SCALE component is unexercised there. A keyframe is a
            // pose of its channel, not a patch on the previous one, and these are the two neutrals.
            final PoseAnimation animation = readOrThrow("""
                    rig: krampus
                    tracks:
                      head:
                        rotate:
                          - { t: 0, yaw: 0 }
                          - { t: 8, yaw: 30 }
                        scale:
                          - { t: 0, y: 1 }
                          - { t: 8, y: 2 }
                    """);
            final PoseTrack track = animation.tracks().getFirst();
            final List<Keyframe> rotate = track.channel(PoseChannel.ROTATE);
            assertTrue(rotate != null);
            final Keyframe.Vector turned = (Keyframe.Vector) rotate.get(1);
            assertEquals(0F, turned.x(), "an unmentioned rotation axis is zero");
            assertEquals(30F, turned.y());
            assertEquals(0F, turned.z());

            final List<Keyframe> scale = track.channel(PoseChannel.SCALE);
            assertTrue(scale != null);
            final Keyframe.Vector grown = (Keyframe.Vector) scale.get(1);
            assertEquals(1F, grown.x(), "an unmentioned scale component is ONE, not zero");
            assertEquals(2F, grown.y());
            assertEquals(1F, grown.z());
        }

        @Test
        @DisplayName("one number in 'value' means every axis; three mean one each")
        void theValueFormTakesOneNumberOrThree() {
            final PoseAnimation animation = readOrThrow("""
                    rig: krampus
                    tracks:
                      head:
                        rotate:
                          - { t: 0, value: 0 }
                          - { t: 8, value: [-95, 1, 2] }
                        scale:
                          - { t: 0, value: 1 }
                          - { t: 8, value: 1.2 }
                    """);
            final PoseTrack track = animation.tracks().getFirst();
            final Keyframe.Vector turned =
                    (Keyframe.Vector) track.channel(PoseChannel.ROTATE).get(1);
            assertEquals(-95F, turned.x());
            assertEquals(1F, turned.y());
            assertEquals(2F, turned.z());
            final Keyframe.Vector grown = (Keyframe.Vector) track.channel(PoseChannel.SCALE).get(1);
            assertEquals(1.2F, grown.x());
            assertEquals(1.2F, grown.y());
            assertEquals(1.2F, grown.z());
        }

        @Test
        @DisplayName("naming both 'value' and an axis is refused, because the two forms disagree")
        void namingBothFormsIsRefused() {
            assertRefused(read("""
                    rig: krampus
                    tracks:
                      head:
                        rotate:
                          - { t: 0, pitch: 0 }
                          - { t: 8, value: 1, pitch: 2 }
                    """), "both 'value'");
        }

        @Test
        @DisplayName("a scale component at or below zero is refused, naming the channel that does that")
        void aZeroScaleIsRefused() {
            assertRefused(read("""
                    rig: krampus
                    tracks:
                      head:
                        scale:
                          - { t: 0, value: 1 }
                          - { t: 8, value: 0 }
                    """), "'visible'");
        }

        @Test
        @DisplayName("an unknown easing is an error, not a fallback to linear")
        void anUnknownEasingIsAnError() {
            final PoseAnimationLoadResult result = read("""
                    rig: krampus
                    tracks:
                      head:
                        rotate:
                          - { t: 0, pitch: 0 }
                          - { t: 8, pitch: 1, ease: bouncy }
                    """);
            assertRefused(result, "names no easing");
            assertTrue(messages(result).contains(Easing.EASE_IN_OUT.key()),
                    "and says what the known ones are");
        }

        @Test
        @DisplayName("every easing parses, in any spelling of its separators")
        void everyEasingParses() {
            final PoseAnimation animation = readOrThrow("""
                    rig: krampus
                    tracks:
                      head:
                        rotate:
                          - { t: 0,  pitch: 0 }
                          - { t: 2,  pitch: 1, ease: linear }
                          - { t: 4,  pitch: 2, ease: step }
                          - { t: 6,  pitch: 3, ease: ease_in }
                          - { t: 8,  pitch: 4, ease: EASE-OUT }
                          - { t: 10, pitch: 5, ease: easeinout }
                    """);
            final List<Keyframe> keyframes =
                    animation.tracks().getFirst().channel(PoseChannel.ROTATE);
            assertEquals(Easing.LINEAR, keyframes.get(0).easing(), "the first keyframe's is meaningless");
            assertEquals(Easing.LINEAR, keyframes.get(1).easing());
            assertEquals(Easing.STEP, keyframes.get(2).easing());
            assertEquals(Easing.EASE_IN, keyframes.get(3).easing());
            assertEquals(Easing.EASE_OUT, keyframes.get(4).easing());
            assertEquals(Easing.EASE_IN_OUT, keyframes.get(5).easing());
        }
    }

    @Nested
    @DisplayName("stepped channels")
    class Stepped {

        @Test
        @DisplayName("a glow or a visibility that is not a boolean is refused")
        void aNonBooleanFlagIsRefused() {
            assertRefused(read("""
                    rig: krampus
                    duration: 10
                    tracks:
                      head:
                        glow:
                          - { t: 0, value: 1 }
                    """), "not true or false");
            assertRefused(read("""
                    rig: krampus
                    duration: 10
                    tracks:
                      head:
                        visible:
                          - { t: 0, value: 'true' }
                    """), "not true or false");
        }

        @Test
        @DisplayName("`yes` IS a boolean, because the server's own parser says so")
        void yesIsABoolean() {
            // A platform fact worth pinning rather than assuming: Bukkit's YamlConfiguration is SnakeYAML,
            // which resolves YAML 1.1's `yes`/`no`/`on`/`off` to booleans. So `value: yes` is true in the
            // file an operator deploys, and this suite is what found that the visualiser's own narrower
            // scalar reader disagreed - the tool was corrected to follow the parser that decides.
            final PoseAnimation animation = readOrThrow("""
                    rig: krampus
                    duration: 10
                    tracks:
                      head:
                        glow:
                          - { t: 0, value: no }
                          - { t: 4, value: yes }
                    """);
            final List<Keyframe> glow = animation.tracks().getFirst().channel(PoseChannel.GLOW);
            assertFalse(((Keyframe.Flag) glow.get(0)).value());
            assertTrue(((Keyframe.Flag) glow.get(1)).value());
        }

        @Test
        @DisplayName("a tint takes '#rrggbb', bare hex or none, and nothing else")
        void aTintTakesHexOrNone() {
            final PoseAnimation animation = readOrThrow("""
                    rig: krampus
                    tracks:
                      head:
                        tint:
                          - { t: 0,  value: none }
                          - { t: 8,  value: "#FF5A2B" }
                          - { t: 16, value: "00ff00" }
                          - { t: 24, value: clear }
                    """);
            final List<Keyframe> tints = animation.tracks().getFirst().channel(PoseChannel.TINT);
            assertEquals(Keyframe.Tint.NONE, ((Keyframe.Tint) tints.get(0)).rgb());
            assertEquals(0xFF5A2B, ((Keyframe.Tint) tints.get(1)).rgb(), "case-insensitive");
            assertEquals("#ff5a2b", ((Keyframe.Tint) tints.get(1)).format(), "printed lower-cased");
            assertEquals(0x00FF00, ((Keyframe.Tint) tints.get(2)).rgb(), "the hash is optional");
            assertTrue(((Keyframe.Tint) tints.get(3)).isNone(), "'clear' is a second spelling of none");
        }

        @Test
        @DisplayName("an unquoted colour is refused, and the message says why the key arrived empty")
        void anUnquotedColourIsRefused() {
            // `value: #ff5a2b` is a YAML comment, so the key reaches the loader with no value at all.
            assertRefused(read("""
                    rig: krampus
                    tracks:
                      head:
                        tint:
                          - { t: 0, value: 123456 }
                    """), "Quote the colour");
        }

        @Test
        @DisplayName("an easing on a stepped channel is a warning, because it reaches nothing")
        void anEasingOnASteppedChannelWarns() {
            assertWarned(read("""
                    rig: krampus
                    duration: 10
                    tracks:
                      head:
                        glow:
                          - { t: 0, value: true, ease: ease-in }
                    """), "stepped channel 'glow'");
        }

        @Test
        @DisplayName("a keyframe repeating the value costs nothing, and the first one always counts")
        void aKeyframeRepeatingTheValueCostsNothing() {
            final PoseAnimation animation = readOrThrow("""
                    rig: krampus
                    tracks:
                      head:
                        glow:
                          - { t: 0,  value: false }
                          - { t: 8,  value: true }
                          - { t: 16, value: true }
                          - { t: 24, value: false }
                    """);
            // The first is a statement, because a stepped channel takes force when the animation becomes
            // live; t=16 repeats t=8 and sends nothing.
            assertEquals(3, animation.boneStateTransitionCount());
        }

        @Test
        @DisplayName("a transition rate past the operator's ceiling is refused by name, not throttled")
        void aChatteringFileIsRefusedByName() {
            final String chatter = """
                    rig: krampus
                    duration: 20
                    tracks:
                      head:
                        glow:
                          - { t: 0,  value: true }
                          - { t: 1,  value: false }
                          - { t: 2,  value: true }
                          - { t: 3,  value: false }
                          - { t: 4,  value: true }
                          - { t: 5,  value: false }
                          - { t: 6,  value: true }
                          - { t: 7,  value: false }
                          - { t: 8,  value: true }
                          - { t: 9,  value: false }
                    """;
            // 10 transitions over 20 ticks is 10 a second, past the shipped ceiling of 8.
            final PoseAnimationLoadResult refused = PoseAnimationLoader.loadText(
                    SOURCE, chatter, AnimationFixtures.shippedSettings());
            assertRefused(refused, "maxBoneStateTransitionsPerSecond");

            // And zero forbids the stepped channels outright, which is the honest way to turn them off.
            assertRefused(PoseAnimationLoader.loadText(SOURCE, """
                    rig: krampus
                    duration: 20
                    tracks:
                      head:
                        glow:
                          - { t: 0, value: true }
                    """, AnimationFixtures.with(new PoseAnimationBounds(64, 128, 8, 0))),
                    "maxBoneStateTransitionsPerSecond");
        }
    }

    @Nested
    @DisplayName("blend modes")
    class Blends {

        @Test
        @DisplayName("an unknown blend mode is an error, for the same reason an unknown easing is")
        void anUnknownBlendModeIsAnError() {
            assertRefused(read("""
                    rig: krampus
                    tracks:
                      head:
                        blend: overlay
                        rotate:
                          - { t: 0, pitch: 0 }
                          - { t: 8, pitch: 1 }
                    """), "names no blend mode");
        }

        @Test
        @DisplayName("replace with no rotate channel warns, because the mode reaches nothing")
        void replaceWithNoRotationWarns() {
            assertWarned(read("""
                    rig: krampus
                    duration: 10
                    tracks:
                      head:
                        blend: replace
                        glow:
                          - { t: 0, value: true }
                    """), "no rotate channel");
        }
    }

    @Nested
    @DisplayName("ceilings")
    class Ceilings {

        @Test
        @DisplayName("tracks past the ceiling are dropped from the end, keeping the ones that fit")
        void tracksPastTheCeilingAreDropped() {
            final PoseAnimationLoadResult result = PoseAnimationLoader.loadText(SOURCE, """
                    rig: krampus
                    tracks:
                      head:
                        rotate:
                          - { t: 0, pitch: 0 }
                          - { t: 8, pitch: 1 }
                      body:
                        rotate:
                          - { t: 0, pitch: 0 }
                          - { t: 8, pitch: 1 }
                      arms:
                        rotate:
                          - { t: 0, pitch: 0 }
                          - { t: 8, pitch: 1 }
                    """, AnimationFixtures.with(new PoseAnimationBounds(2, 128, 8, 8)));
            assertWarned(result, "2-track ceiling");
            assertEquals(2, result.animationOrThrow().trackCount(),
                    "a track is independent of the others, so the ones that fit survive");
        }

        @Test
        @DisplayName("keyframes past the ceiling refuse the file, because truncating a curve changes it")
        void keyframesPastTheCeilingRefuseTheFile() {
            assertRefused(PoseAnimationLoader.loadText(SOURCE, """
                    rig: krampus
                    tracks:
                      head:
                        rotate:
                          - { t: 0, pitch: 0 }
                          - { t: 4, pitch: 1 }
                          - { t: 8, pitch: 2 }
                    """, AnimationFixtures.with(new PoseAnimationBounds(64, 2, 8, 8))),
                    "maxKeyframesPerChannel");
        }
    }

    @Nested
    @DisplayName("the checks that need the operator's rate")
    class RateChecks {

        private @NotNull List<PoseAnimationDiagnostic> checkAt(int emissionHz, @NotNull String yaml) {
            return PoseAnimationLoader.check(SOURCE, readOrThrow(yaml),
                    AnimationCheckContext.withoutRig(emissionHz));
        }

        private static @NotNull String joined(@NotNull List<PoseAnimationDiagnostic> found) {
            final StringBuilder text = new StringBuilder();
            for (final PoseAnimationDiagnostic diagnostic : found) {
                text.append(diagnostic.format()).append('\n');
            }
            return text.toString();
        }

        @Test
        @DisplayName("a segment shorter than one emission interval reaches the client as a snap")
        void aShortSegmentWarns() {
            final String yaml = """
                    rig: krampus
                    blend-out-ticks: 2
                    tracks:
                      head:
                        rotate:
                          - { t: 0, pitch: 0 }
                          - { t: 3, pitch: 1 }
                          - { t: 6, pitch: 0 }
                    """;
            // At 10 Hz the interval is 2 ticks and a 3-tick segment is fine; at 4 Hz it is 5 and both are
            // short. The interval is integer division, exactly as EmissionCadence computes it.
            assertEquals(List.of(), checkAt(10, yaml));
            assertTrue(joined(checkAt(4, yaml)).contains("5-tick emission interval"));
        }

        @Test
        @DisplayName("a segment that says 'ease: step' is exempt, because it already says snap")
        void aSteppedSegmentIsExempt() {
            assertEquals(List.of(), checkAt(4, """
                    rig: krampus
                    blend-in-ticks: 0
                    blend-out-ticks: 0
                    tracks:
                      head:
                        rotate:
                          - { t: 0, pitch: 0 }
                          - { t: 1, pitch: 0, ease: step }
                    """));
        }

        @Test
        @DisplayName("half a turn or more per emission interpolates the other way round")
        void aHalfTurnPerEmissionWarns() {
            // 210 degrees over two ticks is 210 per 2-tick emission at 10 Hz. Checked on the SUM of the
            // three per-axis deltas, which bounds the composed rotation from above - so no file that
            // passes the sum check can violate the real bound, and this one does not pass it.
            assertTrue(joined(checkAt(10, """
                    rig: krampus
                    blend-out-ticks: 2
                    tracks:
                      head:
                        rotate:
                          - { t: 0, pitch: 0 }
                          - { t: 2, value: [70, 70, 70] }
                          - { t: 8, pitch: 0 }
                    """)).contains("turns the other way"));
        }

        @Test
        @DisplayName("a one-shot replace track with no blend-out snaps back to the gait")
        void aReplaceWithNoBlendOutWarns() {
            assertTrue(joined(checkAt(10, """
                    rig: krampus
                    blend-out-ticks: 0
                    tracks:
                      head:
                        blend: replace
                        rotate:
                          - { t: 0,  pitch: 0 }
                          - { t: 10, pitch: 0 }
                    """)).contains("snaps from its last keyframe"),
                    "ending at zero is NOT continuous for a replace track: it hands back to the gait");
        }

        @Test
        @DisplayName("a one-shot add track snaps only if its own tail is away from neutral")
        void anAddWithNoBlendOutWarnsOnlyIfItsTailIsNotNeutral() {
            assertEquals(List.of(), checkAt(10, """
                    rig: krampus
                    blend-out-ticks: 0
                    tracks:
                      head:
                        rotate:
                          - { t: 0,  pitch: 9 }
                          - { t: 10, pitch: 0 }
                    """), "an add tail at zero hands back continuously");
            assertTrue(joined(checkAt(10, """
                    rig: krampus
                    blend-out-ticks: 0
                    tracks:
                      head:
                        rotate:
                          - { t: 0,  pitch: 0 }
                          - { t: 10, pitch: 9 }
                    """)).contains("degrees from rest"));
        }

        @Test
        @DisplayName("two ramps longer than the duration mean nothing ever plays at full amplitude")
        void overlappingRampsWarn() {
            assertTrue(joined(checkAt(10, """
                    rig: krampus
                    blend-in-ticks: 6
                    blend-out-ticks: 6
                    tracks:
                      head:
                        rotate:
                          - { t: 0,  pitch: 0 }
                          - { t: 10, pitch: 0 }
                    """)).contains("never reaches full weight"));
        }
    }

    @Nested
    @DisplayName("the checks that need the rig")
    class RigChecks {

        private @NotNull Rig rig(boolean animationOwned, boolean gait) {
            final ConfigSnapshot defaults = AnimationFixtures.defaults();
            final Rig.Builder builder = Rig.builder("krampus", "krampus",
                    defaults.rigBounds(), defaults.profileBounds());
            builder.bone("body", null, null, animationOwned);
            builder.bone("head", "body", null, animationOwned);
            if (gait) {
                builder.gait(AuthoredGait.builder()
                        .enabled(true)
                        .bone(GaitRole.TORSO, "body")
                        .bone(GaitRole.HEAD, "head")
                        .build());
            }
            return builder.build();
        }

        private @NotNull List<PoseAnimationDiagnostic> checkAgainst(
                @NotNull Rig rig,
                @NotNull AnimationOwnership ownership,
                @NotNull String yaml
        ) {
            return PoseAnimationLoader.check(SOURCE, readOrThrow(yaml),
                    new AnimationCheckContext(10, rig, ownership));
        }

        private static @NotNull String joined(@NotNull List<PoseAnimationDiagnostic> found) {
            final StringBuilder text = new StringBuilder();
            for (final PoseAnimationDiagnostic diagnostic : found) {
                text.append(diagnostic.format()).append('\n');
            }
            return text.toString();
        }

        @Test
        @DisplayName("a track naming a bone the rig does not declare is dropped, not fatal")
        void anUnknownBoneIsDropped() {
            assertTrue(joined(checkAgainst(rig(false, false), AnimationOwnership.RENDERER, """
                    rig: krampus
                    tracks:
                      tail:
                        rotate:
                          - { t: 0, pitch: 0 }
                          - { t: 8, pitch: 0 }
                    """)).contains("does not declare"));
        }

        @Test
        @DisplayName("a model assertion disagreeing with the rig's is an error and withdraws the animation")
        void aModelMismatchIsAnError() {
            final Rig rig = rig(false, false);
            final PoseAnimationLoadResult read = read("""
                    rig: krampus
                    model: moose
                    tracks:
                      head:
                        rotate:
                          - { t: 0, pitch: 0 }
                          - { t: 8, pitch: 0 }
                    """);
            final PoseAnimationLoadResult combined = read.with(PoseAnimationLoader.check(
                    SOURCE, read.animationOrThrow(),
                    new AnimationCheckContext(10, rig, AnimationOwnership.RENDERER)));
            assertFalse(combined.isSuccess(),
                    "the file is about a different model, and nothing can tell which name is wrong");
            assertTrue(joined(combined.diagnostics()).contains("drives 'krampus'"));
        }

        @Test
        @DisplayName("an animation-owned bone under the renderer policy is computed and discarded")
        void anAnimationOwnedBoneUnderTheRendererPolicyWarns() {
            final String yaml = """
                    rig: krampus
                    tracks:
                      head:
                        rotate:
                          - { t: 0, pitch: 0 }
                          - { t: 8, pitch: 0 }
                    """;
            assertTrue(joined(checkAgainst(rig(true, false), AnimationOwnership.RENDERER, yaml))
                    .contains("everything this track computes is discarded"));
            // The escape the warning names, and it really is silent.
            assertEquals(List.of(), checkAgainst(rig(true, false), AnimationOwnership.COMPOSE, yaml));
        }

        @Test
        @DisplayName("a rotation on a gait bone is reported, naming the role and the mode")
        void aRotationOnAGaitBoneIsReported() {
            final Rig walking = rig(false, true);
            final String overlay = """
                    rig: krampus
                    tracks:
                      head:
                        blend: add
                        rotate:
                          - { t: 0, pitch: 0 }
                          - { t: 8, pitch: 0 }
                    """;
            assertTrue(joined(checkAgainst(walking, AnimationOwnership.RENDERER, overlay))
                    .contains("gait drives as 'head'"));

            // A one-shot `replace` on a gait bone is exactly right and says nothing.
            assertEquals(List.of(), checkAgainst(walking, AnimationOwnership.RENDERER, """
                    rig: krampus
                    tracks:
                      head:
                        blend: replace
                        rotate:
                          - { t: 0, pitch: 0 }
                          - { t: 8, pitch: 0 }
                    """));

            // A LOOPING one stops that limb walking for as long as it plays, which is worth saying.
            assertTrue(joined(checkAgainst(walking, AnimationOwnership.RENDERER, """
                    rig: krampus
                    loop: true
                    tracks:
                      head:
                        blend: replace
                        rotate:
                          - { t: 0, pitch: 0 }
                          - { t: 8, pitch: 0 }
                    """)).contains("stops walking"));
        }

        @Test
        @DisplayName("a rig with a gait and no role table gets the honest nothing, not a guess")
        void aGaitWithNoRolesIsNotGuessedAt() {
            // The convention that fills the roles from limb names is the engine's, and reproducing it here
            // would be a second copy that can drift from it silently.
            assertEquals(List.of(), checkAgainst(rig(false, false), AnimationOwnership.RENDERER, """
                    rig: krampus
                    tracks:
                      head:
                        rotate:
                          - { t: 0, pitch: 0 }
                          - { t: 8, pitch: 0 }
                    """));
        }

        @Test
        @DisplayName("a result with no extra diagnostics is the same object, so a clean check is free")
        void aCleanCheckReturnsTheSameResult() {
            final PoseAnimationLoadResult result = read(MINIMAL);
            assertSame(result, result.with(List.of()));
        }
    }
}
