package pandastic.studio.models.internal.vehicle;

import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.VoxelShape;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.internal.nms.MovementBridge;
import pandastic.studio.models.internal.nms.RiderInputBridge;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * A world of partial blocks and refusable chunks, built to ask {@link EntityVehicleHost#probeTerrain}
 * what it reads and what it reports when it is not allowed to read.
 *
 * <h2>Why a proxy rather than a server</h2>
 * The terrain probe asks a world for exactly four things — a block at an integer coordinate, the
 * ceiling, the floor and whether a chunk is loaded — and asks each block for exactly two: whether it is
 * passable, and the boxes of its collision shape. That is a handful of methods out of two very large
 * interfaces, and every one of them is a pure question with no world state behind it, so a proxy answers
 * them as faithfully as a server would and runs in the same pure-JVM suite as everything else in this
 * package.
 *
 * <p>A cell is declared by the height its collision reaches, measured from the cell's own floor: 1 for a
 * full cube, 0.5 for a bottom slab, {@code layers × 0.125} for snow, 1.5 for a fence. A cell that was
 * never declared is <strong>passable</strong>, which is both air and every block with no collision —
 * the platform makes no distinction, because {@code isPassable()} there is literally "the collision
 * shape is empty".
 *
 * <h2>The refusal is modelled, which needs a {@code Bukkit} server and is worth it</h2>
 * {@code EntityVehicleHost.isReadable} short-circuits to true for a column in the vehicle's own chunk and
 * otherwise asks {@link Bukkit#isOwnedByCurrentRegion(World, int, int)} and
 * {@link World#isChunkLoaded(int, int)} — so until a server exists, the one behaviour
 * {@link TerrainAheadMemory} was written for is unreachable from a test. One {@link Server} proxy is
 * therefore installed into {@code Bukkit}'s singleton, once per JVM, answering ownership out of a
 * registry keyed by the world proxy that asked. It answers nothing else: every other method throws by
 * name, so a future reader who makes the probe ask the platform something new finds out immediately
 * rather than getting a {@code null} that unboxes into a mystery.
 *
 * <p>Nothing else in this module's suite reads {@code Bukkit.getServer()} — {@code RuntimeFixtures}
 * proxies {@code Plugin.getServer()} instead, deliberately — so the install is additive, and it declines
 * if something got there first rather than fighting over a singleton.
 *
 * <p>The vehicle still sits near the middle of chunk {@code (0, 0)} by default and the probes that are
 * about block <em>heights</em> still stay inside it, which is the only case a step onto a slab has ever
 * been about. A probe that is about a refusal places the root near a chunk edge on purpose; see
 * {@link #at}.
 */
final class FakeTerrainWorld {

    /** The middle of chunk (0, 0), so a probe of a few blocks in any direction stays in it. */
    static final double ORIGIN_X = 8.5D;

    /** @see #ORIGIN_X */
    static final double ORIGIN_Z = 8.5D;

    /** The root's width, which only {@code clearanceTo} reads and only to halve. */
    private static final double ROOT_WIDTH = 0.6D;

    /**
     * Which fixture owns which world proxy, so the one installed {@link Server} can answer the right
     * one's ownership.
     *
     * <p>Keyed by the proxy instance rather than by a name, because a fixture builds one world per test
     * and two tests must not be able to see each other's refusals. It is never pruned: a world proxy is a
     * few bytes and a suite is a few dozen of them.
     */
    private static final @NotNull Map<World, FakeTerrainWorld> WORLDS = new ConcurrentHashMap<>();

    static {
        installServer();
    }

    /** Collision top per declared cell, keyed by packed coordinate; absent means passable. */
    private final @NotNull Map<Long, Double> tops = new HashMap<>();

    /** Chunks this region does not own, keyed by packed chunk coordinate. */
    private final @NotNull Set<Long> unowned = new HashSet<>();

    /** Chunks that are not loaded, keyed the same way. The probe's second guard. */
    private final @NotNull Set<Long> unloaded = new HashSet<>();

    /** Where the root is. Mutable, so one host can be probed from several positions. */
    private double rootX = ORIGIN_X;

    /** @see #rootX */
    private double rootY;

    /** @see #rootX */
    private double rootZ = ORIGIN_Z;

    /** What the root reports for the platform's own support flag. */
    private boolean onGround = true;

    /** Whether the root has gravity, which is half of what decides who owns its vertical axis. */
    private boolean gravity = true;

    /**
     * Whether the root is an armour stand and, if so, whether it is a marker; {@code null} for a plain
     * entity.
     *
     * <p>Three states rather than two, because the predicate asks a different question of each: any
     * entity is asked about its gravity, and only an armour stand is asked about its marker flag.
     */
    private @Nullable Boolean marker;

    /** Built on first use, so the builder calls above can decide what kind of root it is. */
    private @Nullable World world;

    /** @see #world */
    private @Nullable Entity entity;

    /**
     * Declares one cell's collision height.
     *
     * @param blockX the cell's x
     * @param blockY the cell's y
     * @param blockZ the cell's z
     * @param top    how far up its collision reaches from its own floor, in blocks
     * @return this, for chaining
     */
    @NotNull FakeTerrainWorld put(int blockX, int blockY, int blockZ, double top) {
        this.tops.put(key(blockX, blockY, blockZ), top);
        return this;
    }

    /** Declares a full cube, which is what the probe used to believe every block was. */
    @NotNull FakeTerrainWorld cube(int blockX, int blockY, int blockZ) {
        return put(blockX, blockY, blockZ, 1.0D);
    }

    /** Declares a bottom slab: half a block of collision in a whole block's cell. */
    @NotNull FakeTerrainWorld slab(int blockX, int blockY, int blockZ) {
        return put(blockX, blockY, blockZ, 0.5D);
    }

    /**
     * Takes a cell back out, so a column that held a surface now holds none.
     *
     * <p>Mining, in other words. It exists for the one test that has to read the same column twice and
     * get a surface and then an absence — which is what proves that a measurement supersedes a memory
     * rather than merely replacing it.
     */
    @NotNull FakeTerrainWorld air(int blockX, int blockY, int blockZ) {
        this.tops.remove(key(blockX, blockY, blockZ));
        return this;
    }

    /**
     * Declares cubes filling the cells below {@code blockY}, so a downward scan always terminates on
     * something rather than falling out of the bottom of its window.
     *
     * @param blockX the column's x
     * @param blockZ the column's z
     * @param blockY the first cell <em>not</em> filled
     * @param depth  how many cells below it to fill
     */
    @NotNull FakeTerrainWorld fillUnder(int blockX, int blockZ, int blockY, int depth) {
        for (int offset = 1; offset <= depth; offset++) {
            cube(blockX, blockY - offset, blockZ);
        }
        return this;
    }

    /**
     * Declares that this region does not own the chunk containing a block column.
     *
     * <p>Taken as a block coordinate rather than a chunk one, because every caller knows where the
     * column it cares about is and nobody should have to shift it by four in a test.
     *
     * @param blockX any x inside the chunk
     * @param blockZ any z inside the chunk
     */
    @NotNull FakeTerrainWorld unownedColumn(int blockX, int blockZ) {
        this.unowned.add(key(blockX >> 4, 0, blockZ >> 4));
        return this;
    }

    /** Gives the chunk containing a block column back to this region. */
    @NotNull FakeTerrainWorld ownedColumn(int blockX, int blockZ) {
        this.unowned.remove(key(blockX >> 4, 0, blockZ >> 4));
        return this;
    }

    /** Declares that the chunk containing a block column is not loaded: the probe's second guard. */
    @NotNull FakeTerrainWorld unloadedColumn(int blockX, int blockZ) {
        this.unloaded.add(key(blockX >> 4, 0, blockZ >> 4));
        return this;
    }

    /**
     * Places the root horizontally, which matters only for a probe that is about a chunk boundary.
     *
     * @param x the root's world x
     * @param z its world z
     */
    @NotNull FakeTerrainWorld at(double x, double z) {
        this.rootX = x;
        this.rootZ = z;
        return this;
    }

    /** What the root reports for the platform's own support flag. */
    @NotNull FakeTerrainWorld onGround(boolean supported) {
        this.onGround = supported;
        return this;
    }

    /** Whether the root has gravity at all; {@code false} is a {@code setGravity(false)} root. */
    @NotNull FakeTerrainWorld gravity(boolean value) {
        this.gravity = value;
        return this;
    }

    /**
     * Makes the root an armour stand, which is what a vehicle root usually is.
     *
     * @param isMarker whether it is a marker, i.e. whether the platform runs its {@code travel} pass
     */
    @NotNull FakeTerrainWorld armourStand(boolean isMarker) {
        this.marker = isMarker;
        return this;
    }

    /**
     * A host over this world, with a root entity standing at {@code y} above the configured position.
     *
     * <p>Both bridges are the all-declining defaults: the probe never moves anything, so neither is
     * reached past the one {@code supportsLocalMove} the constructor asks.
     *
     * <p>The host is new each call but the entity is not, and the entity reads this fixture's position
     * <em>live</em> — so a test that needs several probes from several positions keeps one host and calls
     * {@link #moveTo}, which is the only way the memory under test can be given a reading to carry and
     * then a refusal to carry it across.
     */
    @NotNull EntityVehicleHost hostAt(double y) {
        this.rootY = y;
        return new EntityVehicleHost(plugin(), entity(), new MovementBridge() {
        }, new RiderInputBridge() {
        });
    }

    /**
     * Moves the root, leaving the host and its memory alone.
     *
     * @param x the root's new world x
     * @param y its new world y
     * @param z its new world z
     */
    @NotNull FakeTerrainWorld moveTo(double x, double y, double z) {
        this.rootX = x;
        this.rootY = y;
        this.rootZ = z;
        return this;
    }

    private @NotNull World world() {
        if (this.world != null) {
            return this.world;
        }
        final World created = (World) Proxy.newProxyInstance(
                FakeTerrainWorld.class.getClassLoader(),
                new Class<?>[]{World.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getBlockAt" -> blockAt(
                            (Integer) arguments[0], (Integer) arguments[1], (Integer) arguments[2]);
                    case "getMaxHeight" -> 320;
                    case "getMinHeight" -> -64;
                    case "isChunkLoaded" -> !this.unloaded.contains(
                            key((Integer) arguments[0], 0, (Integer) arguments[1]));
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "FakeTerrainWorld";
                    default -> throw new UnsupportedOperationException(
                            "the probe asked the world for " + method.getName()
                                    + ", which this fixture does not model");
                });
        this.world = created;
        WORLDS.put(created, this);
        return created;
    }

    private @NotNull Block blockAt(int blockX, int blockY, int blockZ) {
        final Double top = this.tops.get(key(blockX, blockY, blockZ));
        return (Block) Proxy.newProxyInstance(
                FakeTerrainWorld.class.getClassLoader(),
                new Class<?>[]{Block.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    // What the platform's own answer is: passable means the collision shape is empty.
                    case "isPassable" -> top == null;
                    case "getCollisionShape" -> shapeOf(top);
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "FakeBlock[" + blockX + ", " + blockY + ", " + blockZ + "]";
                    default -> throw new UnsupportedOperationException(
                            "the probe asked a block for " + method.getName()
                                    + ", which this fixture does not model");
                });
    }

    /**
     * A collision shape whose boxes are block-relative, as the platform's are.
     *
     * <p>Two boxes rather than one, and the taller of them second: a real shape with several boxes — a
     * stair, a wall — hands them back in no promised order, so a reader that took the first box instead
     * of the highest one would be right here only by luck. It is caught instead.
     */
    private static @NotNull VoxelShape shapeOf(Double top) {
        final List<BoundingBox> boxes = top == null
                ? List.of()
                : List.of(
                        new BoundingBox(0.0D, 0.0D, 0.0D, 0.5D, top / 2.0D, 1.0D),
                        new BoundingBox(0.5D, 0.0D, 0.0D, 1.0D, top, 1.0D));
        return (VoxelShape) Proxy.newProxyInstance(
                FakeTerrainWorld.class.getClassLoader(),
                new Class<?>[]{VoxelShape.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getBoundingBoxes" -> boxes;
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "FakeShape[" + top + "]";
                    default -> throw new UnsupportedOperationException(
                            "the probe asked a shape for " + method.getName()
                                    + ", which this fixture does not model");
                });
    }

    private @NotNull Entity entity() {
        if (this.entity != null) {
            return this.entity;
        }
        final World world = world();
        final UUID id = UUID.randomUUID();
        final Boolean isMarker = this.marker;
        final Entity created = (Entity) Proxy.newProxyInstance(
                FakeTerrainWorld.class.getClassLoader(),
                new Class<?>[]{isMarker == null ? Entity.class : ArmorStand.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "isValid" -> true;
                    case "getWorld" -> world;
                    // Read live, not captured: see hostAt.
                    case "getX" -> this.rootX;
                    case "getY" -> this.rootY;
                    case "getZ" -> this.rootZ;
                    case "getYaw" -> 0F;
                    case "getWidth" -> ROOT_WIDTH;
                    case "getUniqueId" -> id;
                    case "isOnGround" -> this.onGround;
                    case "hasGravity" -> this.gravity;
                    // Only reached for an armour stand, which is the whole point of the two proxy types.
                    case "isMarker" -> isMarker != null && isMarker;
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "FakeRoot[y=" + this.rootY + "]";
                    default -> throw new UnsupportedOperationException(
                            "the probe asked the entity for " + method.getName()
                                    + ", which this fixture does not model");
                });
        this.entity = created;
        return created;
    }

    private static @NotNull Plugin plugin() {
        return (Plugin) Proxy.newProxyInstance(
                FakeTerrainWorld.class.getClassLoader(),
                new Class<?>[]{Plugin.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "FakePlugin";
                    default -> throw new UnsupportedOperationException(
                            "the probe asked the plugin for " + method.getName()
                                    + ", which this fixture does not model");
                });
    }

    /**
     * Installs the one {@link Server} the ownership guard needs, unless something already has.
     *
     * <p>{@code Bukkit.setServer} refuses to redefine its singleton, so the check is asked rather than
     * caught: if another fixture ever installs one first, these tests fail loudly on an unmodelled
     * method instead of silently reading somebody else's ownership.
     *
     * <h2>Why the install is wrapped, and the bytecode fact that makes the wrap sound</h2>
     * {@code setServer} does two things in order: it assigns its singleton, and <em>then</em> logs the
     * version it has just been handed. The second half is unreachable in a pure-JVM test — the 26.3
     * {@code Bukkit.getVersionMessage} asks {@code io.papermc.paper.ServerBuildInfo.buildInfo()} for a
     * {@code ServiceLoader} provider that only a real server jar supplies, and it throws
     * {@code NoSuchElementException} without one. The assignment has already happened by then
     * ({@code putstatic} at bytecode 17, the logging from 20), so the server <em>is</em> installed and
     * only the log line is lost.
     *
     * <p>Which is why the wrap is followed by a check rather than trusted: if a future Paper moves the
     * assignment after the log line, this fails here with a sentence saying so instead of failing in
     * eleven refusal tests with an unboxing error.
     */
    private static void installServer() {
        if (Bukkit.getServer() != null) {
            return;
        }
        final Logger logger = Logger.getLogger(FakeTerrainWorld.class.getName());
        final Server fake = (Server) Proxy.newProxyInstance(
                FakeTerrainWorld.class.getClassLoader(),
                new Class<?>[]{Server.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "isOwnedByCurrentRegion" -> isOwnedByCurrentRegion(arguments);
                    case "getLogger" -> logger;
                    case "getName" -> "FakeTerrainWorldServer";
                    case "getVersion" -> "test";
                    case "getBukkitVersion" -> "test";
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "FakeTerrainWorldServer";
                    default -> throw new UnsupportedOperationException(
                            "something asked the server for " + method.getName()
                                    + ", which this fixture does not model");
                });
        try {
            Bukkit.setServer(fake);
        } catch (final RuntimeException thrown) {
            // The version line, not the assignment. See the note above.
            if (Bukkit.getServer() != fake) {
                throw new IllegalStateException("Bukkit.setServer no longer installs its singleton"
                        + " before logging the version, so this fixture can no longer model a region"
                        + " refusal through the platform's own guard", thrown);
            }
        }
    }

    /**
     * Whether the current region owns a chunk, answered out of the fixture that built the world asked
     * about.
     *
     * <p>Only the {@code (World, int, int)} overload is modelled, because it is the only one the probe
     * calls. Every other shape of the question throws rather than defaulting to owned: an unowned answer
     * that was really "this fixture has no opinion" would turn a refusal test into one that passes for
     * the wrong reason.
     */
    private static boolean isOwnedByCurrentRegion(Object @NotNull [] arguments) {
        if (arguments.length != 3 || !(arguments[0] instanceof World asked)) {
            throw new UnsupportedOperationException(
                    "only isOwnedByCurrentRegion(World, int, int) is modelled, but "
                            + arguments.length + " argument(s) were passed");
        }
        final FakeTerrainWorld fixture = WORLDS.get(asked);
        if (fixture == null) {
            throw new UnsupportedOperationException(
                    "ownership was asked about a world no FakeTerrainWorld built: " + asked);
        }
        return !fixture.unowned.contains(
                key((Integer) arguments[1], 0, (Integer) arguments[2]));
    }

    private static long key(int blockX, int blockY, int blockZ) {
        return ((long) blockX & 0x3FFFFFFL)
                | (((long) blockZ & 0x3FFFFFFL) << 26)
                | (((long) blockY & 0xFFFL) << 52);
    }
}
