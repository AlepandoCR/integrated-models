package pandastic.studio.models.api.vehicle;

import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;
import java.util.function.IntFunction;

/**
 * A scripted driving simulation over {@link VehicleSolver#advance}, for the tests that have to measure a
 * <em>behaviour</em> rather than pin a formula.
 *
 * <h2>Why this exists beside the unit tests, rather than instead of them</h2>
 * A test asserting that {@link VehicleProfile#turnRateDegreesPerTick(float, boolean)} returns
 * {@code base x authority} proves the multiplication happened. It proves nothing about whether a driver
 * can get round a corner, because what a driver experiences is the <strong>radius</strong> of the path
 * the vehicle actually traces — a quantity that depends on the yaw rate, the speed, the acceleration
 * that produced that speed, and the order the solver integrates them in. The same is true of every claim
 * the motor was asked for: <em>"frenar reduce drásticamente el calor a comparación de simplemente dejar de
 * acelerar"</em> is a statement about two laps of driving, and its truth depends on how long each regime
 * lasts as much as on its rate. A rate six times larger that is reachable for a tenth as long is not six
 * times anything, and that is exactly the defect this harness found. The only honest way to measure either
 * is to drive it and measure it, which is what this does.
 *
 * <h2>One harness, and what it is</h2>
 * It is the pure solver, stepped. {@link #drive} accumulates {@link VehicleMove}'s displacement into a
 * position, carries {@link VehicleMove#next()} into the following step, and records everything a rider
 * would notice: the heat, the published rate, the speed, the heading, the ground covered.
 *
 * <p>It is deliberately <strong>not</strong> the stepper: there is no terrain response, no
 * {@link MoveKind} refusal and no relocation guard, because all three live in the internal module and none
 * of them can change a heading. A measurement taken here is therefore the motion the solver asked for,
 * which is the thing under test; a figure that only survives because the stepper clipped it is not a
 * figure about the solver. {@code MotorDrivingSimulator}, in the internal module, is the same idea over
 * {@code VehicleStepper.plan} and is where a question that needs the terrain layer belongs.
 *
 * <h2>The one piece of the stepper that is modelled, and why it is not optional</h2>
 * The rest snap. {@code VehicleStepper.settle} replaces a coasting vehicle's state with
 * {@link VehicleState#atRest()} once its speed falls under the operator's rest threshold — and that is the
 * <em>only</em> producer of an exactly zero speed, which is the boundary
 * {@link VehicleSolver#isBrakingRequest(float, float)} asks about with {@code speed != 0F}. A harness
 * without it would let the friction tail decay for ever and would never visit the boundary at all. It is
 * reproduced exactly, including that a snapping step contributes no displacement, and the threshold is
 * {@link ShippedSledFixture#REST_SPEED} so the boundary visited here is the one a shipped server visits.
 *
 * <h2>The regime caveat, which is not a bug</h2>
 * The solver decides its regime once per step from that step's own inputs — braking across zero, or
 * coasting across the drift gate, legitimately answer differently for one four-tick step than for four
 * one-tick steps. So {@link #drive} takes the tick count per step explicitly and every measurement states
 * the one it was taken at. One tick per step is the honest default: it is what a vehicle on an unloaded
 * server gets, and it is what every comparison below is driven at.
 */
final class VehicleDriveSim {

    private VehicleDriveSim() {
    }

    // ------------------------------------------------------------------ what the rider is holding

    /** W held, nothing else. */
    static @NotNull VehicleSteering fullThrottle() {
        return new VehicleSteering(1F, 0F, 0F, false, false);
    }

    /** Nothing held: lifting off, and coasting on friction alone. */
    static @NotNull VehicleSteering coasting() {
        return VehicleSteering.NEUTRAL;
    }

    /**
     * S held, which is the brake <em>and</em> the reverse key, because there is only one of them.
     *
     * <p>Named for the key rather than for either meaning on purpose. The heat law reads this one input
     * as a brake request while the vehicle is still travelling the way the rider is not asking for, and
     * as a request for reverse power otherwise — and the fact that one held key crosses between those two
     * meanings at a standstill is the whole of what {@code VehicleSolver.automaticHeatRate} documents.
     */
    static @NotNull VehicleSteering astern() {
        return new VehicleSteering(-1F, 0F, 0F, false, false);
    }

    /** The sprint key alone, which is what a rider coasting into a corner exit holds. */
    static @NotNull VehicleSteering boosting() {
        return new VehicleSteering(0F, 0F, 0F, true, false);
    }

    /** W held with the sprint key down. */
    static @NotNull VehicleSteering fullThrottleBoosting() {
        return new VehicleSteering(1F, 0F, 0F, true, false);
    }

    /** The steering hard over with no throttle: a corner taken off the power. */
    static @NotNull VehicleSteering turning() {
        return new VehicleSteering(0F, 0F, 1F, false, false);
    }

    /** W held with the steering hard over, which is an ordinary (non-drifting) corner. */
    static @NotNull VehicleSteering fullThrottleTurning() {
        return new VehicleSteering(1F, 0F, 1F, false, false);
    }

    /** W held, steering hard over, jump down: the drift. */
    static @NotNull VehicleSteering fullThrottleDrifting() {
        return new VehicleSteering(1F, 0F, 1F, false, true);
    }

    /** Steering and jump with the throttle released: a drift coasting. */
    static @NotNull VehicleSteering coastingDrifting() {
        return new VehicleSteering(0F, 0F, 1F, false, true);
    }

    /** S, steering and jump: a brake taken through a drift. */
    static @NotNull VehicleSteering asternDrifting() {
        return new VehicleSteering(-1F, 0F, 1F, false, true);
    }

    /** The steering a rider holding exactly {@code bits} asks a turning vehicle for. */
    static @NotNull VehicleSteering turning(int bits) {
        return VehicleSteering.of(RiderIntent.ofBits(bits), ControlScheme.TURNING);
    }

    /**
     * A steering with a fractional throttle and a full turn to the right.
     *
     * <p>{@link VehicleSteering} declares its throttle as a unit axis and only documents {@code -1},
     * {@code 0} and {@code +1} as what the key translation produces <em>today</em>; the record itself
     * accepts anything in {@code [-1, 1]} and the solver scales the target by it. That is what makes a
     * <em>steady</em> speed sweep possible at all: a fractional throttle is the only way to hold a
     * vehicle at a chosen fraction of its top speed with the real solver and no injected speed, and the
     * alternative — seeding a state at the speed and reading the first step — measures a transient and a
     * one-step authority lag instead of a circle.
     *
     * <p>The turn is {@code +1}, which is the sign {@code VehicleSteering.of} gives for the right key.
     * Which side it names cannot change a radius, so nothing asserts on it.
     *
     * @param throttle the share of full throttle, in {@code [-1, 1]}
     * @return the steering
     */
    static @NotNull VehicleSteering throttleAndTurn(float throttle) {
        return new VehicleSteering(throttle, 0F, 1F, false, false);
    }

    // ------------------------------------------------------------------ scripts

    /** The same keys for the whole run. */
    static @NotNull IntFunction<VehicleSteering> holding(@NotNull VehicleSteering steering) {
        return index -> steering;
    }

    /**
     * {@code onSteps} steps of one steering followed by {@code offSteps} of another, repeating.
     *
     * <p>The pattern a lap is: a straight on the throttle, a corner off it. The phase is measured from
     * the start of the run, so a run shorter than one cycle sees only the first leg.
     *
     * @param on       what is held for the first leg
     * @param onSteps  how long that leg lasts
     * @param off      what is held for the second leg
     * @param offSteps how long that one lasts
     * @return the alternating script
     */
    static @NotNull IntFunction<VehicleSteering> alternating(
            @NotNull VehicleSteering on,
            int onSteps,
            @NotNull VehicleSteering off,
            int offSteps
    ) {
        if (onSteps < 0 || offSteps < 0 || onSteps + offSteps == 0) {
            throw new IllegalArgumentException("A cycle needs a positive length");
        }
        final int period = onSteps + offSteps;
        return index -> Math.floorMod(index, period) < onSteps ? on : off;
    }

    // ------------------------------------------------------------------ starting conditions

    /** A state at {@code heat} with everything else cold and stopped. */
    static @NotNull VehicleState parkedAtHeat(float heat) {
        return new VehicleState(0F, 0F, 0F, TurnSide.NONE, heat, 0F, 0F);
    }

    /** A state travelling at {@code speed} with the furnace at {@code heat}. */
    static @NotNull VehicleState rollingAt(float speed, float heat) {
        return new VehicleState(speed, 0F, 0F, TurnSide.NONE, heat, 0F, 0F);
    }

    // ------------------------------------------------------------------ one recorded step

    /**
     * One step of a simulation, after it was taken.
     *
     * @param index              which step this was, counting from zero
     * @param elapsedTicks       the tick count handed to the solver
     * @param steering           what the script asked for
     * @param before             the state the step opened with
     * @param after              the state it published, after the rest snap
     * @param x                  the position after the step, in blocks
     * @param z                  the position after the step, in blocks
     * @param stepDistanceBlocks how far the vehicle moved on this step, horizontally
     * @param yawDeltaDegrees    how far the heading turned, normalised across the seam
     */
    record Step(
            int index,
            float elapsedTicks,
            @NotNull VehicleSteering steering,
            @NotNull VehicleState before,
            @NotNull VehicleState after,
            double x,
            double z,
            double stepDistanceBlocks,
            float yawDeltaDegrees
    ) {

        /**
         * The radius of the circle this one step's arc lies on, in blocks.
         *
         * <p>The osculating radius — the instantaneous figure a driver experiences at this moment,
         * computed from the chord and the turned angle rather than from the profile. A step that turned
         * nothing is a straight line, whose radius is infinite.
         *
         * @return blocks, or {@link Double#POSITIVE_INFINITY} for a straight step
         */
        double radiusBlocks() {
            if (this.yawDeltaDegrees == 0F) {
                return Double.POSITIVE_INFINITY;
            }
            return this.stepDistanceBlocks / Math.abs(Math.toRadians(this.yawDeltaDegrees));
        }

        /** The speed the step opened with, which is the one the turn rate was chosen from. */
        float incomingSpeed() {
            return this.before.forwardSpeedBlocksPerTick();
        }

        /** The heat the step published, as a fraction of full scale. */
        float heat() {
            return this.after.heat();
        }

        /** The speed the step published, in blocks per tick. */
        float speed() {
            return this.after.forwardSpeedBlocksPerTick();
        }

        /** The rate the motor law commanded on this step, in fractions of full scale per tick. */
        float heatRatePerTick() {
            return this.after.heatRatePerTick();
        }
    }

    // ------------------------------------------------------------------ what a run recorded

    /**
     * Everything a run recorded, and the measurements taken off it.
     *
     * @param initial the state the run started from, which is the sample before step zero
     * @param steps   every step, in order
     */
    record Trace(@NotNull VehicleState initial, @NotNull List<Step> steps) {

        /** How many steps ran. */
        int size() {
            return this.steps.size();
        }

        /** The step at {@code index}. */
        @NotNull Step step(int index) {
            return this.steps.get(index);
        }

        /** The last step taken. */
        @NotNull Step last() {
            return this.steps.get(this.steps.size() - 1);
        }

        /** The state the run ended in. */
        @NotNull VehicleState finalState() {
            return last().after();
        }

        /** Ticks elapsed by the end of step {@code index}. */
        float ticksAt(int index) {
            float ticks = 0F;
            for (int step = 0; step <= index; step++) {
                ticks += this.steps.get(step).elapsedTicks();
            }
            return ticks;
        }

        /** Ticks the whole run covered. */
        float ticks() {
            return ticksAt(this.steps.size() - 1);
        }

        /** How far the heading swept over {@code [from, to)}, signed, in degrees. */
        double sweptDegrees(int from, int to) {
            double swept = 0.0D;
            for (int index = from; index < to; index++) {
                swept += this.steps.get(index).yawDeltaDegrees();
            }
            return swept;
        }

        /** How far the vehicle travelled over {@code [from, to)}, horizontally, in blocks. */
        double pathLengthBlocks(int from, int to) {
            double length = 0.0D;
            for (int index = from; index < to; index++) {
                length += this.steps.get(index).stepDistanceBlocks();
            }
            return length;
        }

        /** Horizontal blocks covered over the whole run. */
        double distanceBlocks() {
            return pathLengthBlocks(0, this.steps.size());
        }

        /** Horizontal blocks covered in the first {@code ticks} of the run. */
        double distanceAfterTicks(float ticks) {
            for (int index = 0; index < this.steps.size(); index++) {
                if (ticksAt(index) >= ticks) {
                    return pathLengthBlocks(0, index + 1);
                }
            }
            return distanceBlocks();
        }

        /** The highest heat at any sample, the starting state included. */
        float peakHeat() {
            float peak = this.initial.heat();
            for (final Step step : this.steps) {
                peak = Math.max(peak, step.heat());
            }
            return peak;
        }

        /** The lowest heat at any sample, the starting state included. */
        float coldestHeat() {
            float coldest = this.initial.heat();
            for (final Step step : this.steps) {
                coldest = Math.min(coldest, step.heat());
            }
            return coldest;
        }

        /** The highest forward speed at any sample. */
        float peakSpeed() {
            float peak = this.initial.forwardSpeedBlocksPerTick();
            for (final Step step : this.steps) {
                peak = Math.max(peak, step.speed());
            }
            return peak;
        }

        /** Ticks elapsed when the heat first reached {@code threshold}, if it ever did. */
        @NotNull OptionalInt ticksToReachHeat(float threshold) {
            if (this.initial.heat() >= threshold) {
                return OptionalInt.of(0);
            }
            for (int index = 0; index < this.steps.size(); index++) {
                if (this.steps.get(index).heat() >= threshold) {
                    return OptionalInt.of(Math.round(ticksAt(index)));
                }
            }
            return OptionalInt.empty();
        }

        /** Ticks elapsed when the heat first fell to {@code threshold} or below, if it ever did. */
        @NotNull OptionalInt ticksToCoolTo(float threshold) {
            if (this.initial.heat() <= threshold) {
                return OptionalInt.of(0);
            }
            for (int index = 0; index < this.steps.size(); index++) {
                if (this.steps.get(index).heat() <= threshold) {
                    return OptionalInt.of(Math.round(ticksAt(index)));
                }
            }
            return OptionalInt.empty();
        }

        /** Ticks elapsed when the forward speed first reached {@code threshold}, if it ever did. */
        @NotNull OptionalInt ticksToReachSpeed(float threshold) {
            if (this.initial.forwardSpeedBlocksPerTick() >= threshold) {
                return OptionalInt.of(0);
            }
            for (int index = 0; index < this.steps.size(); index++) {
                if (this.steps.get(index).speed() >= threshold) {
                    return OptionalInt.of(Math.round(ticksAt(index)));
                }
            }
            return OptionalInt.empty();
        }

        /**
         * The radius of the arc traced over {@code [from, to)}, as arc length over swept angle.
         *
         * <p>The measurement that needs no curve fitting and no assumption that the path <em>is</em> a
         * circle, so it is the right one for a window where the speed is still changing.
         *
         * @param from first step of the window
         * @param to   one past the last
         * @return blocks
         */
        double arcRadiusBlocks(int from, int to) {
            final double swept = Math.abs(Math.toRadians(sweptDegrees(from, to)));
            if (swept == 0.0D) {
                return Double.POSITIVE_INFINITY;
            }
            return pathLengthBlocks(from, to) / swept;
        }

        /**
         * The radius of the circle that best fits the positions over {@code [from, to)}, in blocks.
         *
         * <p>Kasa's algebraic fit: minimise the sum of squared residuals of
         * {@code x^2 + z^2 + Dx + Ez + F}, which is one 3x3 linear solve and is exact for points that
         * genuinely lie on a circle. Taken on a settled window it agrees with {@link #arcRadiusBlocks}
         * to about a part in ten thousand, and the two agreeing is itself evidence the path is a circle
         * rather than a spiral.
         *
         * @param from first step of the window
         * @param to   one past the last
         * @return blocks
         */
        double fittedRadiusBlocks(int from, int to) {
            final int count = to - from;
            if (count < 3) {
                throw new IllegalArgumentException("A circle needs three points but got " + count);
            }
            double sx = 0.0D;
            double sz = 0.0D;
            double sxx = 0.0D;
            double szz = 0.0D;
            double sxz = 0.0D;
            double sxr = 0.0D;
            double szr = 0.0D;
            double sr = 0.0D;
            for (int index = from; index < to; index++) {
                final Step step = this.steps.get(index);
                final double x = step.x();
                final double z = step.z();
                final double r = x * x + z * z;
                sx += x;
                sz += z;
                sxx += x * x;
                szz += z * z;
                sxz += x * z;
                sxr += x * r;
                szr += z * r;
                sr += r;
            }
            final double n = count;
            // The normal equations for [D, E, F], with the right-hand side negated.
            final double[][] a = {
                    {sxx, sxz, sx},
                    {sxz, szz, sz},
                    {sx, sz, n}
            };
            final double[] b = {-sxr, -szr, -sr};
            final double[] solved = solve3(a, b);
            final double centreX = -solved[0] / 2.0D;
            final double centreZ = -solved[1] / 2.0D;
            return Math.sqrt(centreX * centreX + centreZ * centreZ - solved[2]);
        }

        /**
         * How far sideways of the heading it held at {@code from} the vehicle has moved by {@code to}.
         *
         * <p>The avoidance figure: "a wall is coming, how far off the line can I be". It is the quantity
         * a radius is a proxy for, and the one a driver actually buys with a turn rate.
         *
         * @param from the step whose outgoing position and heading define the line
         * @param to   the step to measure at
         * @return blocks, as a magnitude
         */
        double lateralOffsetBlocks(int from, int to) {
            final Step origin = this.steps.get(from);
            final Step end = this.steps.get(to);
            final double heading = Math.toRadians(origin.after().yawDegrees());
            // Minecraft yaw grows clockwise from +Z, so the facing is (-sin, cos) and the vehicle's own
            // left is (cos, sin) — the axis VehicleSolver projects its own side speed along.
            final double deltaX = end.x() - origin.x();
            final double deltaZ = end.z() - origin.z();
            return Math.abs(deltaX * Math.cos(heading) + deltaZ * Math.sin(heading));
        }

        /**
         * How far along the heading it held at {@code from} the vehicle has got by {@code to}.
         *
         * <p>The companion of {@link #lateralOffsetBlocks}: an obstacle is at a <em>distance</em> and not
         * at a time, so the honest avoidance question is how far sideways the vehicle can be by the time
         * it has covered the ground between itself and the wall. Taking it per second instead flatters
         * whichever vehicle is going faster, which is the one being asked the question.
         *
         * @param from the step whose outgoing position and heading define the line
         * @param to   the step to measure at
         * @return blocks, signed, so a vehicle that doubled back reads negative
         */
        double forwardOffsetBlocks(int from, int to) {
            final Step origin = this.steps.get(from);
            final Step end = this.steps.get(to);
            final double heading = Math.toRadians(origin.after().yawDegrees());
            final double deltaX = end.x() - origin.x();
            final double deltaZ = end.z() - origin.z();
            return -deltaX * Math.sin(heading) + deltaZ * Math.cos(heading);
        }

        /**
         * How far sideways the vehicle is by the time it has covered {@code forwardBlocks} of ground.
         *
         * @param from          the step whose outgoing position and heading define the line
         * @param forwardBlocks the distance to the obstacle, measured along that line
         * @return blocks of lateral room bought, as a magnitude
         */
        double lateralOffsetAfterForwardBlocks(int from, double forwardBlocks) {
            for (int index = from + 1; index < this.steps.size(); index++) {
                if (forwardOffsetBlocks(from, index) >= forwardBlocks) {
                    return lateralOffsetBlocks(from, index);
                }
            }
            throw new IllegalStateException(
                    "The run never got " + forwardBlocks + " blocks down its own line");
        }

        /** A one-line summary, for a measurement a report has to quote. */
        @Override
        public @NotNull String toString() {
            return String.format(Locale.ROOT,
                    "Trace[%.0f ticks in %d steps: heat %.4f -> %.4f (peak %.4f, coldest %.4f),"
                            + " speed %.5f -> %.5f (peak %.5f), %.3f blocks]",
                    ticks(), size(), this.initial.heat(), finalState().heat(), peakHeat(),
                    coldestHeat(), this.initial.forwardSpeedBlocksPerTick(),
                    finalState().forwardSpeedBlocksPerTick(), peakSpeed(), distanceBlocks());
        }

        /** Solve a 3x3 system by Gaussian elimination with partial pivoting. */
        private static double[] solve3(double[][] a, double[] b) {
            for (int column = 0; column < 3; column++) {
                int pivot = column;
                for (int row = column + 1; row < 3; row++) {
                    if (Math.abs(a[row][column]) > Math.abs(a[pivot][column])) {
                        pivot = row;
                    }
                }
                final double[] swapRow = a[column];
                a[column] = a[pivot];
                a[pivot] = swapRow;
                final double swapValue = b[column];
                b[column] = b[pivot];
                b[pivot] = swapValue;
                for (int row = column + 1; row < 3; row++) {
                    final double factor = a[row][column] / a[column][column];
                    for (int inner = column; inner < 3; inner++) {
                        a[row][inner] -= factor * a[column][inner];
                    }
                    b[row] -= factor * b[column];
                }
            }
            final double[] solved = new double[3];
            for (int row = 2; row >= 0; row--) {
                double sum = b[row];
                for (int column = row + 1; column < 3; column++) {
                    sum -= a[row][column] * solved[column];
                }
                solved[row] = sum / a[row][row];
            }
            return solved;
        }
    }

    // ------------------------------------------------------------------ driving

    /**
     * Drive {@code profile} from a dead cold standstill for {@code steps} steps of one tick each.
     *
     * @param profile how the vehicle drives
     * @param steps   how many steps to take
     * @param script  what the rider is holding on each step, by index
     * @return everything the run recorded
     */
    static @NotNull Trace drive(
            @NotNull VehicleProfile profile,
            int steps,
            @NotNull IntFunction<VehicleSteering> script
    ) {
        return drive(profile, VehicleState.STOPPED, steps, script);
    }

    /**
     * Drive {@code profile} from {@code initial} for {@code steps} steps of one tick each.
     *
     * @param profile how the vehicle drives
     * @param initial where it starts, in its own motion
     * @param steps   how many steps to take
     * @param script  what the rider is holding on each step, by index
     * @return everything the run recorded
     */
    static @NotNull Trace drive(
            @NotNull VehicleProfile profile,
            @NotNull VehicleState initial,
            int steps,
            @NotNull IntFunction<VehicleSteering> script
    ) {
        return drive(profile, initial, steps, 1F, script, index -> 0F);
    }

    /**
     * Drive {@code profile} from {@code initial}, with the tick count and the commanded heat scripted too.
     *
     * @param profile      how the vehicle drives
     * @param initial      where it starts, in its own motion
     * @param steps        how many steps to take
     * @param ticksPerStep elapsed ticks each step is handed; see the class note on regimes
     * @param script       what the rider is holding on each step, by index
     * @param stoke        the commanded heat fraction on each step, by index; read only under
     *                     {@link MotorTransmission#MANUAL}
     * @return everything the run recorded
     */
    static @NotNull Trace drive(
            @NotNull VehicleProfile profile,
            @NotNull VehicleState initial,
            int steps,
            float ticksPerStep,
            @NotNull IntFunction<VehicleSteering> script,
            @NotNull IntFunction<Float> stoke
    ) {
        if (!(ticksPerStep > 0F)) {
            throw new IllegalArgumentException("ticksPerStep must be positive but was " + ticksPerStep);
        }
        final List<Step> recorded = new ArrayList<>(steps);
        VehicleState state = initial;
        double x = 0.0D;
        double z = 0.0D;
        for (int index = 0; index < steps; index++) {
            final VehicleSteering steering = script.apply(index);
            final VehicleMove advanced =
                    VehicleSolver.advance(state, steering, profile, ticksPerStep, stoke.apply(index));
            // The stepper's own snap, reproduced term for term: a neutral steering below the rest
            // threshold publishes a dead stop and no displacement at all. See the class note.
            final VehicleMove move =
                    steering.isNeutral() && advanced.next().isAtRest(ShippedSledFixture.REST_SPEED)
                            ? VehicleMove.still(advanced.next().atRest())
                            : advanced;
            x += move.deltaX();
            z += move.deltaZ();
            final float yawDelta = VehicleState.normaliseDegrees(
                    move.yawDegrees() - state.yawDegrees());
            recorded.add(new Step(index, ticksPerStep, steering, state, move.next(), x, z,
                    Math.hypot(move.deltaX(), move.deltaZ()), yawDelta));
            state = move.next();
        }
        return new Trace(initial, List.copyOf(recorded));
    }
}
