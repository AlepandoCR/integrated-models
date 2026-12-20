package pandastic.studio.models.internal.boss;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.binding.RiggedModel;
import pandastic.studio.models.api.boss.AnimationCue;
import pandastic.studio.models.api.boss.ArenaShape;
import pandastic.studio.models.api.boss.AttackCost;
import pandastic.studio.models.api.boss.AttackEffect;
import pandastic.studio.models.api.boss.AttackTrigger;
import pandastic.studio.models.api.boss.Boss;
import pandastic.studio.models.api.boss.BossAttack;
import pandastic.studio.models.api.boss.BossPhase;
import pandastic.studio.models.api.boss.BossProfile;
import pandastic.studio.models.internal.view.ViewerIndex;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a boss is refused for at bind, when the refusal is about an animation name.
 *
 * <h2>Why these are refusals and not diagnostics</h2>
 * Because the two failures they catch are both <em>invisible at the step that would have hit them</em>. A cue
 * answers {@code false} for a name it does not know and the attack goes on winding up and firing, so a typo
 * reads as a rendering problem rather than as a typo; and a looping clip leaves the boss standing in the
 * middle of a swing with this layer's own clock long since moved on. Neither produces a single line anywhere.
 *
 * <p>So the check runs where the person who can fix it is standing — the same argument the binding layer
 * already makes for listing every unresolved bone name in one message.
 */
class BossAnimationBindTest {

    private final @NotNull RecordingBossHost host = new RecordingBossHost();
    private final @NotNull ViewerIndex viewers = new ViewerIndex();

    private @NotNull BossRuntime runtime() {
        return new BossRuntime(creature -> this.host, new ArenaRoster(this.viewers),
                BossSettingsSource.fixed(BossFixtures.settings()), BossFixtures.faults(),
                BossPause.Factory.NONE, null, null, null);
    }

    private static @NotNull BossProfile withAttackAnimation(@NotNull String animationName) {
        return BossProfile.builder()
                .basePool(1_000.0D)
                .hitCooldownTicks(4L)
                .arena(ArenaShape.custom((world, x, y, z) -> true, 10.0D))
                .phases(List.of(BossPhase.of("only", BossPhase.FULL, List.of(
                        new BossAttack("slam", AttackTrigger.ALWAYS, 4L, animationName,
                                AttackEffect.NONE, 100L, AttackCost.FREE)))))
                .build(BossFixtures.bounds());
    }

    private static @NotNull BossProfile withIdleAnimation(@NotNull String animationName) {
        return BossProfile.builder()
                .basePool(1_000.0D)
                .hitCooldownTicks(4L)
                .arena(ArenaShape.custom((world, x, y, z) -> true, 10.0D))
                .phases(List.of(new BossPhase("only", BossPhase.FULL, List.of(), animationName)))
                .build(BossFixtures.bounds());
    }

    private @NotNull Boss bind(@NotNull BossProfile profile, @NotNull RiggedModel visual) {
        return runtime().bind(visual, profile, this.host.mob(), 1).join();
    }

    @Test
    void aNameNeitherVocabularyKnowsIsRefusedAsATypoAndTheMessageListsWhatTheModelDoesKnow() {
        final BossFixtures.FakeVisual visual =
                new BossFixtures.FakeVisual().knowing("windup", "roar", "idle");

        final IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> bind(withAttackAnimation("windup-slam"), visual));

        assertAll(
                () -> assertTrue(refused.getMessage().contains("'windup-slam'"), refused.getMessage()),
                () -> assertTrue(refused.getMessage().contains("attack 'slam'"), refused.getMessage()),
                () -> assertTrue(refused.getMessage().contains("windup"),
                        "the model's own names are in the message, because that is what a typo is fixed"
                                + " against: " + refused.getMessage()),
                () -> assertTrue(refused.getMessage().contains("silently never animates"),
                        refused.getMessage())
        );
    }

    @Test
    void aRendererClipTheModelKnowsIsAccepted() {
        final BossFixtures.FakeVisual visual = new BossFixtures.FakeVisual().knowing("windup");

        final Boss boss = bind(withAttackAnimation("windup"), visual);

        assertTrue(boss.isSpawned());
    }

    @Test
    void aLoadedPoseAnimationIsAcceptedEvenThoughTheRendererHasNeverHeardOfIt() {
        // The two vocabularies are separate namespaces on a model that may have both, and the name is the only
        // thing that says which.
        final BossFixtures.FakeVisual visual = new BossFixtures.FakeVisual();
        visual.poseLengths.put("slam-wind", 12);

        final Boss boss = bind(withAttackAnimation("slam-wind"), visual);

        assertTrue(boss.isSpawned());
    }

    @Test
    void aLoopingPoseAnimationOnAnAttackIsRefusedBecauseItWouldLeaveTheBossStuckMidSwing() {
        // The refusal this layer can always prove: isPoseAnimationLooping answers false for a model that
        // cannot answer at all, so the check can produce a true refusal and never a false one.
        final BossFixtures.FakeVisual visual = new BossFixtures.FakeVisual();
        visual.poseLengths.put("slam-wind", 12);
        visual.loopingPoses.add("slam-wind");

        final IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> bind(withAttackAnimation("slam-wind"), visual));

        assertAll(
                () -> assertTrue(refused.getMessage().contains("loop: true"), refused.getMessage()),
                () -> assertTrue(refused.getMessage().contains("attack 'slam'"), refused.getMessage()),
                () -> assertTrue(refused.getMessage().contains("idle animation instead"),
                        "the message names the one place a loop does belong: " + refused.getMessage())
        );
    }

    @Test
    void aLoopingPoseAnimationOnAPhasesIdleIsExactlyWhatAnIdleIsFor() {
        // The asymmetry is the point. An idle is the one clip this layer plays looping, so refusing a cycle
        // there would refuse the correct thing — and the attack refusal's own message says so.
        final BossFixtures.FakeVisual visual = new BossFixtures.FakeVisual();
        visual.poseLengths.put("breathing", 40);
        visual.loopingPoses.add("breathing");

        final Boss boss = bind(withIdleAnimation("breathing"), visual);

        assertTrue(boss.isSpawned());
    }

    @Test
    void aMistypedIdleIsRefusedToo() {
        // Played on entering a phase, so a mistyped one leaves a boss standing in its bind pose for a whole
        // phase with nothing in any log.
        final BossFixtures.FakeVisual visual = new BossFixtures.FakeVisual().knowing("idle");

        final IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> bind(withIdleAnimation("idel"), visual));

        assertAll(
                () -> assertTrue(refused.getMessage().contains("idle animation of phase 'only'"),
                        refused.getMessage()),
                () -> assertTrue(refused.getMessage().contains("'idel'"), refused.getMessage())
        );
    }

    @Test
    void aBossThatAnimatesNothingIsNotAskedAboutNamesItCannotPlay() {
        // A consumer driving particles from onTelegraph and nothing else said so by choosing the silent cue,
        // and refusing them for a name nothing was ever going to read would be refusing that decision.
        final BossProfile silent = BossProfile.builder()
                .basePool(1_000.0D)
                .hitCooldownTicks(4L)
                .arena(ArenaShape.custom((world, x, y, z) -> true, 10.0D))
                .animationCue(AnimationCue.SILENT)
                .phases(List.of(BossPhase.of("only", BossPhase.FULL, List.of(
                        new BossAttack("slam", AttackTrigger.ALWAYS, 4L, "whatever-this-is",
                                AttackEffect.NONE, 100L, AttackCost.FREE)))))
                .build(BossFixtures.bounds());

        final Boss boss = bind(silent, new BossFixtures.FakeVisual());

        assertTrue(boss.isSpawned());
    }

    @Test
    void anAttackWithNoAnimationIsNotCheckedAgainstAnything() {
        final BossFixtures.FakeVisual visual = new BossFixtures.FakeVisual();

        final Boss boss = bind(withAttackAnimation(BossAttack.NO_ANIMATION), visual);

        assertTrue(boss.isSpawned());
    }

    @Test
    void aBossWithNoPhasesHasNoNamesToGetWrong() {
        final BossProfile plain = BossProfile.builder()
                .basePool(1_000.0D)
                .hitCooldownTicks(4L)
                .arena(ArenaShape.custom((world, x, y, z) -> true, 10.0D))
                .build(BossFixtures.bounds());

        final Boss boss = bind(plain, new BossFixtures.FakeVisual());

        assertTrue(boss.isSpawned());
    }

    // ------------------------------------------------------------------ the unspawned visual

    @Test
    void aRendererClipOnAVisualThatHasNotSpawnedYetIsAccepted() {
        // The defect this suite could not see for a build. BossBinder.bind takes the visual "spawned or
        // not", and an unspawned rigged model answers an EMPTY animation name set — not because it knows no
        // clips, but because its clips live on a tracker it has not created yet. Read as "knows nothing",
        // that refused every boss bound before its visual was shown, which is the ordinary order.
        final BossFixtures.FakeVisual visual =
                new BossFixtures.FakeVisual().knowing("windup").deferred();

        final Boss boss = bind(withAttackAnimation("windup"), visual);

        assertTrue(boss.isSpawned(),
                "a boss bound before its visual is shown must not be refused for a clip the visual has");
    }

    @Test
    void aMistypedIdleOnAVisualThatHasNotSpawnedYetIsAcceptedToo() {
        // The named residual, asserted rather than left to be discovered: the renderer half of the question
        // cannot be asked of a model with no tracker, so a typo in a renderer clip name survives a deferred
        // spawn. Bounded by the next two tests - the pose half still refuses, and a spawned visual gets the
        // whole check.
        final BossFixtures.FakeVisual visual = new BossFixtures.FakeVisual().knowing("idle").deferred();

        final Boss boss = bind(withIdleAnimation("idel"), visual);

        assertTrue(boss.isSpawned());
    }

    @Test
    void aLoopingPoseAnimationIsStillRefusedOnAVisualThatHasNotSpawnedYet() {
        // The half that is a fact about a FILE this server read rather than about a renderer handle, so it
        // is answerable before the spawn and is answered. This is why the gate is below the pose questions
        // rather than at the top of the method.
        final BossFixtures.FakeVisual visual = new BossFixtures.FakeVisual().deferred();
        visual.poseLengths.put("slam-wind", 12);
        visual.loopingPoses.add("slam-wind");

        final IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> bind(withAttackAnimation("slam-wind"), visual));

        assertTrue(refused.getMessage().contains("loop: true"), refused.getMessage());
    }

    @Test
    void aSpawnedVisualIsStillAskedTheWholeQuestion() {
        // The gate must be "can this model answer" and not "skip the check": with the visual showing, the
        // same typo as two tests above is refused by name.
        final BossFixtures.FakeVisual visual = new BossFixtures.FakeVisual().knowing("idle");

        final IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> bind(withIdleAnimation("idel"), visual));

        assertTrue(refused.getMessage().contains("'idel'"), refused.getMessage());
    }

    @Test
    void theRefusalHappensBeforeAnythingIsWrittenToTheCreature() {
        // On the calling thread and before the three bind writes, so a refused profile costs a message rather
        // than a creature left with a zeroed invulnerability window and no boss attached to it.
        final BossFixtures.FakeVisual visual = new BossFixtures.FakeVisual().knowing("windup");

        assertThrows(IllegalArgumentException.class, () -> bind(withAttackAnimation("nope"), visual));

        assertAll(
                () -> assertTrue(this.host.prepares == 0, "the creature was not prepared"),
                () -> assertTrue(!this.host.hasStep(), "and no step was dispatched")
        );
    }
}
