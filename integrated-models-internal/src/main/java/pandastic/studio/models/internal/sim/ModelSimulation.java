package pandastic.studio.models.internal.sim;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.physics.PhysicsDriver;
import pandastic.studio.models.api.physics.PhysicsSolver;
import pandastic.studio.models.api.physics.PhysicsState;
import pandastic.studio.models.api.pose.Pose;
import pandastic.studio.models.api.render.EmissionCadence;
import pandastic.studio.models.api.render.PoseSink;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.internal.render.PendingEmissionSink;

import java.util.Objects;
import java.util.Set;

/**
 * One model's physics: a rig, its pose, its solver state, the latest driver sample, and where the
 * finished pose goes.
 *
 * <p>Everything a step needs is here and nothing else can reach it, which is what lets
 * {@link SimulationLoop} run thousands of these from a single task and still treat each one as
 * independent. A simulation touches no entity, no world and no renderer: the owner's movement arrives
 * through {@link #driver()} as an immutable value a region thread published, and the result leaves
 * through a {@link PoseSink}.
 *
 * <p>Not thread-safe, and does not need to be. The loop's iterations are strictly serialised, so a
 * simulation is only ever stepped by one thread at a time — but not necessarily the <em>same</em>
 * thread twice, which is why none of this state may live in a {@link ThreadLocal}.
 *
 * <h2>Clearing the base pose is this class's job</h2>
 * Secondary motion <strong>adds</strong> to the pose, because it layers on animation rather than
 * replacing it, which makes rewriting the base pose each step the caller's responsibility. This is that
 * caller. Skip it and the solver's own output is fed back in as input every step: offsets compound, a
 * bone winds itself up over a few seconds, and nothing in the solver can detect it.
 *
 * <h2>At rest means silent</h2>
 * See {@link #step(long)}. This is the single biggest bandwidth lever in the design.
 *
 * <h2>Four writers on the pose, in one order</h2>
 * Locomotion writes absolute values, a hand-authored {@linkplain AnimationStage animation} adds or replaces
 * per track, a consumer's {@linkplain BoneHolds hold} adds a commanded angle on top, and the physics adds
 * secondary motion last. The order is not negotiable and each inversion fails quietly: locomotion after an
 * animation or a hold would erase it, and physics before either would be perturbing a bone that is about to
 * be moved somewhere else.
 *
 * <p>The two middle layers differ in exactly one respect and it is a stated rule rather than an accident of
 * which file somebody edited. A held bone's own physics is <strong>suspended</strong> — the owner's ruling
 * about what a hand on a control means, and the one place a layer here replaces another. An <em>animated</em>
 * bone's physics stays live, because an animation is the model moving itself and the swing is exactly what
 * the sleeve, the beard and the skirts should react to. Which is enforced by where the value is read:
 * {@link AnimationStage#advance} takes no {@link PhysicsState}, so no animation path can reach {@code suspend}
 * even by accident.
 *
 * <h2>One settings snapshot per step</h2>
 * The solver, the cadence and the interpolation window all come from a {@link SimulationSettingsSource},
 * read <strong>exactly once</strong> at the top of {@link #step(long)}. That is the same discipline the
 * driver sample already follows and for the same reason: reading the reference twice would let a reload
 * land between two reads, so the step could decide to emit on one cadence and then send the window of
 * another, or — worse — hand a state built by one solver to a different one.
 *
 * <p>A calibration change therefore has to invalidate state, and does: see {@link #rebuild()}.
 */
public final class ModelSimulation {

    /**
     * Nanoseconds in a second.
     *
     * <p><strong>A unit definition, not a tunable.</strong> The clock reports nanoseconds and the solver
     * wants seconds; this is the SI conversion between them and nothing an operator could set.
     */
    private static final float NANOS_PER_SECOND = 1_000_000_000F;

    private final @NotNull Rig rig;
    private final @NotNull SimulationSettingsSource settings;
    private final @NotNull Pose pose;
    private final @NotNull PoseSink sink;

    /**
     * {@link #sink} again when it can hold a change of its own, and {@code null} when it cannot.
     *
     * <p>Resolved once, in the constructor, rather than tested on every step: the question is asked from
     * the rest gate, which is on the step's hot path, and a capability a sink either has or has not for
     * its whole life has no business being re-discovered twenty times a second. See
     * {@link PendingEmissionSink} for what the question is and why the rest gate cannot be correct
     * without it.
     */
    private final @Nullable PendingEmissionSink pending;

    private final @NotNull DriverHolder driver;

    /**
     * Where a consumer publishes the bones it is holding at a commanded rotation.
     *
     * <p>The second seam of the same shape as {@link #driver}: read <strong>once</strong> per step, by
     * identity, because a value read twice could straddle a {@code hold} and have the pose and the
     * suspension disagree about the same bone within one step.
     */
    private final @NotNull BoneHoldHolder holds;

    /**
     * The holds the previous step applied, kept so a release can be detected and the bone's physics
     * seeded from the angle the hold left it at. Compared by identity; see {@link BoneHolds}.
     */
    private @NotNull BoneHolds appliedHolds = BoneHolds.NONE;

    /**
     * Whether a hold has changed since the last emission.
     *
     * <h2>The hazard this field exists for</h2>
     * Emission is gated on something being dirty, and a hold moves a bone the dirty gate cannot see. A
     * structural bone — no physics, no clip, which is what a sled's throttle and brake are — leaves both
     * layers of the rest test permanently settled, so a model that has already emitted its settling pose
     * returns from {@link #step(long)} before the sink is ever called. The held angle would then be
     * computed every step and never put on the wire: precisely the "the control changes tint but never
     * moves" shape this seam exists to remove.
     *
     * <p>Set when the published value's identity changes, cleared only <em>after</em> the sink has
     * accepted — like {@link #restEmitted}, so a sink that throws gets another chance rather than
     * silently costing the model the commanded angle.
     *
     * <p>It overrides the rest gate <strong>without</strong> re-arming the settling emission, because a
     * held bone is an angle standing still rather than motion. Counting it as motion would make every
     * hold cost a second, identical emission as the model settled again.
     */
    private boolean holdsDirty;

    /**
     * Where a consumer publishes the hand-authored animations it wants playing, or {@code null} for a model
     * that cannot play one.
     *
     * <p>The third seam of {@link #driver}'s and {@link #holds}' shape, and drained <strong>once</strong> per
     * step for the same reason: a set read twice could start an animation after the pose was written and
     * before the physics ran, so the pose and the secondary motion would disagree about the same bone inside
     * one step.
     */
    private final @Nullable AnimationHolder animations;

    /**
     * The live animations and their phases, or {@code null} when {@link #animations} is.
     *
     * <p>Non-null exactly when the holder is, which is what lets the step ask about one and dereference the
     * other. Owned by the simulation rather than by the model — it holds a phase, so two simulations sharing
     * one would animate in lockstep — whereas the holder is the model's, so an animation played before a
     * deferred spawn is in force on the first step.
     */
    private final @Nullable AnimationStage animation;

    private final int headBone;

    /**
     * The solver that created {@link #state}, and the thing a reload is detected by.
     *
     * <p>Compared by identity against the snapshot's solver at the top of every step. A calibration
     * reload replaces the solver — it cannot mutate one, since a solver is immutable so that a single
     * instance can serve the whole server — so a new reference <em>is</em> the signal that every live
     * state was built for a step size that no longer applies.
     */
    private @NotNull PhysicsSolver solver;

    /** Rebuilt whenever {@link #solver} changes; see {@link #rebuild()}. */
    private @NotNull PhysicsState state;

    /** The walk cycle, or {@code null} for a model with no locomotion — a decoration, say. */
    private final @Nullable LocomotionStage locomotion;

    /** Steps taken, and therefore the cadence's phase. */
    private long stepIndex;

    /** The clock reading of the previous step; meaningless until {@link #measured} is true. */
    private long previousNanos;
    private boolean measured;

    /** Whether the settled pose has already gone out for the current period of rest. */
    private boolean restEmitted;

    /** A simulation with its own {@link DriverHolder}. */
    public ModelSimulation(
            @NotNull Rig rig,
            @NotNull SimulationSettingsSource settings,
            @NotNull PoseSink sink
    ) {
        this(rig, settings, sink, new DriverHolder());
    }

    /**
     * A simulation sharing {@code driver} with whatever samples the entity.
     *
     * @throws IllegalArgumentException if any bone's tuning would diverge at the solver's step size —
     *                                 raised by {@link PhysicsSolver#createState}, and deliberately
     *                                 raised at bind time rather than tolerated at runtime
     */
    public ModelSimulation(
            @NotNull Rig rig,
            @NotNull SimulationSettingsSource settings,
            @NotNull PoseSink sink,
            @NotNull DriverHolder driver
    ) {
        this(rig, settings, sink, driver, null);
    }

    /**
     * A simulation that also walks, with its own, unreachable hold holder.
     *
     * @param settings   where the solver, the cadence and the emission window are read from, once per
     *                   step. A model that needs its own emission rate gets its own source
     * @param locomotion the walk cycle, or {@code null} for a model with none
     * @throws IllegalArgumentException if any bone's tuning would diverge at the solver's step size, or
     *                                 if {@code locomotion}'s binding expects a different bone count
     *                                 from {@code rig}
     */
    public ModelSimulation(
            @NotNull Rig rig,
            @NotNull SimulationSettingsSource settings,
            @NotNull PoseSink sink,
            @NotNull DriverHolder driver,
            @Nullable LocomotionStage locomotion
    ) {
        this(rig, settings, sink, driver, locomotion, new BoneHoldHolder());
    }

    /**
     * A simulation sharing {@code holds} with whatever a consumer calls.
     *
     * @param holds where commanded bone rotations arrive from. Owned by the <em>model</em> rather than by
     *              this simulation, so a hold set before a deferred spawn is already in force on the
     *              first step and a hold survives the rebuild a calibration reload causes
     * @throws IllegalArgumentException if any bone's tuning would diverge at the solver's step size, or
     *                                 if {@code locomotion}'s binding expects a different bone count
     *                                 from {@code rig}
     */
    public ModelSimulation(
            @NotNull Rig rig,
            @NotNull SimulationSettingsSource settings,
            @NotNull PoseSink sink,
            @NotNull DriverHolder driver,
            @Nullable LocomotionStage locomotion,
            @NotNull BoneHoldHolder holds
    ) {
        this(rig, settings, sink, driver, locomotion, holds, null, null);
    }

    /**
     * A simulation that can also play hand-authored animations, with no stepped-channel sink.
     *
     * @param animations where a consumer publishes the animations it wants playing, or {@code null} for a
     *                   model that cannot play one. Owned by the <em>model</em>, exactly as {@code holds} is
     * @throws IllegalArgumentException if any bone's tuning would diverge at the solver's step size, or
     *                                 if {@code locomotion}'s binding expects a different bone count
     *                                 from {@code rig}
     */
    public ModelSimulation(
            @NotNull Rig rig,
            @NotNull SimulationSettingsSource settings,
            @NotNull PoseSink sink,
            @NotNull DriverHolder driver,
            @Nullable LocomotionStage locomotion,
            @NotNull BoneHoldHolder holds,
            @Nullable AnimationHolder animations
    ) {
        this(rig, settings, sink, driver, locomotion, holds, animations, null);
    }

    /**
     * A simulation whose animations' stepped channels reach {@code boneStates}.
     *
     * @param animations where a consumer publishes the animations it wants playing, or {@code null} for a
     *                   model that cannot play one
     * @param boneStates where an animation's {@code glow} and {@code visible} transitions go, or
     *                   {@code null} for a model whose rendering cannot take a per-bone state. Ignored
     *                   when {@code animations} is {@code null}, because nothing could then send one
     * @throws IllegalArgumentException if any bone's tuning would diverge at the solver's step size, or
     *                                 if {@code locomotion}'s binding expects a different bone count
     *                                 from {@code rig}
     */
    public ModelSimulation(
            @NotNull Rig rig,
            @NotNull SimulationSettingsSource settings,
            @NotNull PoseSink sink,
            @NotNull DriverHolder driver,
            @Nullable LocomotionStage locomotion,
            @NotNull BoneHoldHolder holds,
            @Nullable AnimationHolder animations,
            @Nullable BoneStateSink boneStates
    ) {
        this.holds = Objects.requireNonNull(holds, "holds");
        this.animations = animations;
        this.animation = animations == null ? null : new AnimationStage(rig, boneStates);
        this.locomotion = locomotion;
        this.rig = Objects.requireNonNull(rig, "rig");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.sink = Objects.requireNonNull(sink, "sink");
        this.pending = sink instanceof PendingEmissionSink capable ? capable : null;
        this.driver = Objects.requireNonNull(driver, "driver");
        this.headBone = rig.indexOf("head").orElse(-1);
        this.solver = settings.current().solver();
        this.state = this.solver.createState(rig);
        this.pose = new Pose(rig.boneCount());
    }

    /**
     * Advances the simulation to {@code nowNanos} and emits if this step is an emission step.
     *
     * <h2>Measured time, never a nominal timestep</h2>
     * The delta is the difference between this clock reading and the previous one. It is not
     * {@code 1 / rate}: the scheduler drops missed iterations instead of replaying them, so after a
     * stall the nominal timestep and the real one disagree, and a spring integrated at the wrong speed
     * either rings or crawls. The first step measures zero elapsed time — there is nothing to difference
     * against, and the solver treats a non-positive delta as a no-op — so a simulation constructed long
     * before the loop starts does not open with a jump the size of the gap.
     *
     * <h2>Why a resting simulation emits nothing, except once</h2>
     * A bone whose transform did not change needs no packet, and in a resting rig that is every bone.
     * Skipping those emissions is what makes a decorative model cost nothing instead of its full bone
     * count forever, which on a server with hundreds of them is the difference between viable and not.
     *
     * <p>But the <em>first</em> resting step still has to go out. The solver reaches rest by settling,
     * so the last pose the client was sent is the one before the settling, and going silent one update
     * early leaves every bone stopped a fraction short of where the physics actually ended — a
     * permanent, small, unexplainable offset that only ever resolves when the model next moves. So the
     * step that discovers rest emits, and only the ones after it are skipped. Motion re-arms it, so each
     * period of rest gets exactly one settling update.
     *
     * <p>The flag is set only <em>after</em> the sink returns, so a sink that throws on the settling
     * update gets another chance on the next emission step rather than silently costing the model its
     * final pose.
     *
     * <h2>Why the settings snapshot is read before anything else</h2>
     * One read, at the top, used for the whole step. The step's two decisions that depend on
     * configuration — which solver integrates, and whether and with what window to emit — have to agree
     * with each other, and a second read of the source could return a different snapshot. The guard that
     * follows it is not cosmetic either: a reloaded calibration arrives as a new solver, and a
     * {@link PhysicsState} carries limits derived from the step size of the solver that built it, so
     * handing a stale state to a new solver integrates at one rate against bounds computed for another.
     * That does not throw; it just produces motion nobody can account for.
     *
     * @param nowNanos a reading from the loop's {@link SimulationClock}
     */
    public void step(long nowNanos) {
        // ONE read, before anything else. See the note above.
        final SimulationSettings settings = this.settings.current();
        if (settings.solver() != this.solver) {
            rebuild(settings);
        }

        final float deltaSeconds = measure(nowNanos);

        // Read the published sample once, so both stages see the same snapshot. Reading it twice would
        // let a region thread's update land between them and have the gait and the secondary motion
        // disagree about how fast the owner is moving within a single step.
        final PhysicsDriver sample = this.driver.current();

        // ONE read, for the same reason, and compared by identity: see BoneHolds. A value read twice
        // could be held when the pose is written and released by the time the physics is suspended.
        final BoneHolds holds = this.holds.current();
        // ONE drain, beside the two reads above and for their reason. The instructions are consumed here,
        // at the top, rather than where they are applied: a set read twice could start an animation after
        // the pose was written, so the pose and the physics would disagree about the same bone in one step.
        final AnimationRequests animations =
                this.animations == null ? AnimationRequests.NONE : this.animations.drain();
        if (holds != this.appliedHolds) {
            // Before the pose is touched, because a bone released this step has to get the angle the
            // hold left it at — which is in the value being replaced, not in the new one.
            BoneHolds.resumeReleased(this.appliedHolds, holds, this.state);
            this.appliedHolds = holds;
            this.holdsDirty = true;
        }

        // The caller's job, and this is the caller. See the class javadoc.
        this.pose.reset();

        // Locomotion first: it writes absolute values and establishes the base pose. Physics then adds
        // secondary motion on top. See LocomotionStage for why this order is not negotiable.
        if (this.locomotion != null) {
            this.locomotion.advance(this.pose, deltaSeconds, sample);
        }

        // Locomotion writes the head's base pose. Apply the sampled view after it so the view is
        // preserved, then let physics add secondary motion to the resulting head and descendants.
        if (this.headBone >= 0) {
            this.pose.add(this.headBone, this.driver.headPitchRadians(),
                    this.driver.headYawRadians(), 0F);
        }

        // After locomotion and the head view, before the holds and the solver. After locomotion because
        // locomotion writes ABSOLUTE values, which is the only position from which a 'replace' track can
        // take a bone away from the gait at all; before the solver because the solver reads a bone's
        // ancestors' pose rotations, which is literally how an animated shoulder swings the sleeve hanging
        // off it. Note what is NOT passed: there is no PhysicsState here, so an animated bone's physics
        // stays live and no animation path can reach `suspend` without changing a signature.
        if (this.animation != null) {
            this.animation.advance(animations, this.pose, deltaSeconds);
            final Set<String> playing = this.animation.reportIfChanged();
            if (playing != null) {
                Objects.requireNonNull(this.animations).report(playing);
            }
        }

        // After the base pose and before the solver. A hold ADDS, so it replaces neither the gait nor
        // the head; and it has to be in the pose before the solve because the solver reads a bone's
        // ancestors' pose rotations to decide how far it was carried — a held bone's children swing with
        // it exactly as they would under an animation. The same call suspends each held bone's own
        // physics, which is the owner's ruling: something is holding it, so it has no independent
        // motion. A no-op, to the bit, for a model nobody is holding.
        holds.applyTo(this.pose, this.state);

        this.solver.solve(this.rig, this.state, this.pose, deltaSeconds, sample);

        // All three layers have to be settled. Physics reaching rest while the gait is mid-stride is not an
        // edge case — it is what a model walking at constant speed looks like — and treating it as rest
        // would stop the packets with the legs still visibly swinging. The animation term is the same
        // hazard a third time: a playing animation that did not clear this flag would be computed every
        // step and emitted on none of them, because a resting model returns below before the sink is ever
        // called. See AnimationStage#isSettled for why that term needs no pending-emission twin.
        final boolean atRest = this.state.isAtRest()
                && (this.locomotion == null || this.locomotion.isSettled())
                && (this.animation == null || this.animation.isSettled());
        if (!atRest) {
            this.restEmitted = false;
        }

        final EmissionCadence cadence = settings.cadence();
        final boolean emissionStep = cadence.shouldEmit(this.stepIndex++);
        // A changed hold is a pending EMISSION, not motion — a held bone is by definition standing
        // still — so it overrides the rest gate without re-arming the settling update. That distinction
        // is worth the extra term: treating a hold as motion would cost every hold a second, identical
        // emission as the model "settled" again, and a controller pushing a new angle every tick would
        // pay it on every one of them. See holdsDirty for what happens without any override at all.
        // A sink that is holding an attitude of its own is the third pending-packet-without-motion case,
        // beside a changed hold and for the same reason: a whole-model roll moves every bone's absolute
        // transform without moving any bone's own angles, so nothing above can see it. Asked last and
        // only on an emission step whose other terms have already decided to stay quiet, so a settled
        // model asks it at most once per emission interval. See PendingEmissionSink.
        if (!emissionStep
                || (atRest && this.restEmitted && !this.holdsDirty && !isSinkPending())) {
            return;
        }

        this.sink.accept(this.rig, this.pose, cadence.interpolationTicks());
        // Cleared after the sink returns, never before: a sink that throws on the emission carrying a
        // commanded angle gets another chance on the next emission step rather than dropping it.
        this.holdsDirty = false;
        if (atRest) {
            this.restEmitted = true;
        }
    }

    /**
     * Whether the sink is holding an attitude the next pass would send, for a sink that can hold one.
     *
     * <p>{@code false} for every sink that cannot, which is every test double and every rig with no
     * vehicle behind it — and in that case the gate is character for character the gate it always was.
     */
    private boolean isSinkPending() {
        return this.pending != null && this.pending.hasPendingEmission();
    }

    /**
     * Returns the simulation to its authored rest pose and re-arms the settling emission.
     *
     * <p>For a model being rebound or having physics disabled. Note this snaps — blending out belongs to
     * whichever layer decided to stop simulating, because a settling bone reads as the model relaxing
     * whereas a reset one reads as a glitch.
     *
     * <p>Also drops the measured timestamp, so the next step measures zero rather than the whole gap,
     * and restarts the cadence phase, so the rebound model emits immediately instead of waiting out the
     * remainder of an interval it was not part of.
     *
     * <p>A playing animation is deliberately <strong>not</strong> restarted, where the gait is: the gait is
     * derived state a reload invalidates, whereas an animation is a consumer's standing instruction, so
     * rewinding it here would restart a boss's attack every time an operator saved a file. What the
     * animation stage does drop is its belief about which stepped states it asserted; see
     * {@link AnimationStage#reset()} for why forgetting beats releasing.
     */
    public void reset() {
        this.state.reset();
        if (this.locomotion != null) {
            this.locomotion.reset();
        }
        if (this.animation != null) {
            this.animation.reset();
        }
        this.pose.reset();
        this.stepIndex = 0L;
        this.measured = false;
        this.restEmitted = false;
    }

    /**
     * Discards the solver state and builds a fresh one from the current snapshot's solver.
     *
     * <h2>Why a rate change cannot keep the old state</h2>
     * A {@link PhysicsState} is created by a solver and is private to it: the angular one precomputes
     * per-bone limits from the step size and holds a fractional-time accumulator measured in it. Change
     * {@code substepRateHz} and every one of those numbers is for a step that no longer exists — so the
     * state is not merely stale, it is calibrated for a different integrator. Nothing throws; the bones
     * simply move at the wrong speed and settle at the wrong angles.
     *
     * <p>So this is the explicit path a reload takes, driven by {@link SimulationLoop#reload()} over
     * every registered simulation. {@link #step(long)} carries the same check as a safety net, but the
     * explicit call is what makes the failure visible: {@link PhysicsSolver#createState} is where a
     * tuning that would diverge for this rig is refused, and a reload wants that refusal while the
     * operator is still looking at the console, not sixteen milliseconds later inside the loop's
     * catch-all.
     *
     * <p>Rebuilding snaps the model back to its rest pose and restarts the cadence phase, exactly as
     * {@link #reset()} does — a rebuilt state has no velocity to blend out of, and pretending otherwise
     * would mean keeping numbers from the old calibration.
     *
     * @throws IllegalArgumentException if the new calibration cannot integrate this rig's tuning
     */
    public void rebuild() {
        rebuild(this.settings.current());
    }

    /** {@link #rebuild()} against a snapshot the caller has already read. */
    private void rebuild(@NotNull SimulationSettings settings) {
        final PhysicsSolver replacement = settings.solver();
        // Built before anything is dropped: if the new calibration refuses this rig, the simulation
        // keeps running on the old state rather than being left with none.
        final PhysicsState rebuilt = replacement.createState(this.rig);
        this.solver = replacement;
        this.state = rebuilt;
        reset();
    }

    /**
     * This model's walk cycle, or {@code null} if it has none.
     *
     * <p>The caller reaches through this to set the stance flags — sneaking, airborne — which are
     * inputs a region thread knows and the simulation thread must not go looking for.
     */
    public @Nullable LocomotionStage locomotion() {
        return this.locomotion;
    }

    /** The rig this simulation drives. Its name is what failures are reported against. */
    public @NotNull Rig rig() {
        return this.rig;
    }

    /**
     * The cadence this simulation emits on, as of right now.
     *
     * <p>A fresh read of the source, so it follows a reload. Callers that need the cadence and
     * something else from the same snapshot must not reach it through here twice — that is the
     * multiple-read bug this accessor cannot protect them from.
     */
    public @NotNull EmissionCadence cadence() {
        return this.settings.current().cadence();
    }

    /** The solver that created the live state. Changes when a reload replaces the calibration. */
    public @NotNull PhysicsSolver solver() {
        return this.solver;
    }

    /** Where a region thread publishes the owner's movement. See {@link DriverHolder}. */
    public @NotNull DriverHolder driver() {
        return this.driver;
    }

    /**
     * Where a consumer publishes the bones it is holding at a commanded rotation.
     *
     * <p>The same holder the model owns, by construction, which is what makes a hold and a step two ends
     * of one seam rather than two objects that happen to agree.
     */
    public @NotNull BoneHoldHolder holds() {
        return this.holds;
    }

    /**
     * Where a consumer publishes the hand-authored animations it wants playing, or {@code null} for a model
     * that cannot play one.
     *
     * <p>The same holder the model owns, by construction, which is what makes a {@code play} and a step two
     * ends of one seam rather than two objects that happen to agree.
     */
    public @Nullable AnimationHolder animations() {
        return this.animations;
    }

    /**
     * The live animations and their phases, or {@code null} when {@link #animations()} is.
     *
     * <p>A diagnostic and a test hook. A consumer asks the holder, which also accounts for instructions this
     * stage has not drained yet.
     */
    public @Nullable AnimationStage animation() {
        return this.animation;
    }

    /**
     * Whether everything has stopped changing, and therefore whether this model is costing any
     * bandwidth. The physics, the gait and the animations all have to be settled.
     *
     * <p>A held bone does not make a model restless, and that is not an omission: a hold is an angle
     * standing still, and the bone's own physics is suspended while it is in force, so a model whose
     * only moving part was held really has stopped moving. What a <em>changed</em> hold produces is one
     * pending emission, which {@link #hasPendingHold()} reports.
     */
    public boolean isAtRest() {
        return this.state.isAtRest()
                && (this.locomotion == null || this.locomotion.isSettled())
                && (this.animation == null || this.animation.isSettled());
    }

    /**
     * Whether a hold has changed and the emission carrying it has not gone out yet.
     *
     * <p>Separate from {@link #isAtRest()} because the two answer different questions — "is anything
     * moving" against "is anything owed to the client" — and the emission gate needs both. A diagnostic
     * out here; the gate reads the field.
     */
    public boolean hasPendingHold() {
        return this.holdsDirty;
    }

    /** How many steps have been taken. The cadence's phase, and a diagnostic. */
    public long stepCount() {
        return this.stepIndex;
    }

    /**
     * Seconds since the previous step, or zero for the first one.
     *
     * <p>A non-positive difference — a clock that did not advance within its own resolution, which on
     * Windows covers a whole 16 ms period — is reported as zero rather than clamped to a minimum. The
     * solver banks fractional time and discards nothing, so the missing interval is picked up by the
     * next step that does advance.
     */
    private float measure(long nowNanos) {
        if (!this.measured) {
            this.measured = true;
            this.previousNanos = nowNanos;
            return 0F;
        }
        final long elapsed = nowNanos - this.previousNanos;
        this.previousNanos = nowNanos;
        if (elapsed <= 0L) {
            return 0F;
        }
        return elapsed / NANOS_PER_SECOND;
    }
}
