package pandastic.studio.models.api.boss;

import org.bukkit.Location;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The arena shapes, exercised as what they are: arithmetic over a world identifier and three doubles.
 *
 * <h2>Why the records are tested rather than the factories</h2>
 * {@link ArenaShape#sphere} and {@link ArenaShape#box} read a {@link Location}'s world at construction, and
 * a world cannot be had without a server. The shapes they produce are package-private records whose whole
 * content is the identifier and the numbers, so a test in this package constructs them directly and asserts
 * the containment and the extent — which is the entire behaviour. What the factories add is the world read
 * and the two refusals, and both of those are reachable with a {@link Location} that has no world at all.
 */
class ArenaShapeTest {

    private static final UUID HERE = UUID.randomUUID();
    private static final UUID ELSEWHERE = UUID.randomUUID();

    @Test
    void aSphereContainsWhatIsInsideItsRadiusAndNothingInAnotherWorld() {
        final ArenaShape arena = new SphereArena(HERE, 100.0D, 64.0D, 200.0D, 10.0D);

        assertAll(
                () -> assertTrue(arena.contains(HERE, 100.0D, 64.0D, 200.0D)),
                () -> assertTrue(arena.contains(HERE, 106.0D, 64.0D, 208.0D),
                        "a 6-8-10 triangle is exactly on the boundary, which is inclusive"),
                () -> assertFalse(arena.contains(HERE, 106.0D, 64.0D, 208.1D)),
                () -> assertFalse(arena.contains(ELSEWHERE, 100.0D, 64.0D, 200.0D),
                        "a world mismatch is an unconditional refusal, however close the coordinates are"),
                () -> assertEquals(10.0D, arena.extentBlocks())
        );
    }

    @Test
    void aSphereIsTestedInThreeDimensionsBecauseAnArenaHasAFloorAndACeiling() {
        final ArenaShape arena = new SphereArena(HERE, 0.0D, 64.0D, 0.0D, 10.0D);

        assertAll(
                () -> assertTrue(arena.contains(HERE, 0.0D, 73.0D, 0.0D)),
                () -> assertFalse(arena.contains(HERE, 0.0D, 75.0D, 0.0D),
                        "a player on a tower eleven blocks up is not in the arena")
        );
    }

    @Test
    void aBoxIsNormalisedWhicheverOrderTheCornersCameIn() {
        final ArenaShape arena = new BoxArena(HERE, -5.0D, 5.0D, 60.0D, 70.0D, -5.0D, 5.0D);

        assertAll(
                () -> assertTrue(arena.contains(HERE, 0.0D, 65.0D, 0.0D)),
                () -> assertTrue(arena.contains(HERE, -5.0D, 60.0D, 5.0D), "the faces are inclusive"),
                () -> assertFalse(arena.contains(HERE, -5.1D, 65.0D, 0.0D)),
                () -> assertFalse(arena.contains(HERE, 0.0D, 71.0D, 0.0D)),
                () -> assertFalse(arena.contains(ELSEWHERE, 0.0D, 65.0D, 0.0D))
        );
    }

    @Test
    void aBoxReachesAsFarAsItsCornerRatherThanItsFace() {
        // The bound asks how far the arena reaches, and the corner of a box is further from the middle than
        // the middle of a face is. Half the diagonal of a 10x10x10 box is sqrt(75).
        final ArenaShape arena = new BoxArena(HERE, -5.0D, 5.0D, -5.0D, 5.0D, -5.0D, 5.0D);

        assertEquals(Math.sqrt(75.0D), arena.extentBlocks(), 1.0E-12D);
    }

    @Test
    void nowhereContainsNobodyAndReachesNothing() {
        // The right failure for a decision somebody forgot: loud. A shape that contained everybody would
        // silently scale a dungeon boss to the whole server.
        assertAll(
                () -> assertFalse(ArenaShape.NOWHERE.contains(HERE, 0.0D, 0.0D, 0.0D)),
                () -> assertEquals(0.0D, ArenaShape.NOWHERE.extentBlocks())
        );
    }

    @Test
    void aCustomShapeIsHandedExactlyWhatThePositionIndexPublishes() {
        // Which is the point of the loose coordinates: a custom shape is structurally incapable of reaching
        // for a platform object, so it cannot read a position from a thread that does not own it.
        final ArenaShape arena = ArenaShape.custom(
                (world, x, eyeY, z) -> world.equals(HERE) && eyeY > 100.0D, 32.0D);

        assertAll(
                () -> assertTrue(arena.contains(HERE, 0.0D, 101.0D, 0.0D)),
                () -> assertFalse(arena.contains(HERE, 0.0D, 99.0D, 0.0D)),
                () -> assertFalse(arena.contains(ELSEWHERE, 0.0D, 101.0D, 0.0D)),
                () -> assertEquals(32.0D, arena.extentBlocks())
        );
    }

    @Test
    void aCustomShapeMustDeclareItsExtentBecauseTheBoundHasToBeCheckable() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> ArenaShape.custom((world, x, y, z) -> true, -1.0D)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> ArenaShape.custom((world, x, y, z) -> true, Double.NaN)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> ArenaShape.custom((world, x, y, z) -> true, Double.POSITIVE_INFINITY))
        );
    }

    @Test
    void aMalformedRadiusIsRefusedBeforeTheWorldIsEvenRead() {
        // Which is why these two refusals are reachable with no server: the radius check runs first.
        final Location noWorld = new Location(null, 0.0D, 0.0D, 0.0D);

        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> ArenaShape.sphere(noWorld, 0.0D)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> ArenaShape.sphere(noWorld, -4.0D)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> ArenaShape.sphere(noWorld, Double.NaN))
        );
    }

    @Test
    void aLocationWithNoWorldCannotNameAnArena() {
        // A Location is a mutable value object the caller built and its world may be null; an arena that
        // did not notice would contain nobody and say nothing about why.
        final Location noWorld = new Location(null, 0.0D, 0.0D, 0.0D);

        assertAll(
                () -> assertThrows(IllegalStateException.class,
                        () -> ArenaShape.sphere(noWorld, 10.0D)),
                () -> assertThrows(IllegalStateException.class,
                        () -> ArenaShape.box(noWorld, noWorld))
        );
    }
}
