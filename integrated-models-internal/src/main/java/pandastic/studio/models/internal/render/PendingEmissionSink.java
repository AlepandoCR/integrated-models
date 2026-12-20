package pandastic.studio.models.internal.render;

import pandastic.studio.models.api.render.PoseSink;

/**
 * A {@link PoseSink} that can hold a change of its own, which the emission gate has to ask about.
 *
 * <h2>The silent failure this exists for</h2>
 * {@code ModelSimulation} stops calling its sink once both simulated layers have settled and the
 * settling pose has gone out — that gate is the single biggest bandwidth lever in the design, and it is
 * correct as long as <em>everything</em> a packet could carry comes from the pose. A whole-model roll
 * does not. It is published straight onto the sink by a vehicle's control step and applied inside
 * {@code accept}, so a model whose pose has settled computes the new attitude and never sends it: the
 * lean freezes part-way and stays frozen until something else happens to move a bone.
 *
 * <p>Which is not a corner case for the one feature that uses it. A drift deliberately <em>leaves</em>
 * at the ordinary blend, so the roll is still travelling for tens of ticks after the steering stops —
 * and a sled's own physics bones settle while it does, because a saturated speed and a zero yaw rate
 * make a constant wind. The symptom is a hull stuck at a few degrees of bank on a straight line.
 *
 * <p>So the gate asks. This is the same shape of answer {@code BoneHolds} needs and gets from
 * {@code holdsDirty}: a pending <em>packet</em> that is not <em>motion</em>, so it overrides the rest
 * gate without re-arming the settling emission. And it is a capability rather than a method on
 * {@link PoseSink} for the reason {@code RollableModel} is one: a sink with no attitude of its own —
 * every test double, and any future backend that cannot roll — has nothing to answer, and a default
 * method returning {@code false} on the published interface would invite a backend to inherit the
 * silence rather than notice the question.
 *
 * <h2>Threading</h2>
 * Asked from the simulation thread, inside the step, and only on an emission step whose other terms
 * have already decided to stay quiet — so at most once per emission interval per model. An
 * implementation must therefore be cheap and must not block for long: the simulation loop drives every
 * model on this server from one task.
 */
public interface PendingEmissionSink {

    /**
     * Whether this sink is holding something a pass would put on the wire.
     *
     * <p>Must be a question about state the sink was <em>given</em> and has not yet staged, never about
     * the pose: the pose is the caller's and it has already decided. Answering {@code true} forever
     * would defeat the rest gate entirely, so an implementation answers {@code true} exactly until the
     * next pass has taken the value.
     *
     * @return whether the next pass would send something this one has not
     */
    boolean hasPendingEmission();
}
