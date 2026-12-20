package pandastic.studio.models.internal.sim;

import org.jetbrains.annotations.NotNull;

/**
 * Where {@link AnimationStage} sends a stepped channel's transitions.
 *
 * <h2>Why this is a seam rather than a call into the binding layer</h2>
 * The continuous channels travel in the {@code Pose} and reach the client through the emission path, which
 * the simulation already owns. The stepped ones are renderer <em>state</em> changes — one update per
 * transition, never interpolated, because there is no mix of "glowing" and "not glowing" — so they are
 * ordinary per-bone appearance calls and belong to whatever owns the model's rendering. A simulation may not
 * reach that, so the stage states what it needs and the binder supplies it.
 *
 * <h2>Called from the simulation thread, so the implementation owes the hop</h2>
 * Every method here is invoked from inside a step, off the server tick, on a thread that may not touch an
 * entity or a renderer. An implementation must therefore dispatch to the owner's thread itself — which the
 * production path gets for free, because {@code RiggedModelImpl.control(Runnable)} is
 * {@code anchor.isOwnedByCurrentThread() ? work.run() : anchor.submit(work)} and already performs it for
 * every per-bone appearance call. One transition is one dispatch and one renderer update.
 *
 * <h2>Bones are named, not indexed, and the name the stage hands over is the rig's own</h2>
 * A {@code Pose} is indexed by rig position, so the stage has to turn an index back into a string, and the
 * string it has is {@code RigBone.name()} — already {@link pandastic.studio.models.api.rig.Rig#normalise}d,
 * i.e. lower-cased with renderer tag prefixes stripped. That resolves, and it is checked rather than assumed:
 * the shipped backend's per-bone operations go through {@code BonePredicate.name(n)}, which is
 * {@code b.name().name().equalsIgnoreCase(n)} over BetterModel's own {@code BoneName.name} — the
 * <strong>bare</strong> name, with its tags already parsed off. The two transforms therefore agree, which is
 * the same fact the pose path already relies on.
 *
 * <p>One consequence travels with it: the shipped backend applies these predicates
 * {@code .withChildren()}, so driving a bone's glow or visibility drives its whole subtree. That matches
 * what a consumer calling {@code setBoneGlow} already gets, and it means the release below restores the
 * subtree too.
 *
 * <h2>A release is an assignment, and that is the one consequence to know</h2>
 * When the last animation driving a bone's glow or visibility retires, the stage stops asserting it and
 * hands the bone back to {@link #NEUTRAL_GLOW} / {@link #NEUTRAL_VISIBLE}. It cannot hand it back to what it
 * found, because nothing here can read the renderer's state. So a consumer that had set a bone glowing by
 * hand loses that outline when an animation which also drove the bone's glow ends. That is the honest
 * reading of a channel whose backend operation is an <em>assignment</em>, and it is bounded in a way the
 * {@code tint} channel's is not: a tint clear is an <em>undo</em> on the backend, so a tint channel would
 * need a per-bone depth and would be two counts of one stack shared with a consumer's own pushes. Which is
 * why {@code tint} is not implemented here at all rather than implemented approximately.
 */
public interface BoneStateSink {

    /**
     * What a bone's glow is set to when the stage stops driving it.
     *
     * <p>A <strong>structural identity</strong> rather than a tunable: "not outlined" is what a bone nobody
     * is driving looks like, and an operator key for it would be a switch that leaves a boss glowing after
     * its attack.
     */
    boolean NEUTRAL_GLOW = false;

    /**
     * What a bone's visibility is set to when the stage stops driving it.
     *
     * <p>The same, and the more important of the two: the alternative to restoring visibility is a bone that
     * has gone for the rest of the model's life, which is the one stepped-channel failure a client cannot be
     * talked out of.
     */
    boolean NEUTRAL_VISIBLE = true;

    /** A sink that discards everything, for a model whose rendering cannot take a per-bone state. */
    @NotNull BoneStateSink DISCARDING = new BoneStateSink() {

        @Override
        public void setBoneGlow(@NotNull String bone, boolean glow) {
        }

        @Override
        public void setBoneVisible(@NotNull String bone, boolean visible) {
        }
    };

    /**
     * Outlines {@code bone}, or stops outlining it.
     *
     * @param bone the bone's name, as the renderer spells it
     * @param glow whether it is outlined
     */
    void setBoneGlow(@NotNull String bone, boolean glow);

    /**
     * Draws {@code bone}, or stops drawing it.
     *
     * @param bone    the bone's name, as the renderer spells it
     * @param visible whether it is drawn
     */
    void setBoneVisible(@NotNull String bone, boolean visible);
}
