package pandastic.studio.models.internal.vehicle;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.vehicle.RiderIntent;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A root entity the test drives by hand.
 *
 * <h2>What it models faithfully, because the real thing does</h2>
 * <ul>
 *   <li><strong>Scheduling can fail.</strong> {@link #repeat} answers null once the root is gone, which
 *       is the platform's documented behaviour and the one branch where nothing will ever tear a vehicle
 *       down unless its creator unwinds by hand.</li>
 *   <li><strong>Ownership is a property of the calling thread, not of the object.</strong> It is a flag
 *       here, because a test cannot own a region — but it is readable and writable at any moment, so a
 *       test can assert that an entry point refuses before it does anything.</li>
 *   <li><strong>A teleport completes later, on another thread.</strong> By default it is left pending,
 *       which is the state a vehicle must survive. {@link #completeTeleport(boolean)} is the test
 *       standing in for the destination region.</li>
 *   <li><strong>Ejecting answers whether there was anybody.</strong> Which is how the teardown can be
 *       asserted to have put a rider down rather than merely to have tried.</li>
 * </ul>
 *
 * <h2>The journal</h2>
 * Every world-touching call appends a line. Ordering is the thing most of this layer's correctness is
 * about — heading before translation, cancel before release, dismount before the visual — and an
 * ordering assertion needs a sequence rather than a set of counters.
 */
final class FakeVehicleHost implements VehicleHost {

    private final @NotNull UUID rootId = UUID.randomUUID();
    private final @NotNull List<String> journal = new ArrayList<>();

    /**
     * Which world this host claims to be in, or none.
     *
     * <p>Null by default, which is the seam's own default and means "makes no claim": every test written
     * before a relocation could be refused for naming another world therefore describes the behaviour it
     * was written against. A test about that refusal sets it.
     */
    private @Nullable UUID worldId;

    private boolean owned = true;
    private boolean alive = true;
    private boolean localMove = true;
    private boolean clientSteered;
    private boolean refuseSubmit;
    private boolean refuseSchedule;
    private boolean refuseCarrier;
    private boolean carrierClientSteered;
    private boolean carrierRefusesMount;
    private boolean carrierLocalMove = true;
    private boolean ejected;

    private double x;
    private double y;
    private double z;
    private float yaw;

    /**
     * What {@link #readInto} reports for the root's support, in call order; the last answer repeats.
     *
     * <p>An array rather than a flag because the claim worth pinning is that the control step reads the
     * platform's ground state from the <em>first</em> {@code readInto} of the step and never from the one
     * taken after the move — our own in-place write clobbers the real flag, so a later read is this
     * layer's own answer handed back. A single flag cannot tell those two apart; two scripted answers
     * can. Defaults to one {@code true}, which is what every test written before the flag existed means.
     */
    private boolean[] onGroundAnswers = {true};

    private int readIntoCount;

    /** How many times the root's fall distance was forgotten, which only an airborne step does. */
    private int fallDistanceClears;

    /**
     * What the root's own physics is about to do to it vertically, in blocks per tick.
     *
     * <p>Zero by default, so every test written before the seat carry existed describes the behaviour it
     * was written against. A test about a flight sets it to a plausible fall — the platform's recurrence
     * is {@code v ← (v − 0.08) · 0.98} from a grounded {@code −0.0784}, so {@code −0.3} is about four
     * ticks in — and asserts that the seat target carries it.
     */
    private double verticalVelocity;

    /** How many times the pending vertical movement was asked for, which only an airborne step does. */
    private int verticalVelocityReads;

    /**
     * Every launch this host was handed, in order.
     *
     * <p>A list rather than a count, because the claim worth pinning is that a launch happens
     * <em>exactly once</em> per flight with the value the plan decided — a count could not tell one
     * correct launch from two halves of one, and a single field could not tell a second launch mid-fall
     * from the first being repeated.
     */
    private final @NotNull List<Double> launches = new ArrayList<>();

    /** Whether this host has any terrain to report, which a host with no world does not. */
    private boolean terrainKnown;

    /** Whether the column ahead is readable, which it is not across a region boundary. */
    private boolean aheadKnown = true;

    private double surfaceY;
    private double surfaceYAhead;

    /** How far away the scripted column ahead is, which a real probe decides by walking. */
    private double aheadRunBlocks = TerrainSample.PROBE_RUN_BLOCKS;

    /** How much room is left before the box touches it, or no statement at all. */
    private double aheadClearanceBlocks = TerrainSample.NO_CLEARANCE;

    private int probeCount;

    /** The run the caller last asked for, which is the derivation a test about look-ahead checks. */
    private float lastRunBlocks;

    /**
     * The buffer the last probe was handed, kept by reference on purpose.
     *
     * <p>So that a test can assert the vehicle fills <em>one</em> sample in place rather than handing out
     * a fresh one per step. That is the only claim about allocation this layer makes that can be checked
     * without measuring the heap, and it is the claim that matters: the whole point of the buffer is that
     * a suppressed step has a previous reading still sitting in it.
     */
    private @Nullable TerrainSample lastProbed;

    private final @NotNull List<FakeSeatCarrier> carriers = new ArrayList<>();
    private @NotNull RiderIntent intent = RiderIntent.NONE;

    private @Nullable Runnable body;
    private @Nullable Runnable retired;
    private @Nullable FakeTask task;
    private long period;
    private int scheduleCount;
    private final @NotNull List<Runnable> submitted = new ArrayList<>();
    private @Nullable BooleanSink pendingTeleport;

    @Override
    public @NotNull UUID rootId() {
        return this.rootId;
    }

    @Override
    public boolean isAlive() {
        return this.alive;
    }

    @Override
    public boolean isOwnedByCurrentThread() {
        return this.owned;
    }

    @Override
    public @Nullable UUID worldId() {
        return this.worldId;
    }

    @Override
    public boolean readInto(@NotNull VehicleSample sample) {
        if (!this.alive) {
            return false;
        }
        final int call = this.readIntoCount++;
        sample.set(this.x, this.y, this.z, this.yaw,
                this.onGroundAnswers[Math.min(call, this.onGroundAnswers.length - 1)]);
        return true;
    }

    /**
     * {@inheritDoc}
     *
     * <p>Journals the figure and <strong>stores it as the pending vertical movement</strong>, which is
     * what the real host does: the launch is written into the root's own delta, so a read of that delta
     * later in the same step answers the launch rather than whatever was pending before it. That is the
     * one behaviour a seat test depends on and the one an ordering test can see.
     */
    @Override
    public boolean launchVertical(double blocksPerTick) {
        this.launches.add(blocksPerTick);
        this.verticalVelocity = blocksPerTick;
        this.journal.add("launchVertical:" + blocksPerTick);
        return true;
    }

    @Override
    public double verticalVelocityBlocksPerTick() {
        this.verticalVelocityReads++;
        this.journal.add("verticalVelocity");
        return this.verticalVelocity;
    }

    @Override
    public void clearFallDistance() {
        this.fallDistanceClears++;
        this.journal.add("clearFallDistance");
    }

    /**
     * {@inheritDoc}
     *
     * <p>A scripted hillside. Three states are reachable and all three are real: a reading taken, a
     * reading whose column ahead was refused because another region owns it, and no reading at all. The
     * journal line carries the reach and the run, because both are derived by the caller — from the
     * profile's step height and from the vehicle's own speed — and a test about either derivation has
     * nothing else to look at.
     *
     * <p>The run the caller asked for is <em>not</em> what the scripted answer is placed at: a fake has
     * one hillside and reports it at whichever run it was told to, through {@link #aheadAt}. Defaulting
     * to one column and no clearance is what keeps every test written before the walk existed describing
     * the reading it was written against.
     */
    @Override
    public boolean probeTerrain(
            @NotNull TerrainSample sample,
            float reachBlocks,
            float headingDegrees,
            float runBlocks
    ) {
        this.journal.add("probe:" + reachBlocks);
        this.journal.add("run:" + runBlocks);
        this.probeCount++;
        this.lastRunBlocks = runBlocks;
        this.lastProbed = sample;
        if (!this.terrainKnown) {
            sample.unavailable();
            return false;
        }
        sample.set(this.y, this.surfaceY, this.aheadKnown, this.surfaceYAhead,
                this.aheadRunBlocks, this.aheadClearanceBlocks);
        return true;
    }

    @Override
    public @Nullable VehicleTask repeat(
            @NotNull Runnable newBody,
            @NotNull Runnable newRetired,
            long periodTicks
    ) {
        if (!this.alive || this.refuseSchedule) {
            // The platform's documented behaviour, and the branch where neither callback will ever run.
            // Separately switchable from liveness, because the window it models is the entity going
            // between the caller's own check and the dispatch — a state the fake cannot otherwise be in.
            return null;
        }
        this.body = newBody;
        this.retired = newRetired;
        this.period = periodTicks;
        this.scheduleCount++;
        final FakeTask scheduled = new FakeTask();
        this.task = scheduled;
        this.journal.add("repeat:" + periodTicks);
        return scheduled;
    }

    @Override
    public boolean submit(@NotNull Runnable work) {
        if (this.refuseSubmit) {
            return false;
        }
        this.submitted.add(work);
        this.journal.add("submit");
        return true;
    }

    @Override
    public boolean supportsLocalMove() {
        return this.localMove;
    }

    @Override
    public boolean moveLocal(double deltaX, double deltaY, double deltaZ) {
        this.x += deltaX;
        this.y += deltaY;
        this.z += deltaZ;
        this.journal.add("moveLocal");
        return true;
    }

    @Override
    public void setYaw(float yawDegrees) {
        this.yaw = yawDegrees;
        this.journal.add("setYaw:" + yawDegrees);
    }

    @Override
    public void teleport(
            double toX,
            double toY,
            double toZ,
            float yawDegrees,
            @NotNull BooleanSink whenDone
    ) {
        this.x = toX;
        this.y = toY;
        this.z = toZ;
        this.yaw = yawDegrees;
        this.pendingTeleport = whenDone;
        this.journal.add("teleport");
    }

    @Override
    public @Nullable SeatCarrier spawnCarrier(
            @NotNull String entityTypeName,
            double atX,
            double atY,
            double atZ,
            float yawDegrees
    ) {
        if (this.refuseCarrier) {
            // What an unrecognised carrier type and a refused spawn both look like from above: no
            // carrier, and therefore a seat nobody can occupy.
            return null;
        }
        final FakeSeatCarrier carrier = new FakeSeatCarrier(
                this.journal, "carrier" + this.carriers.size(), atX, atY, atZ, yawDegrees);
        carrier.clientSteered(this.carrierClientSteered)
                .refuseMount(this.carrierRefusesMount)
                .localMove(this.carrierLocalMove);
        this.carriers.add(carrier);
        this.journal.add("carrier.spawn:" + entityTypeName);
        return carrier;
    }

    @Override
    public boolean dismount() {
        // Nobody ever rides the root — riders sit on locators through carriers — so this only ever
        // reports that there was nothing to eject. It is still called on teardown, and the journal line
        // is what proves the order.
        this.ejected = true;
        this.journal.add("dismount");
        return false;
    }

    @Override
    public boolean isClientSteered(@NotNull Player candidate) {
        return this.clientSteered;
    }

    @Override
    public @NotNull RiderIntent intentOf(@NotNull Player candidate) {
        return this.intent;
    }

    @Override
    public @NotNull String describe() {
        return "FakeRoot " + this.rootId;
    }

    // ------------------------------------------------------------------ test control

    /** Dispatches one control step, as the platform would. */
    void runOnce() {
        final Runnable scheduled = this.body;
        if (scheduled == null) {
            throw new IllegalStateException("Nothing has been scheduled");
        }
        if (this.task != null && this.task.cancelled) {
            throw new IllegalStateException(
                    "The task is cancelled; the platform would not dispatch it again");
        }
        scheduled.run();
    }

    /** Fires the platform's retired callback, as it would when the entity is removed. */
    void retire() {
        final Runnable callback = this.retired;
        this.alive = false;
        if (callback != null) {
            callback.run();
        }
    }

    /** Completes a pending relocation, standing in for the destination region. */
    void completeTeleport(boolean succeeded) {
        final BooleanSink sink = this.pendingTeleport;
        if (sink == null) {
            throw new IllegalStateException("No relocation is in flight");
        }
        this.pendingTeleport = null;
        sink.accept(succeeded);
    }

    boolean hasPendingTeleport() {
        return this.pendingTeleport != null;
    }

    /** Runs everything handed to {@link #submit}, as the owning thread would a tick later. */
    void drainSubmitted() {
        final List<Runnable> pending = List.copyOf(this.submitted);
        this.submitted.clear();
        pending.forEach(Runnable::run);
    }

    FakeVehicleHost owned(boolean value) {
        this.owned = value;
        return this;
    }

    /** Gives this host a world to claim, so a cross-world destination can be refused. */
    FakeVehicleHost inWorld(@Nullable UUID value) {
        this.worldId = value;
        return this;
    }

    FakeVehicleHost alive(boolean value) {
        this.alive = value;
        return this;
    }

    FakeVehicleHost localMove(boolean value) {
        this.localMove = value;
        return this;
    }

    /**
     * Whether this host reports the root as standing on something, for every read from now on.
     *
     * <p>Resets the read counter, so a test may set it after the priming step and have the next step's
     * first read be the first scripted one.
     */
    FakeVehicleHost onGround(boolean value) {
        return onGroundPerRead(value);
    }

    /**
     * What to report for the root's support, one answer per {@link #readInto}; the last one repeats.
     *
     * <p>Two answers is the interesting case: a step reads the flag once, at the top, and reads the
     * position again after the move. See the field.
     */
    FakeVehicleHost onGroundPerRead(boolean... answers) {
        if (answers.length == 0) {
            throw new IllegalArgumentException("A host has to answer something about its own support");
        }
        this.onGroundAnswers = answers.clone();
        this.readIntoCount = 0;
        return this;
    }

    /** How many times the root was read, so a test can assert it was read exactly once. */
    int readIntoCount() {
        return this.readIntoCount;
    }

    /** How many times the root's fall distance was forgotten. */
    int fallDistanceClears() {
        return this.fallDistanceClears;
    }

    /**
     * What the root's own physics is about to do to it vertically, from now on.
     *
     * <p>Note that the real thing reports this whatever the root is doing — a grounded root carries the
     * {@code −0.0784} its own landing collision is about to discard — so a test may set it and then
     * assert that a grounded step does not read it.
     */
    FakeVehicleHost verticalVelocity(double blocksPerTick) {
        this.verticalVelocity = blocksPerTick;
        return this;
    }

    /** How many times the pending vertical movement was asked for. */
    int verticalVelocityReads() {
        return this.verticalVelocityReads;
    }

    /** Every launch this host was handed, in order. */
    @NotNull List<Double> launches() {
        return List.copyOf(this.launches);
    }

    FakeVehicleHost clientSteered(boolean value) {
        this.clientSteered = value;
        return this;
    }

    /** Makes every carrier spawn fail, as an unrecognised or refused carrier type does. */
    FakeVehicleHost refuseCarrier(boolean value) {
        this.refuseCarrier = value;
        return this;
    }

    /** Makes every carrier spawned from now on report the rider's client as authoritative. */
    FakeVehicleHost carrierClientSteered(boolean value) {
        this.carrierClientSteered = value;
        return this;
    }

    /** Makes every carrier refuse its mount, as the platform does across a region boundary. */
    FakeVehicleHost carrierRefusesMount(boolean value) {
        this.carrierRefusesMount = value;
        return this;
    }

    /** Makes every carrier spawned from now on have no in-place move, as a server with no adapter. */
    FakeVehicleHost carrierLocalMove(boolean value) {
        this.carrierLocalMove = value;
        return this;
    }

    /** Every carrier this host spawned, in the order they were spawned. */
    @NotNull List<FakeSeatCarrier> carriers() {
        return List.copyOf(this.carriers);
    }

    /** The one carrier, for the common case of a vehicle with a single rider. */
    @NotNull FakeSeatCarrier onlyCarrier() {
        if (this.carriers.size() != 1) {
            throw new IllegalStateException("Expected exactly one carrier but there are "
                    + this.carriers.size());
        }
        return this.carriers.getFirst();
    }

    /** Whether the root's own eject was called, which teardown does defensively. */
    boolean wasEjected() {
        return this.ejected;
    }

    FakeVehicleHost refuseSubmit(boolean value) {
        this.refuseSubmit = value;
        return this;
    }

    FakeVehicleHost refuseSchedule(boolean value) {
        this.refuseSchedule = value;
        return this;
    }

    /**
     * Gives this host a hillside to report: a surface under the vehicle and one in the column ahead.
     *
     * @param under the top face of the surface the vehicle is on
     * @param ahead the top face of the surface one block ahead
     */
    FakeVehicleHost terrain(double under, double ahead) {
        this.terrainKnown = true;
        this.aheadKnown = true;
        this.surfaceY = under;
        this.surfaceYAhead = ahead;
        return this;
    }

    /**
     * Makes the column ahead unreadable, which is what a probe across a region boundary meets.
     *
     * <p>The column under the vehicle is still reported, because the region that owns the vehicle owns
     * the chunk it is in — that half is never refused.
     */
    FakeVehicleHost aheadUnknown() {
        this.aheadKnown = false;
        return this;
    }

    /**
     * Places the scripted column ahead at a distance, with a clearance to its near face.
     *
     * <p>What a real probe works out by walking columns and crossing faces; here it is scripted, so that
     * a test about the climb's duration can say "the step is two blocks off and the box has one and a
     * half to go" without a world. Both default to one column and no clearance at all, which is the
     * reading every test written before the walk existed describes.
     *
     * @param runBlocks       how far along the heading the column ahead is
     * @param clearanceBlocks how far the box may still travel before touching it, or
     *                        {@link TerrainSample#NO_CLEARANCE}
     */
    FakeVehicleHost aheadAt(double runBlocks, double clearanceBlocks) {
        this.aheadRunBlocks = runBlocks;
        this.aheadClearanceBlocks = clearanceBlocks;
        return this;
    }

    /** How many times a terrain probe was asked for, so a test can assert it was not. */
    int probeCount() {
        return this.probeCount;
    }

    /** How far ahead the caller last asked this host to look, in blocks. */
    float lastRunBlocks() {
        return this.lastRunBlocks;
    }

    /** Forgets the count, for a test whose subject is the readings of one stretch of driving. */
    void clearProbeCount() {
        this.probeCount = 0;
    }

    /** The buffer the last probe was handed, for the reuse assertion. See the field. */
    @Nullable TerrainSample lastProbedSample() {
        return this.lastProbed;
    }

    /**
     * Moves the hillside under the vehicle without moving the vehicle.
     *
     * <p>What a player building a ramp under a parked cart looks like from here, and the only way to
     * exercise the one thing the movement deadband cannot notice on its own.
     *
     * @param ahead the new top face of the surface one block ahead
     */
    FakeVehicleHost terrainAhead(double ahead) {
        this.surfaceYAhead = ahead;
        return this;
    }

    FakeVehicleHost at(double newX, double newY, double newZ, float newYaw) {
        this.x = newX;
        this.y = newY;
        this.z = newZ;
        this.yaw = newYaw;
        return this;
    }

    FakeVehicleHost holding(@NotNull RiderIntent newIntent) {
        this.intent = newIntent;
        return this;
    }

    double x() {
        return this.x;
    }

    /** The root's world y, which is the only thing a terrain rise writes. */
    double y() {
        return this.y;
    }

    double z() {
        return this.z;
    }

    float yaw() {
        return this.yaw;
    }

    long period() {
        return this.period;
    }

    int scheduleCount() {
        return this.scheduleCount;
    }

    boolean isTaskAlive() {
        return this.task != null && !this.task.cancelled;
    }

    @NotNull List<String> journal() {
        return List.copyOf(this.journal);
    }

    /**
     * The journal with the carriers' own lines filtered out.
     *
     * <p>For the assertions that are about what was written to the <em>root</em> entity and in which
     * order. A seated vehicle moves its carriers in the same step it moves its root, so an exact-sequence
     * assertion about the root would otherwise have to restate the seating layer's behaviour — and would
     * then fail for the wrong reason every time a seat rule changed. The seat tests assert on the full
     * journal, which is where the interleaving belongs.
     */
    @NotNull List<String> rootJournal() {
        return this.journal.stream().filter(line -> !line.startsWith("carrier")).toList();
    }

    /**
     * The live journal, so a visual can append to the same sequence.
     *
     * <p>One sequence rather than two, because every assertion worth making about a visual is about when
     * it was released relative to what the host was doing.
     */
    @NotNull List<String> sharedJournal() {
        return this.journal;
    }

    void clearJournal() {
        this.journal.clear();
    }

    private static final class FakeTask implements VehicleTask {

        private boolean cancelled;

        @Override
        public void cancel() {
            this.cancelled = true;
        }

        @Override
        public boolean isCancelled() {
            return this.cancelled;
        }
    }
}
