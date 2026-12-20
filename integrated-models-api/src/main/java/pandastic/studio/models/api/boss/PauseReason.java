package pandastic.studio.models.api.boss;

import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * A named reason a boss is held still. Several may be held at once, and a boss is paused while any is.
 *
 * <h2>Why a set of reasons and not a boolean</h2>
 * Because a boolean makes the second {@code resume} undo the first {@code pause}, and the symptom is a
 * boss that starts swinging in the middle of the explanation because a phase transition happened to
 * finish. The dialog is one reason; a cutscene, an admin freeze and a transition are others, and the
 * consumer who opened the dialog is not the one who knows about the transition.
 *
 * <h2>Why a record over a string rather than an enum</h2>
 * So a consumer can name its own reason without this engine shipping a constant for every game it will
 * ever host. Counting is by {@linkplain #key() key}, so two instances carrying one key are one hold —
 * which is what lets the party that paused and the party that resumes be different objects.
 *
 * <p>The three constants here are {@linkplain pandastic.studio.models.api.physics.PhysicsDriver#STILL
 * structure} rather than tuning: they are identity values naming the three holds this engine knows about
 * by name, and nothing about them is a number an operator could want differently.
 *
 * @param key what this hold is called; never blank, and compared case-sensitively because it is an
 *            identifier rather than a label a player reads
 */
public record PauseReason(@NotNull String key) {

    /** The explanatory dialog is open. The reason the pause exists at all. */
    public static final @NotNull PauseReason DIALOG = new PauseReason("dialog");

    /** A phase change, a cutscene or anything else the fight itself is doing. */
    public static final @NotNull PauseReason TRANSITION = new PauseReason("transition");

    /** An operator froze the fight. */
    public static final @NotNull PauseReason ADMIN = new PauseReason("admin");

    public PauseReason {
        Objects.requireNonNull(key, "key");
        if (key.isBlank()) {
            // A blank key would make two unrelated holds the same hold, so the first resume would
            // release the other party's pause — which is exactly the failure a set of reasons exists to
            // make impossible.
            throw new IllegalArgumentException("A pause reason's key must say something, because the key"
                    + " is what makes one party's hold distinct from another's");
        }
    }

    @Override
    public @NotNull String toString() {
        return this.key;
    }
}
