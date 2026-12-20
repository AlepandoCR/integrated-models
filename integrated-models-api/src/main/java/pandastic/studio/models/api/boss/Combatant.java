package pandastic.studio.models.api.boss;

import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.ai.AiPoint;

import java.util.Objects;
import java.util.UUID;

/**
 * One player in a boss's arena, as the position index last published them.
 *
 * <h2>An identity and three doubles, deliberately not a {@code Player}</h2>
 * This is the same decision {@link AiPoint} itself records and the reason is the same one, in a place it
 * bites harder. A boss's combatants are read off the per-viewer position index — one repeating task per
 * player, on that player's own region thread, publishing an immutable record — precisely because a player's
 * position is only safe to read from the thread that owns <em>them</em>. Handing a trigger body a
 * {@code Player} would hand it the ability to ask that object where it is, from the boss's thread, for a
 * player who may be two regions away: a torn read with no diagnostic, which is exactly the defect the index
 * exists to prevent.
 *
 * <p>So a trigger gets the position that was published and an identity it cannot dereference. Outward
 * damage goes through {@link AttackContext#strike(UUID, double)}, where the engine does the one region
 * check that matters once.
 *
 * <p>This is a deliberate narrowing of the design's own {@code AiScan<Player>}: a scan promises that every
 * subject is inside the region the calling thread owns, and nothing about the index can promise that,
 * because the index is global on purpose. Two different guarantees cannot share one type.
 *
 * <h2>The position is the eye</h2>
 * 1.62 blocks above the feet, because that is what the index publishes. Re-deriving the feet would be a
 * second definition of where a player is, and the distances a trigger compares against are measured in
 * blocks, not in centimetres.
 *
 * @param playerId                who they are. Resolvable to a {@code Player} by the consumer if they have
 *                                a reason to, which is their own thread problem rather than this layer's
 * @param eyePosition             where they were when their own sampler last ran — at most one
 *                                {@code view.yml} sampling interval ago
 * @param distanceSquaredBlocks   the squared distance from the boss to them. Squared because every caller
 *                                compares against a configured radius and can square that once instead of
 *                                taking a root per player per boss per step
 */
public record Combatant(
        @NotNull UUID playerId,
        @NotNull AiPoint eyePosition,
        double distanceSquaredBlocks
) {

    public Combatant {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(eyePosition, "eyePosition");
        if (!Double.isFinite(distanceSquaredBlocks) || distanceSquaredBlocks < 0.0D) {
            throw new IllegalArgumentException("distanceSquaredBlocks must be finite and not negative but"
                    + " was " + distanceSquaredBlocks);
        }
    }

    /**
     * How far away they are, in blocks.
     *
     * <p>Derived rather than stored, so the two can never disagree. Costs a square root per call, which is
     * why the stored form is the squared one and why every trigger this layer ships compares squared.
     *
     * @return the distance from the boss, in blocks
     */
    public double distanceBlocks() {
        return Math.sqrt(this.distanceSquaredBlocks);
    }

    @Override
    public @NotNull String toString() {
        return "Combatant[" + this.playerId + " at " + this.eyePosition + ", "
                + distanceBlocks() + " blocks away]";
    }
}
