package pandastic.studio.models.internal.boss;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The per-attacker cooldown and the shares, as arithmetic over game time. */
class DamageLedgerTest {

    private final @NotNull DamageLedger ledger = new DamageLedger();

    @Test
    void anAttackerWhoHasNeverHitIsOffCooldown() {
        // The first hit of a fight is free rather than subject to a window measured from zero.
        assertTrue(this.ledger.isOffCooldown(UUID.randomUUID(), 0L, 100L));
    }

    @Test
    void theWindowIsPerAttackerAndNotPerBoss() {
        // Vanilla's is shared by the whole arena by construction, which is what makes a ten-player fight
        // read as a solo fight — and no value of it could have fixed that.
        final UUID first = UUID.randomUUID();
        final UUID second = UUID.randomUUID();
        this.ledger.record(first, 10.0D, 100L);

        assertAll(
                () -> assertFalse(this.ledger.isOffCooldown(first, 105L, 10L)),
                () -> assertTrue(this.ledger.isOffCooldown(second, 100L, 10L))
        );
    }

    @Test
    void theWindowIsInclusiveAtItsOwnLength() {
        final UUID attacker = UUID.randomUUID();
        this.ledger.record(attacker, 10.0D, 100L);

        assertAll(
                () -> assertFalse(this.ledger.isOffCooldown(attacker, 109L, 10L)),
                () -> assertTrue(this.ledger.isOffCooldown(attacker, 110L, 10L))
        );
    }

    @Test
    void aWorldClockMovedBackwardsReadsAsALongTimeAgoRatherThanLockingEverybodyOut() {
        // Game time is the world's own counter and a command can move it. The safe direction is one extra
        // accepted hit, not an arena that cannot damage the boss until the clock catches up.
        final UUID attacker = UUID.randomUUID();
        this.ledger.record(attacker, 10.0D, 10_000L);

        assertTrue(this.ledger.isOffCooldown(attacker, 5L, 100L));
    }

    @Test
    void damageAccumulatesPerAttacker() {
        final UUID attacker = UUID.randomUUID();

        assertAll(
                () -> assertEquals(10.0D, this.ledger.record(attacker, 10.0D, 0L)),
                () -> assertEquals(35.0D, this.ledger.record(attacker, 25.0D, 20L)),
                () -> assertEquals(35.0D, this.ledger.damageDealtBy(attacker)),
                () -> assertEquals(0.0D, this.ledger.damageDealtBy(UUID.randomUUID()))
        );
    }

    @Test
    void theTopDamagerIsTheLargestShare() {
        final UUID small = UUID.randomUUID();
        final UUID big = UUID.randomUUID();
        this.ledger.record(small, 5.0D, 0L);
        this.ledger.record(big, 50.0D, 0L);

        assertAll(
                () -> assertTrue(this.ledger.topDamager().isPresent()),
                () -> assertEquals(big, this.ledger.topDamager().orElseThrow())
        );
    }

    @Test
    void anEmptyLedgerHasNoTopDamager() {
        assertTrue(this.ledger.topDamager().isEmpty());
    }

    @Test
    void aTieIsBrokenTheSameWayWhicheverOrderTheHitsArrivedIn() {
        // Two hits of exactly the same size must not make the credit for a kill depend on hash iteration
        // order, which would make a reward split non-reproducible for no reason anybody could see. The
        // winner is whichever identity sorts first by UUID#compareTo — note that is a SIGNED comparison of
        // the high bits and therefore not the order the printed forms sort in, which is why this asserts
        // determinism rather than naming a winner.
        final UUID low = UUID.fromString("00000000-0000-0000-0000-000000000001");
        final UUID high = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff");

        this.ledger.record(low, 10.0D, 0L);
        this.ledger.record(high, 10.0D, 0L);
        final UUID oneWay = this.ledger.topDamager().orElseThrow();

        final DamageLedger reversed = new DamageLedger();
        reversed.record(high, 10.0D, 0L);
        reversed.record(low, 10.0D, 0L);

        assertAll(
                () -> assertEquals(oneWay, reversed.topDamager().orElseThrow()),
                () -> assertEquals(low.compareTo(high) < 0 ? low : high, oneWay)
        );
    }

    @Test
    void theSharesComeBackHighestFirst() {
        final UUID low = UUID.randomUUID();
        final UUID high = UUID.randomUUID();
        final UUID middle = UUID.randomUUID();
        this.ledger.record(low, 1.0D, 0L);
        this.ledger.record(high, 100.0D, 0L);
        this.ledger.record(middle, 10.0D, 0L);

        assertEquals(List.of(high, middle, low), List.copyOf(this.ledger.shares().keySet()));
    }

    @Test
    void everyReadIsACopySoAConsumerCannotMutateTheFight() {
        final UUID attacker = UUID.randomUUID();
        this.ledger.record(attacker, 10.0D, 0L);
        final var combatants = this.ledger.combatants();

        this.ledger.record(UUID.randomUUID(), 10.0D, 0L);

        assertAll(
                () -> assertEquals(1, combatants.size()),
                () -> assertEquals(2, this.ledger.combatants().size()),
                () -> assertEquals(2, this.ledger.size())
        );
    }

    @Test
    void theLastAcceptedHitIsRememberedAndClearingForgetsEverything() {
        final UUID attacker = UUID.randomUUID();
        this.ledger.record(attacker, 10.0D, 77L);
        assertEquals(77L, this.ledger.lastAcceptedHit(attacker));

        this.ledger.clear();

        assertAll(
                () -> assertEquals(0, this.ledger.size()),
                () -> assertEquals(0L, this.ledger.lastAcceptedHit(attacker)),
                () -> assertTrue(this.ledger.topDamager().isEmpty())
        );
    }
}
