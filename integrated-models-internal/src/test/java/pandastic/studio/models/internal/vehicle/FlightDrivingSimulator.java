package pandastic.studio.models.internal.vehicle;

import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.vehicle.MoveKind;
import pandastic.studio.models.api.vehicle.RiderIntent;
import pandastic.studio.models.api.vehicle.VehicleProfile;
import pandastic.studio.models.api.vehicle.VehicleState;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.IntUnaryOperator;

/**
 * A scripted pilot for the whole flight step, so a test can assert on what flying <em>feels</em> like.
 *
 * <h2>Why a simulator and not twenty assertions about one multiplication</h2>
 * {@link MotorDrivingSimulator}'s argument, and the file that argument is written on records that not one
 * of the four per-step motor suites could see either of the two defects that shipped — because both were
 * about how long a regime lasts rather than about what its rate is. Flight has exactly that shape in three
 * places: a loop is a pitch trace through the seam at ±180°, a dive is an integral of the coupling over
 * however many ticks the dive lasts, and a stall is a regime whose whole interest is how it is left. None
 * of the three is visible from one step, and {@link FlightSolverTest} says so where it stops.
 *
 * <h2>It drives the real stack, through {@link VehicleStepper#plan}</h2>
 * Not {@link FlightSolver#fly} alone. {@code plan} is the whole of a step: the stick translation, the
 * clamped elapsed time, the flight gate, the solver, the rest snap and the move kind — and that last one is
 * the thing a flight test most needs, because a flying step is the first in this project to put a vertical
 * inside a displacement the local-step threshold squares. Driving anything narrower would be a harness that
 * agreed with the layer it was testing and disagreed with the server.
 *
 * <h2>One tick per step, and the aircraft is in the air unless a test says otherwise</h2>
 * {@link MotorDrivingSimulator}'s reason for the first: step-size independence holds within a regime and
 * not across one, so every figure here is a per-tick figure. The second is this harness's own default
 * rather than a claim — an aeroplane is normally flying, and {@link #onGround(boolean)} is there for the
 * two questions about a runway.
 *
 * <p>The terrain sample is never filled, which is the honest reading rather than a shortcut: a flying
 * profile reads no blocks at all, and {@code VehicleImpl.sampleTerrain} returns before the probe for one
 * whose terrain response is inert. The one thing a flying step needs from the world is the platform's own
 * support flag, and that is {@link #onGround(boolean)}.
 */
final class FlightDrivingSimulator {

    /** The elevator, nose down on this airframe: the forward key under ControlScheme.FLIGHT. */
    static final int NOSE_DOWN = RiderIntent.FORWARD_BIT;

    /** The elevator the other way. */
    static final int NOSE_UP = RiderIntent.BACKWARD_BIT;

    /** The aileron, rolling right, which is an increasing yaw because Minecraft measures yaw clockwise. */
    static final int ROLL_RIGHT = RiderIntent.RIGHT_BIT;

    /** The aileron, rolling left. */
    static final int ROLL_LEFT = RiderIntent.LEFT_BIT;

    /** Nothing held: the stick centred, which is the only state the auto-level is read in. */
    static final int CENTRED = 0;

    private final @NotNull VehicleProfile profile;

    private final @NotNull VehicleSettings settings;

    private final @NotNull TerrainSample sample = new TerrainSample();

    private final @NotNull List<Sample> trace = new ArrayList<>();

    private @NotNull VehicleState state = VehicleState.STOPPED;

    private @NotNull TerrainAttitude attitude = TerrainAttitude.LEVEL;

    private double altitude;

    private double travelled;

    private float throttle;

    private boolean offGround = true;

    private float elapsed;

    FlightDrivingSimulator(@NotNull VehicleProfile profile, @NotNull VehicleSettings settings) {
        this.profile = Objects.requireNonNull(profile, "profile");
        this.settings = Objects.requireNonNull(settings, "settings");
    }

    /** The simulator on the aeroplane every claim in this package is about. */
    static @NotNull FlightDrivingSimulator aircraft() {
        return new FlightDrivingSimulator(FlightFixtures.aircraft(), FlightFixtures.settings());
    }

    // ------------------------------------------------------------------ flying

    /** The commanded power, which under this scheme is the throttle and nothing else. */
    void throttle(float demand) {
        this.throttle = demand;
    }

    /** Whether the platform says the root is standing on something. */
    void onGround(boolean grounded) {
        this.offGround = !grounded;
    }

    /** One tick with exactly the keys named. */
    @NotNull Sample step(int bits) {
        return step(bits, 1F);
    }

    /** One step of {@code ticks} elapsed time with exactly the keys named. */
    @NotNull Sample step(int bits, float ticks) {
        final long nanos = (long) ((double) ticks * (double) VehicleStepper.NANOS_PER_TICK);
        final VehicleStepper.Plan plan = VehicleStepper.plan(this.state, RiderIntent.ofBits(bits),
                this.profile, this.settings, nanos, this.attitude, this.sample, true,
                this.throttle, this.offGround, false);

        this.state = plan.move().next();
        this.attitude = plan.terrain().next();
        this.altitude += plan.move().deltaY();
        this.travelled += Math.hypot(plan.move().deltaX(), plan.move().deltaZ());
        this.elapsed += plan.ticks();

        final Sample taken = new Sample(this.trace.size() + 1, this.elapsed, plan.ticks(),
                this.state.heat(), this.state.forwardSpeedBlocksPerTick(), this.state.yawDegrees(),
                plan.terrain().pitchDegrees(), plan.terrain().bankDegrees(),
                this.attitude.stallSinkBlocksPerTick(), this.altitude, this.travelled,
                plan.move().deltaY(), plan.kind());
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

    // ------------------------------------------------------------------ reading the trace

    /** Everything every step published, in order. */
    @NotNull List<Sample> trace() {
        return List.copyOf(this.trace);
    }

    /** The most recent step, or a zeroed sample before the first. */
    @NotNull Sample latest() {
        return this.trace.isEmpty()
                ? new Sample(0, 0F, 0F, 0F, 0F, 0F, 0F, 0F, 0F, 0.0D, 0.0D, 0.0D, MoveKind.NONE)
                : this.trace.get(this.trace.size() - 1);
    }

    /** The state the next step would be advanced from. */
    @NotNull VehicleState state() {
        return this.state;
    }

    /** How this aeroplane flies. */
    @NotNull VehicleProfile profile() {
        return this.profile;
    }

    /** Whether every step so far wrote its displacement in place rather than paying for a teleport. */
    boolean everyStepWasLocal() {
        for (final Sample taken : this.trace) {
            if (taken.kind() != MoveKind.LOCAL) {
                return false;
            }
        }
        return true;
    }

    /**
     * The total pitch travelled over the whole trace, seam-corrected per step.
     *
     * <p>Seam-corrected because that is the question a loop asks: a nose that went from 179° to −177° moved
     * four degrees and not three hundred and fifty-six, and the whole point of wrapping is that the client
     * reads it the same way. The correction is {@code VehicleState.normaliseDegrees} of the difference,
     * which is the same arithmetic {@code MotorDrivingSimulator.totalYawTravelled} applies to a heading.
     */
    float totalPitchTravelled() {
        float total = 0F;
        float last = 0F;
        for (final Sample taken : this.trace) {
            total += VehicleState.normaliseDegrees(taken.pitchDegrees() - last);
            last = taken.pitchDegrees();
        }
        return total;
    }

    /**
     * The largest seam-corrected pitch change between two consecutive steps, in degrees.
     *
     * <p>What continuity means for an angle that wraps: a trace is continuous when no step moved the nose
     * further than its own rate permits, and a seam crossing read naively is the one thing that would make
     * a perfectly continuous trace look like a 356-degree jump. So this is the figure a loop test asserts
     * against the configured rate rather than against the published angles themselves.
     */
    float largestPitchStep() {
        float largest = 0F;
        float last = 0F;
        for (final Sample taken : this.trace) {
            largest = Math.max(largest,
                    Math.abs(VehicleState.normaliseDegrees(taken.pitchDegrees() - last)));
            last = taken.pitchDegrees();
        }
        return largest;
    }

    /**
     * Everything one step published, which is every figure a claim about flying can be measured from.
     *
     * @param tick         which step this was, counted from one
     * @param elapsedTicks the measured ticks summed over the whole run so far
     * @param stepTicks    the measured ticks this step integrated over, after the clamp
     * @param throttleHeat the power setting in force, as the furnace reports it
     * @param airspeed     the commanded speed along the aircraft's own axis, in blocks per tick
     * @param yawDegrees   the heading
     * @param pitchDegrees the attitude, positive being nose down
     * @param bankDegrees  the roll, positive being right side down
     * @param sink         how fast a stalled aeroplane is sinking, in blocks per tick
     * @param altitude     the accumulated vertical displacement since the first step
     * @param travelled    the accumulated horizontal distance since the first step
     * @param climbStep    this step's own vertical displacement, in blocks
     * @param kind         how the displacement had to reach the world
     */
    record Sample(
            int tick,
            float elapsedTicks,
            float stepTicks,
            float throttleHeat,
            float airspeed,
            float yawDegrees,
            float pitchDegrees,
            float bankDegrees,
            float sink,
            double altitude,
            double travelled,
            double climbStep,
            @NotNull MoveKind kind
    ) {
    }
}
