package pandastic.studio.models.internal.boss;

import org.jetbrains.annotations.NotNull;

/**
 * One sub-layer a boss's step drives, declared so that the step's early return and the step's work cannot
 * disagree about what exists.
 *
 * <h2>The failure this interface exists to make impossible</h2>
 * {@link BossImpl#step()} returns early when there is nothing a step could write — which is not an
 * optimisation but the whole reason an idle fight costs one volatile read and a handful of emptiness checks
 * rather than a clock read, a roster count and a position read per boss per period. That early return is a
 * predicate over everything below it, and a predicate assembled by hand from a list of the things that
 * happen to exist today is the shape this project has already paid for three times: a term is added to the
 * work and not to the predicate, and the symptom is a layer that silently does nothing on an idle boss, with
 * nothing anywhere to point at.
 *
 * <p>So the two are read off <strong>one</strong> registration. {@link BossImpl} holds its workers in a
 * single array, asks every one of them {@link #hasWork()} to decide whether the step proceeds, and calls
 * {@link #step} on every one of them when it does. Adding a worker is one entry in that array and it is in
 * both halves by construction; there is no second place to forget. The two remaining terms —
 * sealing the pool and fighting — are not workers but state predicates, and each one's body is gated on the
 * very boolean the early return read, which is the same property by a different mechanism.
 *
 * <h2>Why both arguments, for workers that each use one</h2>
 * The step reads the game time once and the configuration snapshot once, for the two reasons this project
 * has written down: a second read of either can straddle a reload or a tick and have two halves of one step
 * disagree. Handing both to every worker is what keeps those reads single — a worker that fetched its own
 * would be the second read. A worker using only one of them is the ordinary case and costs nothing.
 *
 * <h2>Threads</h2>
 * Both methods are called on the thread that owns the boss's creature, from inside the boss's own step, and
 * on no other. An implementation may assume that and must not relax it.
 */
interface BossStepWorker {

    /**
     * Whether a step has anything to do here.
     *
     * <p>Must be cheap: it is asked on every period of every boss, including every idle one, and it is the
     * thing that keeps an idle fight from reading a clock. An emptiness check or a size comparison; never a
     * world read, never an allocation.
     *
     * @return whether {@link #step} would do anything
     */
    boolean hasWork();

    /**
     * Does this worker's share of one step.
     *
     * <p>Called whenever the step proceeds, which is <em>not</em> the same as whenever this worker has work:
     * a step that proceeds because the pool is being sealed still calls every worker, exactly as the
     * hand-written sequence it replaces did. A worker with nothing to do therefore owes its own cheap exit.
     *
     * @param gameTime the world's game time, read once by the step
     * @param settings the configuration snapshot, read once by the step
     */
    void step(long gameTime, @NotNull BossSettings settings);
}
