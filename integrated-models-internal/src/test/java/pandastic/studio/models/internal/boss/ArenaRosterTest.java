package pandastic.studio.models.internal.boss;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.boss.ArenaShape;
import pandastic.studio.models.internal.view.ViewerIndex;
import pandastic.studio.models.internal.view.ViewerSnapshot;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The roster, read off the per-viewer position index this plugin already maintains.
 *
 * <p>The design's instruction was "add no task", and these tests are what that means in practice: the
 * index is a real {@link ViewerIndex} here, filled the way a per-player sampler fills it, and the roster is
 * arithmetic over what it last published.
 */
class ArenaRosterTest {

    private static final UUID ARENA_WORLD = UUID.randomUUID();
    private static final UUID OTHER_WORLD = UUID.randomUUID();

    private final @NotNull ViewerIndex viewers = new ViewerIndex();
    private final @NotNull ArenaRoster roster = new ArenaRoster(this.viewers);

    private @NotNull UUID publish(@NotNull UUID world, double x, double eyeY, double z) {
        final UUID player = UUID.randomUUID();
        this.viewers.publish(new ViewerSnapshot(player, world, x, eyeY, z, 0.0D, 0.0D, 1.0D, 10, 0L));
        return player;
    }

    @Test
    void itCountsOnlyWhatIsInsideTheShape() {
        final ArenaShape arena = new pandastic.studio.models.api.boss.ArenaShape() {
            @Override
            public boolean contains(@NotNull UUID worldId, double x, double eyeY, double z) {
                return worldId.equals(ARENA_WORLD) && Math.abs(x) <= 10.0D;
            }

            @Override
            public double extentBlocks() {
                return 10.0D;
            }
        };
        publish(ARENA_WORLD, 0.0D, 64.0D, 0.0D);
        publish(ARENA_WORLD, 5.0D, 64.0D, 0.0D);
        publish(ARENA_WORLD, 50.0D, 64.0D, 0.0D);
        publish(OTHER_WORLD, 0.0D, 64.0D, 0.0D);

        assertEquals(2, this.roster.count(arena));
    }

    @Test
    void aPlayerWhoseSamplerHasNotPublishedIsOutsideEveryArena() {
        // The documented first-two-ticks-after-joining behaviour. Inside the grace window it cannot matter,
        // and afterwards the roster only decides the outside-the-arena verdict, where two ticks of lag is
        // indistinguishable from network jitter.
        final ArenaShape everywhere = ArenaShape.custom((world, x, y, z) -> true, 1.0D);

        assertAll(
                () -> assertEquals(0, this.roster.count(everywhere)),
                () -> assertFalse(this.roster.contains(everywhere, UUID.randomUUID()))
        );
    }

    @Test
    void aPlayerWhoLeftIsForgottenByTheNextCount() {
        final ArenaShape everywhere = ArenaShape.custom((world, x, y, z) -> true, 1.0D);
        final UUID player = publish(ARENA_WORLD, 0.0D, 64.0D, 0.0D);
        assertEquals(1, this.roster.count(everywhere));

        this.viewers.forget(player);

        assertAll(
                () -> assertEquals(0, this.roster.count(everywhere)),
                () -> assertFalse(this.roster.contains(everywhere, player))
        );
    }

    @Test
    void theEyeIsWhatIsTestedBecauseThatIsWhatTheIndexPublishes() {
        // Re-deriving the feet would be a second definition of where a player is. The shape's own
        // documentation says "measured from the eye", and this is the assertion behind it.
        final ArenaShape ceiling = ArenaShape.custom((world, x, eyeY, z) -> eyeY > 100.0D, 1.0D);
        publish(ARENA_WORLD, 0.0D, 101.0D, 0.0D);

        assertEquals(1, this.roster.count(ceiling));
    }

    @Test
    void theIdentitiesInsideAreAvailableForAConsumerSRewardSplit() {
        final ArenaShape arena = ArenaShape.custom((world, x, y, z) -> x < 0.0D, 10.0D);
        final UUID inside = publish(ARENA_WORLD, -1.0D, 64.0D, 0.0D);
        publish(ARENA_WORLD, 1.0D, 64.0D, 0.0D);

        assertAll(
                () -> assertEquals(1, this.roster.inside(arena).size()),
                () -> assertTrue(this.roster.inside(arena).contains(inside))
        );
    }

    @Test
    void aShapeThatContainsNobodyCountsNobodyHoweverManyPlayersAreOnline() {
        for (int player = 0; player < 20; player++) {
            publish(ARENA_WORLD, player, 64.0D, 0.0D);
        }

        assertEquals(0, this.roster.count(pandastic.studio.models.api.boss.ArenaShape.NOWHERE));
    }
}
