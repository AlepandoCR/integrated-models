package pandastic.studio.models.internal.vehicle;

import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.vehicle.MotorResponse;
import pandastic.studio.models.api.vehicle.MoveKind;
import pandastic.studio.models.api.vehicle.RiderIntent;
import pandastic.studio.models.api.vehicle.TerrainResponse;
import pandastic.studio.models.api.vehicle.VehicleKind;
import pandastic.studio.models.api.vehicle.VehicleProfile;
import pandastic.studio.models.api.vehicle.VehicleState;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * A scripted ramp, a lip, and the arc the platform flies after it — so a test can assert on an apex, an
 * air time and a range rather than on one step's multiplication.
 *
 * <h2>Why neither existing harness reaches this</h2>
 * {@code VehicleDriveSim} drives {@code VehicleSolver.advance}, which has no vertical axis at all.
 * {@code MotorDrivingSimulator} drives {@code VehicleStepper.plan}, which <em>decides</em> a launch but
 * not the arc — the arc belongs to the platform — and its own stated premise is "the ground is flat and
 * the host can move in place, so no step is ever downgraded", which is the opposite of a flight's.
 *
 * <p>And the figures the owner will judge are integrals over eight to twenty-two ticks. Every per-step
 * test in this area pins one rate; the apex, the air time and the distance are invisible from one step.
 * That is CLAUDE.md's recorded lesson from the two motor defects — <em>"both were about how long a regime
 * lasts rather than about what its rate is"</em> — and a flight is exactly that shape.
 *
 * <h2>Three facts and one loop</h2>
 * <pre>
 * pos += v;  v = (v - gravity) * airDrag
 * </pre>
 * That order is the platform's and it was read rather than assumed.
 * {@code LivingEntity.handleRelativeFrictionAndCalculateMovement} performs
 * {@code move(MoverType.SELF, getDeltaMovement())} at <strong>its own bytecode 22–30</strong>, with the
 * delta already stored; {@code travelInAir} calls it at <strong>45</strong> and only afterwards subtracts
 * {@code getEffectiveGravity()} (<strong>122–128</strong>) and writes the next delta back
 * (<strong>260</strong>). So the first entity tick after a launch displaces the root by exactly the
 * launch, and the apex is {@code 50·v₀ − n·T} rather than {@code 49·v₀}.
 *
 * <p>Both constants are <strong>constructor arguments and never literals</strong>. Production reads
 * neither — nothing in this plugin integrates an arc — so a test that wants a different world passes
 * different numbers, and this is the only place in the repository either one appears. The shipped figures
 * are {@link #EARTH_GRAVITY_BLOCKS_PER_TICK_SQUARED} and {@link #EARTH_AIR_DRAG}, each cited where it is
 * declared.
 *
 * <h2>The geometry is simulated, not injected</h2>
 * The grade a launch is computed from is produced by driving a scripted ramp and then a scripted lip
 * through the real {@link VehicleStepper#plan}, so the carried grade, the run-up, the climb's arming and
 * the climb's cancel are all the production code's own answers. The one thing the harness supplies is the
 * platform's half: the support flag, and the arc.
 *
 * <h2>The one-tick launch lag is modelled, because it is 2.4% of the apex</h2>
 * The step that crosses the lip still reads <em>grounded</em> — our own in-place move clobbers the
 * platform's support flag, so the only honest reading is at the top of a step, and at that point the
 * platform has not yet noticed. The platform's own tick then moves the root by the {@code −0.0784} a
 * grounded tick leaves, finds no support, and sets the flag; the next control step is the first to read
 * it. So an arc starts {@code 0.0784} blocks below the lip with {@code −0.1552} of downward momentum
 * discarded, and {@link #airTicks()} counts that tick as the first of the flight — because the vehicle is
 * off the ground for it.
 */
final class BallisticFlightSim {

    /**
     * The gravity a root entity falls under, in blocks per tick squared.
     *
     * <p>{@code Attributes.<clinit>} bytecode 480–511:
     * {@code new RangedAttribute("attribute.name.gravity", 0.08, -1.0, 1.0)}, syncable, and included in
     * {@code createLivingAttributes()}. A <em>read</em>, not a figure this project chose.
     */
    static final double EARTH_GRAVITY_BLOCKS_PER_TICK_SQUARED = 0.08D;

    /**
     * The share of its vertical speed a falling entity keeps each tick.
     *
     * <p>{@code LivingEntity.travelInAir} bytecode 225–233 computes it as
     * {@code computeModifiedFriction(0.98f, AIR_DRAG_MODIFIER)}, and {@code LivingEntity.getAirDrag()}
     * (bytecode 13–24) is the identical expression. Terminal velocity is therefore
     * {@code 0.08 × 0.98 / 0.02 = −3.92} blocks a tick, which is the figure every seat and every
     * threshold in this layer is sized against.
     */
    static final double EARTH_AIR_DRAG = 0.98D;

    /** The y the ramp's foot sits on, so a sample is a pair of absolute figures. */
    private static final double GROUND_Y = 64.0D;

    /** Forward, which is what a vehicle has to be holding to arrive at a lip with any speed. */
    private static final int THROTTLE = RiderIntent.FORWARD_BIT;

    private final @NotNull VehicleProfile profile;

    private final @NotNull VehicleSettings settings;

    private final double gravity;

    private final double airDrag;

    private final @NotNull TerrainSample sample = new TerrainSample();

    private final @NotNull List<Sample> trace = new ArrayList<>();

    private @NotNull VehicleState state = VehicleState.STOPPED;

    private @NotNull TerrainAttitude attitude = TerrainAttitude.LEVEL;

    /** Height above the lip, which is what an apex is measured in. Negative below it. */
    private double height;

    /** The root's own pending vertical movement, which the platform applies before gravitying it. */
    private double verticalVelocity;

    /** What the platform's support flag says at the top of the next step. */
    private boolean onGround = true;

    /** Whether the vehicle has left the lip, which is what the harness owns rather than the code. */
    private boolean past;

    private double travelled;

    private int airStartTick = -1;

    private int landingTick = -1;

    BallisticFlightSim(
            @NotNull VehicleProfile profile,
            @NotNull VehicleSettings settings,
            double gravity,
            double airDrag
    ) {
        this.profile = Objects.requireNonNull(profile, "profile");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.gravity = gravity;
        this.airDrag = airDrag;
        flat();
    }

    // ------------------------------------------------------------------ the sled

    /**
     * The shipped sled on the deployed server, with the launch terms navicraft is being handed.
     *
     * <p>{@code launch_efficiency: 1.0} and {@code launch_grade_blend_per_tick: 0.35} are the two lines
     * {@code sled.yml} gains, and the rest of the response is that file verbatim. The furnace carries the
     * deployed {@code heat_speed_multiplier}; see
     * {@link MotorDrivingSimulator#SLED_HEAT_SPEED_MULTIPLIER_AS_DEPLOYED} for why that is a constant of
     * its own rather than the one the motor suites use.
     *
     * @param gradeBlend the run-up rate, so a test can drive both the recommended figure and the
     *                   pass-through default the ten-argument compatibility form would supply
     */
    static @NotNull BallisticFlightSim sled(float gradeBlend) {
        return sled(1F, gradeBlend);
    }

    /**
     * The shipped sled with a chosen launch efficiency.
     *
     * @param efficiency the share of its own speed it redirects upward; {@code 0F} is the fleet as it
     *                   stands today and is what a bit-identical control case is driven with
     * @param gradeBlend the run-up rate
     */
    static @NotNull BallisticFlightSim sled(float efficiency, float gradeBlend) {
        final TerrainResponse terrain = new TerrainResponse(14F, 30F, 0F, 1.5F, 4, 0.18F,
                28F, 0.38F, 0.22F, 3, efficiency, gradeBlend);
        final MotorResponse furnace = MotorDrivingSimulator.sledFurnace(
                MotorDrivingSimulator.SLED_HEAT_SPEED_MULTIPLIER_AS_DEPLOYED);
        return new BallisticFlightSim(
                MotorDrivingSimulator.sledProfile(furnace,
                        MotorDrivingSimulator.sledBoundsAsDeployed(), terrain),
                sledSettings(),
                EARTH_GRAVITY_BLOCKS_PER_TICK_SQUARED,
                EARTH_AIR_DRAG);
    }

    /**
     * A vehicle whose own ceilings are the operator's, for the worst launch {@code vehicle.yml} admits.
     *
     * <p>Not the sled: the question this answers is "what does the file permit", so every speed term is
     * the ceiling rather than the sled's own. The deployed figures are a top speed of half a block a
     * tick, a boost of three and a heat multiplier of 1.6, which is 2.4 blocks a tick flat out.
     *
     * @param gradeBlend the run-up rate, which has to be below one or the lip's own zero reading erases
     *                   the grade before the launch step can spend it; see {@code LaunchArcDriveTest}
     */
    static @NotNull BallisticFlightSim atTheOperatorsCeiling(float gradeBlend) {
        final TerrainResponse terrain = new TerrainResponse(14F, 30F, 0F, 1.5F, 4, 0.18F,
                28F, 0.38F, 0.22F, 3, 1F, gradeBlend);
        final MotorResponse furnace = MotorDrivingSimulator.sledFurnace(
                MotorDrivingSimulator.SLED_HEAT_SPEED_MULTIPLIER_AS_DEPLOYED);
        final VehicleProfile fastest = VehicleProfile.builder(
                        MotorDrivingSimulator.sledBoundsAsDeployed())
                .forwardSpeed(0.5F)
                .reverseSpeed(0.2F)
                // A tenth rather than the ceiling, because the ACCELERATION ceiling is checked against
                // the product with the furnace's torque multiplier: at 0.2 with a doubling furnace the
                // profile is refused by name, which is a bound that has nothing to do with the launch.
                .acceleration(0.1F)
                .braking(0.2F)
                .friction(0.02F)
                .turnRate(3.5F)
                .boost(3F)
                .driftTurn(1.7F)
                .driftMinSpeed(0.12F)
                .turnAuthority(0.45F)
                .kind(VehicleKind.GROUND)
                .terrain(terrain)
                .motor(furnace)
                .build();
        return new BallisticFlightSim(fastest, sledSettings(),
                EARTH_GRAVITY_BLOCKS_PER_TICK_SQUARED, EARTH_AIR_DRAG);
    }

    /**
     * The deployed {@code vehicle.yml}'s own step figures, which is the server these arcs happen on.
     *
     * <p>A four-tick clamp, a four-block local-step threshold and a thousandth-of-a-block rest speed, all
     * read from the live file. The local-step figure is the one that matters here: it is the threshold a
     * flight must never be judged against, and asserting that no step of any arc is a teleport is only
     * meaningful against the real number.
     */
    static @NotNull VehicleSettings sledSettings() {
        return new VehicleSettings(MotorDrivingSimulator.sledBoundsAsDeployed(), 1L, 4F, 4F, 0.001F,
                VehicleFixtures.seatSettings());
    }

    // ------------------------------------------------------------------ the arc, without the pipeline

    /**
     * The arc a launch of {@code launch} flies, by the platform's own recurrence and nothing else.
     *
     * <h2>Why this exists beside the geometric harness rather than instead of it</h2>
     * Two different questions, and only one of them can be answered by driving a ramp. <em>"Does a launch
     * of v₀ reach the apex, the air time and the range the requirement describes"</em> is arithmetic over
     * the platform's recurrence and belongs here; <em>"does the pipeline present the launch expression
     * with the grade it is supposed to"</em> is the geometric harness's and is a question about the grade
     * carry. Collapsing the two would mean a run-up defect and an arc defect failed the same assertion.
     *
     * <p>The same one-tick lag, the same order, the same two constants as arguments. The landing is
     * detected from the step the launch is applied on, exactly as {@link #flyUntil} detects it.
     *
     * @param launch      the upward speed written into the root, in blocks per tick
     * @param gravity     blocks per tick squared, {@link #EARTH_GRAVITY_BLOCKS_PER_TICK_SQUARED} here
     * @param airDrag     the share of vertical speed kept per tick, {@link #EARTH_AIR_DRAG} here
     * @param dropBlocks  how far below the launch height the ground is
     * @param speed       the horizontal speed, which the airborne hold keeps for the whole flight
     * @return the apex above the launch height, the air time in ticks, and the horizontal range
     */
    static @NotNull Arc arcFrom(
            double launch,
            double gravity,
            double airDrag,
            double dropBlocks,
            double speed
    ) {
        // The lag tick: the platform spends the one tick of gravity a grounded tick left pending, which
        // is what puts the start of every arc below the lip.
        double height = -(gravity * airDrag);
        double apex = height;
        double velocity = launch;
        int ticks = 1;
        for (int step = 0; step < 10_000; step++) {
            height += velocity;
            velocity = (velocity - gravity) * airDrag;
            ticks++;
            apex = Math.max(apex, height);
            if (height <= -dropBlocks) {
                return new Arc(apex, ticks, (double) ticks * speed);
            }
        }
        throw new IllegalStateException("The arc did not come back down");
    }

    /**
     * One arc, measured.
     *
     * @param apexBlocks     the highest the vehicle got above the launch height
     * @param airTicks       how long it was off the ground, counting the lag tick
     * @param distanceBlocks how far it travelled horizontally in that time
     */
    record Arc(double apexBlocks, int airTicks, double distanceBlocks) {
    }

    // ------------------------------------------------------------------ the geometry

    /** Points the probe at a ramp rising {@code rise} blocks over the column ahead. */
    void ramp(double rise) {
        this.sample.set(GROUND_Y, GROUND_Y, true, GROUND_Y + rise);
    }

    /** Points the probe at flat ground, which is what makes a vehicle forget a ramp. */
    void flat() {
        this.sample.set(GROUND_Y, GROUND_Y, true, GROUND_Y);
    }

    /**
     * Points the probe at the lip: supported underneath, nothing at all in the column ahead.
     *
     * <p>Which is what {@code TerrainSample.rise()} answers exactly {@code 0} for, and therefore why the
     * launch has to read a carried grade rather than this reading.
     */
    void lip() {
        this.sample.set(GROUND_Y, GROUND_Y, true, TerrainSample.NO_SURFACE);
    }

    // ------------------------------------------------------------------ driving

    /** {@code ticks} grounded steps up a ramp of {@code rise} per column, holding the throttle. */
    void climbRamp(double rise, int ticks) {
        ramp(rise);
        for (int tick = 0; tick < ticks; tick++) {
            step(THROTTLE);
        }
    }

    /** {@code ticks} grounded steps on the flat, holding the throttle. */
    void runFlat(int ticks) {
        flat();
        for (int tick = 0; tick < ticks; tick++) {
            step(THROTTLE);
        }
    }

    /**
     * Drives off the lip and flies until the vehicle is {@code dropBlocks} below it.
     *
     * <p>The lag tick is the first of these and is the step that crosses the lip: it still reads grounded,
     * because the platform has not noticed yet, and the platform's own tick inside it is what sets the
     * flag. Every step after it reads airborne.
     *
     * <h2>The landing is detected from the first airborne control step, never from the lag tick</h2>
     * On the lag tick the vehicle is already {@code 0.0784} blocks below the lip and descending, so a
     * naive "at or below the target height" test would end every arc before its launch was written. From
     * the next step onward the question is honest, because by then the launch either happened or did not.
     * For a vehicle that <em>cannot</em> launch this makes the air time to the launch height two ticks
     * rather than one, which is a measurement convention and not a figure anything depends on; the figure
     * that matters — the air time to ground two blocks below — is unaffected and is seven ticks either way.
     *
     * @param dropBlocks how far below the lip the ground is; {@code 0} measures to the launch height
     * @param bits       the keys held throughout, so a test can assert the retention is key-independent
     * @param ceiling    the most ticks to fly before giving up, so a broken arc fails rather than hangs
     */
    void flyUntil(double dropBlocks, int bits, int ceiling) {
        flyUntil(dropBlocks, bits, bits, ceiling);
    }

    /**
     * The same, with the keys on the lag tick chosen separately from the keys in the air.
     *
     * <p>Which is what isolates the hold from the take-off speed. The lag tick is a <em>grounded</em>
     * control step, so {@code approach} runs on it and a released throttle costs one tick of friction
     * there — the retention is of the speed the vehicle <strong>left with</strong>, and the step it left
     * on is still the ground's. Holding the throttle through the lag tick and releasing it afterwards is
     * therefore the only way to ask "does the flight itself cost anything" rather than "does the last
     * grounded tick".
     *
     * @param dropBlocks how far below the lip the ground is
     * @param lagBits    the keys held on the step that crosses the lip, which is still a grounded one
     * @param airBits    the keys held for every step of the flight
     * @param ceiling    the most ticks to fly before giving up
     */
    void flyUntil(double dropBlocks, int lagBits, int airBits, int ceiling) {
        lip();
        this.past = true;
        final int first = this.trace.size() + 1;
        for (int tick = 0; tick < ceiling; tick++) {
            step(tick == 0 ? lagBits : airBits);
            if (this.trace.size() > first && this.height <= -dropBlocks) {
                this.landingTick = this.trace.size();
                return;
            }
        }
        throw new IllegalStateException("The arc did not land within " + ceiling + " ticks");
    }

    /**
     * One step: the control step first, then the platform's own tick.
     *
     * <p>That order is the one the server runs — Folia dispatches the entity schedulers before
     * {@code tickChildren} — and it is what makes the support flag read at the top of a control step the
     * answer the platform's previous vertical move left behind.
     */
    @NotNull Sample step(int bits) {
        final boolean offGround = !this.onGround;
        final VehicleStepper.Plan plan = VehicleStepper.plan(this.state, RiderIntent.ofBits(bits),
                this.profile, this.settings, VehicleStepper.NANOS_PER_TICK, this.attitude,
                this.sample, true, 0F, offGround);

        this.state = plan.move().next();
        this.attitude = plan.terrain().next();

        final double launch = plan.terrain().launchSpeedBlocksPerTick();
        if (plan.terrain().hasLaunch()) {
            // VehicleImpl writes this through host.launchVertical AFTER its own in-place move, so the
            // pending vertical is REPLACED rather than added to. The downward momentum the platform had
            // accumulated is discarded, which is the one cost of the one-tick lag.
            this.verticalVelocity = launch;
        }

        final double stepDistance = Math.hypot(plan.move().deltaX(), plan.move().deltaZ());
        this.travelled += stepDistance;

        // Then the platform's own tick. The move happens with the INCOMING delta and gravity is applied
        // to it afterwards; see the class note for the bytecode.
        if (this.past) {
            this.height += this.verticalVelocity;
            this.verticalVelocity = (this.verticalVelocity - this.gravity) * this.airDrag;
            // And the support flag, which the platform writes from its own vertical move: once the
            // vehicle is past the lip it finds nothing beneath it.
            this.onGround = false;
            if (this.airStartTick < 0) {
                this.airStartTick = this.trace.size() + 1;
            }
        } else {
            // A grounded tick. The platform's own vertical move is blocked by the ground, restituted to
            // zero — bounciness is 0.0 on every entity — and then gravitied, so what stands in the delta
            // at the end of every grounded tick is exactly one tick of gravity. That figure is what the
            // lag tick spends, and it is why an arc starts 0.0784 blocks below the lip.
            this.verticalVelocity = (0.0D - this.gravity) * this.airDrag;
            this.onGround = true;
        }

        final Sample taken = new Sample(this.trace.size() + 1, this.height, this.verticalVelocity,
                launch, this.state.forwardSpeedBlocksPerTick(), this.state.heat(),
                this.attitude.ascendingGrade(), stepDistance, this.travelled, plan.kind(),
                offGround, plan.move().deltaY());
        this.trace.add(taken);
        return taken;
    }

    /** Holds the throttle and the boost for {@code ticks}, which is how a furnace is filled. */
    void runHot(int ticks) {
        flat();
        for (int tick = 0; tick < ticks; tick++) {
            step(THROTTLE | RiderIntent.SPRINT_BIT);
        }
    }

    /** Forces the heat, for a test about what a full furnace buys rather than about earning one. */
    void forceHeat(float heat) {
        this.state = new VehicleState(this.state.forwardSpeedBlocksPerTick(),
                this.state.strafeSpeedBlocksPerTick(), this.state.yawDegrees(),
                this.state.driftSide(), heat, this.state.heatRatePerTick(),
                this.state.boostTimerTicks());
    }

    /**
     * Forces the speed the vehicle arrives at the lip with.
     *
     * <h2>Why an arc is driven at a given speed rather than at an earned one</h2>
     * The arc is a function of two numbers — the speed at the lip and the grade — and <em>earning</em> a
     * speed is a question a different harness already answers: {@code MotorRewardDriveTest} owns "what
     * does a full furnace buy" and {@code MotorBoostDriveTest} owns the burst. Driving the arc from an
     * earned speed would make every figure here also a figure about the motor, so a retune of the
     * furnace would fail an assertion about a jump.
     *
     * <p>The forced value survives, which is the property that makes this honest rather than convenient:
     * the airborne steps <strong>carry</strong> the speed by construction, and on the one grounded step
     * of a flight — the lag tick — {@code approach} is a fixed point whenever the forced speed is the
     * target the held keys and the forced heat ask for. The drive suites pick the three ladder speeds so
     * that it is, and assert the speed actually measured at the lip rather than assuming it.
     *
     * @param speed the forward speed to arrive with, which the profile's own envelope still clamps
     */
    void forceSpeed(float speed) {
        this.state = new VehicleState(speed, this.state.strafeSpeedBlocksPerTick(),
                this.state.yawDegrees(), this.state.driftSide(), this.state.heat(),
                this.state.heatRatePerTick(), this.state.boostTimerTicks());
    }

    // ------------------------------------------------------------------ reading the arc

    /** Everything every step published, in order. */
    @NotNull List<Sample> trace() {
        return List.copyOf(this.trace);
    }

    /** The most recent step. */
    @NotNull Sample latest() {
        if (this.trace.isEmpty()) {
            throw new IllegalStateException("Nothing has been stepped");
        }
        return this.trace.getLast();
    }

    /** The launch the one step that produced one decided, or zero. */
    double launchSpeed() {
        for (final Sample taken : this.trace) {
            if (taken.launch() != 0.0D) {
                return taken.launch();
            }
        }
        return 0.0D;
    }

    /** How many steps produced a launch, which must never be more than one per flight. */
    int launchCount() {
        int count = 0;
        for (final Sample taken : this.trace) {
            if (taken.launch() != 0.0D) {
                count++;
            }
        }
        return count;
    }

    /**
     * The highest the vehicle got above the lip during the flight, in blocks.
     *
     * <p>Over the airborne phase only. The grounded steps up the ramp all report a height of zero —
     * this measurement is relative to the lip and the ramp is not part of the arc — so including them
     * would floor every apex at zero and make a flight that never regains its launch height
     * indistinguishable from one that exactly does.
     */
    double apexBlocks() {
        if (this.airStartTick < 1) {
            return 0.0D;
        }
        double peak = Double.NEGATIVE_INFINITY;
        for (int tick = this.airStartTick; tick <= this.trace.size(); tick++) {
            peak = Math.max(peak, this.trace.get(tick - 1).height());
        }
        return peak;
    }

    /**
     * How long the flight lasted, in ticks, counting the lag tick.
     *
     * <p>The lag tick is part of the flight because the vehicle is off the ground for it, even though the
     * control step that ran inside it still believed otherwise.
     */
    int airTicks() {
        if (this.airStartTick < 0) {
            return 0;
        }
        final int end = this.landingTick < 0 ? this.trace.size() : this.landingTick;
        return end - this.airStartTick + 1;
    }

    /** How far the vehicle travelled horizontally during the flight, in blocks. */
    double flightDistanceBlocks() {
        if (this.airStartTick < 0) {
            return 0.0D;
        }
        final int end = this.landingTick < 0 ? this.trace.size() : this.landingTick;
        double total = 0.0D;
        for (int tick = this.airStartTick; tick <= end; tick++) {
            total += this.trace.get(tick - 1).stepDistance();
        }
        return total;
    }

    /**
     * The speed the lag tick published, which is the speed the launch step comes in with and holds.
     *
     * <p>Read off the lag tick rather than off the step before it, because that is the state the launch
     * step is advanced from and the airborne hold then carries it unchanged — so this is the figure
     * {@code E · speed · sinθ} is actually computed against.
     */
    float speedAtTheLip() {
        return this.airStartTick < 1 ? 0F : this.trace.get(this.airStartTick - 1).forwardSpeed();
    }

    /** The grade the lag tick carried forward, which is what the launch step reads. */
    float gradeAtTheLip() {
        return this.airStartTick < 1 ? 0F : this.trace.get(this.airStartTick - 1).grade();
    }

    /** How this vehicle drives, so a test can ask the published method for the figure it expects. */
    @NotNull VehicleProfile profile() {
        return this.profile;
    }

    /** The state the next step would be advanced from. */
    @NotNull VehicleState state() {
        return this.state;
    }

    /**
     * One step of an arc.
     *
     * @param tick             which step this was, counted from one
     * @param height           how far above the lip the vehicle is, in blocks
     * @param verticalVelocity what the platform will apply on its next tick, in blocks per tick
     * @param launch           what this step wrote into the root's own movement, or zero
     * @param forwardSpeed     the commanded speed along the facing
     * @param heat             the furnace, as a fraction of full scale
     * @param grade            the grade the vehicle now believes it is climbing
     * @param stepDistance     how far this step moved on the horizontal plane
     * @param travelled        how far it has moved in total
     * @param kind             how the displacement had to reach the world; never TELEPORT in a sound arc
     * @param offGround        what the control step was told about the root's support
     * @param deltaY           the move's own vertical, which must be a climb's rise or nothing
     */
    record Sample(
            int tick,
            double height,
            double verticalVelocity,
            double launch,
            float forwardSpeed,
            float heat,
            float grade,
            double stepDistance,
            double travelled,
            @NotNull MoveKind kind,
            boolean offGround,
            double deltaY
    ) {
    }
}
