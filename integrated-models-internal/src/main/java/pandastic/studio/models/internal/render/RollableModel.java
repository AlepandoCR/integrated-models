package pandastic.studio.models.internal.render;

import pandastic.studio.models.api.model.Model;

/**
 * A model whose whole-model roll can be set: the third component of an attitude, which the published
 * rendering seam cannot carry.
 *
 * <h2>Why this is a capability rather than a method on {@code Model}</h2>
 * {@link Model#setRotation(float, float)} takes a pitch and a yaw because the renderer's own whole-model
 * rotation takes a pitch and a yaw. The roll does not travel with them: it reaches the client folded into
 * the per-bone transforms this plugin writes itself, which only exist for a model that has a
 * <strong>rig</strong> bound to it. A decoration or an entity model with no rig has no transform of ours
 * to fold anything into, so a roll on it would be a method that accepts a value and discards it — the
 * exact defect this seam exists to remove.
 *
 * <p>So the capability is asked for rather than declared on every model, the same way
 * {@code internal.view.CullableModel} is: a caller that holds a published handle checks for it and does
 * nothing when it is absent, and the honest answer for a backend or a model shape that cannot roll is
 * that it does not implement this.
 *
 * <h2>What the value means</h2>
 * Degrees, positive with the model's right side down, and it is <strong>absolute</strong> rather than
 * incremental: each call replaces the roll in force. Setting zero levels the model. See {@link BodyRoll}
 * for the geometry, the axis and the order it composes with the renderer's own pitch and yaw in.
 *
 * <p>Independent of {@link Model#setRotation(float, float)} by design. A caller that sets a pitch and a
 * yaw does not disturb the roll, and a caller that sets a roll does not disturb the pitch and yaw —
 * which is what lets a vehicle's control step push whichever of the three actually moved.
 */
public interface RollableModel {

    /**
     * Rolls the whole model to {@code rollDegrees}, right side down positive.
     *
     * <p>Safe from any thread and safe on a model that is not spawned, where it does nothing. It is one
     * published value and it reads no entity, no block and no world, so it is not region-bound — but an
     * implementation that routes it through a renderer handle may defer it to the owning thread, so a
     * caller must not assume it has taken effect by the time the call returns.
     *
     * <p>Takes effect on the model's next pose emission, which also means a model whose simulation is at
     * rest shows the new roll on the emission the change itself provokes rather than on the next one it
     * would otherwise have made.
     *
     * @param rollDegrees the roll in degrees; must be finite
     * @throws IllegalArgumentException if {@code rollDegrees} is not finite
     */
    void setBodyRoll(float rollDegrees);
}
