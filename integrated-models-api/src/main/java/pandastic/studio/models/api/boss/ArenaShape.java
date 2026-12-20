package pandastic.studio.models.api.boss;

import org.bukkit.Location;
import org.bukkit.World;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;
import java.util.UUID;

/**
 * Where the fight is: the test that says whether a player is in it.
 *
 * <h2>Why the test takes loose coordinates rather than a {@link Location}</h2>
 * Because of where the coordinates come from. The engine evaluates an arena against the per-viewer
 * position index this plugin already maintains — one repeating task per player, on that player's own
 * region thread, publishing an immutable record of a world <em>id</em> and three doubles — precisely
 * because a player's world and position are only safe to read from the thread that owns them. Handing a
 * shape exactly those values makes a custom shape <strong>structurally incapable</strong> of reaching for
 * a platform object, which is the one thing a {@code Predicate<Location>} could not promise.
 *
 * <p>The factories below still take {@link Location}s, because that is what a consumer has. They read
 * the world's identifier and three doubles out of it at construction and keep no reference to the world
 * — so an arena is a value, safe to hold and safe to evaluate from anywhere.
 *
 * <h2>The position is the eye</h2>
 * 1.62 blocks above the feet, because that is what the index publishes. Re-deriving the feet would be a
 * second definition of where a player is, and an arena is measured in tens of blocks.
 *
 * <h2>Not sealed</h2>
 * A sealed interface would have to name every permitted implementation here, and the custom form's
 * cannot be named — that is the whole point of it. The three the engine ships are package-private
 * records.
 */
public interface ArenaShape {

    /**
     * An arena that contains nobody.
     *
     * <p>The identity value, and what a profile gets when a consumer has not decided yet. A boss bound
     * with this accepts no hits at all ({@link DamageVerdict#IGNORED_OUTSIDE_ARENA}) and scales for a
     * roster of zero — which is loud, and is the right failure for a required decision somebody forgot,
     * where a shape that contained everybody would silently scale a dungeon boss to the whole server.
     */
    @NotNull ArenaShape NOWHERE = new ArenaShape() {

        @Override
        public boolean contains(@NotNull UUID worldId, double x, double eyeY, double z) {
            Objects.requireNonNull(worldId, "worldId");
            return false;
        }

        @Override
        public double extentBlocks() {
            return 0.0D;
        }

        @Override
        public @NotNull String toString() {
            return "ArenaShape.NOWHERE";
        }
    };

    /**
     * Pure arithmetic over values already read out of the position index.
     *
     * <p>Implementations must be safe to call from any thread and must not touch the platform. They are
     * called once per player per boss step, so a body doing anything expensive is multiplied by the
     * player count.
     */
    @FunctionalInterface
    interface PointTest {

        /**
         * Whether a point is inside the arena.
         *
         * @param worldId which world the point is in
         * @param x       the point's x, in blocks
         * @param eyeY    the point's y, which for a player is their eye rather than their feet
         * @param z       the point's z, in blocks
         * @return whether it is inside
         */
        boolean contains(@NotNull UUID worldId, double x, double eyeY, double z);
    }

    /**
     * Whether a point is inside this arena.
     *
     * @param worldId which world the point is in
     * @param x       the point's x, in blocks
     * @param eyeY    the point's y, which for a player is their eye
     * @param z       the point's z, in blocks
     * @return whether it is inside
     */
    boolean contains(@NotNull UUID worldId, double x, double eyeY, double z);

    /**
     * How far this arena reaches from its own middle, in blocks.
     *
     * <h2>Why every shape has to answer this, including a custom one</h2>
     * {@code boss.yml}'s {@code maxArenaRadiusBlocks} is a <strong>correctness</strong> bound rather than
     * a cost one: an arena wider than the server's simulation distance counts players who cannot see the
     * fight, so the pool is scaled for a party that is not there. A bound a consumer can opt out of by
     * choosing a different factory is a bound that bounds nothing, so there is no unmeasured form of
     * {@link #custom} — the extent is an argument, and the author of a custom shape is the one party who
     * knows it.
     *
     * @return the largest distance from the arena's middle to a point it contains; never negative, never
     *         NaN
     */
    double extentBlocks();

    /**
     * A ball of {@code radiusBlocks} around {@code centre}.
     *
     * @param centre       the middle of the arena; its world is read here and not retained
     * @param radiusBlocks how far the arena reaches, in blocks
     * @return the shape
     * @throws IllegalArgumentException if the radius is not finite and positive
     * @throws IllegalStateException    if {@code centre} has no world, which is a {@link Location} that
     *                                  cannot name where it is
     */
    @Contract(value = "_, _ -> new", pure = true)
    static @NotNull ArenaShape sphere(@NotNull Location centre, double radiusBlocks) {
        Objects.requireNonNull(centre, "centre");
        if (!Double.isFinite(radiusBlocks) || radiusBlocks <= 0.0D) {
            throw new IllegalArgumentException(
                    "An arena radius must be finite and positive but was " + radiusBlocks);
        }
        return new SphereArena(worldOf(centre), centre.getX(), centre.getY(), centre.getZ(),
                radiusBlocks);
    }

    /**
     * The axis-aligned box between two opposite corners.
     *
     * <p>The corners may be given in either order and in either rotation; what is kept is the minimum and
     * the maximum of each axis. Both must be in the same world, because a box spanning two worlds is not
     * a shape.
     *
     * @param corner   one corner
     * @param opposite the opposite corner
     * @return the shape
     * @throws IllegalArgumentException if the two corners are in different worlds, or if the box has no
     *                                 volume at all on some axis
     * @throws IllegalStateException    if either corner has no world
     */
    @Contract(value = "_, _ -> new", pure = true)
    static @NotNull ArenaShape box(@NotNull Location corner, @NotNull Location opposite) {
        Objects.requireNonNull(corner, "corner");
        Objects.requireNonNull(opposite, "opposite");
        final UUID world = worldOf(corner);
        if (!world.equals(worldOf(opposite))) {
            throw new IllegalArgumentException("An arena box's two corners must be in one world, but got "
                    + world + " and " + worldOf(opposite));
        }
        return new BoxArena(world,
                Math.min(corner.getX(), opposite.getX()), Math.max(corner.getX(), opposite.getX()),
                Math.min(corner.getY(), opposite.getY()), Math.max(corner.getY(), opposite.getY()),
                Math.min(corner.getZ(), opposite.getZ()), Math.max(corner.getZ(), opposite.getZ()));
    }

    /**
     * Whatever shape the consumer can describe in arithmetic.
     *
     * @param test         the containment test; pure, thread-safe and platform-free
     * @param extentBlocks how far the shape reaches from its own middle. See {@link #extentBlocks()} for
     *                     why this is an argument rather than something the engine could derive
     * @return the shape
     * @throws IllegalArgumentException if {@code extentBlocks} is not finite and non-negative
     */
    @Contract(value = "_, _ -> new", pure = true)
    static @NotNull ArenaShape custom(@NotNull PointTest test, double extentBlocks) {
        Objects.requireNonNull(test, "test");
        if (!Double.isFinite(extentBlocks) || extentBlocks < 0.0D) {
            throw new IllegalArgumentException("A custom arena's extent must be finite and"
                    + " non-negative but was " + extentBlocks);
        }
        return new CustomArena(test, extentBlocks);
    }

    /**
     * The identifier of a location's world, refusing one that has none.
     *
     * <p>A {@link Location} may carry a {@code null} world — it is a mutable value object the caller
     * built — and an arena that did not notice would contain nobody and say nothing about why.
     */
    private static @NotNull UUID worldOf(@NotNull Location location) {
        final World world = location.getWorld();
        if (world == null) {
            throw new IllegalStateException("An arena location must name a world, but "
                    + location + " has none");
        }
        return world.getUID();
    }
}

/** A ball. Holds a world identifier and four doubles; no platform reference survives construction. */
record SphereArena(
        @NotNull UUID worldId,
        double x,
        double y,
        double z,
        double radiusBlocks
) implements ArenaShape {

    @Override
    public boolean contains(@NotNull UUID worldId, double x, double eyeY, double z) {
        Objects.requireNonNull(worldId, "worldId");
        if (!this.worldId.equals(worldId)) {
            return false;
        }
        // Compared squared, so a roster count over every online player costs no square roots.
        final double dx = x - this.x;
        final double dy = eyeY - this.y;
        final double dz = z - this.z;
        return dx * dx + dy * dy + dz * dz <= this.radiusBlocks * this.radiusBlocks;
    }

    @Override
    public double extentBlocks() {
        return this.radiusBlocks;
    }
}

/** An axis-aligned box, stored already normalised so containment is six comparisons. */
record BoxArena(
        @NotNull UUID worldId,
        double minX,
        double maxX,
        double minY,
        double maxY,
        double minZ,
        double maxZ
) implements ArenaShape {

    @Override
    public boolean contains(@NotNull UUID worldId, double x, double eyeY, double z) {
        Objects.requireNonNull(worldId, "worldId");
        return this.worldId.equals(worldId)
                && x >= this.minX && x <= this.maxX
                && eyeY >= this.minY && eyeY <= this.maxY
                && z >= this.minZ && z <= this.maxZ;
    }

    /**
     * Half the box's diagonal, which is the largest distance from its middle to a corner.
     *
     * <p>Not the longest edge: the bound exists to ask how far the arena reaches, and the corner of a box
     * is further from the middle than the middle of a face is.
     */
    @Override
    public double extentBlocks() {
        final double halfX = (this.maxX - this.minX) * 0.5D;
        final double halfY = (this.maxY - this.minY) * 0.5D;
        final double halfZ = (this.maxZ - this.minZ) * 0.5D;
        return Math.sqrt(halfX * halfX + halfY * halfY + halfZ * halfZ);
    }
}

/** The consumer's own test, with the extent they declared for it. */
record CustomArena(
        @NotNull ArenaShape.PointTest test,
        double extentBlocks
) implements ArenaShape {

    @Override
    public boolean contains(@NotNull UUID worldId, double x, double eyeY, double z) {
        return this.test.contains(worldId, x, eyeY, z);
    }
}
