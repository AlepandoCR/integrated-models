package pandastic.studio.models.internal.boss;

import org.bukkit.damage.DamageType;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.boss.ArenaShape;
import pandastic.studio.models.api.boss.BossProfile;
import pandastic.studio.models.api.boss.BossState;
import pandastic.studio.models.api.boss.DamageVerdict;
import pandastic.studio.models.api.boss.HitAttribution;
import pandastic.studio.models.api.boss.PauseReason;
import pandastic.studio.models.internal.view.ViewerIndex;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The six verdicts, the one conversion, and the two properties the whole health design rests on.
 *
 * <h2>What these tests can and cannot reach</h2>
 * They drive {@code judge} and {@code applyHit}, which is everything about <em>deciding</em> and
 * <em>charging</em>. They cannot drive {@link BossDamageListener} itself: an {@code EntityDamageEvent}
 * cannot be constructed without a server, because its damage source needs a damage type out of the server's
 * own registry. So the one line those two methods exist to sit either side of —
 * {@code event.setDamage(0)}, unconditionally and before the charge — is <strong>not</strong> asserted
 * anywhere in this repository and is named as a gap. What <em>is</em> asserted is the shape that makes it
 * possible: that judging changes nothing, so a caller can zero the event between the two halves.
 */
class BossDamageTest {

    private final @NotNull DamageType melee = BossFixtures.damageType("mob_attack");
    private final @NotNull RecordingBossHost host = new RecordingBossHost();
    private final @NotNull BossFixtures.FakeVisual visual = new BossFixtures.FakeVisual();
    private final @NotNull List<BossImpl> stopped = new ArrayList<>();

    /**
     * The index the per-player samplers would fill, which is what an arena is evaluated against.
     *
     * <p>A real one rather than a substitute: it is pure, touches no platform type, and is the thing the
     * design says the boss layer reads rather than re-samples.
     */
    private final @NotNull ViewerIndex viewers = new ViewerIndex();

    /**
     * A player who is in the arena, because their own sampler has published.
     *
     * <p>Both halves matter. A player the index has never heard of is outside <em>every</em> arena however
     * permissive its shape — the documented first-two-ticks-after-joining behaviour — so a test that built a
     * player and did not publish them would be asserting against
     * {@link DamageVerdict#IGNORED_OUTSIDE_ARENA} while believing it was asserting about something else.
     */
    private @NotNull Player attacker(@NotNull String name) {
        final Player player = BossFixtures.player(name);
        BossFixtures.seen(this.viewers, player);
        return player;
    }

    private @NotNull BossImpl boss(@NotNull BossProfile profile) {
        return new BossImpl(this.host, this.visual, profile, 1,
                new ArenaRoster(this.viewers),
                BossSettingsSource.fixed(BossFixtures.settings()),
                BossFixtures.faults(), BossPause.NONE, null, null, this.stopped::add);
    }

    private @NotNull BossImpl engaged(@NotNull BossProfile profile) {
        final BossImpl boss = boss(profile);
        assertTrue(boss.engage());
        return boss;
    }

    private @NotNull DamageVerdict hit(@NotNull BossImpl boss, @NotNull Player attacker, double amount) {
        final BossImpl.Judgement judgement =
                boss.judge(attacker, attacker, false, this.melee, amount);
        boss.applyHit(judgement);
        return judgement.verdict();
    }

    @Test
    void aPlayerSHitIsAcceptedAndCostsThePoolTheConvertedAmount() {
        final BossImpl boss = engaged(BossFixtures.profile());
        final Player attacker = attacker("alep");

        final DamageVerdict verdict = hit(boss, attacker, 20.0D);

        assertAll(
                () -> assertEquals(DamageVerdict.ACCEPTED, verdict),
                // The fixture's conversion is three, so a layer that forgot to convert at all would read 20.
                () -> assertEquals(60.0D, boss.getState().damageTaken()),
                () -> assertEquals(60.0D, boss.damageDealtBy(attacker.getUniqueId())),
                () -> assertEquals(1, boss.getCombatants().size())
        );
    }

    @Test
    void aHitWithNoCausingPlayerIsUnattributedAndThatIsWhatStopsACactus() {
        // The single question that excludes fall damage, cactus contact, drowning, lava, suffocation, the
        // void, fire ticks, cramming, flying into a wall and every custom type a data pack can add — because
        // the one property they all share is having no causing entity. There is no damage-cause list here,
        // by proof rather than by omission, which is why this test passes one null and not nine causes.
        final BossImpl boss = engaged(BossFixtures.profile());

        final BossImpl.Judgement judgement = boss.judge(null, null, false, this.melee, 500.0D);
        boss.applyHit(judgement);

        assertAll(
                () -> assertEquals(DamageVerdict.IGNORED_UNATTRIBUTED, judgement.verdict()),
                () -> assertEquals(0.0D, boss.getState().damageTaken()),
                () -> assertEquals(0.0D, judgement.hit().bossDamage(),
                        "every ignored verdict carries a zero so a listener can sum the column"),
                () -> assertEquals(500.0D, judgement.hit().platformDamage(),
                        "the platform's own figure is still reported, which is what makes the verdict"
                                + " debuggable")
        );
    }

    @Test
    void aHitFromAnotherMobIsUnattributedToo() {
        // A skeleton that shot the boss did not earn anybody a share of the kill. The causing entity being
        // a non-player is the same question as there being none.
        final BossImpl boss = engaged(BossFixtures.profile());

        final BossImpl.Judgement judgement = boss.judge(null, this.host.mob(), true, this.melee, 7.0D);

        assertAll(
                () -> assertEquals(DamageVerdict.IGNORED_UNATTRIBUTED, judgement.verdict()),
                () -> assertSame(this.host.mob(), judgement.hit().directEntity(),
                        "the direct entity is still reported, so a consumer can see what hit it"),
                () -> assertTrue(judgement.hit().indirect())
        );
    }

    @Test
    void aBossThatHasNotEngagedIgnoresEveryHit() {
        // A boss can stand in its arena indefinitely while players gather, and hitting it costs nothing.
        final BossImpl boss = boss(BossFixtures.profile());

        final DamageVerdict verdict = hit(boss, attacker("alep"), 20.0D);

        assertAll(
                () -> assertEquals(DamageVerdict.IGNORED_NOT_ENGAGED, verdict),
                () -> assertEquals(0.0D, boss.getState().damageTaken())
        );
    }

    @Test
    void aPausedBossIgnoresDamage() {
        // The alternative — accepting damage while the players read an explanation — is a boss that loses a
        // quarter of its pool to a dialog nobody closed.
        final BossImpl boss = engaged(BossFixtures.profile());
        assertTrue(boss.pause(PauseReason.DIALOG));

        final DamageVerdict verdict = hit(boss, attacker("alep"), 20.0D);

        assertAll(
                () -> assertEquals(DamageVerdict.IGNORED_PAUSED, verdict),
                () -> assertEquals(0.0D, boss.getState().damageTaken()),
                () -> assertTrue(boss.getState().paused())
        );
    }

    @Test
    void oneAttackerIsHeldToTheirOwnCooldownAndEverybodyElseIsNot() {
        // Vanilla's window is shared by the whole arena by construction, which is what makes a ten-player
        // fight read as a solo fight. This one is per attacker, so ten players hitting on the same tick are
        // ten accepted hits.
        final BossImpl boss = engaged(BossFixtures.profile());
        final Player first = attacker("alep");
        final Player second = attacker("pandastic");

        final DamageVerdict one = hit(boss, first, 10.0D);
        final DamageVerdict again = hit(boss, first, 10.0D);
        final DamageVerdict other = hit(boss, second, 10.0D);

        assertAll(
                () -> assertEquals(DamageVerdict.ACCEPTED, one),
                () -> assertEquals(DamageVerdict.IGNORED_COOLDOWN, again),
                () -> assertEquals(DamageVerdict.ACCEPTED, other),
                () -> assertEquals(60.0D, boss.getState().damageTaken(),
                        "two accepted hits of ten at a conversion of three")
        );
    }

    @Test
    void theCooldownIsMeasuredInGameTimeAndElapses() {
        final BossImpl boss = engaged(BossFixtures.profile());
        final Player attacker = attacker("alep");
        assertEquals(DamageVerdict.ACCEPTED, hit(boss, attacker, 10.0D));

        // The fixture's cooldown is four ticks, so three is not enough and four is.
        this.host.gameTime += 3L;
        final DamageVerdict tooSoon = hit(boss, attacker, 10.0D);
        this.host.gameTime += 1L;
        final DamageVerdict elapsed = hit(boss, attacker, 10.0D);

        assertAll(
                () -> assertEquals(DamageVerdict.IGNORED_COOLDOWN, tooSoon),
                () -> assertEquals(DamageVerdict.ACCEPTED, elapsed)
        );
    }

    @Test
    void aSniperOutsideTheArenaIsIgnored() {
        final BossImpl boss = engaged(rebuiltWithArena(BossFixtures.nowhere()));

        final DamageVerdict verdict = hit(boss, attacker("alep"), 20.0D);

        assertAll(
                () -> assertEquals(DamageVerdict.IGNORED_OUTSIDE_ARENA, verdict),
                () -> assertEquals(0.0D, boss.getState().damageTaken())
        );
    }

    @Test
    void aConsumerFilterMayNarrowAnAcceptedHit() {
        final BossProfile filtered = BossProfile.builder()
                .basePool(1_000.0D)
                .vanillaToBossDamage(3.0D)
                .hitCooldownTicks(4L)
                .arena(BossFixtures.everywhere())
                .damageFilter((hit, engineVerdict) -> DamageVerdict.IGNORED_OUTSIDE_ARENA)
                .build(BossFixtures.bounds());
        final BossImpl boss = engaged(filtered);

        final BossImpl.Judgement judgement =
                boss.judge(attacker("alep"), null, false, this.melee, 20.0D);
        boss.applyHit(judgement);

        assertAll(
                () -> assertEquals(DamageVerdict.IGNORED_OUTSIDE_ARENA, judgement.verdict()),
                () -> assertEquals(0.0D, judgement.hit().bossDamage(),
                        "the converted figure is dropped with the verdict, including one the consumer chose"),
                () -> assertEquals(0.0D, boss.getState().damageTaken())
        );
    }

    @Test
    void aFilterThatWidensIsUnreachableRatherThanDetected() {
        // A filter is only consulted for a hit the engine already accepted, so answering ACCEPTED for
        // something it refused cannot happen: there is no path that asks. If there were, a consumer could
        // re-admit the very damage the attribution rule exists to exclude and this layer's whole claim
        // would be false.
        final BossProfile greedy = BossProfile.builder()
                .basePool(1_000.0D)
                .arena(BossFixtures.everywhere())
                .damageFilter((hit, engineVerdict) -> DamageVerdict.ACCEPTED)
                .build(BossFixtures.bounds());
        final BossImpl boss = engaged(greedy);

        final BossImpl.Judgement cactus = boss.judge(null, null, false, this.melee, 1_000.0D);
        boss.applyHit(cactus);

        assertAll(
                () -> assertEquals(DamageVerdict.IGNORED_UNATTRIBUTED, cactus.verdict()),
                () -> assertEquals(0.0D, boss.getState().damageTaken())
        );
    }

    @Test
    void aFilterThatThrowsKeepsTheEnginesOwnVerdictAndIsEventuallyStopped() {
        // A broken filter must not be able to make a boss invulnerable, and a filter that throws throws on
        // every hit — so it is counted, reported and stopped, and the fight carries on with the engine's own
        // answer.
        final StringBuilder reports = new StringBuilder();
        final BossProfile broken = BossProfile.builder()
                .basePool(1_000.0D)
                .vanillaToBossDamage(3.0D)
                .hitCooldownTicks(2L)
                .arena(BossFixtures.everywhere())
                .damageFilter((hit, engineVerdict) -> {
                    throw new IllegalStateException("the consumer's own bug");
                })
                .build(BossFixtures.bounds());
        final BossImpl boss = new BossImpl(this.host, this.visual, broken, 1,
                new ArenaRoster(this.viewers),
                BossSettingsSource.fixed(BossFixtures.settings()),
                BossFixtures.faults(reports), BossPause.NONE, null, null, this.stopped::add);
        assertTrue(boss.engage());

        final int attempts = 6;
        for (int attempt = 0; attempt < attempts; attempt++) {
            final Player attacker = attacker("attacker" + attempt);
            assertEquals(DamageVerdict.ACCEPTED, hit(boss, attacker, 10.0D),
                    "a thrown filter must not change the verdict");
        }

        assertAll(
                () -> assertEquals(attempts * 30.0D, boss.getState().damageTaken()),
                () -> assertTrue(reports.toString().contains("boss damage filter"), reports.toString()),
                () -> assertTrue(reports.toString().contains("will not be called again"),
                        "the fixture's limit is three consecutive failures: " + reports)
        );
    }

    @Test
    void judgingChangesNothingSoTheCallerCanZeroTheEventBetweenTheTwoHalves() {
        // The property that makes "setDamage(0) unconditionally, and before the charge" expressible. A
        // charge that spends the pool kills the creature from inside the damage handler, and the server
        // would otherwise carry on and subtract a non-zero amount from an entity that has already died.
        final BossImpl boss = engaged(BossFixtures.profile());
        final BossState before = boss.getState();

        final BossImpl.Judgement judgement =
                boss.judge(attacker("alep"), null, false, this.melee, 20.0D);

        assertAll(
                () -> assertSame(before, boss.getState(), "judging published nothing"),
                () -> assertEquals(0, this.host.kills, "judging killed nothing"),
                () -> assertEquals(DamageVerdict.ACCEPTED, judgement.verdict())
        );
    }

    @Test
    void theJudgementCarriesTheClockItReadSoTheChargeCannotUseADifferentOne() {
        final BossImpl boss = engaged(BossFixtures.profile());
        this.host.gameTime = 4_242L;

        final BossImpl.Judgement judgement =
                boss.judge(attacker("alep"), null, false, this.melee, 1.0D);

        assertEquals(4_242L, judgement.gameTime());
    }

    @Test
    void aPoolSpentInsideTheGraceWindowDoesNotEndTheFightYet() {
        final BossImpl boss = engaged(BossFixtures.profile());
        final Player attacker = attacker("alep");
        this.host.setOnline(attacker);

        // The engage pool is 1 000 at a roster of zero and a conversion of three, so 400 platform points
        // spend it exactly. The pool is not sealed yet, so this must NOT kill it.
        hit(boss, attacker, 400.0D);

        assertAll(
                () -> assertFalse(boss.getState().isSpent(),
                        "a boss cannot be spent while its total is still being decided"),
                () -> assertEquals(0, this.host.kills),
                () -> assertEquals(0, this.host.damageCalls,
                        "nothing in this layer may end a fight through the damage pipeline")
        );
    }

    @Test
    void aFilterIdentityIsAskedByReferenceSoTheCommonCaseCostsNothing() {
        final BossImpl boss = engaged(BossFixtures.profile());

        assertSame(pandastic.studio.models.api.boss.BossDamageFilter.NONE,
                boss.getProfile().damageFilter());
    }

    @Test
    void anAcceptedHitReachesTheListenerWithItsVerdictAndSoDoesAnIgnoredOne() {
        // A consumer debugging "why does hitting it do nothing" needs the ignored verdicts, and a verdict
        // only visible in a log is a verdict nobody sees.
        final List<DamageVerdict> heard = new ArrayList<>();
        final BossProfile watched = BossProfile.builder()
                .basePool(1_000.0D)
                .hitCooldownTicks(4L)
                .arena(BossFixtures.everywhere())
                .listener(new pandastic.studio.models.api.boss.BossListener() {
                    @Override
                    public void onHit(
                            @NotNull pandastic.studio.models.api.boss.Boss boss,
                            @NotNull HitAttribution hit,
                            @NotNull DamageVerdict verdict
                    ) {
                        heard.add(verdict);
                    }
                })
                .build(BossFixtures.bounds());
        final BossImpl boss = engaged(watched);
        final Player attacker = attacker("alep");

        hit(boss, attacker, 5.0D);
        hit(boss, attacker, 5.0D);
        boss.applyHit(boss.judge(null, null, false, this.melee, 5.0D));

        assertEquals(List.of(DamageVerdict.ACCEPTED, DamageVerdict.IGNORED_COOLDOWN,
                DamageVerdict.IGNORED_UNATTRIBUTED), heard);
    }

    /** The fixture profile with a different arena. */
    private @NotNull BossProfile rebuiltWithArena(@NotNull ArenaShape arena) {
        return BossProfile.builder()
                .basePool(1_000.0D)
                .vanillaToBossDamage(3.0D)
                .hitCooldownTicks(4L)
                .arena(arena)
                .build(BossFixtures.bounds());
    }
}
