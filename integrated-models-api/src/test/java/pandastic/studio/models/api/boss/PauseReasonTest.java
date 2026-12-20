package pandastic.studio.models.api.boss;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Counting a hold by key, which is what lets the party that paused and the party that resumes be different
 * objects.
 */
class PauseReasonTest {

    @Test
    void twoInstancesCarryingOneKeyAreOneHold() {
        // The dialog callback that resumes is not the object that paused, and a boss held under one name
        // twice is held once.
        // Set.copyOf and not Set.of, which refuses a duplicate rather than collapsing it — the collapse is
        // the property under test and the refusal would hide it.
        assertAll(
                () -> assertEquals(PauseReason.DIALOG, new PauseReason("dialog")),
                () -> assertEquals(1,
                        Set.copyOf(List.of(PauseReason.DIALOG, new PauseReason("dialog"))).size())
        );
    }

    @Test
    void differentNamesAreDifferentHolds() {
        // Which is the whole reason this is a set rather than a boolean: a transition finishing must not
        // release the hold the dialog took.
        assertEquals(3, Set.of(PauseReason.DIALOG, PauseReason.TRANSITION, PauseReason.ADMIN).size());
    }

    @Test
    void aConsumerMayNameItsOwnReason() {
        assertEquals("cutscene", new PauseReason("cutscene").key());
    }

    @Test
    void aBlankKeyIsRefusedBecauseItWouldMergeTwoUnrelatedHolds() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class, () -> new PauseReason("")),
                () -> assertThrows(IllegalArgumentException.class, () -> new PauseReason("   ")),
                () -> assertThrows(NullPointerException.class, () -> new PauseReason(null))
        );
    }

    @Test
    void itPrintsAsItsKeySoALogLineReadsAsASentence() {
        assertTrue(("held for " + PauseReason.DIALOG).endsWith("dialog"));
    }
}
