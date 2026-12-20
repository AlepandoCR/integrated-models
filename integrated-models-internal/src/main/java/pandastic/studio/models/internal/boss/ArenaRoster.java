package pandastic.studio.models.internal.boss;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.ai.AiPoint;
import pandastic.studio.models.api.boss.ArenaShape;
import pandastic.studio.models.api.boss.Combatant;
import pandastic.studio.models.internal.view.ViewerIndex;
import pandastic.studio.models.internal.view.ViewerSnapshot;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Who is in an arena, read off the per-viewer position index this plugin already maintains.
 *
 * <h2>Why this reads an existing index and starts no task of its own</h2>
 * The roster needs every player's position, and on a regionised server a player's position is only safe
 * to read from the thread that owns <em>them</em> — which a boss's own step is not. The per-viewer culler
 * already solves exactly that: one repeating task per player, on that player's own scheduler, publishing
 * an immutable record of a world identifier, an eye position and a look vector, at
 * {@code view.yml}'s {@code sampleIntervalTicks}. The samplers are dispatched before anything else in the
 * runtime and {@code view.yml} has no off switch.
 *
 * <p>So the boss layer reads that index and builds nothing. That is zero new scheduled tasks, a roster at
 * most one sampling interval stale, and it deletes the second period key this layer would otherwise have
 * needed — which would have been the same sentence twice, and a second rate nothing could reconcile with
 * the first.
 *
 * <h2>What a reader is promised, and why weak consistency is the right guarantee</h2>
 * {@link ViewerIndex#viewers()} is an unmodifiable <em>view</em> of a concurrent map rather than a copy,
 * deliberately: the culler walks it once per pass and a copy would be an allocation proportional to the
 * player count. Walking it is therefore legal from any thread and weakly consistent — a player who joined
 * during the walk may or may not be seen, and one who quit may still be. Both are correct for a count: the
 * joiner is in the next step's count, and nothing anywhere depends on two walks agreeing.
 *
 * <h2>Two consequences, stated rather than discovered</h2>
 * <ul>
 *   <li><strong>The position is the eye</strong>, 1.62 blocks above the feet, because that is what the
 *       index publishes. Re-deriving the feet would be a second definition of where a player is, and an
 *       arena is measured in tens of blocks. {@link ArenaShape} says so where a consumer reads it.</li>
 *   <li><strong>A player whose sampler has not published yet is not in the roster</strong> — the first
 *       couple of ticks after they join. Inside the grace window that cannot matter, and afterwards the
 *       roster only decides {@code IGNORED_OUTSIDE_ARENA}, where two ticks of lag is indistinguishable
 *       from network jitter.</li>
 * </ul>
 */
public final class ArenaRoster {

    private final @NotNull ViewerIndex viewers;

    /**
     * @param viewers the index the per-player samplers publish into. The runtime's own, not a second one:
     *                a boss reading a private index would see nobody and scale every fight for a solo
     *                player
     */
    public ArenaRoster(@NotNull ViewerIndex viewers) {
        this.viewers = Objects.requireNonNull(viewers, "viewers");
    }

    /**
     * How many players are inside {@code arena} right now.
     *
     * <p>One walk of the index, one shape test per player, no allocation and no square roots — the shapes
     * compare squared distances. Safe from any thread.
     *
     * @param arena where the fight is
     * @return the count
     */
    public int count(@NotNull ArenaShape arena) {
        Objects.requireNonNull(arena, "arena");
        int inside = 0;
        for (final ViewerSnapshot viewer : this.viewers.viewers().values()) {
            if (arena.contains(viewer.worldId(), viewer.x(), viewer.eyeY(), viewer.z())) {
                inside++;
            }
        }
        return inside;
    }

    /**
     * Whether one player is inside {@code arena} right now.
     *
     * <p>One map lookup and one shape test. Safe from any thread, which is what lets the damage listener
     * ask it from whichever region fired the event rather than hopping.
     *
     * @param arena  where the fight is
     * @param player who to ask about
     * @return whether they are inside; {@code false} for a player the index has never heard of
     */
    public boolean contains(@NotNull ArenaShape arena, @NotNull UUID player) {
        Objects.requireNonNull(arena, "arena");
        Objects.requireNonNull(player, "player");
        final ViewerSnapshot viewer = this.viewers.viewer(player);
        return viewer != null
                && arena.contains(viewer.worldId(), viewer.x(), viewer.eyeY(), viewer.z());
    }

    /**
     * Everybody inside {@code arena} right now, measured from {@code origin}, nearest first.
     *
     * <h2>Why this allocates and {@link #count(ArenaShape)} does not</h2>
     * Because they are asked by different bosses. A boss with no phases needs only the count, for the pool,
     * and a list per boss per tick would be an allocation nothing reads — which is why that method exists
     * separately and why the step chooses between them rather than always building the list. A boss with
     * attacks needs every trigger in its active phase to be able to ask about distances, so the walk happens
     * once and the figures are carried in the step's own context.
     *
     * <p>Sorted nearest first, which is what lets {@code AttackEffect.strikeWithin} stop at the first player
     * out of reach instead of testing all of them, and what makes "the nearest combatant" the first element
     * rather than a second walk.
     *
     * @param arena  where the fight is
     * @param origin where the boss is; every distance is measured from it
     * @return the combatants, nearest first, immutable
     */
    public @NotNull List<Combatant> combatants(@NotNull ArenaShape arena, @NotNull AiPoint origin) {
        Objects.requireNonNull(arena, "arena");
        Objects.requireNonNull(origin, "origin");
        final List<Combatant> found = new ArrayList<>();
        for (final Map.Entry<UUID, ViewerSnapshot> entry : this.viewers.viewers().entrySet()) {
            final Combatant combatant = combatantOf(arena, origin, entry.getKey(), entry.getValue());
            if (combatant != null) {
                found.add(combatant);
            }
        }
        found.sort(Comparator.comparingDouble(Combatant::distanceSquaredBlocks));
        return List.copyOf(found);
    }

    /**
     * The nearest player inside {@code arena} and within {@code radiusBlocks} of {@code origin}.
     *
     * <h2>Why this exists beside {@link #combatants(ArenaShape, AiPoint)}</h2>
     * Because its caller is a projectile's own flight step, which runs once per tick per projectile in
     * flight. Building and sorting a list there would allocate on every tick of every projectile, where the
     * one thing the step needs is a single identity — so this walks once, keeps the best, and allocates
     * nothing at all.
     *
     * <p>Safe from any thread, which is what lets a carrier's own region ask it without hopping.
     *
     * @param arena        where the fight is
     * @param origin       where to measure from
     * @param radiusBlocks how far counts, in blocks
     * @return who is nearest, or {@code null} if nobody in the arena is within the radius
     */
    public @Nullable UUID nearestWithin(
            @NotNull ArenaShape arena,
            @NotNull AiPoint origin,
            double radiusBlocks
    ) {
        Objects.requireNonNull(arena, "arena");
        Objects.requireNonNull(origin, "origin");
        final double limit = radiusBlocks * radiusBlocks;
        UUID best = null;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (final Map.Entry<UUID, ViewerSnapshot> entry : this.viewers.viewers().entrySet()) {
            final ViewerSnapshot viewer = entry.getValue();
            if (!arena.contains(viewer.worldId(), viewer.x(), viewer.eyeY(), viewer.z())) {
                continue;
            }
            final double dx = viewer.x() - origin.x();
            final double dy = viewer.eyeY() - origin.y();
            final double dz = viewer.z() - origin.z();
            final double distance = dx * dx + dy * dy + dz * dz;
            if (distance <= limit && distance < bestDistance) {
                best = entry.getKey();
                bestDistance = distance;
            }
        }
        return best;
    }

    /** One viewer as a combatant, or {@code null} if the arena does not contain them. */
    private static @Nullable Combatant combatantOf(
            @NotNull ArenaShape arena,
            @NotNull AiPoint origin,
            @NotNull UUID playerId,
            @NotNull ViewerSnapshot viewer
    ) {
        if (!arena.contains(viewer.worldId(), viewer.x(), viewer.eyeY(), viewer.z())) {
            return null;
        }
        final AiPoint eye = new AiPoint(viewer.x(), viewer.eyeY(), viewer.z());
        return new Combatant(playerId, eye, origin.distanceSquaredTo(eye));
    }

    /**
     * Every player inside {@code arena} right now, as identities.
     *
     * <p>A copy, for a consumer's reward split or a diagnostic. Not used by the step, which only needs the
     * count and must not allocate per boss per tick.
     *
     * @param arena where the fight is
     * @return the identities, in the index's own weakly-consistent order
     */
    public @NotNull Set<UUID> inside(@NotNull ArenaShape arena) {
        Objects.requireNonNull(arena, "arena");
        final Set<UUID> found = new LinkedHashSet<>();
        for (final Map.Entry<UUID, ViewerSnapshot> entry : this.viewers.viewers().entrySet()) {
            final ViewerSnapshot viewer = entry.getValue();
            if (arena.contains(viewer.worldId(), viewer.x(), viewer.eyeY(), viewer.z())) {
                found.add(entry.getKey());
            }
        }
        return found;
    }

    @Override
    public @NotNull String toString() {
        return "ArenaRoster[" + this.viewers.size() + " viewer(s) known]";
    }
}
