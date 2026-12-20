package pandastic.studio.models.api.vehicle;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

/**
 * How one aircraft answers its stick: two rates, a coordinated turn, an auto-level, a stick convention,
 * a speed coupling and four terms describing what happens when it stops flying.
 *
 * <h2>Why there is no {@code isInert()}, and why that is the whole of the gating argument</h2>
 * {@link TerrainResponse#isInert()} is a wholesale predicate computed from a list of terms, and this
 * project has paid for an incomplete one <strong>three times</strong> — {@code driftBankDegrees}, then
 * {@code launchEfficiency}, then the {@code pushRotation} gate a flying vehicle needs. Each time the
 * symptom was a layer silently switched off for the life of a vehicle with nothing anywhere to point at,
 * and each time the repair was to remember one more term.
 *
 * <p>So this type has no such predicate and never will. The question "does this profile fly" is
 * {@link VehicleProfile#flies()}, which is {@code kind().hasFreeVerticalMotion() && flight() != NONE} — a
 * <strong>reference</strong> comparison against the one shared constant below. A term list can rot when a
 * component is added; a reference comparison cannot, because adding a component to this record cannot
 * change which object {@link #NONE} is. That is the same proof {@link MotorResponse}'s class note makes
 * for being the identity by arithmetic, expressed as identity rather than as arithmetic because flight is
 * a <em>regime</em> rather than a multiplier: a flying vehicle takes a different branch of the control
 * step, so "all the coefficients are zero" is not the same statement as "this vehicle does not fly".
 *
 * <p>The consequence is deliberate and is stated rather than hidden: a hand-built response whose every
 * term happens to equal {@link #NONE}'s is <em>not</em> {@code NONE} and such a profile <strong>does</strong>
 * fly, with no stick authority and no coupling. That is the honest reading — a consumer that constructed a
 * {@code FlightResponse} asked for flight — and it is why {@link #NONE} is a constant the compatibility
 * constructors hand out rather than a value anybody is expected to assemble.
 *
 * <h2>A flying profile's throttle is {@link Vehicle#stokeMotor(float)}, and the engine refuses the
 * alternative</h2>
 * Under {@link ControlScheme#FLIGHT} the throttle axis <em>is</em> the pitch stick, so there is no key
 * left for engine power. The throttle is therefore the commanded heat, which means a flying profile needs
 * a {@link MotorTransmission#MANUAL} motor — and {@link VehicleProfile} refuses a flying profile whose
 * motor is automatic <em>by name</em> rather than ignoring it. That is not pedantry: an automatic motor
 * derives its gain from {@link VehicleSteering#throttle()}, which under this scheme is the elevator, so
 * pushing the nose down would stoke the furnace and pulling up would cool it. A plane with
 * {@link MotorResponse#NONE} would simply never move, which is the silent failure this project refuses.
 *
 * <h2>And the root entity's gravity is the consumer's, which a flying profile has to switch off</h2>
 * This layer commands the vertical as a <strong>displacement</strong>, so the platform's own
 * {@code deltaMovement.y} still accumulates on the root and converges on 3.92 blocks a tick of descent
 * whatever the aircraft commands. {@link VehicleBinder} is explicit that the root's type, lifetime and
 * <em>gravity</em> are the caller's — the engine never creates one and {@link Vehicle#getEntity()} is
 * always empty — so a plugin shipping an aircraft calls {@code Entity#setGravity(false)} on the root
 * before handing it over. The engine cannot do it on the plugin's behalf and does not pretend to.
 *
 * <h2>Per vehicle, not per server</h2>
 * The split {@link TerrainResponse} and {@link MotorResponse} make. How briskly a particular airframe
 * rolls is a statement about a <em>thing</em>; how far any aircraft on this server may rotate between two
 * pose emissions is a statement about the server, and that is {@link FlightBounds}.
 *
 * @param pitchRateDegreesPerTick     how fast the nose moves at full elevator, in degrees per tick.
 *                                    {@code 0} is an aircraft with no elevator, which is legal and is
 *                                    what a balloon is
 * @param rollRateDegreesPerTick      how fast the aircraft rolls at full aileron, in degrees per tick
 * @param yawFollowsBankDegreesPerTick the coordinated turn: degrees of yaw per tick at a
 *                                    <em>ninety-degree</em> bank, scaled by {@code sin(roll)} so a level
 *                                    aircraft yaws not at all and an inverted one yaws back the other
 *                                    way. {@code 0} is no coordinated turn, which is an aircraft that
 *                                    rolls without going anywhere — legal, and what a rudderless model
 *                                    glider does. It is a <em>yaw rate</em>, so it is checked against the
 *                                    operator's existing {@code maxTurnRateDegreesPerTick} rather than
 *                                    against a key of its own; see {@link VehicleProfile#requireWithin}
 * @param levelRollReturnBlendPerTick share of the remaining roll closed each tick while the aileron is
 *                                    centred, in {@code [0, 1]}. {@code 0} is <strong>none</strong> and
 *                                    is the additive identity by arithmetic rather than by a branch — a
 *                                    blend of zero leaves the angle exactly where it was — so an aircraft
 *                                    that says nothing about it holds whatever bank the pilot left it in,
 *                                    which is what an aerobatic airframe does. {@code 1} snaps level the
 *                                    moment the stick centres. Read only while the aileron is centred,
 *                                    because a return that fought the stick would be a stick with less
 *                                    authority than its own rate says
 * @param pitchStickInverted          whether pulling back raises the nose. {@code false} is the
 *                                    <em>un</em>inverted convention and means the forward key pitches the
 *                                    nose <strong>down</strong>, which is what a player who has just been
 *                                    driving something expects: forward is forward. {@code true} is the
 *                                    flight-sim convention, and it is one flag rather than a negated rate
 *                                    because a rate is a magnitude and which way a stick points is not
 * @param speedCouplingBlocksPerTickSquared how much speed a dive buys and a climb costs, in blocks per
 *                                    tick squared at a vertical attitude, scaled by {@code sin(pitch)}.
 *                                    {@code 0} is an aircraft whose speed is its engine's alone, which is
 *                                    the identity. The coupling reads the pitch the aircraft
 *                                    <em>held</em> through the step rather than the one it ends with,
 *                                    which is both the honest reading and what keeps the pitch
 *                                    integration and the speed from being mutually recursive
 * @param stallSpeedBlocksPerTick     airspeed below which the aircraft stops flying. {@code 0} is an
 *                                    aircraft that never stalls, by arithmetic: no magnitude is below
 *                                    zero. Compared against the magnitude, for
 *                                    {@link VehicleProfile#driftMinSpeedBlocksPerTick()}'s reason
 * @param stallPitchAuthority         share of {@link #pitchRateDegreesPerTick()} the elevator keeps while
 *                                    stalled, in {@code (0, 1]}. {@code 1} is the identity — a stall that
 *                                    costs no control. <strong>Zero is refused</strong>, and so is
 *                                    anything at or below {@code 0x1.0p-24}: this project has already paid
 *                                    for a positive fraction that vanished in single precision once, on
 *                                    {@link VehicleProfile#turnAuthorityAtTopSpeed()}, and a stall that
 *                                    took the elevator away <em>entirely</em> is an aircraft that cannot
 *                                    be recovered rather than one that is hard to recover
 * @param stallNoseDropPitchDegrees   the attitude a stalled aircraft's nose settles toward, positive
 *                                    being nose down in the sign the server measures pitch in. {@code 0}
 *                                    is a stall that does not drop the nose, which is the identity. The
 *                                    nose reaches it at the profile's own
 *                                    {@link TerrainResponse#angleBlendPerTick()}, because that key is
 *                                    already "the share of the remaining difference to an angle this
 *                                    model closes each tick" and a second rate would be the same sentence
 *                                    in two places
 * @param stallSinkBlocksPerTick      how fast a fully stalled aircraft sinks, in blocks per tick, as a
 *                                    positive figure. {@code 0} is the identity. This is the one term
 *                                    here that adds to a step's displacement beyond the envelope the
 *                                    profile's own speeds describe, which is why {@link FlightBounds}
 *                                    carries a ceiling for it and why that ceiling is the one flight
 *                                    figure an operator's local-step threshold is checked against
 * @param stallSinkBlendPerTick       share of the remaining difference to the sink closed each tick, in
 *                                    {@code (0, 1]}. {@code 1} snaps, which is the identity and what
 *                                    {@link #NONE} carries; zero would be a sink that is asked for and
 *                                    never arrives, which is {@link MotorResponse#manualHeatBlendPerTick()}'s
 *                                    own range and own reason. It governs the way back as well as the way
 *                                    in: on recovery the sink blends toward zero at the same rate, so a
 *                                    dive out of a stall is a thing with a duration rather than a switch
 */
public record FlightResponse(
        float pitchRateDegreesPerTick,
        float rollRateDegreesPerTick,
        float yawFollowsBankDegreesPerTick,
        float levelRollReturnBlendPerTick,
        boolean pitchStickInverted,
        float speedCouplingBlocksPerTickSquared,
        float stallSpeedBlocksPerTick,
        float stallPitchAuthority,
        float stallNoseDropPitchDegrees,
        float stallSinkBlocksPerTick,
        float stallSinkBlendPerTick
) {

    /**
     * The smallest authority that survives the subtraction a stalled rate is computed with.
     *
     * <p><strong>A mathematical fact about single precision</strong>, in the category this project's
     * configuration rule admits without a file: {@code 1F - a} rounds to exactly {@code 1F} for every
     * positive {@code a} at or below {@code 2^-25}, so a fraction below this one is positive, passes every
     * naive check, and is indistinguishable from zero everywhere it is used. It is the same constant
     * {@link VehicleProfile#turnAuthorityAtTopSpeed()} is refused below, named here because this is the
     * second term in the project to need it and a literal written twice is a literal that can disagree
     * with itself.
     */
    public static final float MIN_STALL_AUTHORITY = 0x1.0p-24F;

    /**
     * A vehicle that does not fly at all.
     *
     * <p>The identity value, and what every {@link VehicleProfile} constructor written before this type
     * existed supplies. It is the value {@link VehicleProfile#flies()} compares against <strong>by
     * reference</strong>, which is the whole of the gating argument; see the class note.
     *
     * <p>A constant rather than a fresh record, exactly as {@link TerrainResponse#NONE} and
     * {@link MotorResponse#NONE} are — and here the sharing is load-bearing rather than merely tidy,
     * because the reference is what the gate reads.
     */
    public static final @NotNull FlightResponse NONE =
            new FlightResponse(0F, 0F, 0F, 0F, false, 0F, 0F, 1F, 0F, 0F, 1F);

    public FlightResponse {
        requireRate(pitchRateDegreesPerTick, "pitchRateDegreesPerTick");
        requireRate(rollRateDegreesPerTick, "rollRateDegreesPerTick");
        requireRate(yawFollowsBankDegreesPerTick, "yawFollowsBankDegreesPerTick");
        // [0, 1] rather than (0, 1], and the difference from the two blends below is the whole of what
        // "0 = none" means: a blend of zero leaves the angle exactly where it was, which for an auto-level
        // is the honest reading "this airframe does not level itself". The sink blend cannot say that,
        // because something is being asked for there.
        requireFraction(levelRollReturnBlendPerTick, "levelRollReturnBlendPerTick");
        requireRate(speedCouplingBlocksPerTickSquared, "speedCouplingBlocksPerTickSquared");
        requireRate(stallSpeedBlocksPerTick, "stallSpeedBlocksPerTick");
        // Strictly positive and strictly above the subtraction's floor, which is two refusals with two
        // reasons: an authority of zero is an aircraft whose elevator a stall deletes, and one below
        // MIN_STALL_AUTHORITY is the same aircraft wearing a positive number. The second check is the one
        // that was missing from turnAuthorityAtTopSpeed and shipped.
        if (!Float.isFinite(stallPitchAuthority) || stallPitchAuthority <= 0F
                || stallPitchAuthority > 1F) {
            throw new IllegalArgumentException("stallPitchAuthority must be in (0, 1] but was "
                    + stallPitchAuthority
                    + "; it is the share of pitchRateDegreesPerTick the elevator keeps in a stall, and"
                    + " zero is an aircraft that cannot be recovered rather than one that is hard to"
                    + " recover. One is the identity, which is a stall that costs no control");
        }
        if (stallPitchAuthority < MIN_STALL_AUTHORITY) {
            throw new IllegalArgumentException("stallPitchAuthority is " + stallPitchAuthority
                    + ", which is positive but below " + MIN_STALL_AUTHORITY
                    + " — the smallest value that survives single precision, since 1 - a is exactly 1 for"
                    + " anything smaller. A stalled elevator rate of exactly zero is what that produces,"
                    + " which is the refusal above wearing a positive number");
        }
        requireAngle(stallNoseDropPitchDegrees, "stallNoseDropPitchDegrees");
        requireRate(stallSinkBlocksPerTick, "stallSinkBlocksPerTick");
        if (!Float.isFinite(stallSinkBlendPerTick) || stallSinkBlendPerTick <= 0F
                || stallSinkBlendPerTick > 1F) {
            throw new IllegalArgumentException("stallSinkBlendPerTick must be in (0, 1] but was "
                    + stallSinkBlendPerTick
                    + "; zero would mean a sink that is asked for and never arrives, and the same rate"
                    + " carries the aircraft back out of the stall. One snaps, which is the identity");
        }
    }

    /**
     * A builder for a response, seeded with {@link #NONE}'s values.
     *
     * <p>A builder rather than an eleven-argument constructor for the reason {@link MotorResponse#builder}
     * has one: eight same-typed floats in a row accept two transposed arguments without complaint, and the
     * result here would be an aircraft that rolls with its elevator and stalls at its cruise speed —
     * wrong in a way no exception points at.
     *
     * <p>Note that {@code builder().build()} is <em>not</em> {@link #NONE}: it is a response equal to it
     * that a profile will nevertheless fly on, which is the class note's stated consequence of the gate
     * being a reference comparison. A consumer that wants no flight passes the constant.
     *
     * @return a builder describing an aircraft with no control authority, which every setter widens
     */
    @Contract(value = "-> new", pure = true)
    public static @NotNull Builder builder() {
        return new Builder();
    }

    /**
     * The elevator rate in force at this airspeed, which is the stalled one below the stall speed.
     *
     * <h2>One method, two readers, which is the discipline this project already paid for once</h2>
     * {@code FlightSolver} integrates the nose with it and a test asserts against it, exactly as
     * {@link VehicleProfile#turnRateDegreesPerTick(float, boolean)} is shared between the solver and the
     * bank's denominator. A rate computed at two sites is a rate two sites can compute differently.
     *
     * <p>The authority can only ever <strong>lower</strong> the rate, which is a proof rather than an
     * omission: {@link FlightBounds#maxPitchRateDegreesPerTick()} therefore still bounds the fastest this
     * aircraft will ever pitch, and a stall needs no bound of its own.
     *
     * @param speedBlocksPerTick the airspeed to judge the stall at; the magnitude is used, so an aircraft
     *                           being pushed backwards stalls like one that has run out of speed
     * @param airborne           whether the aircraft is off the ground. A stall on the runway is a
     *                           stationary aeroplane, not an emergency, so the term is gated on this
     *                           rather than on the speed alone
     * @return degrees per tick, never above {@link #pitchRateDegreesPerTick()}
     */
    @Contract(pure = true)
    public float pitchRateDegreesPerTick(float speedBlocksPerTick, boolean airborne) {
        return isStalled(speedBlocksPerTick, airborne)
                ? this.pitchRateDegreesPerTick * this.stallPitchAuthority
                : this.pitchRateDegreesPerTick;
    }

    /**
     * Whether the aircraft has stopped flying.
     *
     * <p>Here rather than in the solver for {@link TerrainResponse#launchSpeedBlocksPerTick}'s reason: a
     * reader of {@link #stallSpeedBlocksPerTick()} should find the sentence the key means beside the
     * accessor, and the four stall terms all read this one question.
     *
     * <p>No epsilon and no hysteresis. A stall speed of zero answers {@code false} at every airspeed by
     * arithmetic, which is the identity; and a stall that flickers either side of its own boundary is an
     * aircraft whose sink and nose drop are both first-order blends, so the flicker costs a fraction of a
     * degree rather than a judder. Hysteresis would be a second key describing the same boundary twice.
     *
     * @param speedBlocksPerTick the airspeed, signed; the magnitude is what is judged
     * @param airborne           whether the aircraft is off the ground
     * @return whether the stall terms are in force this step
     */
    @Contract(pure = true)
    public boolean isStalled(float speedBlocksPerTick, boolean airborne) {
        return airborne && Math.abs(speedBlocksPerTick) < this.stallSpeedBlocksPerTick;
    }

    /**
     * Checks the four terms that cost the server something against the operator's ranges.
     *
     * <p>Throws rather than clamping, for the reason every programmatic bound in this project does: a
     * plugin passing a coefficient out of range has a bug, and a clamp would leave it flying an aircraft
     * it did not describe. Called from {@link VehicleProfile#requireWithin(VehicleBounds)}, so one call
     * validates a whole profile.
     *
     * <p><strong>{@link #yawFollowsBankDegreesPerTick()} is deliberately not checked here</strong>, and
     * that is the same asymmetry the drift's product check has: it is a <em>yaw rate</em>, so the ceiling
     * it belongs under is {@link VehicleBounds#maxTurnRateDegreesPerTick()} — a key the operator already
     * has and which already means "the fastest a model on this server may rotate between two pose
     * emissions". A {@code maxYawFollowsBank} would be that same statement a second time, in a second
     * place, able to disagree. The check is therefore in {@link VehicleProfile#requireWithin}, where both
     * halves are in hand.
     *
     * @param bounds the ranges this server accepts
     * @throws IllegalArgumentException naming the term and the ceiling it broke
     */
    public void requireWithin(@NotNull FlightBounds bounds) {
        requireAtMost(this.pitchRateDegreesPerTick, bounds.maxPitchRateDegreesPerTick(),
                "pitchRateDegreesPerTick", "maxPitchRateDegreesPerTick");
        requireAtMost(this.rollRateDegreesPerTick, bounds.maxRollRateDegreesPerTick(),
                "rollRateDegreesPerTick", "maxRollRateDegreesPerTick");
        requireAtMost(this.speedCouplingBlocksPerTickSquared,
                bounds.maxSpeedCouplingBlocksPerTickSquared(),
                "speedCouplingBlocksPerTickSquared", "maxSpeedCouplingBlocksPerTickSquared");
        requireAtMost(this.stallSinkBlocksPerTick, bounds.maxStallSinkBlocksPerTick(),
                "stallSinkBlocksPerTick", "maxStallSinkBlocksPerTick");
    }

    /** Fluent assembler for a {@link FlightResponse}; see {@link FlightResponse#builder()}. */
    public static final class Builder {

        private float pitchRateDegreesPerTick;
        private float rollRateDegreesPerTick;
        private float yawFollowsBankDegreesPerTick;

        /** The additive identity: an airframe that says nothing about it holds the bank it is given. */
        private float levelRollReturnBlendPerTick;

        /** Forward is forward: an airframe that says nothing about it pitches the nose down on W. */
        private boolean pitchStickInverted;

        private float speedCouplingBlocksPerTickSquared;
        private float stallSpeedBlocksPerTick;

        /** The identity: an airframe that says nothing about it keeps its whole elevator in a stall. */
        private float stallPitchAuthority = 1F;

        private float stallNoseDropPitchDegrees;
        private float stallSinkBlocksPerTick;

        /** The identity: an airframe that says nothing about it reaches its sink in one tick. */
        private float stallSinkBlendPerTick = 1F;

        private Builder() {
        }

        /** How fast the nose moves at full elevator, in degrees per tick. */
        public @NotNull Builder pitchRate(float degreesPerTick) {
            this.pitchRateDegreesPerTick = degreesPerTick;
            return this;
        }

        /** How fast the aircraft rolls at full aileron, in degrees per tick. */
        public @NotNull Builder rollRate(float degreesPerTick) {
            this.rollRateDegreesPerTick = degreesPerTick;
            return this;
        }

        /** Degrees of yaw per tick at a ninety-degree bank. {@code 0} is no coordinated turn. */
        public @NotNull Builder yawFollowsBank(float degreesPerTick) {
            this.yawFollowsBankDegreesPerTick = degreesPerTick;
            return this;
        }

        /** Share of the remaining roll closed each tick while the aileron is centred. {@code 0} is none. */
        public @NotNull Builder levelRollReturn(float perTick) {
            this.levelRollReturnBlendPerTick = perTick;
            return this;
        }

        /** Whether pulling back raises the nose, rather than the forward key pitching it down. */
        public @NotNull Builder pitchStickInverted(boolean inverted) {
            this.pitchStickInverted = inverted;
            return this;
        }

        /** Speed a vertical dive buys, in blocks per tick squared, scaled by the sine of the pitch. */
        public @NotNull Builder speedCoupling(float blocksPerTickSquared) {
            this.speedCouplingBlocksPerTickSquared = blocksPerTickSquared;
            return this;
        }

        /** Airspeed below which the aircraft stops flying. {@code 0} never stalls. */
        public @NotNull Builder stallSpeed(float blocksPerTick) {
            this.stallSpeedBlocksPerTick = blocksPerTick;
            return this;
        }

        /** Share of the elevator kept in a stall, in {@code (0, 1]}. {@code 1} is the identity. */
        public @NotNull Builder stallPitchAuthority(float share) {
            this.stallPitchAuthority = share;
            return this;
        }

        /** The attitude a stalled nose settles toward, positive being nose down. */
        public @NotNull Builder stallNoseDrop(float degrees) {
            this.stallNoseDropPitchDegrees = degrees;
            return this;
        }

        /** How fast a fully stalled aircraft sinks, in blocks per tick. */
        public @NotNull Builder stallSink(float blocksPerTick) {
            this.stallSinkBlocksPerTick = blocksPerTick;
            return this;
        }

        /** Share of the remaining difference to the sink closed each tick, in {@code (0, 1]}. */
        public @NotNull Builder stallSinkBlend(float perTick) {
            this.stallSinkBlendPerTick = perTick;
            return this;
        }

        /**
         * The response, checked for being arithmetically well formed.
         *
         * <p>Not checked against {@link FlightBounds}: that happens where the whole profile is validated,
         * for {@link MotorResponse.Builder}'s reason.
         *
         * @return the response
         * @throws IllegalArgumentException if any term is malformed
         */
        @Contract(value = "-> new", pure = true)
        public @NotNull FlightResponse build() {
            return new FlightResponse(
                    this.pitchRateDegreesPerTick,
                    this.rollRateDegreesPerTick,
                    this.yawFollowsBankDegreesPerTick,
                    this.levelRollReturnBlendPerTick,
                    this.pitchStickInverted,
                    this.speedCouplingBlocksPerTickSquared,
                    this.stallSpeedBlocksPerTick,
                    this.stallPitchAuthority,
                    this.stallNoseDropPitchDegrees,
                    this.stallSinkBlocksPerTick,
                    this.stallSinkBlendPerTick);
        }
    }

    private static void requireRate(float value, String name) {
        if (!Float.isFinite(value) || value < 0F) {
            throw new IllegalArgumentException(name + " must be finite and not negative but was " + value
                    + "; it is a magnitude, and which way the stick moves the aircraft is the solver's");
        }
    }

    private static void requireAngle(float value, String name) {
        if (!Float.isFinite(value) || value < 0F) {
            throw new IllegalArgumentException(name + " must be finite and not negative but was " + value
                    + "; a stall drops the nose, and positive is nose down in the sign the server"
                    + " measures pitch in — a negative value would be a stall that climbs");
        }
    }

    private static void requireFraction(float value, String name) {
        if (!Float.isFinite(value) || value < 0F || value > 1F) {
            throw new IllegalArgumentException(
                    name + " must be a finite fraction between 0 and 1 but was " + value);
        }
    }

    private static void requireAtMost(float value, float bound, String name, String boundName) {
        if (value > bound) {
            throw new IllegalArgumentException(name + " must not exceed " + boundName + ", which is "
                    + bound + ", but is " + value);
        }
    }
}
