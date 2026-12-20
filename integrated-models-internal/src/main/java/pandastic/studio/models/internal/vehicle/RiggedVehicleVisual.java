package pandastic.studio.models.internal.vehicle;

import org.bukkit.entity.Entity;
import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.binding.RiggedModel;
import pandastic.studio.models.internal.render.RollableModel;
import pandastic.studio.models.internal.view.CullableModel;

import java.util.Objects;
import java.util.Optional;

/**
 * A {@link VehicleVisual} backed by a rigged model bound to the vehicle's root entity.
 *
 * <p>Four delegating methods, and the reason it is a class rather than a method reference is that the
 * handle is single use: a rigged model that has despawned refuses to spawn again, so the vehicle layer
 * must never try — and the only way to be sure of that is for the thing holding the handle to be the
 * thing that owns its lifecycle.
 *
 * <p>Note what it does <em>not</em> do: drive anything. The model follows the root entity through the
 * binding layer's own per-tick sampler, which is the single writer into the pose pipeline; see
 * {@link VehicleVisual} for why that is deliberate.
 *
 * <h2>The seats come from here because the model does</h2>
 * {@link #locators()} is the one method that is not a delegation. A seat is a locator of the model this
 * visual spawned, so the place that knows which model is standing on which entity is the place that can
 * ask the renderer about it — which it does through {@link SeatLocatorSource}, keyed on the entity and
 * the model id rather than on a handle, so that the answer is about what is actually rendered.
 */
public final class RiggedVehicleVisual implements VehicleVisual {

    private final @NotNull RiggedModel model;
    private final @NotNull SeatLocatorSource locators;

    /**
     * @param model the rigged model bound to this vehicle's root entity, not yet spawned
     * @param locators where this vehicle's seat locators are read from, usually
     *                 {@link SeatLocatorSource#renderer()}
     */
    public RiggedVehicleVisual(
            @NotNull RiggedModel model,
            @NotNull SeatLocatorSource locators
    ) {
        this.model = Objects.requireNonNull(model, "model");
        this.locators = Objects.requireNonNull(locators, "locators");
    }

    @Override
    public boolean spawn() {
        return this.model.spawn();
    }

    @Override
    public void despawn() {
        this.model.despawn();
    }

    @Override
    public boolean isAlive() {
        return this.model.isAlive();
    }

    /**
     * {@inheritDoc}
     *
     * <h2>One attitude, two calls, because the renderer can only carry two of its three components</h2>
     * {@link pandastic.studio.models.api.model.Model#setRotation(float, float)} is the renderer's own
     * whole-model rotation and it takes a pitch and a yaw, because the shipped renderer's is a pitch and
     * a yaw: {@code ModelRotation} is a two-component record, packed into the two rotation bytes an
     * entity's orientation travels in. There is no third field, so a roll handed to it is computed and
     * dropped — which is what used to happen here, and what made a banking vehicle render upright.
     *
     * <p>The roll goes through the other path instead. This plugin writes each bone's display
     * <strong>transformation</strong> itself, and a transformation's rotation is a quaternion, which does
     * carry roll. {@link RollableModel} is that path, and the capability is asked for rather than assumed
     * because the handle is the published {@link RiggedModel} interface: a model with no rig bound to it
     * has no transform of ours to fold a roll into, and on such a backend the pitch and the yaw still
     * apply rather than the whole rotation being refused over the component that cannot.
     *
     * <p>The two meet on the client as {@code R_yaw · R_pitch · R_roll} — the renderer's rotation is
     * applied outside the per-bone transformation, so ours lands inside it — which is the intrinsic
     * yaw-then-pitch-then-roll order an aircraft attitude is defined in: the bank is about the nose after
     * it has been aimed. See {@code BodyRoll} for the derivation and for the two kinds of bone the roll
     * does not reach.
     */
    @Override
    public void setBodyRotation(float pitchDegrees, float yawDegrees, float rollDegrees) {
        this.model.setRotation(pitchDegrees, yawDegrees);
        if (this.model instanceof RollableModel rollable) {
            rollable.setBodyRoll(rollDegrees);
        }
    }

    /**
     * {@inheritDoc}
     *
     * <p>Answered from the model's own viewport, which is the culler's published state and the only
     * authority on who holds a model. The handle is the published {@link RiggedModel} interface and the
     * viewport is an internal concern, so the capability is asked for rather than assumed: a model that
     * is not a {@link CullableModel} is not tracked by the culler, which means nothing is taking viewers
     * away from it and the honest answer is that it is seen.
     *
     * <p>A model that is cullable but <em>not</em> culled — one no viewer has reached yet, or one the
     * culler has suspended — reports no viewers, and that is the answer this is for: it is the same state
     * the culler uses to take the model's simulation off the loop, so a vehicle reading no blocks for it
     * is consistent with the model not being posed either.
     */
    @Override
    public boolean hasViewers() {
        return !(this.model instanceof CullableModel cullable)
                || cullable.viewport().shownCount() > 0;
    }

    @Override
    public @NotNull SeatLocators locators() {
        // Empty when the model is bound to something that is not an entity, which cannot happen for a
        // vehicle but is a legal shape of a rigged model. Answering NONE rather than throwing keeps the
        // seat chart the place that reports it.
        final Optional<Entity> entity = this.model.getEntity();
        if (entity.isEmpty()) {
            return SeatLocators.NONE;
        }
        return this.locators.locatorsOf(entity.get(), this.model.getRig().getModelId());
    }

    /** The model behind this visual, so a caller can reach the rig it drives. */
    public @NotNull RiggedModel model() {
        return this.model;
    }

    @Override
    public @NotNull String toString() {
        return "RiggedVehicleVisual[" + this.model + "]";
    }
}
