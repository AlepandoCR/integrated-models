package pandastic.studio.models.api.vehicle;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * How one vehicle drives: eleven numbers, two enums, a terrain response and a motor response, immutable
 * and validated.
 *
 * <h2>Why the kind and the two responses live here and not beside this type</h2>
 * Because "how this vehicle drives" is exactly this type's contract, and {@link VehicleKind},
 * {@link TerrainResponse} and {@link MotorResponse} are statements about precisely that. Split across
 * several types they would be several things a caller can pass separately, which means several things it
 * can pass <em>inconsistently</em> — a boat's terrain response handed to a flyer's kind, a motor whose
 * torque ceiling nobody checked against this profile's acceleration — and the combination is the thing
 * worth validating. One record, one constructor, one {@link #requireWithin(VehicleBounds)} call, and the
 * contradiction is reported at the point the vehicle is described rather than discovered on the first
 * hill.
 *
 * <h2>Error or ignored: which contradictions are refused</h2>
 * {@link VehicleKind} promises that a term its kind does not honour is "ignored rather than rejected", so
 * that one {@link TerrainResponse} can be shared across kinds without a caller having to blank the fields
 * that do not apply. This record keeps that promise, and the rule it follows is:
 *
 * <ul>
 *   <li><strong>Ignored</strong> — a term the kind does not honour. It is unused, not broken:
 *       {@link TerrainResponse#stepHeightBlocks()} on anything but {@link VehicleKind#GROUND},
 *       {@link TerrainResponse#slopePitchDegrees()} on a kind that does not
 *       {@link VehicleKind#followsSlope()}, and {@link TerrainResponse#accelerationPitchDegrees()} on
 *       one that does not {@link VehicleKind#pitchesFromAcceleration()}. Refusing these would make
 *       sharing a response impossible and would buy nothing: the vehicle drives correctly, it simply
 *       does not use that number.</li>
 *   <li><strong>Refused</strong> — a term that <em>is</em> honoured and that nothing can drive. Every
 *       angle in a response is a ceiling scaled by the fraction of a full-rate input achieved, so a term
 *       whose full rate is zero is a zero-over-zero: see {@link #requireBankIsDrivable}. That is not an
 *       unused number, it is an undefined one, and an undefined roll is a model that renders wrong rather
 *       than a model that renders flat.</li>
 * </ul>
 *
 * <p>The three remaining scalings cannot fall into that trap and so need no rule: the acceleration pitch
 * divides by {@link #accelerationBlocksPerTickSquared()} and {@link #brakingBlocksPerTickSquared()},
 * which this constructor already requires to be positive, and the slope pitch is scaled by the terrain
 * rather than by any term of this profile.
 *
 * <h2>Per vehicle, not per server</h2>
 * The same split {@link pandastic.studio.models.api.rig.PhysicsProfile} makes. A profile is a statement
 * about a <em>thing</em> — this cart is slow and turns tightly, that hovercraft is fast and slides — so
 * it belongs to the plugin that shipped the thing. What the operator owns is the
 * {@link VehicleBounds} every profile is checked against, because that is a statement about the server.
 *
 * <h2>Speeds are blocks per tick</h2>
 * The same unit {@link pandastic.studio.models.api.physics.PhysicsDriver} uses, and for the same reason:
 * a position delta between two consecutive ticks already is a blocks-per-tick figure, so a vehicle whose
 * speeds are expressed this way can be compared against the thresholds the rest of the pipeline already
 * carries without a conversion nobody would remember to keep in step. Accelerations are therefore blocks
 * per tick squared, and the turn rate is degrees per tick.
 *
 * <h2>Friction is a fraction, and it is per tick</h2>
 * {@code frictionPerTick} is the share of the current speed a coasting vehicle loses each tick, so
 * {@code 0} coasts forever and {@code 1} stops dead the moment the key is released. It is applied
 * geometrically over the elapsed tick count rather than linearly, which is what makes a step of two
 * ticks identical to two steps of one — a linear application would make a vehicle's stopping distance
 * depend on how often the control loop happened to run.
 *
 * @param maxForwardSpeedBlocksPerTick top speed ahead, before any boost
 * @param maxReverseSpeedBlocksPerTick top speed astern, as a positive figure. Usually well below the
 *                                     forward speed, because reversing fast is what makes a vehicle feel
 *                                     wrong rather than fast
 * @param maxStrafeSpeedBlocksPerTick  top speed sideways, as a positive figure. Only reachable under
 *                                     {@link ControlScheme#STRAFING}, but declared regardless so a
 *                                     profile can be switched between schemes without being rebuilt
 * @param accelerationBlocksPerTickSquared how fast speed rises toward what the rider asked for
 * @param brakingBlocksPerTickSquared  how fast speed falls when the rider asks for the other direction.
 *                                     Separate from the acceleration because a vehicle that brakes as
 *                                     slowly as it accelerates is a vehicle that cannot be parked
 * @param frictionPerTick              share of speed lost per tick while coasting, {@code 0} to {@code 1}
 * @param turnRateDegreesPerTick       how fast the vehicle yaws at full turn input
 * <h2>Drifting: a second turn rate and a gate, and nothing about speed</h2>
 * A vehicle that {@link #drifts()} reads the jump key, together with a steering key, as "take this corner
 * sideways": it turns at {@link #driftingTurnRateDegreesPerTick()} instead of its ordinary rate and —
 * through its {@link TerrainResponse} — leans further while it does.
 *
 * <p>There is deliberately <strong>no drift speed term</strong>, and that absence is the requirement
 * rather than an omission. A drift costs no speed at all: {@link VehicleSolver#advance} reads the drift
 * on exactly one line, the one selecting the turn rate, and it reaches neither target, neither clamp, the
 * friction nor the boost. A second multiplier beside the boost could push a single step past the server's
 * local-move threshold and teleport the vehicle, and no file would describe the combination.
 *
 * <p>{@link #driftMinSpeedBlocksPerTick()} is a <strong>gate and never a term</strong>: below it the keys
 * simply do not start a drift. Without one, a parked vehicle with the keys held would pirouette on the
 * spot at its drift rate with its full drift lean on, which reads as a bug rather than as a drift. It is
 * compared against the speed's magnitude, so a reverse top speed well below it makes a reverse drift
 * unreachable without an operator lowering the gate on purpose.
 *
 * <p>Under {@link ControlScheme#STRAFING} the tighter turn has nothing to act on — a strafing vehicle
 * does not yaw — so such a profile's drift is lean-only. That follows {@link VehicleKind}'s own rule
 * that a term the vehicle does not honour is ignored rather than refused, and it is said here rather
 * than enforced because a shared profile switched between schemes must not stop building.
 *
 * @param boostMultiplier              multiple of the forward top speed the sprint key unlocks; {@code 1}
 *                                     for a vehicle with no boost
 * @param driftTurnMultiplier          multiple of {@code turnRateDegreesPerTick} the vehicle yaws at
 *                                     while drifting; {@code 1} for a vehicle whose drift is no tighter
 *                                     than its ordinary turn
 * @param driftMinSpeedBlocksPerTick   speed below which the keys do not start a drift, as a positive
 *                                     figure compared against the magnitude. {@code 0} permits a drift
 *                                     from a standstill
 * <h2>Steering gets harder with speed, and that is one method with two readers</h2>
 * {@link #turnAuthorityAtTopSpeed()} is the share of {@link #turnRateDegreesPerTick()} the vehicle keeps
 * when it is going as fast as it can, with every speed in between interpolated linearly and every speed
 * above the unboosted top speed clamped there. So a braked vehicle corners tighter than a flat-out one as
 * a <em>code term</em> rather than only as the geometry of {@code r = v / ω}, and at {@code 1} — the
 * identity — nothing changes at all from the behaviour before 2.1.0.
 *
 * <p>The authority is never above one, so the rate can only ever be <strong>lowered</strong>. That is a
 * proof rather than an omission: it means {@link #requireWithin}'s existing product check still bounds
 * the fastest this vehicle will ever rotate, so speed-sensitive steering needs no bound of its own.
 *
 * <p>Two further decisions. The denominator is the <em>unboosted</em> top speed with the fraction clamped
 * at one, so neither the boost nor a hot motor costs extra <em>rate</em> — and that word is doing the
 * load-bearing work, so it is worth being exact about what the clamp does and does not buy. It holds the
 * yaw rate: the shipped sled turns at 1.575°/tick flat out whether it is cold, redlined or inside a boost
 * burst. It does not hold the <em>room</em>, because a faster vehicle reaches the wall sooner: measured on
 * that sled, the lateral offset achieved within five blocks of travel along the entry line is 1.04 blocks
 * cold and 0.83 boosted with a full furnace. So "a boosted vehicle that could not avoid the wall it was
 * heading for is the opposite of what a boost is for" is the reason the clamp exists, and the clamp
 * delivers as much of it as a rate can — the remaining 20% is {@code r = v / ω} and no steering term can
 * repeal it. What the clamp does buy outright is that bolting a furnace onto a vehicle does not silently
 * retune its steering curve. And the component is on the profile rather than on the
 * {@link MotorResponse}, because speed-sensitive steering is a <em>handling</em> property: a rail trolley
 * or a horse-drawn cart must be able to declare it without being given a furnace.
 *
 * @param turnAuthorityAtTopSpeed      share of {@link #turnRateDegreesPerTick()} the vehicle still turns
 *                                     at when travelling at {@link #maxForwardSpeedBlocksPerTick()}, in
 *                                     {@code (0, 1]}. {@code 1} is speed-blind steering, which is how
 *                                     every vehicle behaved before 2.1.0. <strong>Zero is refused</strong>
 *                                     and not merely discouraged: a zero rate in force makes the model's
 *                                     lean a zero over zero, which is a NaN roll rather than a vehicle
 *                                     that cannot steer — and so is anything below {@code 0x1.0p-24},
 *                                     which is positive but vanishes in the subtraction the rate in force
 *                                     is computed with. Both are refused, by two checks with two reasons
 * @param controlScheme                what the rider's left and right keys do
 * @param kind                         what medium the vehicle moves through, and therefore which terms
 *                                     of {@code terrain} are honoured
 * @param terrain                      how far the model leans, pitches and climbs in answer to what it
 *                                     is driving over, and how far it leans while drifting.
 *                                     {@link TerrainResponse#NONE} for a vehicle that does not react to
 *                                     terrain at all
 * @param motor                        how this vehicle's furnace earns heat and what heat buys it.
 *                                     {@link MotorResponse#NONE} for a vehicle with no motor, which is
 *                                     the identity by arithmetic rather than by a flag
 * <h2>Flight is a regime rather than a set of coefficients, so its gate is a reference</h2>
 * {@link #flies()} is {@code kind().hasFreeVerticalMotion() && flight() != FlightResponse.NONE}, and the
 * second half is an <strong>identity</strong> comparison against the one shared constant. That is not the
 * shape the other two responses use and the difference is the point: a motor is a multiplier, so
 * {@link MotorResponse#NONE} can be the identity <em>by arithmetic</em> and needs no gate at all, while a
 * flying vehicle takes a different branch of the control step — a projection rather than a ground
 * translation — so something has to decide which branch. A term list deciding it is exactly the
 * {@link TerrainResponse#isInert()} trap that has cost this project three builds, and a reference
 * comparison cannot rot when a component is added. {@link FlightResponse} carries the argument in full.
 *
 * <p>Two refusals follow from the regime, both in the constructor and both naming the key:
 *
 * <ul>
 *   <li><strong>A flying profile needs {@link ControlScheme#FLIGHT}.</strong> Under any other scheme the
 *       throttle axis is the throttle, so the elevator has no key — the aircraft would fly with its nose
 *       wherever it was left and no way to move it.</li>
 *   <li><strong>A flying profile needs a {@link MotorTransmission#MANUAL} motor.</strong> Under
 *       {@link ControlScheme#FLIGHT} the throttle axis <em>is</em> the elevator, so engine power can only
 *       come from {@link Vehicle#stokeMotor(float)} — and an automatic furnace derives its gain from
 *       {@link VehicleSteering#throttle()}, which would make pushing the nose down stoke the fire. With
 *       {@link MotorResponse#NONE} the aircraft would simply never move, which is the silent failure this
 *       project refuses in favour of a sentence.</li>
 * </ul>
 *
 * @param flight                       how this airframe answers its stick, and what happens when it stops
 *                                     flying. {@link FlightResponse#NONE} for anything that is not an
 *                                     aircraft, which is what every profile written before this term
 *                                     existed described
 */
public record VehicleProfile(
        float maxForwardSpeedBlocksPerTick,
        float maxReverseSpeedBlocksPerTick,
        float maxStrafeSpeedBlocksPerTick,
        float accelerationBlocksPerTickSquared,
        float brakingBlocksPerTickSquared,
        float frictionPerTick,
        float turnRateDegreesPerTick,
        float boostMultiplier,
        float driftTurnMultiplier,
        float driftMinSpeedBlocksPerTick,
        float turnAuthorityAtTopSpeed,
        @NotNull ControlScheme controlScheme,
        @NotNull VehicleKind kind,
        @NotNull TerrainResponse terrain,
        @NotNull MotorResponse motor,
        @NotNull FlightResponse flight
) {

    /**
     * A profile in the shape this record had before 2.0.0: the same eleven arguments, in the same order.
     *
     * <p>Supplies the two neutral drift values — the multiplicative identity for the turn and the
     * additive identity for the gate — so {@link #drifts()} is false unless the {@code terrain} response
     * asks for a drift lean, and the vehicle behaves exactly as it did before drifting existed.
     *
     * @param maxForwardSpeedBlocksPerTick top speed ahead, before any boost
     * @param maxReverseSpeedBlocksPerTick top speed astern, as a positive figure
     * @param maxStrafeSpeedBlocksPerTick  top speed sideways, as a positive figure
     * @param accelerationBlocksPerTickSquared how fast speed rises toward what the rider asked for
     * @param brakingBlocksPerTickSquared  how fast speed falls when the rider asks for the other way
     * @param frictionPerTick              share of speed lost per tick while coasting, {@code 0} to 1
     * @param turnRateDegreesPerTick       how fast the vehicle yaws at full turn input
     * @param boostMultiplier              multiple of the forward top speed the sprint key unlocks
     * @param controlScheme                what the rider's left and right keys do
     * @param kind                         what medium the vehicle moves through
     * @param terrain                      how far the model leans, pitches and climbs
     */
    public VehicleProfile(
            float maxForwardSpeedBlocksPerTick,
            float maxReverseSpeedBlocksPerTick,
            float maxStrafeSpeedBlocksPerTick,
            float accelerationBlocksPerTickSquared,
            float brakingBlocksPerTickSquared,
            float frictionPerTick,
            float turnRateDegreesPerTick,
            float boostMultiplier,
            @NotNull ControlScheme controlScheme,
            @NotNull VehicleKind kind,
            @NotNull TerrainResponse terrain
    ) {
        this(maxForwardSpeedBlocksPerTick, maxReverseSpeedBlocksPerTick, maxStrafeSpeedBlocksPerTick,
                accelerationBlocksPerTickSquared, brakingBlocksPerTickSquared, frictionPerTick,
                turnRateDegreesPerTick, boostMultiplier, 1F, 0F, controlScheme, kind, terrain);
    }

    /**
     * A profile in the shape this record had before 2.1.0: the same thirteen arguments, in the same order.
     *
     * <p>Supplies the two identities this version added — speed-blind steering, which is what every
     * profile written before 2.1.0 had, and {@link MotorResponse#NONE}, which is a vehicle with no
     * furnace. Both are identities rather than chosen tunings, so a consumer that moves to 2.1.0 and
     * changes nothing keeps the behaviour it had bit for bit.
     *
     * @param maxForwardSpeedBlocksPerTick top speed ahead, before any boost
     * @param maxReverseSpeedBlocksPerTick top speed astern, as a positive figure
     * @param maxStrafeSpeedBlocksPerTick  top speed sideways, as a positive figure
     * @param accelerationBlocksPerTickSquared how fast speed rises toward what the rider asked for
     * @param brakingBlocksPerTickSquared  how fast speed falls when the rider asks for the other way
     * @param frictionPerTick              share of speed lost per tick while coasting, {@code 0} to 1
     * @param turnRateDegreesPerTick       how fast the vehicle yaws at full turn input
     * @param boostMultiplier              multiple of the forward top speed the sprint key unlocks
     * @param driftTurnMultiplier          multiple of the turn rate the vehicle yaws at while drifting
     * @param driftMinSpeedBlocksPerTick   speed below which the keys do not start a drift
     * @param controlScheme                what the rider's left and right keys do
     * @param kind                         what medium the vehicle moves through
     * @param terrain                      how far the model leans, pitches and climbs
     */
    public VehicleProfile(
            float maxForwardSpeedBlocksPerTick,
            float maxReverseSpeedBlocksPerTick,
            float maxStrafeSpeedBlocksPerTick,
            float accelerationBlocksPerTickSquared,
            float brakingBlocksPerTickSquared,
            float frictionPerTick,
            float turnRateDegreesPerTick,
            float boostMultiplier,
            float driftTurnMultiplier,
            float driftMinSpeedBlocksPerTick,
            @NotNull ControlScheme controlScheme,
            @NotNull VehicleKind kind,
            @NotNull TerrainResponse terrain
    ) {
        this(maxForwardSpeedBlocksPerTick, maxReverseSpeedBlocksPerTick, maxStrafeSpeedBlocksPerTick,
                accelerationBlocksPerTickSquared, brakingBlocksPerTickSquared, frictionPerTick,
                turnRateDegreesPerTick, boostMultiplier, driftTurnMultiplier,
                driftMinSpeedBlocksPerTick, 1F, controlScheme, kind, terrain, MotorResponse.NONE);
    }

    /**
     * A profile in the shape this record had before the flight layer: the same fifteen arguments, in the
     * same order.
     *
     * <p>Supplies {@link FlightResponse#NONE}, which is the identity in the strongest available sense: it
     * is the very object {@link #flies()} compares against, so a profile built this way takes the ground
     * path with no predicate anywhere able to decide otherwise, and both of the flight refusals in the
     * canonical constructor are unreachable for it.
     *
     * @param maxForwardSpeedBlocksPerTick top speed ahead, before any boost
     * @param maxReverseSpeedBlocksPerTick top speed astern, as a positive figure
     * @param maxStrafeSpeedBlocksPerTick  top speed sideways, as a positive figure
     * @param accelerationBlocksPerTickSquared how fast speed rises toward what the rider asked for
     * @param brakingBlocksPerTickSquared  how fast speed falls when the rider asks for the other way
     * @param frictionPerTick              share of speed lost per tick while coasting, {@code 0} to 1
     * @param turnRateDegreesPerTick       how fast the vehicle yaws at full turn input
     * @param boostMultiplier              multiple of the forward top speed the sprint key unlocks
     * @param driftTurnMultiplier          multiple of the turn rate the vehicle yaws at while drifting
     * @param driftMinSpeedBlocksPerTick   speed below which the keys do not start a drift
     * @param turnAuthorityAtTopSpeed      share of the turn rate kept at the top speed
     * @param controlScheme                what the rider's left and right keys do
     * @param kind                         what medium the vehicle moves through
     * @param terrain                      how far the model leans, pitches and climbs
     * @param motor                        how this vehicle's furnace earns heat
     */
    public VehicleProfile(
            float maxForwardSpeedBlocksPerTick,
            float maxReverseSpeedBlocksPerTick,
            float maxStrafeSpeedBlocksPerTick,
            float accelerationBlocksPerTickSquared,
            float brakingBlocksPerTickSquared,
            float frictionPerTick,
            float turnRateDegreesPerTick,
            float boostMultiplier,
            float driftTurnMultiplier,
            float driftMinSpeedBlocksPerTick,
            float turnAuthorityAtTopSpeed,
            @NotNull ControlScheme controlScheme,
            @NotNull VehicleKind kind,
            @NotNull TerrainResponse terrain,
            @NotNull MotorResponse motor
    ) {
        this(maxForwardSpeedBlocksPerTick, maxReverseSpeedBlocksPerTick, maxStrafeSpeedBlocksPerTick,
                accelerationBlocksPerTickSquared, brakingBlocksPerTickSquared, frictionPerTick,
                turnRateDegreesPerTick, boostMultiplier, driftTurnMultiplier,
                driftMinSpeedBlocksPerTick, turnAuthorityAtTopSpeed, controlScheme, kind, terrain,
                motor, FlightResponse.NONE);
    }

    public VehicleProfile {
        Objects.requireNonNull(controlScheme, "controlScheme");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(terrain, "terrain");
        Objects.requireNonNull(motor, "motor");
        Objects.requireNonNull(flight, "flight");
        requirePositive(maxForwardSpeedBlocksPerTick, "maxForwardSpeedBlocksPerTick");
        // Zero is legal for these two and means "this vehicle does not do that at all": a one-way
        // conveyor cannot reverse, and a turning vehicle never strafes.
        requireNonNegative(maxReverseSpeedBlocksPerTick, "maxReverseSpeedBlocksPerTick");
        requireNonNegative(maxStrafeSpeedBlocksPerTick, "maxStrafeSpeedBlocksPerTick");
        requirePositive(accelerationBlocksPerTickSquared, "accelerationBlocksPerTickSquared");
        requirePositive(brakingBlocksPerTickSquared, "brakingBlocksPerTickSquared");
        requireFraction(frictionPerTick, "frictionPerTick");
        // Zero is legal and means a vehicle that cannot be steered, which is what a rail-bound one is.
        requireNonNegative(turnRateDegreesPerTick, "turnRateDegreesPerTick");
        if (!Float.isFinite(boostMultiplier) || boostMultiplier < 1F) {
            throw new IllegalArgumentException(
                    "boostMultiplier must be finite and at least 1, the neutral multiplier, but was "
                            + boostMultiplier);
        }
        // One is the floor, not zero: this is a multiplier of the vehicle's own turn rate, and a drift
        // that turned LESS tightly than an ordinary corner is the opposite of what a drift is.
        if (!Float.isFinite(driftTurnMultiplier) || driftTurnMultiplier < 1F) {
            throw new IllegalArgumentException("driftTurnMultiplier must be finite and at least 1, the"
                    + " neutral multiplier, but was " + driftTurnMultiplier
                    + "; a drift takes a tighter line than an ordinary turn, never a wider one");
        }
        requireNonNegative(driftMinSpeedBlocksPerTick, "driftMinSpeedBlocksPerTick");
        // Strictly positive, and this is correctness before feel. At zero the rate in force at top speed
        // is zero, so TerrainSolver's bank fraction — the achieved yaw rate over the rate in force — is a
        // zero over zero, which is a NaN roll that throws out of the motion's constructor every step.
        // That is a crash loop rather than a vehicle that steers badly, and it is the exact failure
        // #requireBankIsDrivable exists to prevent. The operator's own floor on the FEEL is
        // VehicleBounds#minTurnAuthorityAtTopSpeed, checked separately in #requireWithin: two checks, two
        // reasons. One is also the ceiling, because an authority is a share of the profile's own rate and
        // there is no more of it to keep than all of it.
        if (!Float.isFinite(turnAuthorityAtTopSpeed) || turnAuthorityAtTopSpeed <= 0F
                || turnAuthorityAtTopSpeed > 1F) {
            throw new IllegalArgumentException("turnAuthorityAtTopSpeed must be in (0, 1] but was "
                    + turnAuthorityAtTopSpeed
                    + "; it is the share of turnRateDegreesPerTick kept at top speed, and zero would"
                    + " make the model's lean a zero over zero rather than a vehicle that cannot steer."
                    + " One is the identity, which is speed-blind steering");
        }
        // And the same refusal asked of the OUTPUT, because the check above reads the component and the
        // hazard is in what the component becomes. Nothing divides by this figure: #turnRateDegreesPerTick
        // divides by `1F - fraction * (1F - component)`, and at or above the top speed the fraction is
        // exactly one — so the quantity in force is `1F - (1F - component)`. In single precision
        // `1F - a` rounds to exactly `1F` for every positive `a` at or below 2^-25 (2.9802322e-8, the tie
        // that round-to-even settles upward), so the authority in force underflows to exactly 0F for a
        // value the check above admits, and the vehicle is the NaN roll that check exists to refuse. It
        // is also not a theoretical shape: it passes every other gate too, because
        // VehicleBounds#minTurnAuthorityAtTopSpeed is 0F in every compatibility constructor and
        // #requireBankIsDrivable reads the NOMINAL rate, which is positive. The symptom is a vehicle
        // that drives correctly below its top speed and throws out of every control step at or above it.
        // The first value that survives is 0x1.0p-24F.
        if (1F - (1F - turnAuthorityAtTopSpeed) <= 0F) {
            throw new IllegalArgumentException("turnAuthorityAtTopSpeed is " + turnAuthorityAtTopSpeed
                    + ", which is positive but too small to survive the subtraction the rate in force is"
                    + " computed with: 1 - (1 - " + turnAuthorityAtTopSpeed + ") is "
                    + (1F - (1F - turnAuthorityAtTopSpeed)) + " in single precision, so the vehicle would"
                    + " turn at exactly zero degrees per tick at top speed and the model's lean would be a"
                    + " zero over zero. The smallest usable value is " + 0x1.0p-24F);
        }
        requireBankIsDrivable(terrain, controlScheme, turnRateDegreesPerTick,
                maxStrafeSpeedBlocksPerTick);
        // The two flight contradictions, refused rather than ignored. Both are reachable only for a
        // profile that actually flies, which is why they are last: the question needs the kind and the
        // response, and both are already null-checked above. See the class note for the full argument.
        if (kind.hasFreeVerticalMotion() && flight != FlightResponse.NONE) {
            if (controlScheme != ControlScheme.FLIGHT) {
                throw new IllegalArgumentException("a profile carrying a FlightResponse must use"
                        + " ControlScheme.FLIGHT but uses ControlScheme." + controlScheme
                        + "; under any other scheme the forward and back keys are the throttle, so the"
                        + " elevator has no key at all and the aircraft would fly with its nose wherever"
                        + " it was left");
            }
            if (motor.transmission() != MotorTransmission.MANUAL) {
                throw new IllegalArgumentException("a profile carrying a FlightResponse must use"
                        + " MotorTransmission.MANUAL but uses MotorTransmission." + motor.transmission()
                        + "; under ControlScheme.FLIGHT the throttle axis IS the elevator, so an"
                        + " aircraft's power comes from Vehicle.stokeMotor(float) and nowhere else. An"
                        + " automatic furnace derives its gain from the throttle axis, so pushing the"
                        + " nose down would stoke the fire and pulling up would cool it; with"
                        + " MotorResponse.NONE the aircraft would never move at all");
            }
        }
    }

    /**
     * A profile in the shape this record had before 1.1.0: the same nine arguments, in the same order.
     *
     * <p>Supplies {@link VehicleKind#GROUND} and {@link TerrainResponse#NONE}, which together are
     * exactly what a profile written before those two existed described — a vehicle on solid ground that
     * does not lean, does not pitch and does not climb. So a consumer that moves to 1.1.0 and changes
     * {@code new VehicleProfile(...)} to this call keeps the behaviour it already had, bit for bit, and
     * the compiler points at every site it has to look at.
     *
     * <p>{@link TerrainResponse#NONE} is a constant rather than a fresh record, so every profile built
     * this way shares one identity-stable response; a consumer comparing responses by identity across
     * two profiles gets the answer it expects.
     *
     * @param maxForwardSpeedBlocksPerTick top speed ahead, before any boost
     * @param maxReverseSpeedBlocksPerTick top speed astern, as a positive figure
     * @param maxStrafeSpeedBlocksPerTick  top speed sideways, as a positive figure
     * @param accelerationBlocksPerTickSquared how fast speed rises toward what the rider asked for
     * @param brakingBlocksPerTickSquared  how fast speed falls when the rider asks for the other way
     * @param frictionPerTick              share of speed lost per tick while coasting, {@code 0} to 1
     * @param turnRateDegreesPerTick       how fast the vehicle yaws at full turn input
     * @param boostMultiplier              multiple of the forward top speed the sprint key unlocks
     * @param controlScheme                what the rider's left and right keys do
     * @return the profile, on the ground and inert to terrain
     * @throws IllegalArgumentException if any component is malformed, exactly as before
     */
    @Contract(value = "_, _, _, _, _, _, _, _, _ -> new", pure = true)
    public static @NotNull VehicleProfile withoutTerrain(
            float maxForwardSpeedBlocksPerTick,
            float maxReverseSpeedBlocksPerTick,
            float maxStrafeSpeedBlocksPerTick,
            float accelerationBlocksPerTickSquared,
            float brakingBlocksPerTickSquared,
            float frictionPerTick,
            float turnRateDegreesPerTick,
            float boostMultiplier,
            @NotNull ControlScheme controlScheme
    ) {
        return new VehicleProfile(
                maxForwardSpeedBlocksPerTick,
                maxReverseSpeedBlocksPerTick,
                maxStrafeSpeedBlocksPerTick,
                accelerationBlocksPerTickSquared,
                brakingBlocksPerTickSquared,
                frictionPerTick,
                turnRateDegreesPerTick,
                boostMultiplier,
                1F,
                0F,
                1F,
                controlScheme,
                VehicleKind.GROUND,
                TerrainResponse.NONE,
                MotorResponse.NONE,
                FlightResponse.NONE);
    }

    /**
     * A builder seeded with {@code bounds}, which {@link Builder#build()} validates against.
     *
     * <p>A builder rather than a thirteen-argument constructor for the reason
     * {@link pandastic.studio.models.api.locomotion.GaitTuning} has one: a row of same-typed floats
     * accepts two transposed arguments without complaint, and the result is a vehicle that drives
     * slightly wrong in a way no exception points at.
     *
     * <p>The bounds are supplied here rather than at {@code build()} so that a caller cannot assemble a
     * profile and then forget to check it. Everything the builder does not set keeps a neutral value: no
     * reverse, no strafe, no boost, no drift, no friction, {@link ControlScheme#TURNING},
     * {@link VehicleKind#GROUND} and {@link TerrainResponse#NONE} — which together are what a vanilla
     * mount does.
     *
     * @param bounds the operator's ranges
     * @return a builder
     */
    @Contract(value = "_ -> new", pure = true)
    public static @NotNull Builder builder(@NotNull VehicleBounds bounds) {
        return new Builder(bounds);
    }

    /**
     * This profile, or a complaint naming the component that is out of range.
     *
     * <p>Separate from the constructor because the constructor enforces what is <em>arithmetically</em>
     * required — finite, non-negative, a fraction where a fraction is meant — while this enforces what
     * the operator permits. A profile can be perfectly well formed and still be refused by a server that
     * does not want a vehicle that fast.
     *
     * <p>Checks the {@link #terrain()}, {@link #motor()} and {@link #flight()} responses as well, against
     * their nested halves of {@code bounds}, so one call validates the whole profile. A caller that had to
     * remember a second call for one of them would eventually not, and the half it forgot is the half that
     * moves the model.
     *
     * @param bounds the operator's ranges
     * @return this profile
     * @throws IllegalArgumentException if any component exceeds its bound, naming both
     */
    @Contract(value = "_ -> this", pure = true)
    public @NotNull VehicleProfile requireWithin(@NotNull VehicleBounds bounds) {
        Objects.requireNonNull(bounds, "bounds");
        requireAtMost(this.maxForwardSpeedBlocksPerTick, "maxForwardSpeedBlocksPerTick",
                bounds.maxSpeedBlocksPerTick(), "maxSpeedBlocksPerTick");
        requireAtMost(this.maxReverseSpeedBlocksPerTick, "maxReverseSpeedBlocksPerTick",
                bounds.maxSpeedBlocksPerTick(), "maxSpeedBlocksPerTick");
        requireAtMost(this.maxStrafeSpeedBlocksPerTick, "maxStrafeSpeedBlocksPerTick",
                bounds.maxSpeedBlocksPerTick(), "maxSpeedBlocksPerTick");
        requireAtMost(this.accelerationBlocksPerTickSquared, "accelerationBlocksPerTickSquared",
                bounds.maxAccelerationBlocksPerTickSquared(), "maxAccelerationBlocksPerTickSquared");
        requireAtMost(this.brakingBlocksPerTickSquared, "brakingBlocksPerTickSquared",
                bounds.maxAccelerationBlocksPerTickSquared(), "maxAccelerationBlocksPerTickSquared");
        requireAtMost(this.turnRateDegreesPerTick, "turnRateDegreesPerTick",
                bounds.maxTurnRateDegreesPerTick(), "maxTurnRateDegreesPerTick");
        requireAtMost(this.boostMultiplier, "boostMultiplier",
                bounds.maxBoostMultiplier(), "maxBoostMultiplier");
        requireAtMost(this.driftTurnMultiplier, "driftTurnMultiplier",
                bounds.maxDriftTurnMultiplier(), "maxDriftTurnMultiplier");
        // The PRODUCT, and it is not implied by either factor's own check. The drift rate is the fastest
        // this vehicle will ever rotate, which is exactly the figure maxTurnRateDegreesPerTick's own
        // comment is about — a model rotating faster than its interpolation can carry. A profile can sit
        // comfortably inside both the rate ceiling and the ratio ceiling and still break it.
        requireAtMost(driftingTurnRateDegreesPerTick(),
                "turnRateDegreesPerTick * driftTurnMultiplier",
                bounds.maxTurnRateDegreesPerTick(), "maxTurnRateDegreesPerTick");
        requireAtMost(this.driftMinSpeedBlocksPerTick, "driftMinSpeedBlocksPerTick",
                bounds.maxSpeedBlocksPerTick(), "maxSpeedBlocksPerTick");
        // A FLOOR, which is the only one in this method. The constructor already refused zero because a
        // zero rate in force is a NaN roll; this is the operator's separate statement that a vehicle too
        // unsteerable at speed to avoid an obstacle is a vehicle their world cannot carry.
        requireAtLeast(this.turnAuthorityAtTopSpeed, "turnAuthorityAtTopSpeed",
                bounds.minTurnAuthorityAtTopSpeed(), "minTurnAuthorityAtTopSpeed");
        this.motor.requireWithin(bounds.motor());
        // The PRODUCT, by the same argument the drift rate's own product check above makes: a profile can
        // sit inside the acceleration ceiling and inside the torque ratio ceiling and still break the
        // ceiling with both applied, because what a hot vehicle actually accelerates at is the product.
        //
        // Note what is deliberately NOT checked here: maxForwardSpeedBlocksPerTick times the heat speed
        // multiplier against maxSpeedBlocksPerTick. That key means "the fastest DECLARED top speed",
        // exactly as it does for the boost today — boostedForwardSpeedBlocksPerTick is already permitted
        // to exceed it — so adding the check would refuse profiles that were legal yesterday. The
        // absolute speed a hot boosted vehicle reaches is caught by the two cross-file product checks in
        // ConfigMapper, against this file's local-move threshold and against simulation.yml's.
        requireAtMost(hottestAccelerationBlocksPerTickSquared(),
                "accelerationBlocksPerTickSquared * heatTorqueMultiplier",
                bounds.maxAccelerationBlocksPerTickSquared(), "maxAccelerationBlocksPerTickSquared");
        this.flight.requireWithin(bounds.flight());
        // The coordinated turn, against the key that already means "the fastest a model on this server may
        // rotate between two pose emissions". It is checked HERE rather than inside FlightResponse because
        // the ceiling is on this record's bounds and not on FlightBounds — and it is on this record's
        // bounds because a yaw rate is a yaw rate however it was produced, and a maxYawFollowsBank would be
        // the same statement in a second place, able to disagree with the first. FlightBounds says so too.
        //
        // The nominal figure rather than a product, which is a proof rather than an omission: the term is
        // scaled by sin(roll), whose magnitude is at most one, so the ceiling bounds the fastest a
        // coordinated turn can ever yaw. There is deliberately nothing here about the drift multiplier —
        // a flying profile cannot drift, by where the value is read.
        requireAtMost(this.flight.yawFollowsBankDegreesPerTick(),
                "flight.yawFollowsBankDegreesPerTick",
                bounds.maxTurnRateDegreesPerTick(), "maxTurnRateDegreesPerTick");
        // Last, so that a profile breaking both a speed ceiling and an angle ceiling complains about the
        // speed first: the speed is what decides whether the server can move the vehicle at all, and the
        // angle is cosmetic on top of it.
        this.terrain.requireWithin(bounds.terrain());
        return this;
    }

    /**
     * Whether this vehicle climbs steps, which needs both a kind that climbs and a height to climb.
     *
     * <p>Here rather than on either half because it is the one question that needs both, and a caller
     * asking it with the two apart is a caller that can ask it of a mismatched pair.
     *
     * @return whether a step up is something this profile does
     */
    @Contract(pure = true)
    public boolean climbs() {
        return this.terrain.climbs(this.kind);
    }

    /**
     * Whether this vehicle is flown rather than driven, which needs both a kind with a vertical axis and a
     * response describing what to do with it.
     *
     * <h2>An identity comparison, and that is the whole defence against the trap</h2>
     * The second half is {@code flight != FlightResponse.NONE} — the very object, not an equal one. A
     * predicate assembled from "is every coefficient zero" is {@link TerrainResponse#isInert()}'s shape,
     * which has silently disabled a layer for the life of a vehicle three times in this project
     * ({@code driftBankDegrees}, {@code launchEfficiency}, and the whole-model rotation gate a flying
     * vehicle needs). Adding a component to {@link FlightResponse} can break such a list; it cannot change
     * which object {@link FlightResponse#NONE} is.
     *
     * <p>Shaped like {@link #climbs()} and {@link #drifts()} for their reason as well: it is the one
     * question that needs both halves, and a caller asking it with the two apart can ask it of a
     * mismatched pair. The kind's half is {@link VehicleKind#hasFreeVerticalMotion()}, which is the same
     * property that decides whether the rider may ask for vertical motion at all — a {@code GROUND}
     * vehicle handed a flight response is the mirror of a flyer handed a step height, and
     * {@link VehicleKind}'s own rule says that term is ignored rather than refused.
     *
     * @return whether the control step takes the flight branch for this profile
     */
    @Contract(pure = true)
    public boolean flies() {
        return this.kind.hasFreeVerticalMotion() && this.flight != FlightResponse.NONE;
    }

    /**
     * Whether this vehicle has a furnace at all.
     *
     * <h2>A reference comparison, for {@link #flies()}'s reason exactly</h2>
     * {@code motor != MotorResponse.NONE} — the very object, not an equal one. {@link MotorResponse}'s own
     * note explains why that type carries no {@code isInert()}: it is the identity <em>by arithmetic</em>,
     * so the law needs no predicate, and a predicate assembled from "is every coefficient zero" is the
     * shape that has silently disabled a layer three times in this project. That argument is about a
     * predicate the <em>law</em> would read. This one is read by nothing inside the law; it answers a
     * different question — did the plugin that shipped this vehicle ask for a furnace — and a reference
     * comparison cannot rot, because adding a component to {@link MotorResponse} cannot change which
     * object {@link MotorResponse#NONE} is.
     *
     * <h2>What it gates, and the one honest consequence</h2>
     * {@link Vehicle#addHeat(float)} and nothing else. A vehicle whose profile declares
     * {@link MotorResponse#NONE} has opted out of the whole heat vocabulary, so an outside impulse into it
     * would be a number stored on a state whose own documentation says <em>"zero is a vehicle with no
     * motor"</em>, arithmetically inert — both factors are exactly {@code 1F} at every heat — and visible
     * only on a gauge that would then be lying. That is the {@code groundLaunchEfficiency} argument
     * restated: a hay cart a third plugin can heat up is a surprise its own plugin did not ask for.
     *
     * <p>The consequence of comparing by reference is that a hand-built all-identity response — one that
     * sets every rate to zero and both multipliers to one without using the constant — <strong>does</strong>
     * answer {@code true} here. That is the honest reading, it is {@link FlightResponse#NONE}'s own stated
     * consequence, and it is pinned by a test so that nobody "fixes" it into an {@code equals}: such a
     * profile asked for a furnace and got one that happens to buy nothing.
     *
     * @return whether this profile carries a motor response other than the identity constant
     */
    @Contract(pure = true)
    public boolean hasMotor() {
        return this.motor != MotorResponse.NONE;
    }

    /**
     * The top forward speed this profile reaches with the boost applied.
     *
     * <p>On the profile rather than computed at each use, because it is the figure that has to be
     * compared against the server's own movement thresholds: a vehicle whose <em>boosted</em> top speed
     * crosses the local-move threshold teleports under boost and not otherwise, which is a bug report
     * about one key rather than about speed.
     *
     * @return blocks per tick
     */
    @Contract(pure = true)
    public float boostedForwardSpeedBlocksPerTick() {
        return this.maxForwardSpeedBlocksPerTick * this.boostMultiplier;
    }

    /**
     * Whether this vehicle drifts at all, which needs either a tighter turn or a deeper lean to show.
     *
     * <p>Shaped like {@link #climbs()} and for the same reason: it is the one question that needs both
     * halves, and a caller asking it with the two apart can ask it of a mismatched pair. The disjunction
     * rather than a conjunction is the decision worth knowing — a profile that only turns tighter drifts
     * invisibly but really, and one that only leans further drifts visibly without changing its line.
     * Both are legal configurations and both are a drift; it is "neither" that means the jump key is not
     * consumed and {@link VehicleState#driftSide()} stays {@link TurnSide#NONE} however the keys are held.
     *
     * @return whether anything about this profile changes when a drift starts
     */
    @Contract(pure = true)
    public boolean drifts() {
        return this.driftTurnMultiplier > 1F || this.terrain.driftBankDegrees() > 0F;
    }

    /**
     * How fast the vehicle yaws at full turn input while drifting.
     *
     * <p>On the profile rather than computed at each use for the reason
     * {@link #boostedForwardSpeedBlocksPerTick()} is: it is the figure that has to be compared against
     * the server's turn-rate ceiling, and a product computed at two call sites is a product that can be
     * computed one way for the check and another for the motion.
     *
     * @return degrees per tick
     */
    @Contract(pure = true)
    public float driftingTurnRateDegreesPerTick() {
        return this.turnRateDegreesPerTick * this.driftTurnMultiplier;
    }

    /**
     * How fast the vehicle yaws at full turn input, at this speed, drifting or not.
     *
     * <h2>One method, and it is the whole answer to the bank-denominator hazard</h2>
     * On the profile rather than inlined for the reason {@link #boostedForwardSpeedBlocksPerTick()} and
     * {@link #driftingTurnRateDegreesPerTick()} are: a product computed at two call sites is a product
     * that can be computed one way for the check and another for the motion. The two sites here are
     * {@link VehicleSolver#advance}, which integrates the heading, and {@code TerrainSolver}'s bank
     * fraction, which divides by it — precisely the two that must not disagree. Get them out of step and
     * the vehicle either saturates its lean or under-reads it, which is the same failure the drift's
     * replaced denominator cost once already.
     *
     * <p>The curve is linear with no exponent key: one behaviour was asked for, not a curve editor. A
     * sharper feel comes from lowering {@link #turnAuthorityAtTopSpeed()}, which the class note says.
     *
     * <p>Full authority at zero speed, which is today's behaviour and what a player expects when
     * manoeuvring in a tight space — a parked vehicle keeps its whole pivot rate.
     *
     * @param forwardSpeedBlocksPerTick the speed to judge the authority at; the magnitude is used, so
     *                                  reversing costs the same steering as going ahead
     * @param drifting                  whether the drift rate is the one being scaled
     * @return degrees per tick, never above {@link #driftingTurnRateDegreesPerTick()}
     */
    @Contract(pure = true)
    public float turnRateDegreesPerTick(float forwardSpeedBlocksPerTick, boolean drifting) {
        final float base = drifting
                ? driftingTurnRateDegreesPerTick()
                : this.turnRateDegreesPerTick;
        // Clamped at one against the UNBOOSTED top speed, so neither the boost nor a hot motor costs
        // extra steering; see the class note for why that is a decision rather than a simplification.
        final float fraction = Math.min(
                Math.abs(forwardSpeedBlocksPerTick) / this.maxForwardSpeedBlocksPerTick, 1F);
        final float authority = 1F - fraction * (1F - this.turnAuthorityAtTopSpeed);
        return base * authority;
    }

    /**
     * The top forward speed this profile reaches with the boost applied and the furnace full.
     *
     * <p>The fastest single step this vehicle will ever take, which is the figure the server's two
     * teleport thresholds have to clear — and on the profile for the same reason
     * {@link #boostedForwardSpeedBlocksPerTick()} is. It is also the rail
     * {@link VehicleSolver#advance} passes to its integrator, which is the half of a heat multiplier
     * that is easy to miss: scaling the target alone achieves nothing, because the rail clamps it back.
     *
     * @return blocks per tick
     */
    @Contract(pure = true)
    public float hottestForwardSpeedBlocksPerTick() {
        return boostedForwardSpeedBlocksPerTick() * this.motor.heatSpeedMultiplier();
    }

    /**
     * The acceleration this profile reaches with the furnace full.
     *
     * <p>On the profile for the same reason the two products above are, and it is the figure
     * {@link #requireWithin} checks against the operator's acceleration ceiling: a profile can sit inside
     * that ceiling and inside the torque ratio ceiling and still break the ceiling with both applied.
     *
     * @return blocks per tick squared
     */
    @Contract(pure = true)
    public float hottestAccelerationBlocksPerTickSquared() {
        return this.accelerationBlocksPerTickSquared * this.motor.heatTorqueMultiplier();
    }

    /** Fluent assembler for a {@link VehicleProfile}; see {@link VehicleProfile#builder}. */
    public static final class Builder {

        private final @NotNull VehicleBounds bounds;

        private float maxForwardSpeedBlocksPerTick;
        private float maxReverseSpeedBlocksPerTick;
        private float maxStrafeSpeedBlocksPerTick;
        private float accelerationBlocksPerTickSquared;
        private float brakingBlocksPerTickSquared;
        private float frictionPerTick;
        private float turnRateDegreesPerTick;

        /** The neutral multiplier: a profile that says nothing about boost does not boost. */
        private float boostMultiplier = 1F;

        /** The neutral multiplier again: a profile that says nothing about drifting turns no tighter. */
        private float driftTurnMultiplier = 1F;

        /** The additive identity: a profile that says nothing about it may drift from a standstill. */
        private float driftMinSpeedBlocksPerTick;

        /** The identity: a profile that says nothing about it steers the same at every speed. */
        private float turnAuthorityAtTopSpeed = 1F;

        private @NotNull ControlScheme controlScheme = ControlScheme.TURNING;

        /** What a vanilla mount is, and what every profile written before the kind existed described. */
        private @NotNull VehicleKind kind = VehicleKind.GROUND;

        /** The identity: a vehicle that says nothing about terrain does not react to it. */
        private @NotNull TerrainResponse terrain = TerrainResponse.NONE;

        /** The identity: a vehicle that says nothing about a motor has none, by arithmetic. */
        private @NotNull MotorResponse motor = MotorResponse.NONE;

        /** The identity, by reference: a vehicle that says nothing about flight does not fly. */
        private @NotNull FlightResponse flight = FlightResponse.NONE;

        private Builder(@NotNull VehicleBounds bounds) {
            this.bounds = Objects.requireNonNull(bounds, "bounds");
        }

        /** Top speed ahead, in blocks per tick, before any boost. */
        public @NotNull Builder forwardSpeed(float blocksPerTick) {
            this.maxForwardSpeedBlocksPerTick = blocksPerTick;
            return this;
        }

        /** Top speed astern, in blocks per tick, as a positive figure. */
        public @NotNull Builder reverseSpeed(float blocksPerTick) {
            this.maxReverseSpeedBlocksPerTick = blocksPerTick;
            return this;
        }

        /** Top speed sideways, in blocks per tick, as a positive figure. */
        public @NotNull Builder strafeSpeed(float blocksPerTick) {
            this.maxStrafeSpeedBlocksPerTick = blocksPerTick;
            return this;
        }

        /** How fast speed rises toward what the rider asked for, in blocks per tick squared. */
        public @NotNull Builder acceleration(float blocksPerTickSquared) {
            this.accelerationBlocksPerTickSquared = blocksPerTickSquared;
            return this;
        }

        /** How fast speed falls when the rider asks for the other direction. */
        public @NotNull Builder braking(float blocksPerTickSquared) {
            this.brakingBlocksPerTickSquared = blocksPerTickSquared;
            return this;
        }

        /** Share of speed lost per tick while coasting, {@code 0} to {@code 1}. */
        public @NotNull Builder friction(float perTick) {
            this.frictionPerTick = perTick;
            return this;
        }

        /** How fast the vehicle yaws at full turn input, in degrees per tick. */
        public @NotNull Builder turnRate(float degreesPerTick) {
            this.turnRateDegreesPerTick = degreesPerTick;
            return this;
        }

        /** Multiple of the forward top speed the sprint key unlocks. */
        public @NotNull Builder boost(float multiplier) {
            this.boostMultiplier = multiplier;
            return this;
        }

        /**
         * Multiple of the turn rate the vehicle yaws at while drifting, at least {@code 1}.
         *
         * <p>On its own this gives a vehicle that corners harder in a drift and shows nothing for it;
         * the lean is the {@link TerrainResponse}'s, through {@link #terrain}.
         */
        public @NotNull Builder driftTurn(float multiplier) {
            this.driftTurnMultiplier = multiplier;
            return this;
        }

        /** Speed below which the keys do not start a drift, in blocks per tick. {@code 0} permits one. */
        public @NotNull Builder driftMinSpeed(float blocksPerTick) {
            this.driftMinSpeedBlocksPerTick = blocksPerTick;
            return this;
        }

        /**
         * Share of the turn rate the vehicle keeps at its top speed, in {@code (0, 1]}.
         *
         * <p>{@code 1} is the identity and means speed-blind steering. Lower values make a braked
         * vehicle corner tighter than a flat-out one; zero is refused, because a zero rate in force
         * makes the model's lean undefined.
         */
        public @NotNull Builder turnAuthority(float shareAtTopSpeed) {
            this.turnAuthorityAtTopSpeed = shareAtTopSpeed;
            return this;
        }

        /** What the rider's left and right keys do. */
        public @NotNull Builder controls(@NotNull ControlScheme scheme) {
            this.controlScheme = Objects.requireNonNull(scheme, "scheme");
            return this;
        }

        /** What medium the vehicle moves through, which selects the terrain terms that are honoured. */
        public @NotNull Builder kind(@NotNull VehicleKind kind) {
            this.kind = Objects.requireNonNull(kind, "kind");
            return this;
        }

        /**
         * How far the model leans, pitches and climbs in answer to the terrain.
         *
         * <p>The response may be shared with other profiles, including profiles of another
         * {@link VehicleKind}: it is immutable, and terms the kind does not honour are ignored.
         */
        public @NotNull Builder terrain(@NotNull TerrainResponse terrain) {
            this.terrain = Objects.requireNonNull(terrain, "terrain");
            return this;
        }

        /**
         * How this vehicle's furnace earns heat and what heat buys it.
         *
         * <p>The response may be shared with other profiles: it is immutable, and a term its
         * transmission does not honour is carried and ignored rather than refused.
         */
        public @NotNull Builder motor(@NotNull MotorResponse motor) {
            this.motor = Objects.requireNonNull(motor, "motor");
            return this;
        }

        /**
         * How this airframe answers its stick, and what happens when it stops flying.
         *
         * <p>Setting anything but {@link FlightResponse#NONE} on a profile whose
         * {@link VehicleKind#hasFreeVerticalMotion()} makes it an aircraft, which
         * {@link #build()} then requires to carry {@link ControlScheme#FLIGHT} and a
         * {@link MotorTransmission#MANUAL} motor. Note that {@code FlightResponse.builder().build()} is
         * <em>equal</em> to {@code NONE} and is not it, so such a profile flies with no stick authority;
         * see {@link FlightResponse} for why the gate is a reference comparison.
         */
        public @NotNull Builder flight(@NotNull FlightResponse flight) {
            this.flight = Objects.requireNonNull(flight, "flight");
            return this;
        }

        /**
         * The profile, checked against the bounds this builder was given.
         *
         * @return the profile
         * @throws IllegalArgumentException if the profile is malformed or outside the bounds
         */
        @Contract(value = "-> new", pure = true)
        public @NotNull VehicleProfile build() {
            return new VehicleProfile(
                    this.maxForwardSpeedBlocksPerTick,
                    this.maxReverseSpeedBlocksPerTick,
                    this.maxStrafeSpeedBlocksPerTick,
                    this.accelerationBlocksPerTickSquared,
                    this.brakingBlocksPerTickSquared,
                    this.frictionPerTick,
                    this.turnRateDegreesPerTick,
                    this.boostMultiplier,
                    this.driftTurnMultiplier,
                    this.driftMinSpeedBlocksPerTick,
                    this.turnAuthorityAtTopSpeed,
                    this.controlScheme,
                    this.kind,
                    this.terrain,
                    this.motor,
                    this.flight)
                    .requireWithin(this.bounds);
        }
    }

    /**
     * Refuses a bank angle that nothing in this profile can drive.
     *
     * <p>{@link TerrainResponse#bankDegrees()} is a <em>ceiling</em> reached at a full-rate turn, and the
     * solver scales it by the fraction of that full rate the vehicle is currently achieving. Which
     * input the fraction is taken from is the {@link ControlScheme}'s to say: a turning vehicle leans
     * because it is yawing, so the denominator is {@code turnRateDegreesPerTick}; a strafing vehicle
     * never yaws, so it leans because it is sliding, and the denominator is
     * {@code maxStrafeSpeedBlocksPerTick}.
     *
     * <p>A zero denominator is therefore not a vehicle that leans less — it is a fraction of the form
     * {@code 0 / 0}. Left to the solver that is a NaN roll, and a NaN rotation is a model the renderer
     * draws wrong rather than a model it draws level, which is why this one is refused where the three
     * kind-applicability contradictions are ignored. A zero bank needs no driver and is always legal, so
     * {@link TerrainResponse#NONE} passes under either scheme and no profile written before the terrain
     * layer existed can be refused by this check.
     *
     * <h2>Both lean ceilings, because either one can be the one in force</h2>
     * The check is on the larger of {@link TerrainResponse#bankDegrees()} and
     * {@link TerrainResponse#driftBankDegrees()}: a profile that leans <em>only</em> while drifting has a
     * zero ordinary bank and a real drift one, and the fraction that scales it has the same {@code 0 / 0}
     * hazard with the drift rate as its denominator. The drift rate is a multiple of the ordinary one, so
     * a positive ordinary rate makes both denominators positive and one test covers both — which is why
     * this is a widened condition rather than a second method.
     */
    private static void requireBankIsDrivable(
            @NotNull TerrainResponse terrain,
            @NotNull ControlScheme controlScheme,
            float turnRateDegreesPerTick,
            float maxStrafeSpeedBlocksPerTick
    ) {
        final float bank = Math.max(terrain.bankDegrees(), terrain.driftBankDegrees());
        if (bank <= 0F) {
            return;
        }
        // "Not strafing" rather than "is turning", which is identical over the two schemes that existed
        // before ControlScheme.FLIGHT and is the right reading for the third: a flight stick puts left and
        // right on the turn axis, so a profile declaring that scheme without actually flying leans because
        // it is yawing. Asking for a strafe speed there would refuse a perfectly ordinary profile and then
        // hand the solver a 0 / 0 anyway. The terrain layer's own fraction reads the same condition.
        final boolean turning = controlScheme != ControlScheme.STRAFING;
        final float driver = turning ? turnRateDegreesPerTick : maxStrafeSpeedBlocksPerTick;
        if (driver > 0F) {
            return;
        }
        final String driverName =
                turning ? "turnRateDegreesPerTick" : "maxStrafeSpeedBlocksPerTick";
        final String bankName =
                bank == terrain.bankDegrees() ? "bankDegrees" : "driftBankDegrees";
        throw new IllegalArgumentException(bankName + " is " + bank
                + ", which is the lean at a full-rate input, but " + driverName + " is "
                + driver + " under ControlScheme." + controlScheme
                + ", so the fraction of full rate the lean is scaled by is undefined; either give the"
                + " vehicle something to lean from or set " + bankName + " to 0");
    }

    private static void requirePositive(float value, String name) {
        if (!Float.isFinite(value) || value <= 0F) {
            throw new IllegalArgumentException(name + " must be finite and positive but was " + value);
        }
    }

    private static void requireNonNegative(float value, String name) {
        if (!Float.isFinite(value) || value < 0F) {
            throw new IllegalArgumentException(
                    name + " must be finite and not negative but was " + value);
        }
    }

    private static void requireFraction(float value, String name) {
        if (!Float.isFinite(value) || value < 0F || value > 1F) {
            throw new IllegalArgumentException(
                    name + " must be a finite fraction between 0 and 1 but was " + value);
        }
    }

    private static void requireAtMost(float value, String name, float bound, String boundName) {
        if (value > bound) {
            throw new IllegalArgumentException(name + " must not exceed " + boundName + ", which is "
                    + bound + ", but is " + value);
        }
    }

    private static void requireAtLeast(float value, String name, float bound, String boundName) {
        if (value < bound) {
            throw new IllegalArgumentException(name + " must be at least " + boundName + ", which is "
                    + bound + ", but is " + value);
        }
    }
}
