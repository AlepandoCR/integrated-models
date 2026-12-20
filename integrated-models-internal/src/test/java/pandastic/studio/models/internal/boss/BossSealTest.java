package pandastic.studio.models.internal.boss;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.boss.ArenaShape;
import pandastic.studio.models.api.boss.Boss;
import pandastic.studio.models.api.boss.BossListener;
import pandastic.studio.models.api.boss.BossProfile;
import pandastic.studio.models.api.boss.BossState;
import pandastic.studio.models.api.boss.PauseReason;
import pandastic.studio.models.internal.view.ViewerIndex;
import pandastic.studio.models.internal.view.ViewerSnapshot;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The grace window: two writes, both inside it, the second raising only, and then never again.
 *
 * <p>The owner named the failure this exists to prevent — <em>"un boss cuya vida sube cuando alguien entra
 * es un boss que no se puede matar por desgaste"</em> — so the proof obligation is not that the arithmetic
 * is right but that the total <strong>stops moving</strong>. That is what
 * {@link #theTotalIsBitIdenticalToItsValueOnTheSealingStepForEverAfterwards()} drives, with players joining
 * and leaving at random for ten thousand steps.
 */
class BossSealTest {

    private final @NotNull RecordingBossHost host = new RecordingBossHost();
    private final @NotNull BossFixtures.FakeVisual visual = new BossFixtures.FakeVisual();
    private final @NotNull ViewerIndex viewers = new ViewerIndex();
    private final @NotNull List<BossImpl> stopped = new ArrayList<>();

    /** A boss whose arena is the whole world, so the roster is exactly what the index holds. */
    private @NotNull BossImpl boss(@NotNull BossSettings settings, @NotNull BossListener listener) {
        final BossProfile profile = BossProfile.builder()
                .basePool(1_000.0D)
                .playerHealthGrowth(1.0D)
                .playerHealthExponent(1.0D)
                .hitCooldownTicks(4L)
                .arena(ArenaShape.custom((world, x, y, z) -> true, 10.0D))
                .listener(listener)
                .build(BossFixtures.bounds());
        return new BossImpl(this.host, this.visual, profile, 1, new ArenaRoster(this.viewers),
                BossSettingsSource.fixed(settings), BossFixtures.faults(), BossPause.NONE,
                null, null, this.stopped::add);
    }

    private @NotNull UUID join() {
        final UUID player = UUID.randomUUID();
        this.viewers.publish(new ViewerSnapshot(player, BossFixtures.WORLD,
                0.0D, 64.0D, 0.0D, 0.0D, 0.0D, 1.0D, 10, 0L));
        return player;
    }

    /** A player whose own sampler has published, so they are inside the arena. */
    private @NotNull Player attacker(@NotNull String name) {
        final Player player = BossFixtures.player(name);
        BossFixtures.seen(this.viewers, player);
        return player;
    }

    @Test
    void engagementPublishesAPoolImmediatelySoTheBarIsHonestFromTheFirstTick() {
        join();
        join();
        final BossImpl boss = boss(BossFixtures.settings(), BossListener.NONE);

        assertTrue(boss.engage());

        assertAll(
                () -> assertEquals(2_000.0D, boss.getState().totalPool(),
                        "two players at a growth of one is twice the base"),
                () -> assertFalse(boss.getState().poolSealed()),
                () -> assertTrue(boss.getState().isEngaged())
        );
    }

    @Test
    void theWindowTracksTheHighWaterCountSoSomebodyWhoCameAndLeftStillCounts() {
        // A player who entered the arena and left again was there while the pool was being decided, and a
        // pool that shrank when they left would let a party game the total by walking a member out on the
        // last tick of the window.
        final UUID first = join();
        final BossImpl boss = boss(BossFixtures.settings(), BossListener.NONE);
        assertTrue(boss.engage());

        join();
        join();
        this.host.gameTime += 1L;
        boss.step();

        this.viewers.forget(first);
        this.host.gameTime += 10L;
        boss.step();

        assertAll(
                () -> assertTrue(boss.getState().poolSealed()),
                () -> assertEquals(3, boss.getState().rosterAtSeal()),
                () -> assertEquals(3_000.0D, boss.getState().totalPool())
        );
    }

    @Test
    void theSealRaisesOnlyAndALeaverCannotShrinkIt() {
        final UUID first = join();
        final UUID second = join();
        final BossImpl boss = boss(BossFixtures.settings(), BossListener.NONE);
        assertTrue(boss.engage());
        assertEquals(2_000.0D, boss.getState().totalPool());

        this.viewers.forget(first);
        this.viewers.forget(second);
        this.host.gameTime += 10L;
        boss.step();

        assertAll(
                () -> assertTrue(boss.getState().poolSealed()),
                () -> assertEquals(2_000.0D, boss.getState().totalPool(),
                        "an empty arena at the seal must not lower what engagement published")
        );
    }

    @Test
    void theRaiseCannotGiveBackDamageTheWindowsOwnHitsDealt() {
        // The whole of why damageTaken is the stored quantity: the finish line moves and the runner does
        // not.
        join();
        final BossImpl boss = boss(BossFixtures.settings(), BossListener.NONE);
        assertTrue(boss.engage());
        boss.applyHit(boss.judge(attacker("alep"), null, false,
                BossFixtures.damageType("mob_attack"), 100.0D));
        assertEquals(100.0D, boss.getState().damageTaken());

        join();
        join();
        this.host.gameTime += 10L;
        boss.step();

        // Four in the arena at the seal: the one who joined before engagement, the attacker, and the two
        // who turned up during the window.
        assertAll(
                () -> assertEquals(100.0D, boss.getState().damageTaken()),
                () -> assertEquals(4, boss.getState().rosterAtSeal()),
                () -> assertEquals(4_000.0D, boss.getState().totalPool()),
                () -> assertEquals(3_900.0D, boss.getState().remaining())
        );
    }

    @Test
    void theSealFiresExactlyOnce() {
        final List<Integer> sealedWith = new ArrayList<>();
        join();
        final BossImpl boss = boss(BossFixtures.settings(), new BossListener() {
            @Override
            public void onPoolSealed(@NotNull Boss boss, double totalPool, int roster) {
                sealedWith.add(roster);
            }
        });
        assertTrue(boss.engage());

        for (int step = 0; step < 100; step++) {
            this.host.gameTime += 1L;
            boss.step();
        }

        assertEquals(List.of(1), sealedWith);
    }

    @Test
    void theTotalIsBitIdenticalToItsValueOnTheSealingStepForEverAfterwards() {
        // The design's own proof obligation, driven: ten thousand steps with players joining and leaving at
        // random, asserting the total never moves again once it is sealed. A property rather than a case,
        // because the failure it guards against — a boss whose health rises when somebody walks in — is one
        // nobody would notice from a single scenario.
        final Random random = new Random(20_261_219L);
        final List<UUID> present = new ArrayList<>();
        join();
        final BossImpl boss = boss(BossFixtures.settings(), BossListener.NONE);
        assertTrue(boss.engage());

        double sealedTotal = Double.NaN;
        int sealedRoster = -1;
        for (int step = 0; step < 10_000; step++) {
            if (random.nextBoolean()) {
                present.add(join());
            } else if (!present.isEmpty()) {
                this.viewers.forget(present.remove(random.nextInt(present.size())));
            }
            this.host.gameTime += 1L;
            boss.step();

            final BossState published = boss.getState();
            if (published.poolSealed()) {
                if (Double.isNaN(sealedTotal)) {
                    sealedTotal = published.totalPool();
                    sealedRoster = published.rosterAtSeal();
                } else {
                    assertEquals(Double.doubleToRawLongBits(sealedTotal),
                            Double.doubleToRawLongBits(published.totalPool()),
                            "the total moved on step " + step);
                    assertEquals(sealedRoster, published.rosterAtSeal());
                }
            }
        }

        assertTrue(boss.getState().poolSealed());
    }

    @Test
    void aPausedStepReadsNothingAtAll() {
        // The clock, the roster and every later trigger evaluation all sit below the pause check. Moving it
        // below either read would leave the pause working and the guarantee "a cooldown does not advance
        // while paused" false, with nothing to point at — which is why the counter is the assertion.
        join();
        final BossImpl boss = boss(BossFixtures.settings(), BossListener.NONE);
        assertTrue(boss.engage());
        final int readsAfterEngage = this.host.gameTimeReads;
        final int viewersBefore = this.viewers.size();

        assertTrue(boss.pause(PauseReason.DIALOG));
        for (int step = 0; step < 50; step++) {
            this.host.gameTime += 1L;
            boss.step();
        }

        assertAll(
                () -> assertEquals(readsAfterEngage, this.host.gameTimeReads,
                        "a paused step read the clock"),
                () -> assertFalse(boss.getState().poolSealed(),
                        "a paused boss's grace window does not close either, by the absence of a term"),
                () -> assertEquals(viewersBefore, this.viewers.size())
        );
    }

    @Test
    void anUnengagedStepReadsNoClockAndNoRosterEither() {
        // Not merely an optimisation: it is what keeps the per-boss cost of a boss standing in its arena
        // waiting for a party to one volatile read.
        join();
        final BossImpl boss = boss(BossFixtures.settings(), BossListener.NONE);

        for (int step = 0; step < 50; step++) {
            boss.step();
        }

        assertEquals(0, this.host.gameTimeReads);
    }

    @Test
    void aSealedStepReadsNoClockEither() {
        join();
        final BossImpl boss = boss(BossFixtures.settings(), BossListener.NONE);
        assertTrue(boss.engage());
        this.host.gameTime += 10L;
        boss.step();
        assertTrue(boss.getState().poolSealed());
        final int readsAtSeal = this.host.gameTimeReads;

        for (int step = 0; step < 50; step++) {
            this.host.gameTime += 1L;
            boss.step();
        }

        assertEquals(readsAtSeal, this.host.gameTimeReads);
    }

    @Test
    void theWindowIsMeasuredFromEngagementAndNotFromTheBind() {
        // So a boss that stood in its arena for an hour before the fight started still gets its whole
        // window.
        join();
        final BossImpl boss = boss(BossFixtures.settings(20), BossListener.NONE);
        this.host.gameTime = 100_000L;
        assertTrue(boss.engage());

        this.host.gameTime += 19L;
        boss.step();
        final boolean sealedEarly = boss.getState().poolSealed();
        this.host.gameTime += 1L;
        boss.step();

        assertAll(
                () -> assertFalse(sealedEarly),
                () -> assertTrue(boss.getState().poolSealed())
        );
    }

    @Test
    void aSecondEngageIsRefusedRatherThanRestartingTheWindow() {
        join();
        final BossImpl boss = boss(BossFixtures.settings(), BossListener.NONE);
        assertTrue(boss.engage());
        final BossState first = boss.getState();

        assertAll(
                () -> assertFalse(boss.engage()),
                () -> assertSame(first, boss.getState())
        );
    }

    @Test
    void aPoolSpentInsideTheWindowIsCollectedOnTheStepThatSealsIt() {
        // The one case a hit cannot end a fight, because isSpent() is gated on the seal. Without the check
        // on the sealing step the fight would carry on with a pool already spent and nothing would ever
        // charge it again.
        join();
        final BossImpl boss = boss(BossFixtures.settings(), BossListener.NONE);
        assertTrue(boss.engage());
        boss.applyHit(boss.judge(attacker("alep"), null, false,
                BossFixtures.damageType("mob_attack"), 5_000.0D));
        assertEquals(0, this.host.kills, "a boss cannot die while its total is still being decided");

        this.host.gameTime += 10L;
        boss.step();

        assertAll(
                () -> assertEquals(1, this.host.kills),
                () -> assertEquals(0, this.host.damageCalls),
                () -> assertTrue(boss.getState().isSpent())
        );
    }
}
