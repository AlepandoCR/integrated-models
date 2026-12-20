package pandastic.studio.models.internal.vehicle;

import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.vehicle.MotorBounds;
import pandastic.studio.models.api.vehicle.MotorResponse;
import pandastic.studio.models.api.vehicle.RiderIntent;
import pandastic.studio.models.api.vehicle.TerrainBounds;
import pandastic.studio.models.api.vehicle.TerrainResponse;
import pandastic.studio.models.api.vehicle.TurnSide;
import pandastic.studio.models.api.vehicle.VehicleBounds;
import pandastic.studio.models.api.vehicle.VehicleKind;
import pandastic.studio.models.api.vehicle.VehicleProfile;
import pandastic.studio.models.api.vehicle.VehicleState;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.IntUnaryOperator;

/**
 * A scripted driver for the whole vehicle step, so a test can assert on what driving <em>feels</em> like.
 *
 * <h2>Why a simulator and not twenty assertions about one multiplication</h2>
 * Every term in the motor is a multiply whose own arithmetic is already pinned by its own suite. What is
 * not pinned anywhere is whether those terms <em>compose</em>: heat raises the top speed while the turn
 * authority falls with speed, the boost injects heat mid-drift, the acceleration pitch divides by a
 * denominator the furnace scales, and the bank divides by a rate that now depends on the speed the heat
 * raised. None of those interactions is visible from one step. They need hundreds of steps with a script
 * on the keys, a trace, and an assertion about the figure a driver would actually notice — a lap time, a
 * cornering radius, a top speed reached.
 *
 * <h2>It drives the real stack, through {@link VehicleStepper#plan}</h2>
 * Not {@code VehicleSolver.advance} alone. {@code plan} is a pure static over nine arguments and it is
 * the whole of a step: the steering translation, the clamped elapsed time, the solver, the rest snap
 * (which is where the furnace was once silently emptied), the move kind, the climb permission and the
 * terrain response. Driving anything narrower would be a harness that agreed with the layer it was
 * testing and disagreed with the server.
 *
 * <h2>One tick per step, deliberately</h2>
 * The build phase established that step-size independence holds only <em>within</em> a regime: braking
 * across zero, or coasting across the drift gate, legitimately give a different answer for one four-tick
 * step than for four one-tick steps, because the solver decides its regime once per step from that step's
 * own inputs — the same discipline {@code driftSide} has. So {@link #step(int)} advances exactly one tick
 * and every figure below is a per-tick figure. {@link #step(int, float)} exists for the tests that are
 * about the clamp itself.
 *
 * <h2>The ground is flat and the host can move in place</h2>
 * So the only pitch a test can see is the acceleration pitch, which is the term the furnace reaches, and
 * no step is ever downgraded to a relocation that would withhold a climb. A test that wants a grade sets
 * the sample itself through {@link #groundAhead(double)}.
 */
final class MotorDrivingSimulator {

    /** Forward and a left steer, which is the corner every lap test takes. */
    static final int THROTTLE = RiderIntent.FORWARD_BIT;

    /** The brake: the opposite key, which is what {@code isBrakingRequest} reads. */
    static final int BRAKE = RiderIntent.BACKWARD_BIT;

    /** Steering right, which is an increasing yaw because Minecraft measures yaw clockwise. */
    static final int RIGHT = RiderIntent.RIGHT_BIT;

    /** Steering left. */
    static final int LEFT = RiderIntent.LEFT_BIT;

    /** The drift key, which does nothing at all without a steering key beside it. */
    static final int DRIFT = RiderIntent.JUMP_BIT;

    /** The boost key. */
    static final int BOOST = RiderIntent.SPRINT_BIT;

    /** Nothing held: coasting. */
    static final int COAST = 0;

    /** The y the whole simulation sits on, so a flat sample is a pair of equal figures. */
    private static final double GROUND_Y = 64.0D;

    private final @NotNull VehicleProfile profile;

    private final @NotNull VehicleSettings settings;

    private final @NotNull TerrainSample sample = new TerrainSample();

    private final @NotNull List<Sample> trace = new ArrayList<>();

    private @NotNull VehicleState state = VehicleState.STOPPED;

    private @NotNull TerrainAttitude attitude = TerrainAttitude.LEVEL;

    private double x;

    private double z;

    private float stokeDemand;

    private float elapsed;

    MotorDrivingSimulator(@NotNull VehicleProfile profile, @NotNull VehicleSettings settings) {
        this.profile = Objects.requireNonNull(profile, "profile");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.sample.set(GROUND_Y, GROUND_Y, true, GROUND_Y);
    }

    /** The simulator on the shipped sled, which is the vehicle every claim here is about. */
    static @NotNull MotorDrivingSimulator sled() {
        return new MotorDrivingSimulator(sledProfile(), sledSettings());
    }

    /** The simulator on the shipped sled with its furnace switched off, as the control case. */
    static @NotNull MotorDrivingSimulator coldSled() {
        return new MotorDrivingSimulator(sledProfile(MotorResponse.NONE), sledSettings());
    }

    // ------------------------------------------------------------------ the shipped sled, mirrored

    /**
     * The server ceilings {@code navicraft}'s {@code SledProfiles.STOCK_BOUNDS} mirrors, verbatim.
     *
     * <p>Stated rather than borrowed from {@link VehicleFixtures}: the point of this file is that the
     * figures are the ones the owner will drive, so a ceiling wide enough for anything would hide a
     * profile that the real server refuses. If {@code vehicle.yml}'s defaults move, this is the one place
     * here that follows.
     */
    static final @NotNull VehicleBounds SLED_BOUNDS = new VehicleBounds(
            0.5F, 0.2F, 9.0F, 2.5F, 2.0F, 0.25F,
            new TerrainBounds(45.0F, 45.0F, 30.0F, 1.5F, 10, 0.02F),
            new MotorBounds(1.15F, 3.0F));

    /**
     * What {@code heat_speed_multiplier} says in the <em>deployed</em> {@code sled_motor.yml}.
     *
     * <h2>This disagrees with {@link #sledFurnace()} and the disagreement is a finding, not a choice</h2>
     * The mirror below carries {@code 1.15}, which is the engine's own {@code heat.maxSpeedMultiplier}
     * default rather than anything the sled's file says; the file on the live server says {@code 1.6},
     * and so does that server's own {@code vehicle.yml} ceiling. The consequence is arithmetic: the
     * sled's peak horizontal is {@code 0.42 × 1.5 × 1.6 = 1.008} blocks a tick on the deployed server and
     * {@code 0.7245} against the mirror.
     *
     * <p>It is <strong>not</strong> corrected in place, and that is measured rather than assumed:
     * changing the two mirrors to {@code 1.6} fails <strong>sixteen</strong> assertions across the four
     * existing motor drive suites, because every figure they pin — ticks to earn a given heat, blocks a
     * furnace is worth, the boost's measured impulse — is a figure at the old multiplier. Retuning those
     * is a separate change with its own owner.
     *
     * <p>So the launch suites take the deployed figure through this constant, which is the one place it
     * appears, and the one place the two numbers are named together.
     */
    static final float SLED_HEAT_SPEED_MULTIPLIER_AS_DEPLOYED = 1.6F;

    /**
     * The ceilings the <em>deployed</em> {@code plugins/integrated-models/vehicle.yml} states.
     *
     * <p>{@link #SLED_BOUNDS} mirrors the engine's compiled defaults, which is what
     * {@code SledProfiles.STOCK_BOUNDS} was written against. This mirrors the file actually on the live
     * server, which differs in three places and in no others: the boost ceiling is {@code 3.0} rather
     * than {@code 2.5}, the heat speed ceiling is {@code 1.6} rather than {@code 1.15}, and
     * {@code terrain.maxLaunchEfficiency} is the permissive {@code 1.0} every build since this one
     * declares. The remaining seven figures are identical, which is why they are restated rather than
     * derived — a bounds object assembled half from one file and half from another would describe a
     * server nobody runs.
     */
    static @NotNull VehicleBounds sledBoundsAsDeployed() {
        return new VehicleBounds(0.5F, 0.2F, 9.0F, 3.0F, 2.0F, 0.25F,
                new TerrainBounds(45.0F, 45.0F, 30.0F, 1.5F, 10, 0.02F, 1.0F),
                new MotorBounds(SLED_HEAT_SPEED_MULTIPLIER_AS_DEPLOYED, 3.0F));
    }

    /**
     * The sled's furnace exactly as {@code sled_motor.yml} ships it.
     *
     * <p>Twenty-two keys in that file; these are the twelve the solver reads. The other ten are the
     * sound, which is the consumer's and reaches no arithmetic here.
     *
     * <p>One of the twelve is stale against the deployed file; see
     * {@link #SLED_HEAT_SPEED_MULTIPLIER_AS_DEPLOYED} for which, by how much and why it is not corrected
     * here.
     */
    static @NotNull MotorResponse sledFurnace() {
        return sledFurnace(1.15F);
    }

    /**
     * The sled's furnace with {@code heat_speed_multiplier} chosen.
     *
     * <p>One builder rather than two, so the other eleven keys cannot drift apart. The parameter exists
     * because the figure is the one term of that file this repository's mirrors and the deployed server
     * disagree about.
     *
     * @param speedMultiplier what a full furnace buys on the top speed
     */
    static @NotNull MotorResponse sledFurnace(float speedMultiplier) {
        return MotorResponse.builder()
                .throttleHeat(0.004F)
                // Shares of the CURRENT heat, not of full scale: the balance review's one structural
                // change. See MotorResponse#coastCoolPerTick and the derivation on the api module's
                // ShippedSledFixture, which mirrors the same two keys.
                .coastCool(0.020F)
                .brakeCool(0.120F)
                .driftHeat(0.006F)
                .boostHeatImpulse(0.35F)
                .boostDuration(30F)
                .boostCooldown(100F)
                .speedMultiplier(speedMultiplier)
                .torqueMultiplier(2.0F)
                .build();
    }

    /** The sled's terrain response exactly as {@code sled.yml} ships it. */
    static @NotNull TerrainResponse sledTerrain() {
        // accelerationPitchDegrees is an explicit zero on the shipped sled: a GROUND vehicle does not
        // pitch from acceleration at all, so the term is unreachable there by kind as well as by value.
        return new TerrainResponse(14F, 30F, 0F, 1F, 4, 0.18F, 28F, 0.38F, 0.22F, 3);
    }

    /** The sled's profile exactly as {@code sled.yml} ships it, furnace included. */
    static @NotNull VehicleProfile sledProfile() {
        return sledProfile(sledFurnace());
    }

    /** The sled's profile with {@code motor} substituted, for the cold control case. */
    static @NotNull VehicleProfile sledProfile(@NotNull MotorResponse motor) {
        return sledProfile(motor, SLED_BOUNDS, sledTerrain());
    }

    /**
     * The sled's chassis with its furnace, its ceilings and its terrain response all chosen.
     *
     * <p>One builder for the twelve chassis keys, so that the launch suites drive the same sled the motor
     * suites do rather than a second mirror of it. The three arguments are exactly the three things that
     * differ between a question about the furnace and a question about a jump: the furnace's own stale
     * multiplier, the ceilings that admit it, and a terrain response carrying the two launch terms.
     *
     * @param motor   the furnace to fit
     * @param bounds  the server ceilings to validate against
     * @param terrain the terrain response to carry
     */
    static @NotNull VehicleProfile sledProfile(
            @NotNull MotorResponse motor,
            @NotNull VehicleBounds bounds,
            @NotNull TerrainResponse terrain
    ) {
        return VehicleProfile.builder(bounds)
                .forwardSpeed(0.42F)
                .reverseSpeed(0.08F)
                .acceleration(0.018F)
                .braking(0.030F)
                .friction(0.02F)
                .turnRate(3.5F)
                .boost(1.5F)
                .driftTurn(1.7F)
                .driftMinSpeed(0.12F)
                .turnAuthority(0.45F)
                .kind(VehicleKind.GROUND)
                .terrain(terrain)
                .motor(motor)
                .build();
    }

    /**
     * The shipped sled's figures on a {@link VehicleKind#BOAT} hull with a snapping blend.
     *
     * <p>Only a kind that {@code pitchesFromAcceleration()} reaches the acceleration-pitch denominator at
     * all, and the shipped sled is {@code GROUND} with an explicit zero there — so the one term the
     * furnace touches in the terrain layer is unreachable on the vehicle this project ships. A boat is the
     * nearest real consumer of it, and keeping every driving figure identical means a pitch measured here
     * is about the denominator rather than about a different vehicle.
     *
     * <p>The blend is exactly one so the published angle <em>is</em> the target. The slope ceiling is zero
     * so the only pitch a test can see is the acceleration one.
     */
    static @NotNull VehicleProfile boatProfile() {
        return VehicleProfile.builder(SLED_BOUNDS)
                .forwardSpeed(0.42F)
                .reverseSpeed(0.08F)
                .acceleration(0.018F)
                .braking(0.030F)
                .friction(0.02F)
                .turnRate(3.5F)
                .boost(1.5F)
                .driftTurn(1.7F)
                .driftMinSpeed(0.12F)
                .turnAuthority(0.45F)
                .kind(VehicleKind.BOAT)
                .terrain(new TerrainResponse(14F, 0F, 30F, 1F, 4, 1F, 28F, 1F, 0F, 0))
                .motor(sledFurnace())
                .build();
    }

    /** The engine's own {@code vehicle.yml} step figures, which is the server the sled drives on. */
    static @NotNull VehicleSettings sledSettings() {
        return new VehicleSettings(SLED_BOUNDS, 1L, 4F, 4F, 0.001F,
                VehicleFixtures.seatSettings());
    }

    // ------------------------------------------------------------------ driving

    /** One tick with exactly the keys named. */
    @NotNull Sample step(int bits) {
        return step(bits, 1F);
    }

    /** One step of {@code ticks} elapsed time with exactly the keys named. */
    @NotNull Sample step(int bits, float ticks) {
        final long nanos = (long) ((double) ticks * (double) VehicleStepper.NANOS_PER_TICK);
        final VehicleStepper.Plan plan = VehicleStepper.plan(this.state, RiderIntent.ofBits(bits),
                this.profile, this.settings, nanos, this.attitude, this.sample, true,
                this.stokeDemand);

        final float turnRateInForce = this.profile.turnRateDegreesPerTick(
                this.state.forwardSpeedBlocksPerTick(), plan.move().next().isDrifting());

        this.state = plan.move().next();
        this.attitude = plan.terrain().next();
        this.x += plan.move().deltaX();
        this.z += plan.move().deltaZ();
        this.elapsed += plan.ticks();

        final Sample taken = new Sample(this.trace.size() + 1, this.elapsed, plan.ticks(),
                this.state.heat(), this.state.heatRatePerTick(), this.state.boostTimerTicks(),
                this.state.forwardSpeedBlocksPerTick(), this.state.yawDegrees(),
                this.state.driftSide(), plan.terrain().bankDegrees(),
                plan.terrain().pitchDegrees(), this.x, this.z,
                Math.hypot(plan.move().deltaX(), plan.move().deltaZ()), turnRateInForce);
        this.trace.add(taken);
        return taken;
    }

    /** {@code steps} ticks with the same keys held throughout. */
    @NotNull Sample run(int steps, int bits) {
        Sample last = latest();
        for (int index = 0; index < steps; index++) {
            last = step(bits);
        }
        return last;
    }

    /** {@code steps} ticks whose keys come from {@code script}, indexed from zero. */
    @NotNull Sample run(int steps, @NotNull IntUnaryOperator script) {
        Sample last = latest();
        for (int index = 0; index < steps; index++) {
            last = step(script.applyAsInt(index));
        }
        return last;
    }

    /** The heat forced to {@code heat} with everything else kept, for probing one factor in isolation. */
    void forceHeat(float heat) {
        this.state = new VehicleState(this.state.forwardSpeedBlocksPerTick(),
                this.state.strafeSpeedBlocksPerTick(), this.state.yawDegrees(),
                this.state.driftSide(), heat, this.state.heatRatePerTick(),
                this.state.boostTimerTicks());
    }

    /** The commanded heat a {@code MANUAL} furnace blends toward, as {@code stokeMotor} would set it. */
    void stoke(float demand) {
        this.stokeDemand = demand;
    }

    /** A grade of {@code rise} blocks over the one-block probe run ahead of the vehicle. */
    void groundAhead(double rise) {
        this.sample.set(GROUND_Y, GROUND_Y, true, GROUND_Y + rise);
    }

    // ------------------------------------------------------------------ reading the trace

    /** Everything every step published, in order. */
    @NotNull List<Sample> trace() {
        return List.copyOf(this.trace);
    }

    /** The most recent step, or a zeroed sample before the first. */
    @NotNull Sample latest() {
        return this.trace.isEmpty()
                ? new Sample(0, 0F, 0F, 0F, 0F, 0F, 0F, 0F, TurnSide.NONE, 0F, 0F, 0.0D, 0.0D, 0.0D,
                        this.profile.turnRateDegreesPerTick(0F, false))
                : this.trace.get(this.trace.size() - 1);
    }

    /** How far the vehicle has travelled on the horizontal plane, summed per step. */
    double distanceTravelled() {
        double total = 0.0D;
        for (final Sample taken : this.trace) {
            total += taken.stepDistance();
        }
        return total;
    }

    /** The highest speed any step published. */
    float peakSpeed() {
        float peak = 0F;
        for (final Sample taken : this.trace) {
            peak = Math.max(peak, taken.forwardSpeed());
        }
        return peak;
    }

    /** The highest heat any step published. */
    float peakHeat() {
        float peak = 0F;
        for (final Sample taken : this.trace) {
            peak = Math.max(peak, taken.heat());
        }
        return peak;
    }

    /** The largest absolute roll any step published. */
    float peakAbsoluteBank() {
        float peak = 0F;
        for (final Sample taken : this.trace) {
            peak = Math.max(peak, Math.abs(taken.bankDegrees()));
        }
        return peak;
    }

    /** The largest absolute pitch any step published. */
    float peakAbsolutePitch() {
        float peak = 0F;
        for (final Sample taken : this.trace) {
            peak = Math.max(peak, Math.abs(taken.pitchDegrees()));
        }
        return peak;
    }

    /** The total heading change over the whole trace, in degrees, seam-corrected per step. */
    float totalYawTravelled() {
        float total = 0F;
        float last = 0F;
        for (final Sample taken : this.trace) {
            total += VehicleState.normaliseDegrees(taken.yawDegrees() - last);
            last = taken.yawDegrees();
        }
        return total;
    }

    /** The state the next step would be advanced from. */
    @NotNull VehicleState state() {
        return this.state;
    }

    /** How this vehicle drives. */
    @NotNull VehicleProfile profile() {
        return this.profile;
    }

    /**
     * The cornering radius a steady turn at this sample implies, in blocks.
     *
     * <p>{@code v / ω} with the rate converted to radians, which is the figure a driver experiences as
     * "how tight a corner can I take". It is the one number that composes the two halves of this probe:
     * heat raises {@code v} and the authority lowers {@code ω}, so a reward that raised the radius would
     * be a reward that made the vehicle unable to corner.
     *
     * @param taken the step to read
     * @return blocks, or {@link Float#POSITIVE_INFINITY} for a vehicle that is not turning
     */
    static double radiusBlocks(@NotNull Sample taken) {
        final double rate = Math.toRadians(Math.abs(taken.turnRateInForce()));
        return rate == 0.0D
                ? Double.POSITIVE_INFINITY
                : Math.abs(taken.forwardSpeed()) / rate;
    }

    /**
     * Everything one step published, which is every figure a claim about feel can be measured from.
     *
     * @param tick            which step this was, counted from one
     * @param elapsedTicks    the measured ticks summed over the whole run so far
     * @param stepTicks       the measured ticks this step integrated over, after the clamp
     * @param heat            the furnace, as a fraction of full scale
     * @param heatRate        the rate the law commanded, before the unit clamp
     * @param boostTimer      positive bursting, negative cooling, zero ready
     * @param forwardSpeed    the commanded speed along the facing, in blocks per tick
     * @param yawDegrees      the heading
     * @param driftSide       the side resolved this step, or {@link TurnSide#NONE}
     * @param bankDegrees     the roll the terrain layer decided
     * @param pitchDegrees    the pitch the terrain layer decided
     * @param x               the accumulated displacement east
     * @param z               the accumulated displacement south
     * @param stepDistance    how far this step moved on the horizontal plane
     * @param turnRateInForce the rate the solver integrated the heading at, which is the bank's own
     *                        denominator and the figure a cornering radius is computed from
     */
    record Sample(
            int tick,
            float elapsedTicks,
            float stepTicks,
            float heat,
            float heatRate,
            float boostTimer,
            float forwardSpeed,
            float yawDegrees,
            @NotNull TurnSide driftSide,
            float bankDegrees,
            float pitchDegrees,
            double x,
            double z,
            double stepDistance,
            float turnRateInForce
    ) {
    }
}
