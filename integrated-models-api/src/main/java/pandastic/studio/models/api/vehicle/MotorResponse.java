package pandastic.studio.models.api.vehicle;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * How one vehicle's furnace earns heat, and what being hot buys it.
 *
 * <h2>Heat is a fraction, not a temperature</h2>
 * {@link VehicleState#heat()} runs from {@code 0} to {@code 1} and every multiplier that reads it is a
 * lerp, so the arithmetic stays unitless and nothing here needs a scale. A temperature would need an
 * ambient to measure from, and that ambient would be either a literal — a defect under this project's
 * configuration rule — or a key the physics never reads. A furnace's degrees are a <em>presentation</em>
 * question and belong to whoever draws the gauge.
 *
 * <h2>Every multiplier is {@code 1 + heat · (M − 1)}, so heat is earned extra and never a derate</h2>
 * At {@code heat == 0} both factors are exactly {@code 1F}, the multiplicative identity, so every
 * multiplication they take part in is bit-for-bit what it was before this type existed. At
 * {@code heat == 1} they are {@link #heatSpeedMultiplier()} and {@link #heatTorqueMultiplier()}. A cold
 * vehicle therefore drives exactly as it always did, and {@link #NONE} drives exactly as it always did at
 * <em>every</em> heat — two independent reasons the existing fleet is untouched.
 *
 * <h2>Why there is no {@code isInert()}</h2>
 * Because {@link #NONE} is the identity <strong>by arithmetic</strong> rather than by a branch: every rate
 * is zero, both multipliers are one, {@link #pulsesBoost()} is false so the boost reads the live key
 * exactly as it used to, and cooling is gated off at zero heat because there is nothing to cool. So the
 * whole law is a no-op for a motorless vehicle with no predicate anywhere, which is the only way the trap
 * {@link TerrainResponse#isInert()} fell into cannot recur here — a wholesale predicate computed from an
 * incomplete list of terms silently disables a layer for the life of a vehicle.
 * {@link #pulsesBoost()} is the one predicate, it reads exactly one term, and the constructor couples the
 * other to it.
 *
 * <h2>Per vehicle, not per server</h2>
 * The same split {@link TerrainResponse} makes. These coefficients are a statement about a <em>thing</em>
 * — this sled rewards a held throttle, that trolley has a hand lever — so they belong to the plugin that
 * shipped the thing. What the operator owns is the {@link MotorBounds} the two multipliers are checked
 * against, because what they multiply is the distance one tick covers.
 *
 * <h2>A term the transmission does not honour is ignored, never refused</h2>
 * {@link MotorTransmission#AUTOMATIC} does not read {@link #manualHeatBlendPerTick()} and
 * {@link MotorTransmission#MANUAL} does not read the four driving-action rates, and in both directions the
 * unread term is still validated and still carried. That is {@link VehicleKind}'s own rule, and it is what
 * lets a file be copied from one vehicle to another without the keys that do not apply having to be
 * blanked first.
 *
 * @param transmission           where this step's heat delta comes from
 * @param throttleHeatPerTick    fraction of full scale gained per tick while the throttle is held and the
 *                               rider is not braking, scaled by the throttle's magnitude. Ignored under
 *                               {@link MotorTransmission#MANUAL}
 * @param driftHeatPerTick       fraction gained per tick while drifting. <em>Adds</em> to the throttle
 *                               term rather than replacing it, so a vehicle accelerating through a drift
 *                               earns both — which is what makes drifting a technique rather than only
 *                               cosmetic. Ignored under {@link MotorTransmission#MANUAL}
 * @param coastCoolPerTick       share of the heat the vehicle <strong>currently has</strong> lost per tick
 *                               with the throttle released, in {@code [0, 1]}. Note the unit: a share of
 *                               the reading rather than of full scale, so cooling is geometric and each
 *                               style of driving settles at its own heat instead of at a rail. See
 *                               {@link VehicleSolver} for the measurements that decided that and for why
 *                               the ceiling of one is not an operator's choice. Ignored under
 *                               {@link MotorTransmission#MANUAL}
 * @param brakeCoolPerTick       share of the current heat lost per tick while the rider is asking for the
 *                               direction opposite to the one the vehicle is travelling, in {@code [0, 1]}.
 *                               <em>Exclusive</em> with the coast term rather than cumulative: braking is
 *                               the strictly stronger statement, and the two are meant to differ by a
 *                               factor rather than to compound — a factor that now holds at
 *                               <em>every</em> heat, because both are shares of the same quantity. Not
 *                               required to exceed the coast rate — a hand-lever trolley is a legal
 *                               vehicle — but a racing profile that does not is a profile whose brake
 *                               pedal says nothing. Ignored under {@link MotorTransmission#MANUAL}
 * @param boostHeatImpulse       fraction added once, on the step a burst fires. Clamped into the unit
 *                               range with the heat it is added to, so any value above {@code 1} is
 *                               identical to {@code 1}
 * @param boostDurationTicks     how long one burst of {@link VehicleProfile#boostMultiplier()} lasts.
 *                               {@code 0} is the identity and means <em>today's behaviour</em>: the boost
 *                               is a plain held key with no timer, no impulse and no cooldown. Any
 *                               positive value turns the key into a pulse; see {@link #pulsesBoost()}
 * @param boostCooldownTicks     how long after a burst ends before another may fire. Requires a positive
 *                               duration, because a cooldown on a held boost would be a key the file
 *                               describes and the solver never reads
 * @param manualHeatBlendPerTick fraction of the remaining distance to the commanded fraction closed each
 *                               tick, in {@code (0, 1]}. {@code 1} snaps, which is the identity. Ignored
 *                               under {@link MotorTransmission#AUTOMATIC}
 * @param heatSpeedMultiplier    what a full furnace multiplies the top speed by, ahead <em>and</em>
 *                               astern. {@code 1} is the neutral multiplier
 * @param heatTorqueMultiplier   what a full furnace multiplies the acceleration by. Braking is deliberately
 *                               untouched, so a hot vehicle is not also a better stopper and stopping
 *                               distance stays a property of the profile alone. {@code 1} is neutral
 */
public record MotorResponse(
        @NotNull MotorTransmission transmission,
        float throttleHeatPerTick,
        float driftHeatPerTick,
        float coastCoolPerTick,
        float brakeCoolPerTick,
        float boostHeatImpulse,
        float boostDurationTicks,
        float boostCooldownTicks,
        float manualHeatBlendPerTick,
        float heatSpeedMultiplier,
        float heatTorqueMultiplier
) {

    /**
     * A vehicle with no motor at all: nothing heats it, nothing cools it, heat buys it nothing and its
     * boost key is the plain held key it was before this type existed.
     *
     * <p>The identity value, and the right default for a profile written before this type existed —
     * which is exactly what {@link VehicleProfile}'s shorter constructors supply. It is the identity by
     * arithmetic and not by a flag: see the class note on why that matters.
     *
     * <p>A constant rather than a fresh record, so every profile built without a motor shares one
     * identity-stable response, exactly as {@link TerrainResponse#NONE} does.
     */
    public static final @NotNull MotorResponse NONE = new MotorResponse(
            MotorTransmission.AUTOMATIC, 0F, 0F, 0F, 0F, 0F, 0F, 0F, 1F, 1F, 1F);

    public MotorResponse {
        Objects.requireNonNull(transmission, "transmission");
        requireRate(throttleHeatPerTick, "throttleHeatPerTick");
        requireRate(driftHeatPerTick, "driftHeatPerTick");
        requireCoolingRate(coastCoolPerTick, "coastCoolPerTick");
        requireCoolingRate(brakeCoolPerTick, "brakeCoolPerTick");
        // No ceiling, deliberately. The impulse is added to a figure clamped into [0, 1], so every value
        // above one is identical to one and an operator ceiling would describe nothing.
        requireRate(boostHeatImpulse, "boostHeatImpulse");
        requireRate(boostDurationTicks, "boostDurationTicks");
        requireRate(boostCooldownTicks, "boostCooldownTicks");
        if (boostCooldownTicks > 0F && boostDurationTicks <= 0F) {
            // Refused rather than ignored, because ignoring it is the silent-failure shape this project
            // refuses: with no duration the boost falls to the held-key branch, which has no phase for a
            // cooldown to belong to, so the file would describe a cooldown nothing reads.
            throw new IllegalArgumentException("boostCooldownTicks is " + boostCooldownTicks
                    + " but boostDurationTicks is " + boostDurationTicks
                    + "; a cooldown only exists between two bursts, and with no duration the boost is a"
                    + " plain held key — give the burst a duration or set the cooldown to 0");
        }
        if (!Float.isFinite(manualHeatBlendPerTick) || manualHeatBlendPerTick <= 0F
                || manualHeatBlendPerTick > 1F) {
            // The same range TerrainResponse#angleBlendPerTick has, and for the same reason: zero would
            // mean a commanded heat that is asked for and never arrives.
            throw new IllegalArgumentException("manualHeatBlendPerTick must be in (0, 1] but was "
                    + manualHeatBlendPerTick
                    + "; zero would mean the furnace never reaches the fraction it was asked for");
        }
        requireMultiplier(heatSpeedMultiplier, "heatSpeedMultiplier");
        requireMultiplier(heatTorqueMultiplier, "heatTorqueMultiplier");
    }

    /**
     * A builder for a response, seeded with {@link #NONE}'s values.
     *
     * <p>A builder rather than an eleven-argument constructor for the reason
     * {@link VehicleProfile#builder} has one: eight same-typed floats in a row accept two transposed
     * arguments without complaint, and the result here would be a furnace that cools on the throttle and
     * heats on the brakes — wrong in a way no exception points at.
     *
     * <p>Unlike {@link VehicleProfile#builder} it takes no bounds, because the operator's two ceilings are
     * checked where the whole profile is: {@link VehicleProfile#requireWithin(VehicleBounds)} calls
     * {@link #requireWithin(MotorBounds)} as one of its clauses, so a motor cannot reach a vehicle
     * unchecked and a caller cannot be asked to remember a second call.
     *
     * @return a builder describing no motor, which every setter narrows
     */
    @Contract(value = "-> new", pure = true)
    public static @NotNull Builder builder() {
        return new Builder();
    }

    /**
     * What a furnace at {@code heat} multiplies the top speed by.
     *
     * <h2>This method and {@link #torqueFactor(float)} are the whole of what heat does</h2>
     * One multiply each, linear in the heat, and nothing else in this layer reads it. So at {@code 0.85}
     * this factor has delivered <strong>85%</strong> of its range, not 95% — the figure is a lerp and
     * there is no curve anywhere to bend it.
     *
     * <h2>There is no overheat penalty, and that is a decision rather than a gap</h2>
     * This used to be written as the seam a deferred danger zone would land in. It is not deferred: a
     * four-lens balance review ruled against it unanimously, and the ruling is recorded here rather than
     * left as an absence, because a stated gap that has been closed is worse than no note at all.
     * {@code dangerHeatAbove} and {@code dangerSpeedFactor} are never declared and these two expressions
     * stay single and unbranched. Four measurements decided it:
     *
     * <ol>
     *   <li><strong>It is redundant.</strong> Under the proportional cooling {@link VehicleSolver}
     *       describes, the share of a driven lap spent at or above {@code 0.85} is 100% flat out, 46.8% on
     *       a racing lap and <strong>0.0%</strong> for every style that lifts or brakes — so the top of the
     *       gauge belongs exclusively to the driver who never lifts, and a penalty there would take back
     *       the only reward the law has, from precisely the player it was built to reward. Before that
     *       change it would have fired for 94–100% of every style, which is a flat tax: arithmetically
     *       identical to lowering {@link #heatSpeedMultiplier()} and costing two keys and a branch to
     *       express.</li>
     *   <li><strong>It cannot reorder anything.</strong> Across 56 driven laps over seven control policies
     *       and eight combinations of law and ceiling, the fastest policy was "hold the throttle, drift the
     *       corners, boost when ready" in <em>every</em> one — including a reductio where a full furnace was
     *       worth literally nothing, where it still won by 3.7%. Heat is not what makes the dominant
     *       strategy dominant, so taxing heat cannot change the strategy; it only makes the optimum
     *       "hover below the threshold", which is throttle modulation — the thing the requirement says
     *       should lose.</li>
     *   <li><strong>It could not be read.</strong> One cell of a ten-cell bar is ten points of heat and a
     *       committed driver's heat lives in a window about four points wide, so the zone would be at most
     *       one cell; and heat above {@code 0.85} is already the alarm colour, so "too hot" would need a
     *       fifth colour that must not be confusable with it.</li>
     *   <li><strong>The penalty already exists and costs no key.</strong> A full furnace widens the
     *       flat-out turning radius from 15.279 to 17.571 blocks — exactly this multiplier — and cuts the
     *       lateral room bought within five blocks of travel from 1.04 to 0.83 when boosted. Hotter is
     *       already worse at cornering, continuously, at every value.</li>
     * </ol>
     *
     * <p><strong>The one condition that would reverse it:</strong> if {@link #driftHeatPerTick()} were ever
     * taken to zero, so that drifting stopped being a route to the ceiling and sustained throttle were the
     * only one left. Nothing proposes that, and if somebody does, this ruling is the thing to re-open.
     *
     * <p>If a cost at the top of the gauge is ever genuinely wanted, the honest shape is not a derate —
     * which contradicts "the hotter it is, the better it goes" at every value — but a <em>consumable</em>:
     * heat feeding something a player spends. That is a separate decision and nobody has asked for it.
     *
     * @param heat the fraction of full scale, as {@link VehicleState#heat()} reports it
     * @return the multiplier, exactly {@code 1F} at zero heat and for {@link #NONE} at any heat
     */
    @Contract(pure = true)
    public float speedFactor(float heat) {
        return 1F + heat * (this.heatSpeedMultiplier - 1F);
    }

    /**
     * What a furnace at {@code heat} multiplies the acceleration by.
     *
     * <p>"Torque" in this codebase <em>is</em>
     * {@link VehicleProfile#accelerationBlocksPerTickSquared()}: there is no mass and no force anywhere in
     * this layer, so this one multiply is the whole of it. It reaches the accelerating branch only — see
     * {@link #heatTorqueMultiplier()} for why braking stays cold.
     *
     * @param heat the fraction of full scale, as {@link VehicleState#heat()} reports it
     * @return the multiplier, exactly {@code 1F} at zero heat and for {@link #NONE} at any heat
     */
    @Contract(pure = true)
    public float torqueFactor(float heat) {
        return 1F + heat * (this.heatTorqueMultiplier - 1F);
    }

    /**
     * Whether the boost key fires a timed burst rather than being read live.
     *
     * <p>The one predicate on this type, and it reads exactly one term. False is the identity: the solver
     * then reads {@link VehicleSteering#boosting()} on the step it is asked, exactly as it did before a
     * timer existed, with no impulse and no cooldown. The constructor refuses a cooldown without a
     * duration, so there is no value of the other two terms that makes this answer wrong.
     *
     * @return whether {@link #boostDurationTicks()} is positive
     */
    @Contract(pure = true)
    public boolean pulsesBoost() {
        return this.boostDurationTicks > 0F;
    }

    /**
     * Checks the two multipliers against the operator's ranges.
     *
     * <p>Throws rather than clamping, for the reason every programmatic bound in this project does: a
     * plugin passing a coefficient out of range has a bug, and a clamp would leave it driving a vehicle it
     * did not describe. Called from {@link VehicleProfile#requireWithin(VehicleBounds)}, so one call
     * validates a whole profile.
     *
     * @param bounds the ranges this server accepts
     * @throws IllegalArgumentException naming the term and the ceiling it broke
     */
    public void requireWithin(@NotNull MotorBounds bounds) {
        Objects.requireNonNull(bounds, "bounds");
        requireAtMost(this.heatSpeedMultiplier, "heatSpeedMultiplier",
                bounds.maxSpeedMultiplier(), "maxSpeedMultiplier");
        requireAtMost(this.heatTorqueMultiplier, "heatTorqueMultiplier",
                bounds.maxTorqueMultiplier(), "maxTorqueMultiplier");
    }

    /** Fluent assembler for a {@link MotorResponse}; see {@link MotorResponse#builder()}. */
    public static final class Builder {

        /** What the engine derives a delta from unless the caller says otherwise. */
        private @NotNull MotorTransmission transmission = MotorTransmission.AUTOMATIC;

        private float throttleHeatPerTick;
        private float driftHeatPerTick;
        private float coastCoolPerTick;
        private float brakeCoolPerTick;
        private float boostHeatImpulse;
        private float boostDurationTicks;
        private float boostCooldownTicks;

        /** The identity: a response that says nothing about a manual blend snaps to what it was told. */
        private float manualHeatBlendPerTick = 1F;

        /** The neutral multiplier: a response that says nothing about speed buys none. */
        private float heatSpeedMultiplier = 1F;

        /** The neutral multiplier again, for the acceleration. */
        private float heatTorqueMultiplier = 1F;

        private Builder() {
        }

        /** Where this step's heat delta comes from. */
        public @NotNull Builder transmission(@NotNull MotorTransmission transmission) {
            this.transmission = Objects.requireNonNull(transmission, "transmission");
            return this;
        }

        /** Fraction of full scale gained per tick on the throttle, scaled by its magnitude. */
        public @NotNull Builder throttleHeat(float perTick) {
            this.throttleHeatPerTick = perTick;
            return this;
        }

        /** Fraction gained per tick while drifting, which adds to the throttle term. */
        public @NotNull Builder driftHeat(float perTick) {
            this.driftHeatPerTick = perTick;
            return this;
        }

        /** Share of the heat the vehicle has, lost per tick with the throttle released, in {@code [0, 1]}. */
        public @NotNull Builder coastCool(float perTick) {
            this.coastCoolPerTick = perTick;
            return this;
        }

        /**
         * Share of the current heat lost per tick on the brakes, in {@code [0, 1]}.
         *
         * <p>Replaces the coast term rather than adding to it.
         */
        public @NotNull Builder brakeCool(float perTick) {
            this.brakeCoolPerTick = perTick;
            return this;
        }

        /** Fraction injected once, on the step a burst fires. */
        public @NotNull Builder boostHeatImpulse(float fraction) {
            this.boostHeatImpulse = fraction;
            return this;
        }

        /**
         * How long one burst lasts, in ticks. Zero keeps the boost a plain held key.
         *
         * <p>This is the term {@link MotorResponse#pulsesBoost()} reads, so setting it is what turns the
         * key into a pulse — the impulse and the cooldown are shapes of a burst and cannot produce one.
         */
        public @NotNull Builder boostDuration(float ticks) {
            this.boostDurationTicks = ticks;
            return this;
        }

        /** How long after a burst ends before another may fire, in ticks. Needs a positive duration. */
        public @NotNull Builder boostCooldown(float ticks) {
            this.boostCooldownTicks = ticks;
            return this;
        }

        /** Fraction of the remaining gap to the commanded heat closed each tick, in {@code (0, 1]}. */
        public @NotNull Builder manualHeatBlend(float perTick) {
            this.manualHeatBlendPerTick = perTick;
            return this;
        }

        /** What a full furnace multiplies the top speed by, at least {@code 1}. */
        public @NotNull Builder speedMultiplier(float multiplier) {
            this.heatSpeedMultiplier = multiplier;
            return this;
        }

        /** What a full furnace multiplies the acceleration by, at least {@code 1}. */
        public @NotNull Builder torqueMultiplier(float multiplier) {
            this.heatTorqueMultiplier = multiplier;
            return this;
        }

        /**
         * The response, checked for being arithmetically well formed.
         *
         * <p>Not checked against {@link MotorBounds}: that happens where the whole profile is validated.
         * See {@link MotorResponse#builder()}.
         *
         * @return the response
         * @throws IllegalArgumentException if any term is malformed
         */
        @Contract(value = "-> new", pure = true)
        public @NotNull MotorResponse build() {
            return new MotorResponse(
                    this.transmission,
                    this.throttleHeatPerTick,
                    this.driftHeatPerTick,
                    this.coastCoolPerTick,
                    this.brakeCoolPerTick,
                    this.boostHeatImpulse,
                    this.boostDurationTicks,
                    this.boostCooldownTicks,
                    this.manualHeatBlendPerTick,
                    this.heatSpeedMultiplier,
                    this.heatTorqueMultiplier);
        }
    }

    private static void requireRate(float value, String name) {
        if (!Float.isFinite(value) || value < 0F) {
            throw new IllegalArgumentException(name + " must be finite and not negative but was " + value
                    + "; it is a magnitude, and which way the furnace moves is the law's");
        }
    }

    /**
     * A {@link #requireRate} with a ceiling of one, for the two rates that are exponent bases.
     *
     * <h2>Why these two and not {@link #requireRate} generally</h2>
     * Because the ceiling is a <em>mathematical</em> fact about these two terms and not an operator's
     * taste. The solver decays the heat by {@code pow(1 - rate, ticks)}, so a rate above one makes the
     * base negative — and {@link Math#pow(double, double)} of a negative base to a fractional exponent is
     * {@code NaN}. {@link VehicleState} refuses a non-finite heat by name, so the vehicle would throw on
     * the first step whose measured tick count was not a whole number: an <em>intermittent,
     * step-size-dependent</em> failure, since the same file gives {@code pow(-0.2, 1) == -0.2} on a whole
     * tick and merely clamps. That is the worst shape a validation hole can have and it is the one this
     * project has already paid for once, in a turn-authority underflow.
     *
     * <p>No new key: an exponent base in {@code [0, 1]} is a mathematical fact, which is the one category
     * of literal this project's configuration rule admits without a file. And it is deliberately
     * <em>not</em> on every rate — a {@link #throttleHeatPerTick()} of {@code 2.0} is a silly furnace that
     * fills in half a tick, but it is a legal one and it is not an exponent base.
     *
     * @param value the rate
     * @param name  the term, for the message
     */
    private static void requireCoolingRate(float value, String name) {
        requireRate(value, name);
        if (value > 1F) {
            throw new IllegalArgumentException(name + " must be at most 1 but was " + value
                    + "; it is the share of the heat removed each tick, so the solver decays by"
                    + " pow(1 - " + name + ", ticks) — above one that base is negative and a step of a"
                    + " fractional tick count yields NaN, which a vehicle state refuses. One already"
                    + " means the whole furnace goes out in a single tick");
        }
    }

    private static void requireMultiplier(float value, String name) {
        if (!Float.isFinite(value) || value < 1F) {
            throw new IllegalArgumentException(name + " must be finite and at least 1, the neutral"
                    + " multiplier, but was " + value
                    + "; heat is earned extra and never a derate, so a value below one would make a hot"
                    + " vehicle slower than a cold one with no file describing it");
        }
    }

    private static void requireAtMost(float value, String name, float bound, String boundName) {
        if (value > bound) {
            throw new IllegalArgumentException(name + " must not exceed " + boundName + ", which is "
                    + bound + ", but is " + value);
        }
    }
}
