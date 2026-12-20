package pandastic.studio.models.api.model;

import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.animation.PoseAnimation;
import pandastic.studio.models.api.rig.Rig;

import java.util.Collections;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * One model this plugin put into the world: the root of the only model family there is.
 *
 * <p>Everything a consumer can hold is one of these — a
 * {@link pandastic.studio.models.api.binding.RiggedModel} on an entity, a
 * {@link pandastic.studio.models.api.decoration.Decoration} standing on its own, a
 * {@link pandastic.studio.models.api.vehicle.Vehicle} somebody rides, or an {@link EntityModel} built out
 * of components. They differ in how they are <em>created</em> and in what extra capabilities they carry;
 * they do not differ in what a model <em>is</em>, which is what this interface states.
 *
 * <h2>Why this type exists, and what it cost not to have it</h2>
 * It did not exist for a while. The component API ({@link EntityModel} and its components) and the rig
 * pipeline ({@code RiggedModel}, {@code Decoration}, {@code Vehicle}) grew as two disjoint hierarchies
 * that shared no supertype, so there was no answer to "give me everything this plugin has in the world",
 * no single meaning for "despawned", and two unrelated vocabularies for the same eight appearance
 * operations — one of them a component carrying setters, the other a flat method per setter. A plugin
 * holding a mixed collection had to know which kind each element was in order to shut it down. This
 * interface is the answer: one identity, one end of life, one notion of being spawned, one way to show a
 * model to a player, and one appearance vocabulary.
 *
 * <h2>What is deliberately not here</h2>
 * <strong>Spawning.</strong> It is the one thing the kinds genuinely disagree about: an
 * {@link EntityModel} spawns at a {@code Location} or attaches to an existing entity, a
 * {@link pandastic.studio.models.api.binding.RiggedModel} spawns with no argument on its owner's thread,
 * and a {@link pandastic.studio.models.api.vehicle.Vehicle} is already running when its binder hands it
 * back. A common {@code spawn()} would have to be a no-op on at least one of them, and a lifecycle method
 * that silently does nothing is worse than a method that is not there. The half that matters to the
 * holder of a mixed collection — {@link #despawn()} — <em>is</em> common.
 *
 * <p><strong>Ticking.</strong> {@link EntityModel} is its own
 * {@link pandastic.studio.models.api.util.schedule.TickerController} because its components are driven by
 * one task on its base entity's own scheduler. A decoration has no entity and therefore no entity
 * scheduler: it is stepped by a shared off-tick loop it does not own and cannot hand out. Promising a
 * {@code ScheduledTask} from here would be promising something most of the kinds cannot produce.
 *
 * <h2>Thread rules</h2>
 * {@link #despawn()} and {@link #close()} are safe from any thread, any number of times, on every
 * implementation — the most common caller is the platform noticing that the thing a model was attached to
 * is gone, and the second most common is a plugin shutting down. Every getter here is safe from any
 * thread. Anything that touches the world states its own rule on the subinterface that declares it.
 */
public interface Model extends AutoCloseable {

    /**
     * This model's identity, stable for its whole life including across spawn and despawn.
     *
     * <p>Never the attached entity's UUID. Two models on one entity are legal — a cloak and a tail, say —
     * so an entity's identity cannot name a model.
     *
     * @return the identifier, and the key {@link ModelManager} stores this model under
     */
    @NotNull UUID getUniqueIdentifier();

    /**
     * A human-readable name, for logs, menus and diagnostics.
     *
     * <p>Defaults to the rig's own name, which for a model bound without a rig file is the renderer's
     * model id; see {@link Rig#modelOnly(String)}.
     *
     * @return the name; never blank
     */
    default @NotNull String getName() {
        return getRig().getName();
    }

    /**
     * The rig this model drives.
     *
     * <p>Never absent, because "the renderer's authored model with none of our bones driven" is itself a
     * rig — {@link Rig#modelOnly(String)} — rather than the absence of one. That is what lets the rig sit
     * on the root: a consumer asking what a model is does not have to branch on which kind it holds.
     *
     * <p>Fixed for the model's whole life. A rig is immutable, so holding it is safe, but a configuration
     * reload replaces the loaded definitions — a model bound before a reload keeps driving the definition
     * it was bound to until it is rebound.
     *
     * @return the rig
     */
    @NotNull Rig getRig();

    /**
     * The entity this model is attached to, when it is attached to one.
     *
     * <p>Empty for a model with nothing underneath it, and empty for a kind that deliberately does not
     * expose what it is standing on — a {@link pandastic.studio.models.api.vehicle.Vehicle}'s root entity
     * is an implementation choice its own interface keeps to itself.
     *
     * <p>Attaching a model to an entity never replaces or owns it: the entity keeps its AI, its traits
     * and its metadata, and the renderer's display entities are separate things posed on top of it.
     *
     * @return the entity, or empty
     */
    default @NotNull Optional<Entity> getEntity() {
        return Optional.empty();
    }

    /**
     * Whether this model is in the world and being driven.
     *
     * <p>The one question every kind answers the same way, which is why it is the method the others are
     * written in terms of.
     *
     * @return whether it is spawned
     */
    boolean isSpawned();

    /**
     * {@link #isSpawned()}, under the name the rig pipeline has always used for it.
     *
     * <p>Kept because it reads better for the kinds that are handed back already running — "is this
     * vehicle alive" rather than "is this vehicle spawned" — and because it is the name every piece of
     * published documentation about them uses. It is an alias, not a second state: an implementation
     * overrides {@link #isSpawned()} and this follows it.
     *
     * <p>Which means it is {@code true} on exactly the same models, on every kind. In particular an
     * {@link EntityModel} is alive while its renderer handle is open <em>and</em> its base entity is
     * still valid — a model whose handle has been released or whose entity has gone answers
     * {@code false} under both names.
     *
     * @return whether it is spawned
     */
    default boolean isAlive() {
        return isSpawned();
    }

    /**
     * Takes this model out of the world and releases everything it holds.
     *
     * <p>Idempotent, safe from any thread, and safe on a model that never spawned. The teardown runs
     * exactly once however many callers reach it and from however many threads.
     *
     * <p>What it releases is this plugin's: trackers, tasks, loop registrations and the
     * {@link ModelManager} entry. An entity the <em>caller</em> supplied is the caller's and outlives the
     * model — except on {@link EntityModel}, which removes the entity it spawned itself; that
     * subinterface says so.
     */
    void despawn();

    /**
     * {@link #despawn()}, so any model can be managed with try-with-resources.
     *
     * <p>Declared without the checked exception {@link AutoCloseable} permits: nothing about releasing a
     * model can fail in a way a caller could handle, and a checked exception here would force a catch
     * block at every call site that does nothing with it.
     */
    @Override
    default void close() {
        despawn();
    }

    /**
     * Shows this model to one player.
     *
     * <p>Defaults to doing nothing and saying so, for the kinds whose visibility is the server's own
     * entity tracking rather than this plugin's — a
     * {@link pandastic.studio.models.api.vehicle.Vehicle} is seen by whoever can see its root entity, and
     * there is no per-viewer decision for a caller to make. Every kind that owns its viewer list
     * implements it.
     *
     * @param player who to show it to
     * @return whether this was a change — {@code false} if they already had it, if this model is not
     *         spawned, or if this kind does not decide who sees it
     */
    default boolean show(@NotNull Player player) {
        return false;
    }

    /**
     * Hides this model from one player.
     *
     * @param player who to take it away from
     * @return whether this was a change; see {@link #show(Player)} for when it cannot be
     */
    default boolean hide(@NotNull Player player) {
        return false;
    }

    /**
     * Shows this model to {@code player} and hides it from everybody else.
     *
     * <p>Iterates the players online at the moment of the call, so somebody who joins afterwards gets
     * whatever the server's own tracking gives them. The player list is global and safe to read from any
     * thread; what it does with each player is {@link #show(Player)} and {@link #hide(Player)}, so this
     * inherits their thread rule rather than relaxing it.
     *
     * @param player the only player who should see it
     */
    default void hideForAllExcept(@NotNull Player player) {
        final UUID kept = player.getUniqueId();
        for (final Player online : Bukkit.getOnlinePlayers()) {
            if (online.getUniqueId().equals(kept)) {
                show(online);
            } else {
                hide(online);
            }
        }
    }

    /**
     * Shows this model to everybody except {@code player}, who it is hidden from.
     *
     * @param player the only player who should not see it
     */
    default void showForAllExcept(@NotNull Player player) {
        final UUID hidden = player.getUniqueId();
        for (final Player online : Bukkit.getOnlinePlayers()) {
            if (online.getUniqueId().equals(hidden)) {
                hide(online);
            } else {
                show(online);
            }
        }
    }

    /**
     * Changes the scale of the whole model.
     *
     * <p>This and the setters below are the one appearance vocabulary. A kind that cannot express one of
     * them ignores it rather than throwing, because a consumer tinting every model it owns should not
     * have to ask each one what it is; {@link EntityModel} routes the ones its
     * {@link pandastic.studio.models.api.model.component.decoration.ModelDecorator} expresses to that
     * component, so the component API and the rig pipeline are two spellings of one operation rather than
     * two operations.
     *
     * @param scale scale multiplier; 1.0 keeps the model's original size
     */
    default void setScale(float scale) {}

    /**
     * Adds a fixed pitch/yaw rotation to the model.
     *
     * @param pitchDegrees pitch in degrees
     * @param yawDegrees yaw in degrees
     */
    default void setRotation(float pitchDegrees, float yawDegrees) {}

    /** Applies a tint to every visible bone. The RGB value uses {@code 0xRRGGBB}. */
    default void setTint(int rgb) {}

    /** Removes the model tint. */
    default void clearTint() {}

    /** Enables or disables the whole-model glow outline. */
    default void setGlow(boolean glow) {}

    /** Changes the whole-model glow outline color. The RGB value uses {@code 0xRRGGBB}. */
    default void setGlowColor(int rgb) {}

    /** Enables or disables the enchanted-item glint. */
    default void setGlint(boolean glint) {}

    /** Changes block and sky brightness for every display bone. */
    default void setBrightness(int blockLight, int skyLight) {}

    /** Changes the model's rendering distance. */
    default void setViewRange(float blocks) {}

    /** Shows or hides the whole model, without changing who counts as a viewer of it. */
    default void setVisible(boolean visible) {}

    /**
     * Shows or hides one rendered bone and, where supported, its children.
     *
     * <p>This and the three below are the per-bone group, and every kind of model in this plugin honours
     * all four: a rigged model, a decoration, a vehicle and a component-API {@link EntityModel}. The
     * {@code default} is kept because {@code Model} is the root of a published hierarchy and the rule
     * above applies here too — a kind that cannot express an operation ignores it — <strong>not</strong>
     * because a kind in this plugin does not implement it. Three did not until 2.1.0, which is a defect
     * recorded on {@code EntityModel} and on the decoration rather than a contract.
     *
     * <p>Bones are named by the renderer's own identifiers and matched the way the renderer matches them,
     * which is not how {@link #holdBoneRotation} matches a bone: that one is a <em>rig</em> bone, matched
     * case-insensitively against the bare names a rig file declares. A model with no rig file can be
     * recoloured and cannot be posed, and the two therefore cannot share one lookup.
     *
     * <p>A bone the model draws nothing for — a pure grouping node with no geometry of its own — has no
     * display to hide, so the call reaches its children through the hierarchy and nothing else. That is a
     * property of the model rather than of this call.
     *
     * @param boneName the bone to hide
     * @param visible  whether it and its children are drawn
     */
    default void setBoneVisible(@NotNull String boneName, boolean visible) {}

    /** Tints one rendered bone and, where supported, its children. The RGB value uses {@code 0xRRGGBB}. */
    default void setBoneTint(@NotNull String boneName, int rgb) {}

    /**
     * Removes tint from one rendered bone.
     *
     * <p><strong>Not idempotent</strong>, and the renderer's own semantics are why: a clear is an
     * <em>undo</em> of the last tint rather than a reset, so two clears for one tint put the earlier
     * colour back. A caller that needs a reset it can repeat pushes the resting colour through
     * {@link #setBoneTint}, which is a plain assignment. This is the one member of the group that behaves
     * this way; {@link #setBoneGlow} does not.
     */
    default void clearBoneTint(@NotNull String boneName) {}

    /**
     * Enables or disables glow on one rendered bone and, where supported, its children.
     *
     * <p>{@code false} is an assignment rather than an undo, so <strong>one call takes an outline off
     * however many turned it on</strong> — the opposite of {@link #clearBoneTint}, and the fact a
     * controller that paints a warning lamp depends on. A lamp that stays lit after the condition
     * cleared is therefore a caller that stopped calling rather than a value that failed to arrive:
     * nothing between here and the wire holds a glow, and the engine pins both directions by test.
     *
     * @param boneName the bone to outline
     * @param glow     whether it and its children glow
     */
    default void setBoneGlow(@NotNull String boneName, boolean glow) {}

    /**
     * Turns one bone to a fixed rotation and <strong>holds it there</strong> until it is released.
     *
     * <h2>Why holding is a different operation from setting</h2>
     * The four operations above are states: a bone is tinted or it is not. A rotation is not, because
     * this plugin's own physics and gait are already writing the same bone every step, so the question
     * "what angle is this bone at" has a second answer that changes by itself. A consumer that wants the
     * yoke of a sled at twelve degrees wants it to <em>stay</em> at twelve degrees — which means the
     * bone's own spring has to stop while the hold is in force, and start again when it ends.
     *
     * <p>So the vocabulary is hold and {@linkplain #releaseBoneRotation(String) release} rather than one
     * setter, and <strong>zero is a legitimate held angle</strong>: holding a bone at zero pins it to its
     * authored rest pose and stops it wobbling, which is a different instruction from releasing it and
     * letting the spring recentre it. A single setter with a sentinel could not express both.
     *
     * <h2>What happens to the bone's physics while it is held</h2>
     * Nothing — deliberately. The bone's own secondary motion is suspended for exactly as long as the
     * hold lasts: a hand on the wheel beats the spring. When the hold is released the spring resumes
     * <em>from the angle the hold left the bone at</em>, with no velocity, so it relaxes back to rest
     * instead of snapping. A bone the rig gives no physics has nothing to resume, so releasing it returns
     * it to its authored rest pose on the next emission; a consumer that wants a pedal to come back up
     * gradually holds it at a shrinking angle rather than releasing it.
     *
     * <h2>What it composes with, and what it does not replace</h2>
     * The held angle is <em>added</em> to whatever else writes the bone: the rig's bind pose, the walk
     * cycle if the model has one, and — under
     * {@code AnimationOwnership.COMPOSE} — the model's own running clip. It replaces none of them. Two
     * consequences worth knowing before calling it:
     *
     * <ul>
     *   <li>A bone the rig declares {@code animation-owned} is written by the renderer rather than by
     *       this plugin under the default ownership policy, so a hold on it is computed and never sent.
     *       Hold bones the rig actually drives.</li>
     *   <li>Held beyond the limits the rig author gave the bone, the angle still reaches the client in
     *       full — the limits bound the <em>physics</em>, not a commanded angle — but the angle the
     *       physics resumes from on release is clamped into them.</li>
     *   <li>A bone the rig declares but the model draws nothing for — a pure grouping node, with no
     *       geometry of its own — has no display to turn, so the hold reaches its <em>children</em>
     *       through the hierarchy and nothing else. That is the same limitation every per-bone operation
     *       here has, and it is a property of the model rather than of this call.</li>
     * </ul>
     *
     * <h2>Angles, axes and units</h2>
     * Degrees, like every other angle on this interface, and three of them rather than the two
     * {@link #setRotation(float, float)} takes: that one is limited to a pitch and a yaw because the
     * renderer's whole-model rotation is, while a <em>bone</em> transform is a quaternion and carries all
     * three. Each is the bone's rotation about its own pivot in its own authored frame, applied in the
     * renderer's {@code Rz·Ry·Rx} order, and the call is <strong>absolute</strong>: each one replaces the
     * held angle rather than adding to it.
     *
     * <h2>Threads, and calling it on a tick</h2>
     * Safe from any thread and never blocking: it publishes one immutable value that the off-tick
     * simulation reads once per step, and it touches no entity, no tracker and no world. It is therefore
     * safe to call from a vehicle's control step, from an input handler, or from an async task.
     *
     * <p>It takes effect on the model's next emission, within one emission interval. Calling it every
     * tick with the <em>same</em> angles is free: an unchanged hold publishes nothing and provokes no
     * packet, so a controller may push its current value unconditionally rather than tracking whether it
     * changed.
     *
     * @param boneName     the bone, matched case-insensitively against the bare names the rig declares
     * @param pitchDegrees rotation about the bone's local X axis
     * @param yawDegrees   rotation about the bone's local Y axis
     * @param rollDegrees  rotation about the bone's local Z axis
     * @return whether the hold is in force: {@code false} if this kind of model cannot turn bones, if it
     *         has stopped, or if its rig declares no such bone — never an exception, because a consumer
     *         holding the same bone on every model it owns should not have to ask each one what it is
     * @throws IllegalArgumentException if any angle is not finite. A {@code NaN} is a caller's bug rather
     *                                 than a model's limitation, and it reaches the client as a bone that
     *                                 vanishes or swallows the screen, so it is refused on the calling
     *                                 thread instead of being ignored
     */
    default boolean holdBoneRotation(
            @NotNull String boneName,
            float pitchDegrees,
            float yawDegrees,
            float rollDegrees
    ) {
        return false;
    }

    /**
     * Lets go of a bone held by {@link #holdBoneRotation}, handing it back to its own physics.
     *
     * <p>The one explicit counterpart to the hold, and the reason the hold is not a setter: see
     * {@link #holdBoneRotation} for why "no angle" and "an angle of zero" have to be different
     * instructions. A bone with physics resumes from where the hold left it and settles; a bone without
     * returns to its authored rest pose.
     *
     * <p>Safe from any thread, and safe on a bone nothing is holding. Nothing has to be released before
     * {@link #despawn()}: a model's holds die with it.
     *
     * @param boneName the bone, matched the way {@link #holdBoneRotation} matches it
     * @return whether this released a hold that was in force
     */
    default boolean releaseBoneRotation(@NotNull String boneName) {
        return false;
    }

    /**
     * Lets go of every bone this model is holding.
     *
     * <p>Here so that a consumer cannot strand a bone: a controller that handed out holds per input, or
     * that lost track of which it set, has one call that undoes all of them, and it does not need to name
     * anything. The expected caller is whatever stops controlling a model — a rider dismounting, a
     * controller being replaced, a plugin disabling.
     *
     * @return how many holds were released
     */
    default int releaseAllBoneRotations() {
        return 0;
    }

    /**
     * Whether {@link #holdBoneRotation} is currently in force for {@code boneName}.
     *
     * <p>Allocation-free and safe from any thread, so it is usable as a guard on a tick. Note it answers
     * whether <em>this plugin</em> is holding the bone, not whether anything else is moving it.
     *
     * @param boneName the bone, matched the way {@link #holdBoneRotation} matches it
     * @return whether that bone is held
     */
    default boolean isBoneRotationHeld(@NotNull String boneName) {
        return false;
    }

    /**
     * Turns one bone to a fixed rotation <strong>for one viewer only</strong> and holds it there until it
     * is released.
     *
     * <h2>What this is for</h2>
     * A shopkeeper whose head turns toward whoever is talking to it — every player seeing the head look
     * at <em>them</em>. That is forty answers from one model, and {@link #holdBoneRotation(String, float,
     * float, float)} structurally cannot give it: the per-model hold travels in the model's own pose,
     * which carries one angle per bone. This is the same instruction addressed to one connection.
     *
     * <h2>What a bone held both ways does: it adds, and the per-model hold is underneath</h2>
     * The two compose, they do not replace each other, and the order is the one the pipeline already
     * uses: the model's own pose is built first — bind pose, gait, per-model hold, physics — and the
     * per-viewer angle is added to the finished result for the viewer who asked. So a bone at a
     * per-model hold of 12° with a per-viewer hold of 20° reaches that viewer at <strong>32°</strong> and
     * everybody else at 12°. Releasing the per-viewer hold leaves that viewer seeing 12° like everyone
     * else; releasing the per-model one leaves them seeing 20° past whatever the physics is doing.
     *
     * <p>It is <em>absolute</em> per call, like the per-model hold: each call replaces that viewer's
     * angle rather than adding to it.
     *
     * <h2>What it does about physics: nothing, and that is forced rather than chosen</h2>
     * A per-model hold suspends that bone's own spring, because a hand on a control beats it. A
     * per-viewer hold <strong>does not</strong>, and cannot: the solver state is one per model, so
     * suspending a bone because one of forty viewers is holding it would stop that bone moving for the
     * other thirty-nine and would seed the spring on release from whichever viewer let go last. So the
     * model's secondary motion carries on underneath a per-viewer hold, for everybody including the
     * holder, and the held angle rides on top of it.
     *
     * <p>Which is the right behaviour for the use this exists for — a head that tracks a player should
     * still breathe — and the honest answer for a consumer that wants a bone frozen for one viewer is
     * that it has to hold the whole model's bone, with {@link #holdBoneRotation(String, float, float,
     * float)}, and accept that everyone sees it.
     *
     * <h2>What it costs, and how often it reaches the client</h2>
     * While any viewer holds a bone, that bone and everything parented under it stop travelling in the
     * renderer's own server-wide packet and are delivered <strong>per viewer</strong> instead —
     * including to viewers holding nothing, who receive exactly the pose they would have received
     * anyway. That is not an implementation choice there is a cheaper version of: a display entity's
     * transform is one field per connection and the server-wide packet is flushed last, so it would
     * overwrite a per-viewer one inside the same frame, every frame.
     *
     * <p>The emission cadence still applies, and it applies <em>per viewer</em>: at most one update per
     * viewer per interval, with an interpolation window at least as long as the interval, on its own
     * configured rate. So this is not a method to call once per tick expecting a packet per tick — it is
     * a value to publish, which the next per-viewer emission picks up. Calling it every tick with the
     * same angles is <strong>free</strong>: an unchanged hold publishes nothing and provokes no packet,
     * per viewer, so a controller may push forty players' current angles unconditionally rather than
     * tracking which of them moved.
     *
     * <h2>Threads, and the viewer's lifetime</h2>
     * Safe from any thread and never blocking: one immutable value is published and no entity, tracker
     * or world is touched. {@code viewer} is read for its {@linkplain Player#getUniqueId() identity}
     * only, so this does not have to run on that player's region thread.
     *
     * <p>Nothing has to be released for a viewer who leaves. A player who quits is forgotten, and a
     * player who stops being able to see the model at all — a different world, out of range, culled —
     * costs no packets while that is true and resumes receiving their own angle if they come back. A
     * model's holds, per-viewer ones included, die with the model.
     *
     * @param viewer       the one player this angle is for
     * @param boneName     the bone, matched case-insensitively against the bare names the rig declares
     * @param pitchDegrees rotation about the bone's local X axis
     * @param yawDegrees   rotation about the bone's local Y axis
     * @param rollDegrees  rotation about the bone's local Z axis
     * @return whether the hold is in force: {@code false} if this kind of model cannot turn bones per
     *         viewer, if it has stopped, or if its rig declares no such bone
     * @throws IllegalArgumentException if any angle is not finite, for
     *                                 {@link #requireFiniteRotation}'s reason
     */
    default boolean holdBoneRotation(
            @NotNull Player viewer,
            @NotNull String boneName,
            float pitchDegrees,
            float yawDegrees,
            float rollDegrees
    ) {
        return false;
    }

    /**
     * Lets go of a bone held for one viewer by {@link #holdBoneRotation(Player, String, float, float,
     * float)}.
     *
     * <p>That viewer then sees the bone exactly as every other viewer does. The model's own per-model
     * hold, if it has one, is untouched — the two are independent layers and this releases only the
     * outer one.
     *
     * <p>Safe from any thread, and safe on a bone nothing is holding for that viewer.
     *
     * @param viewer   whose hold to drop
     * @param boneName the bone, matched the way {@link #holdBoneRotation(Player, String, float, float,
     *                 float)} matches it
     * @return whether this released a hold that was in force
     */
    default boolean releaseBoneRotation(@NotNull Player viewer, @NotNull String boneName) {
        return false;
    }

    /**
     * Lets go of every bone this model is holding for one viewer.
     *
     * <p>The per-viewer counterpart of {@link #releaseAllBoneRotations()}, and it exists for the same
     * reason: a controller that handed out holds per input, or that lost track of which it set for whom,
     * has one call that undoes all of one viewer's without naming anything. The expected callers are a
     * conversation ending and a player walking away.
     *
     * <p>It does <strong>not</strong> touch the per-model holds, and
     * {@link #releaseAllBoneRotations()} does not touch anybody's per-viewer holds. Two vocabularies,
     * two layers, and a call that quietly cleared the other one would be the surprise.
     *
     * @param viewer whose holds to drop
     * @return how many of that viewer's holds were released
     */
    default int releaseAllBoneRotations(@NotNull Player viewer) {
        return 0;
    }

    /**
     * Whether {@link #holdBoneRotation(Player, String, float, float, float)} is currently in force for
     * {@code boneName} and {@code viewer}.
     *
     * <p>Allocation-free and safe from any thread, so it is usable as a guard on a tick. It answers
     * about <em>that viewer's</em> hold alone: a bone held for the whole model answers {@code false}
     * here and {@code true} from {@link #isBoneRotationHeld(String)}, which is what lets a caller tell
     * the two layers apart.
     *
     * @param viewer   whose hold to ask about
     * @param boneName the bone, matched the way the hold matches it
     * @return whether that bone is held for that viewer
     */
    default boolean isBoneRotationHeld(@NotNull Player viewer, @NotNull String boneName) {
        return false;
    }

    /**
     * Refuses a held rotation that is not a number, naming the bone.
     *
     * <p>Declared here, as the one copy, because every implementation of {@link #holdBoneRotation} owes
     * the same refusal and owes it <strong>on the calling thread</strong>: the angle is published to a
     * simulation that runs off the tick, so a {@code NaN} accepted here surfaces as a bone that vanishes
     * or swallows the screen, on another thread, with nothing left that names the caller. It is the one
     * part of the vocabulary that throws rather than ignoring, and the asymmetry is deliberate — a kind
     * that cannot turn bones ignoring a hold is a limitation, while a {@code NaN} is a defect in the
     * caller.
     *
     * @param boneName     the bone, for the message
     * @param pitchDegrees rotation about the bone's local X axis
     * @param yawDegrees   rotation about the bone's local Y axis
     * @param rollDegrees  rotation about the bone's local Z axis
     * @throws IllegalArgumentException if any of the three is not finite
     */
    static void requireFiniteRotation(
            @NotNull String boneName,
            float pitchDegrees,
            float yawDegrees,
            float rollDegrees
    ) {
        if (!Float.isFinite(pitchDegrees) || !Float.isFinite(yawDegrees) || !Float.isFinite(rollDegrees)) {
            throw new IllegalArgumentException(
                    "A held bone rotation must be finite, got (" + pitchDegrees + ", " + yawDegrees
                            + ", " + rollDegrees + ") for bone '" + boneName + "'");
        }
    }

    /** Names available for {@link #playAnimation(String)} and {@link #replaceAnimation(String, String)}. */
    default @NotNull Set<String> getAnimationNames() {
        return Collections.emptySet();
    }

    /**
     * Starts a looping animation.
     *
     * @param animationName the clip to play
     * @return true if the animation exists and was started
     */
    default boolean playAnimation(@NotNull String animationName) {
        return false;
    }

    /** Starts an animation once and lets it finish at its last frame. */
    default boolean playAnimationOnce(@NotNull String animationName) {
        return false;
    }

    /** Stops a currently running animation. */
    default boolean stopAnimation(@NotNull String animationName) {
        return false;
    }

    /** Stops {@code targetAnimation} and starts {@code newAnimation} in its place. */
    default boolean replaceAnimation(@NotNull String targetAnimation, @NotNull String newAnimation) {
        return false;
    }

    /**
     * How long the <strong>pose</strong> animation called {@code name} lasts, in ticks.
     *
     * <h2>Two questions, one answer, and that is the point</h2>
     * It answers {@link PoseAnimation#UNKNOWN_LENGTH_TICKS} — {@code -1} — for a name no pose animation is
     * loaded under, and a loaded one is validated to last <strong>at least one tick</strong>. So "how long
     * is it" and "does it exist at all" have a single answer and cannot disagree, which is what lets a
     * caller refuse a typo at bind rather than discover it as a boss that silently never animates.
     *
     * <h2>A different vocabulary from {@link #playAnimation(String)}, deliberately</h2>
     * That one names one of the <em>renderer's</em> clips, resolved inside the {@code .bbmodel}. This one
     * names a {@code animations/*.yml} file this plugin loaded. Collapsing the two would make one method
     * decide which writer a name belongs to on a model that may have both, and the names are the only
     * thing that says which.
     *
     * <h2>Why it is a {@code default} answering "unknown"</h2>
     * The discriminator this project uses is whether the operation can be <em>expressed</em>. An
     * {@link EntityModel} has no rig, no {@link pandastic.studio.models.api.pose.Pose} and no simulation, so
     * it genuinely cannot carry a pose animation and {@code -1} is the honest answer rather than a missing
     * override — the {@code Vehicle.setRotation} shape, not the {@code Vehicle.relocate} shape. The kinds
     * that answer for real are {@link pandastic.studio.models.api.binding.RiggedModel},
     * {@link pandastic.studio.models.api.decoration.Decoration} and
     * {@link pandastic.studio.models.api.vehicle.Vehicle} by routing to its visual.
     *
     * <p>Safe from any thread and allocation-free: it is a fact about a loaded file, not about anything
     * playing, so it needs no simulation state and takes no lock.
     *
     * @param name the animation's name, as the file declares it
     * @return the duration in ticks, always at least one when it exists, or
     *         {@link PoseAnimation#UNKNOWN_LENGTH_TICKS}
     */
    default int poseAnimationLengthTicks(@NotNull String name) {
        return PoseAnimation.UNKNOWN_LENGTH_TICKS;
    }

    /**
     * Whether the pose animation called {@code name} declares {@code loop: true}.
     *
     * <p>A property of the <strong>file</strong> rather than of a play call, which is why this is a question
     * a caller asks rather than an override it passes: whether a motion is a cycle or a gesture is an
     * authoring decision, the same reason there is no weight parameter. It is what makes "an attack clip
     * that loops is a boss stuck mid-swing" refusable by name at bind.
     *
     * <p>{@code false} for a name nothing is loaded under, which is deliberately <em>not</em> distinguishable
     * from a loaded one-shot: a caller that needs to tell those apart is asking the existence question, and
     * {@link #poseAnimationLengthTicks(String)} is the method that answers it.
     *
     * @param name the animation's name, as the file declares it
     * @return whether it loops
     */
    default boolean isPoseAnimationLooping(@NotNull String name) {
        return false;
    }

    /**
     * Starts the <strong>pose</strong> animation called {@code name} at the priority its own file declares.
     *
     * <p>Safe from any thread. The instruction is published to the simulation thread, which stamps it from
     * its own clock on the first step it sees it, so the cost is up to one simulation step of latency — at
     * the 60 Hz loop rate, below one client tick.
     *
     * <h2>What {@code false} means, and it is three things</h2>
     * No animation is loaded under {@code name}; or this model has already despawned; or it is already at
     * {@code animation.yml}'s {@code maxConcurrentAnimations} and this is not one of the animations
     * occupying it. All three are refusals the caller can act on, which is why the ceiling is enforced
     * where {@code play} is called rather than silently a step later.
     *
     * <p>Playing something <strong>already playing is a restart</strong>, not a no-op: its phase returns
     * to zero and its blend-in runs again. A boss whose attack fires while the previous swing is still
     * finishing wants the second swing, and dropping it would be "the attack does nothing".
     *
     * <h2>A separate vocabulary from {@link #playAnimation(String)}, deliberately</h2>
     * That one names one of the <em>renderer's</em> clips, resolved inside the {@code .bbmodel}. This one
     * names an {@code animations/*.yml} file this plugin loaded and writes into the same
     * {@link pandastic.studio.models.api.pose.Pose} the gait, the bone holds and the physics write. One
     * method deciding which writer a name belongs to would be the two-writer defect
     * {@link pandastic.studio.models.api.rig.AnimationOwnership} exists to arbitrate, reinvented a layer
     * up; the names are what say which.
     *
     * <h2>Why it is a {@code default} answering {@code false}</h2>
     * The discriminator this project uses is whether the operation can be <em>expressed</em>. An
     * {@link EntityModel} has no rig, no {@code Pose} and no simulation, so it genuinely cannot carry one
     * and {@code false} is the honest answer rather than a missing override — the
     * {@code Vehicle.setRotation} shape, not the {@code Vehicle.relocate} shape. The kinds that answer for
     * real are {@link pandastic.studio.models.api.binding.RiggedModel},
     * {@link pandastic.studio.models.api.decoration.Decoration} and
     * {@link pandastic.studio.models.api.vehicle.Vehicle} by routing to its visual.
     *
     * @param name the animation's name, in any case
     * @return whether it is now playing
     */
    default boolean playPoseAnimation(@NotNull String name) {
        return false;
    }

    /**
     * {@link #playPoseAnimation(String)} at a priority of the caller's choosing.
     *
     * <p>Priority decides which animation wins a bone two of them want <em>absolutely</em>: every
     * {@code add} rotation sums and needs no arbitration at all, while at most one {@code replace} wins
     * per bone — the highest priority, a tie going to the later start, because that is the newer
     * instruction. A stepped channel is won outright by the highest-priority live animation declaring it,
     * which is the only sane rule for a boolean.
     *
     * <p>It is an argument here and a configuration key nowhere, which is the bone hold's own argument:
     * a priority is a consumer's instruction, not an operator's calibration.
     *
     * @param name     the animation's name, in any case
     * @param priority which animation wins when two want one bone absolutely; higher wins
     * @return whether it is now playing
     */
    default boolean playPoseAnimation(@NotNull String name, int priority) {
        return false;
    }

    /**
     * Stops the pose animation called {@code name}, which blends out over its own {@code blendOutTicks}.
     *
     * <p>Safe from any thread, and deliberately <strong>not</strong> gated on whether this model has
     * despawned: letting go has to work from anywhere at any time, which is
     * {@link #releaseBoneRotation(String)}'s own rule.
     *
     * @param name the animation's name, in any case
     * @return whether it was playing, or about to be
     */
    default boolean stopPoseAnimation(@NotNull String name) {
        return false;
    }

    /**
     * Stops every pose animation on this model.
     *
     * <p>Blends out rather than snapping, and that asymmetry with
     * {@link #releaseAllBoneRotations()} is the point: a hold's release is a hand letting go, whereas an
     * animation's stop has a ramp the author declared, so ignoring it here would make "stop everything"
     * mean something "stop this one" does not.
     *
     * @return how many were stopped
     */
    default int stopAllPoseAnimations() {
        return 0;
    }

    /**
     * Whether the pose animation called {@code name} is playing.
     *
     * <p>Answers {@code true} for one that has been asked for and has not reached the simulation thread
     * yet, because a consumer that just called {@link #playPoseAnimation(String)} and is told {@code false}
     * has no way to tell that from a refusal.
     *
     * @param name the animation's name, in any case
     * @return whether it is playing or about to be
     */
    default boolean isPoseAnimationPlaying(@NotNull String name) {
        return false;
    }

    /**
     * Every pose animation playing on this model.
     *
     * <p>Allocation-free and identity-stable while nothing changes, so a consumer may read it every tick.
     *
     * <p>There is deliberately <strong>no progress reader</strong> beside it: an elapsed-ticks answer would
     * be about a transient the next step is already advancing, which is {@code Vehicle.addHeat}'s argument
     * for having no reader for its pending amount. A consumer that wants to act at a particular tick of an
     * animation counts its own ticks, which it is already doing for everything else.
     *
     * @return an unmodifiable set of names, lower-cased the way the library keys them
     */
    default @NotNull Set<String> playingPoseAnimations() {
        return Collections.emptySet();
    }
}
