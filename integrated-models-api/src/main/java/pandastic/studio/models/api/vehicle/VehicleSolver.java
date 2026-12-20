package pandastic.studio.models.api.vehicle;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * The whole of a vehicle's motion, as one pure function of state, steering, profile and elapsed time.
 *
 * <h2>Why a vehicle gets a closed form and not an integrator</h2>
 * The same reason {@code WalkCycleSolver} does. There is no second-order system here — nothing
 * oscillates, nothing overshoots, there is no spring to go unstable — so there is nothing for a
 * substepped integrator to stabilise and nothing for a stability bound to protect. A vehicle's speed
 * approaches what the rider asked for at a declared rate and its heading turns at a declared rate, and
 * both of those are expressible exactly. That matters beyond elegance: a closed form is
 * <strong>step-size independent</strong>, so a control loop that missed three ticks produces the same
 * answer as three loops that did not, and a server under load gets a vehicle that is slow to respond
 * rather than one that travels a different distance.
 *
 * <h2>Turn first, then translate</h2>
 * The heading is integrated before the displacement is projected, so a vehicle turning while accelerating
 * travels along the heading it <em>ends</em> the step with. The other order is a half-step of lag that
 * shows up as a vehicle cutting the inside of every corner, which reads as the controls being late.
 *
 * <h2>Friction compounds, acceleration does not</h2>
 * Coasting multiplies the speed by {@code (1 - friction)} once per tick, so over a fractional or
 * multiple tick count the exponent is the tick count — which is what makes one step of two ticks agree
 * with two steps of one. Acceleration, by contrast, is a rate and is multiplied by the tick count. Using
 * the wrong one of the two for either is the classic way to get a vehicle whose stopping distance
 * depends on the server's load.
 *
 * <h2>A drift costs no speed, and that is enforced by where it is read</h2>
 * {@link VehicleState#driftSide()} is resolved once per step and read on <strong>exactly two lines</strong>
 * of {@link #advance}: the one selecting between the profile's turn rate and its drift rate, and the one
 * handing the side to the motor's heat gain. It is not passed to {@link #approach}, does not reach either
 * target, neither clamp, the friction or the boost. So "a drift loses no speed" is not a coefficient set
 * to one somewhere — it is the absence of any term, and a future cornering penalty could not be added
 * without moving one of those two reads.
 *
 * <p>The second read was added with the motor and it is worth being exact about what it does and does
 * not do: it <em>adds heat</em>, which is a reward, and the heat it adds reaches the speed through the
 * same two multipliers every other source of heat does. A drift therefore makes a vehicle faster rather
 * than slower, eventually, and still costs it nothing on the step it happens.
 *
 * <p>The tighter turn is still closed form and still step-size independent: a multiplier on a rate times
 * the tick count keeps one step of two ticks equal to two steps of one, exactly as the ordinary rate does.
 *
 * <h2>The motor is integrated here, before the speed, and that order is load-bearing</h2>
 * Heat is the one thing in this function that is <em>carried forward</em> rather than derived, so it is
 * advanced first and the speed below reads <strong>this step's new heat</strong>. The alternative — speed
 * from the incoming heat — would make the gauge and the physics disagree by one step, permanently, and
 * would make a boost's impulse arrive a step after the burst it belongs to.
 *
 * <p>Four orderings inside the motor step matter and each fails quietly:
 *
 * <ol>
 *   <li><strong>The boost impulse is applied before the speed is computed</strong>, so launching a burst
 *       helps the same step. That is what "fire the boost" should feel like. It also reaches
 *       {@link VehicleState#heatRatePerTick()}, divided by the step, because a figure published as "what
 *       the law asked for this step" that omitted the largest term the law has is a gauge pointing the
 *       wrong way on the one step a rider is watching it.</li>
 *   <li><strong>Cooling vanishes at zero heat and heating is not skipped at full heat.</strong> The two
 *       cooling rates are a share of the heat the vehicle <em>has</em>, so there is literally nothing to
 *       cool at zero and a cold parked vehicle publishes an exactly zero rate with no branch gating it;
 *       an indicator therefore reads <em>steady</em>. Sustaining the ceiling, by contrast, is the one fact
 *       a driver most wants confirmed, so a redlined vehicle on full throttle still publishes a positive
 *       rate. The two rails are not symmetric facts, and the asymmetry is what replaces a deadband key —
 *       at the cold rail an exact zero means no term <em>could</em> apply, so
 *       {@code signum(heatRatePerTick)} needs no epsilon.</li>
 *   <li><strong>Both speed rails use the FULL-heat multiplier, never this step's factor.</strong> Scaling
 *       only the target achieves nothing, because {@link #approach}'s own clamp eats it; scaling the rail
 *       by this step's factor would clamp a cooling vehicle down every step, so its deceleration would
 *       become the <em>cooling</em> rate rather than the braking rate — a vehicle that slows faster the
 *       colder it gets, with no file describing it. Same lesson as the boost's rail, one line below.</li>
 *   <li><strong>The torque multiplier reaches the accelerating branch only.</strong> Braking stays cold,
 *       which makes "braking kills heat" true in the physics as well as on the gauge and keeps stopping
 *       distance a property of the profile alone — the figure an operator sizes a track against. The
 *       coasting branch is friction, which is the world and not the engine.</li>
 * </ol>
 *
 * <h2>An outside impulse is a change to the furnace, never a term in the law</h2>
 * {@code heatImpulse} is read on <strong>exactly two lines</strong> — the one that moves the heat and the
 * one that publishes the rate — which is the discipline the drift and the airborne carry both state, and
 * the reason it needs no bound of its own. It reaches neither cooling rate, neither gain, neither
 * multiplier, the boost timer, the turn rate, either target, either rail or the friction. So "an outside
 * impulse costs nothing and buys nothing except heat" is the absence of any term rather than a coefficient
 * somebody could later find and change, and a future rule making a chilled vehicle also handle worse could
 * not be added without moving one of those two reads.
 *
 * <p>Two consequences follow, and the second is the whole reason the seam has this shape rather than being
 * a transient multiplier on the speed:
 *
 * <ul>
 *   <li><strong>It needs no new bound and adds no new product.</strong> The heat it lands in is clamped
 *       into {@code [0, 1]} on the line that lands it, and every cross-file product this project checks
 *       already carries {@link MotorResponse#heatSpeedMultiplier()} at its <em>full</em> value — the rails
 *       below are {@link VehicleProfile#hottestForwardSpeedBlocksPerTick()} whatever the heat is. So no
 *       value of an impulse can produce a step the existing checks did not already bound. A second
 *       multiplier could, which is exactly what this class's own drift note warns about.</li>
 *   <li><strong>It needs no duration, no timer and no decay term.</strong> The impulse is a step change and
 *       the law already carries it: under {@link MotorTransmission#AUTOMATIC} the two cooling rates are a
 *       share of the heat the vehicle <em>has</em>, so a gift decays geometrically the moment the rider
 *       lifts or brakes and a theft has to be re-earned at the gain rate; under
 *       {@link MotorTransmission#MANUAL} the blend reclaims it toward the commanded fraction at
 *       {@link MotorResponse#manualHeatBlendPerTick()}, which at that term's own default of {@code 1} is a
 *       single step. In neither case is there anything to time out, and in neither case does a new key
 *       exist to describe a window.</li>
 * </ul>
 *
 * <p>The strafe axis is deliberately untouched: {@link #approach} is called for it with a torque factor of
 * exactly {@code 1F}. A strafing vehicle slides on thrusters or on a hull, and a furnace driving a
 * sideways slide is a claim nobody made.
 *
 * <p>And <strong>only forward power heats</strong>. There is one key for "brake" and "reverse", so a law
 * that read "any throttle at all" as asking the engine to work made a held brake re-light the furnace the
 * moment the vehicle crossed a standstill, and made crawling backwards exactly as rewarding as going flat
 * out. Asking astern therefore cools at the coasting rate. {@link #automaticHeatRate} carries the
 * measurements, and it is the one place in this function where the vehicle's own direction of travel
 * decides what a key means.
 *
 * <h2>A vehicle off its surface keeps both speeds, and that is the absence of a term</h2>
 * {@link #approach} is <strong>not called</strong> while {@code airborne}: the two translational speeds
 * are carried through, clamped only against the profile's own envelope. So the retention is exactly
 * 100%, for every input, bit for bit against the same step taken on the ground — and
 * {@link VehicleProfile#frictionPerTick()}, {@link VehicleProfile#brakingBlocksPerTickSquared()}, both
 * targets, the boost and the heat-scaled rails are all <em>unreachable</em> in that regime rather than
 * multiplied by something neutral.
 *
 * <p>There is deliberately <strong>no coefficient and no key</strong>, and the reason is in the term's
 * own definition: {@code frictionPerTick} is documented as what a <em>coasting</em> vehicle loses each
 * tick, which is a statement about a surface, and in the air there is none. Enforced by where the value
 * is read, exactly as the drift above is, so a future air-drag term cannot be added without moving the
 * one branch that selects between the two — and a reader looking for a drag coefficient finds nothing
 * instead of finding a one somebody might change.
 *
 * <p>Three things are untouched by it and each is deliberate. The <strong>heading still integrates</strong>,
 * at the ordinary speed-scaled rate, because a rider who cannot aim a jump has the controls taken away at
 * the moment they are most engaged. The <strong>motor still runs</strong> — a held throttle still heats,
 * a boost still bursts and lands its impulse — because the furnace is the drive train and not the ground.
 * And the <strong>envelope rail is still applied</strong>, which costs nothing and still catches a speed
 * carried over from a profile that has since been narrowed.
 *
 * <p>On landing the configuration takes over again on the step the flag goes false: {@link #approach}
 * resumes from the take-off speed, so a rider on the throttle keeps accelerating and a coasting one
 * resumes friction at exactly the configured rate. <strong>The retention is of the speed, not of the
 * regime.</strong>
 *
 * <h2>Nothing here is tunable</h2>
 * Every coefficient arrives in the {@link VehicleProfile}, every limit in the {@link VehicleBounds} that
 * validated it, and the elapsed time from a measured clock. The only literals are {@code 0} and
 * {@code 1}, as the additive and multiplicative identities.
 */
public final class VehicleSolver {

    private VehicleSolver() {
    }

    /**
     * The vehicle's motion over {@code ticks} of elapsed time, with no commanded heat.
     *
     * <p>The shape this function had before 2.1.0, and the right call for every vehicle whose furnace is
     * stoked by driving rather than by hand. The substituted demand is {@code 0F}, which is an identity
     * twice over: under {@link MotorTransmission#AUTOMATIC} it is not read at all, and under
     * {@link MotorTransmission#MANUAL} a furnace nobody is stoking goes out, which is what a manual
     * vehicle with no fireman is.
     *
     * @param state    where the vehicle is in its own motion
     * @param steering what the rider is asking for
     * @param profile  how this vehicle drives
     * @param ticks    elapsed server ticks; zero yields a move that goes nowhere
     * @return the displacement, the new heading and the state to carry forward
     * @throws IllegalArgumentException if {@code ticks} is negative or not finite
     */
    @Contract(value = "_, _, _, _ -> new", pure = true)
    public static @NotNull VehicleMove advance(
            @NotNull VehicleState state,
            @NotNull VehicleSteering steering,
            @NotNull VehicleProfile profile,
            float ticks
    ) {
        return advance(state, steering, profile, ticks, 0F);
    }

    /**
     * The vehicle's motion over {@code ticks} of elapsed time.
     *
     * <p>{@code ticks} is a real measured figure, not the constant the loop was dispatched at: a region
     * thread's period is a request rather than a guarantee, and a loop that assumes its own nominal
     * period makes every vehicle on a loaded server travel a distance that depends on the load. The
     * caller is responsible for clamping it, because what counts as "too long a gap to integrate across"
     * is configuration and this function has none.
     *
     * @param state    where the vehicle is in its own motion
     * @param steering what the rider is asking for
     * @param profile  how this vehicle drives
     * @param ticks    elapsed server ticks; zero yields a move that goes nowhere
     * @param stokeDemand the heat fraction something outside this layer has commanded, clamped into
     *                 {@code [0, 1]} before it is used. Read on exactly one line, and only under
     *                 {@link MotorTransmission#MANUAL}: an automatic transmission derives its own delta
     *                 from the driving actions and ignores this entirely. Must be finite — the published
     *                 setter refuses anything else, so a complaint from here is a caller driving the
     *                 solver directly
     * @return the displacement, the new heading and the state to carry forward
     * @throws IllegalArgumentException if {@code ticks} is negative or not finite, or if
     *                                  {@code stokeDemand} is not finite
     */
    @Contract(value = "_, _, _, _, _ -> new", pure = true)
    public static @NotNull VehicleMove advance(
            @NotNull VehicleState state,
            @NotNull VehicleSteering steering,
            @NotNull VehicleProfile profile,
            float ticks,
            float stokeDemand
    ) {
        // False is the identity rather than a chosen value: every vehicle written before 2.1.0 had its
        // speed decided on the ground, so this form is bit-for-bit what it always was.
        return advance(state, steering, profile, ticks, stokeDemand, false);
    }

    /**
     * The vehicle's motion over {@code ticks} of elapsed time, on the ground or off it.
     *
     * <p>See the five-argument form for everything about the first five arguments, which is unchanged.
     *
     * @param state    where the vehicle is in its own motion
     * @param steering what the rider is asking for
     * @param profile  how this vehicle drives
     * @param ticks    elapsed server ticks; zero yields a move that goes nowhere
     * @param stokeDemand the heat fraction something outside this layer has commanded
     * @param airborne whether the vehicle is off the surface it drives on. <strong>Read on exactly one
     *                 line</strong> — the selection between carrying the two translational speeds and
     *                 approaching their targets — which is what makes "a flight costs no speed" the
     *                 absence of a term rather than a coefficient somebody could retune. The caller owns
     *                 the question of what being off a surface means: this function is told, and a kind
     *                 with no surface to leave is never told {@code true}. See the class note
     * @return the displacement, the new heading and the state to carry forward
     * @throws IllegalArgumentException if {@code ticks} is negative or not finite, or if
     *                                  {@code stokeDemand} is not finite
     */
    @Contract(value = "_, _, _, _, _, _ -> new", pure = true)
    public static @NotNull VehicleMove advance(
            @NotNull VehicleState state,
            @NotNull VehicleSteering steering,
            @NotNull VehicleProfile profile,
            float ticks,
            float stokeDemand,
            boolean airborne
    ) {
        // Zero is the additive identity of the one term it feeds, so this form is bit-for-bit what it
        // always was: the impulse reaches exactly two expressions below, and both are a sum.
        return advance(state, steering, profile, ticks, stokeDemand, airborne, 0F);
    }

    /**
     * The vehicle's motion over {@code ticks} of elapsed time, with an outside impulse to its furnace.
     *
     * <p>See the six-argument form for everything about the first six arguments, which is unchanged.
     *
     * @param state    where the vehicle is in its own motion
     * @param steering what the rider is asking for
     * @param profile  how this vehicle drives
     * @param ticks    elapsed server ticks; zero yields a move that goes nowhere
     * @param stokeDemand the heat fraction something outside this layer has commanded
     * @param airborne whether the vehicle is off the surface it drives on
     * @param heatImpulse a signed fraction of full scale something outside this layer has <em>delivered</em>
     *                 to the furnace this step, from {@code Vehicle.addHeat(float)} as the caller drained
     *                 it once. Read on <strong>exactly two lines</strong> below — the one that moves the
     *                 heat and the one that publishes the rate — which is what keeps it a change to the
     *                 furnace's reading rather than a term in the law: it reaches neither cooling rate,
     *                 neither gain, the boost timer, the turn, either target, either rail or the friction.
     *                 Honoured under <strong>both</strong> transmissions, unlike {@code stokeDemand}; see
     *                 {@code Vehicle.addHeat} for why a delta has a meaning on an automatic furnace where
     *                 a commanded level has none. Must be finite
     * @return the displacement, the new heading and the state to carry forward
     * @throws IllegalArgumentException if {@code ticks} is negative or not finite, or if
     *                                  {@code stokeDemand} or {@code heatImpulse} is not finite
     */
    @Contract(value = "_, _, _, _, _, _, _ -> new", pure = true)
    public static @NotNull VehicleMove advance(
            @NotNull VehicleState state,
            @NotNull VehicleSteering steering,
            @NotNull VehicleProfile profile,
            float ticks,
            float stokeDemand,
            boolean airborne,
            float heatImpulse
    ) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(steering, "steering");
        Objects.requireNonNull(profile, "profile");
        if (!Float.isFinite(ticks) || ticks < 0F) {
            throw new IllegalArgumentException(
                    "ticks must be finite and not negative but was " + ticks);
        }
        if (!Float.isFinite(stokeDemand)) {
            // Refused here rather than folded to zero, because a commanded heat of "not a number" is a
            // caller's bug and a silent zero would read as "the fire went out" with nothing to point at.
            throw new IllegalArgumentException("stokeDemand must be finite but was " + stokeDemand);
        }
        if (!Float.isFinite(heatImpulse)) {
            // The same refusal and for the same reason. A non-finite impulse would reach the heat, and
            // VehicleState refuses a non-finite heat by name — so the vehicle would throw out of the step
            // that delivered it rather than at whoever delivered it. The published setter refuses it too,
            // so a complaint from here is a caller driving the solver directly.
            throw new IllegalArgumentException("heatImpulse must be finite but was " + heatImpulse);
        }
        if (ticks == 0F) {
            // No elapsed time is not the same as no input: the rider may be holding a key, but nothing
            // has happened yet and inventing a displacement for it would make the vehicle's speed
            // depend on how often it was asked rather than on how long it drove.
            return VehicleMove.still(state);
        }

        // Resolved once, read once. Two lines below read it — the turn rate and the heat gain — and both
        // are named in the class note, which is also where the argument lives for why a drift still
        // costs no speed: it reaches neither target, neither clamp, the friction nor the boost.
        final TurnSide drift = driftSide(state, steering, profile);

        // The motor, first, because everything below reads this step's heat rather than last step's.
        final MotorResponse motor = profile.motor();
        final float heatBefore = state.heat();
        final float commandedRate;
        float heat;
        if (motor.transmission() == MotorTransmission.MANUAL) {
            // The engine derives nothing: it blends toward what something else commanded. The four
            // driving-action rates are carried and deliberately not read; see MotorResponse.
            final float next = blendToward(heatBefore, clampUnit(stokeDemand),
                    motor.manualHeatBlendPerTick(), ticks);
            // The rate the law produced before the unit clamp, which is the one formulation that serves
            // both transmissions. The blend cannot overshoot the clamp on this branch — the target is
            // already clamped and a first-order blend never passes it — so this term and the heat it
            // produced agree exactly. An outside impulse added below can part them, which is the
            // "before the unit clamp" contract doing what it says rather than an inconsistency.
            commandedRate = (next - heatBefore) / ticks;
            heat = next;
        } else {
            commandedRate = automaticHeatRate(state, steering, motor, drift.isSide(), ticks);
            heat = clampUnit(heatBefore + commandedRate * ticks);
        }

        final float timer;
        final boolean boosting;
        float impulse = 0F;
        if (motor.pulsesBoost()) {
            final float armed = boostTimer(state, steering, motor, ticks);
            if (armed > 0F && state.boostTimerTicks() == 0F) {
                // The arming step, and the impulse lands here — before the speed, so the burst and the
                // heat it injects help the same step.
                impulse = motor.boostHeatImpulse();
                heat = clampUnit(heat + impulse);
            }
            timer = armed;
            boosting = armed > 0F;
        } else {
            // The identity, bit for bit: a profile with no burst duration reads the key live, has no
            // timer to carry and no impulse to inject, exactly as every profile did before the motor.
            timer = 0F;
            boosting = steering.boosting();
        }

        // THE FIRST OF THE TWO LINES THE OUTSIDE IMPULSE IS READ ON, and its position is the whole of its
        // containment: after the law and after the boost, before the speed. After the law, because the
        // delivery is not a term of the law — a chill must not change what the throttle earns, and a
        // reader looking for a "chilled" coefficient finds no term at all. Before the speed, because the
        // boost's own ordering argument applies verbatim: an impulse that helped only from the next step
        // is an impulse that arrives after the moment somebody spent an item on.
        //
        // Its OWN clamp rather than one sum folded into the boost's, which matters on the one step both
        // land. The boost's overflow is railed and discarded — that is MotorResponse#boostHeatImpulse's
        // documented contract — so a furnace taken to the ceiling by a burst really is at the ceiling, and
        // a chill arriving in the same step takes it down from there. Folding the two into one clamp would
        // let the discarded overflow absorb the chill, which is heat the rail had already thrown away
        // buying something. With a zero impulse this line is the identity: the heat is already in [0, 1].
        heat = clampUnit(heat + heatImpulse);

        // Everything the law asked for this step, as one rate. The impulse is a fraction of full scale
        // where every other term is a fraction per tick, so it is divided by the step the way the others
        // are multiplied by it — which keeps the published figure the average rate over the step and
        // keeps a four-tick step's figure the one four single-tick steps would have averaged.
        //
        // Leaving it out was a published value contradicting the state it was published beside: a sled
        // coasting toward a corner at heat 0.30 that fires its boost gains 0.348 of full scale in one
        // step while the rate said -0.002, so a gauge selecting its glyph from signum(rate) — which is
        // what the HUD does, and correctly, because this record's own note explains why a reader must
        // not difference the heat — printed a FALLING arrow on the step the furnace gained a third of
        // its scale. Parked and cold it was worse: exactly zero, i.e. "steady".
        //
        // The clamp is deliberately still not applied to this figure. "Before the unit clamp" is the
        // documented contract, so firing a boost into a full furnace publishes the whole impulse while
        // the heat does not move — exactly as sustaining full throttle at the rail publishes
        // +throttleHeatPerTick. That is the same rail asymmetry, and it is the only thing anywhere that
        // reports an impulse the rail discarded.
        //
        // THE SECOND OF THE TWO LINES THE OUTSIDE IMPULSE IS READ ON, and it is here rather than omitted
        // for exactly the reason the boost's own term is: a figure published as "what the law asked for
        // this step" that left out the largest thing that happened to the furnace is a gauge pointing the
        // wrong way on the one step a rider is watching it. Divided by the step for the same reason too —
        // a fraction of full scale beside terms that are fractions per tick — so rate x ticks stays the
        // heat that was delivered at any step size, and a chill publishes a NEGATIVE rate, which is what
        // puts a falling arrow on the victim's gauge on the step they lost it.
        final float heatRate = commandedRate + (impulse + heatImpulse) / ticks;

        final float turnRate = profile.turnRateDegreesPerTick(
                state.forwardSpeedBlocksPerTick(), drift.isSide());
        final float yawDegrees = VehicleState.normaliseDegrees(
                state.yawDegrees() + steering.turn() * turnRate * ticks);

        final float boost = boosting ? profile.boostMultiplier() : 1F;
        final float speedFactor = motor.speedFactor(heat);
        // Boost applies ahead only. A vehicle that reverses or slides faster when the rider holds
        // sprint is a vehicle whose boost key is a speed key, which is a different feature. Heat is NOT
        // that: the boost's argument is about a key, while a furnace is the drive train, and it drives
        // it both ways — a vehicle whose fastest direction when cold was backwards is the alternative.
        final float forwardTarget = steering.throttle() >= 0F
                ? steering.throttle() * profile.maxForwardSpeedBlocksPerTick() * boost * speedFactor
                : steering.throttle() * profile.maxReverseSpeedBlocksPerTick() * speedFactor;
        final float strafeTarget = steering.strafe() * profile.maxStrafeSpeedBlocksPerTick();

        // The clamps are the profile's absolute envelope rather than this step's target, so releasing
        // the boost lets the speed decay at the braking rate instead of being snapped down to the
        // unboosted ceiling the instant the key comes up. The same argument applies to the furnace, and
        // the rails therefore carry the FULL-heat multiplier rather than this step's factor: see the
        // class note, point 3. Scaling the target without the rail achieves nothing at all.
        //
        // THE ONE LINE THE AIRBORNE FLAG IS READ ON, for each axis. Off a surface the speed is carried
        // through the same rail and nothing else of this block is reached: no friction, no braking rate,
        // neither target, no torque. See the class note for why that is the whole feature and why there
        // is no coefficient.
        final float forwardSpeed = airborne
                ? Math.clamp(state.forwardSpeedBlocksPerTick(),
                        -profile.maxReverseSpeedBlocksPerTick() * motor.heatSpeedMultiplier(),
                        profile.hottestForwardSpeedBlocksPerTick())
                : approach(state.forwardSpeedBlocksPerTick(), forwardTarget,
                        profile, ticks, profile.hottestForwardSpeedBlocksPerTick(),
                        profile.maxReverseSpeedBlocksPerTick() * motor.heatSpeedMultiplier(),
                        motor.torqueFactor(heat));
        // One, the multiplicative identity, because the strafe axis is deliberately outside the motor.
        final float strafeSpeed = airborne
                ? Math.clamp(state.strafeSpeedBlocksPerTick(),
                        -profile.maxStrafeSpeedBlocksPerTick(),
                        profile.maxStrafeSpeedBlocksPerTick())
                : approach(state.strafeSpeedBlocksPerTick(), strafeTarget,
                        profile, ticks, profile.maxStrafeSpeedBlocksPerTick(),
                        profile.maxStrafeSpeedBlocksPerTick(), 1F);

        // Minecraft yaw grows clockwise from +Z, so the facing is (-sin, cos) and the vehicle's own
        // left — the axis strafe is measured along — is (cos, sin). The same convention the pose
        // pipeline's driver sampler projects into, so a vehicle and the model on it agree about which
        // way sideways is.
        final double heading = Math.toRadians(yawDegrees);
        final double sin = Math.sin(heading);
        final double cos = Math.cos(heading);
        final double forwardDistance = (double) forwardSpeed * ticks;
        final double strafeDistance = (double) strafeSpeed * ticks;

        return new VehicleMove(
                -forwardDistance * sin + strafeDistance * cos,
                // Vertical motion belongs to the entity's own physics; see VehicleMove.
                0.0D,
                forwardDistance * cos + strafeDistance * sin,
                yawDegrees,
                new VehicleState(forwardSpeed, strafeSpeed, yawDegrees, drift,
                        heat, heatRate, timer));
    }

    /**
     * Whether the rider is asking for the direction opposite to the one the vehicle is travelling.
     *
     * <h2>Deliberately NOT {@link #approach}'s {@code gaining} predicate, and the reason is twofold</h2>
     * It is <em>forced</em>: {@code gaining} compares the speed against the forward target, the target
     * depends on the heat, and the heat would then depend on the target — a cycle. And it is the
     * <em>meaning asked for</em>: the requirement contrasts braking with easing off, which is pressing
     * the opposite key versus releasing. {@code gaining} would call "lifting the throttle while rolling
     * forward" braking, and that is coasting.
     *
     * <p>It needs no epsilon, which is worth stating because every other speed comparison in this layer
     * has one. The caller snaps a coasting vehicle to a dead stop below its rest threshold and
     * {@link VehicleState}'s constructor folds negative zero, so {@code speed != 0F} is an exact
     * question with an exact answer. Setting off from a standstill is therefore not braking, which is
     * right: there is nothing to brake.
     *
     * <p>Package-private and read on exactly one line, so that "the brake is the opposite key" has one
     * home and a test can ask it directly rather than inferring it from a heat figure.
     *
     * @param throttle the rider's throttle, {@code -1}, {@code 0} or {@code +1} today
     * @param speed    the speed the vehicle is travelling at, incoming
     * @return whether this is a brake request rather than an acceleration or a coast
     */
    @Contract(pure = true)
    static boolean isBrakingRequest(float throttle, float speed) {
        return throttle != 0F && speed != 0F && (throttle > 0F) != (speed > 0F);
    }

    /**
     * The net rate the motor law commands this step under {@link MotorTransmission#AUTOMATIC}.
     *
     * <p>Throttle and drift <strong>add</strong>, so a vehicle accelerating through a corner earns both —
     * which is the reward structure asked for and what makes drifting a technique rather than only
     * cosmetic. Braking and coasting are <strong>exclusive</strong>: braking is the strictly stronger
     * statement, and the point of having two rates is that they differ by a factor rather than compound.
     *
     * <h2>Only forward power heats, and that is what makes the brake a brake</h2>
     * The gain is gated on a <em>positive</em> throttle, and the cooling branch takes every throttle that
     * is not one. Both halves of that matter, because there is exactly one key for "brake" and "reverse"
     * and it was previously read as two different instructions either side of a standstill:
     *
     * <ul>
     *   <li>A rider holding the brake from top speed cooled for the fourteen ticks it took to stop and
     *       then <strong>re-heated</strong>, because once the vehicle was travelling astern the same held
     *       key stopped being a brake request and started being a throttle. The furnace was back at full
     *       scale forty-one ticks later with the key never released, {@code heatRatePerTick} published
     *       {@code +throttleHeatPerTick} throughout, and a gauge reading {@code signum} of it printed a
     *       rising arrow at a rider standing on the brake. The measured consequence was that
     *       <em>"braking cools drastically more than lifting off"</em> inverted after 1.9 seconds: past
     *       about thirty-eight ticks a plain coast had removed more heat than a held brake ever could,
     *       and over any longer hold the brake removed none at all. The window the brake term could
     *       possibly apply for was bounded by the stopping time, so no value of
     *       {@link MotorResponse#brakeCoolPerTick()} could have fixed it.</li>
     *   <li>And reversing was as rewarding as going flat out. {@code throttle != 0F} is true of the
     *       reverse key, so a cold vehicle crawling backwards at a fifth of its forward speed filled its
     *       furnace in exactly the tick count a flat-out forward run takes — satisfying "go flat out and
     *       you are rewarded" by travelling twenty blocks in the wrong direction.</li>
     * </ul>
     *
     * <p>So asking astern neither earns heat nor is free: it <strong>coasts</strong>, which is the honest
     * reading of a rider who is not asking the engine for the power it is geared to deliver, and it keeps
     * the three branches exhaustive with no third rate and no new key. The ordering the requirement asks
     * for — brake strictly faster than coast, coast strictly slower than throttle — then holds for
     * <em>every</em> window length rather than only for the one the vehicle takes to stop.
     *
     * <h2>The gain is absolute and the loss is proportional, which is what gives the gauge an interior</h2>
     * The two cooling rates are a share of the <strong>heat the vehicle has</strong> rather than of full
     * scale, so the loss is {@link #blendToward}'s geometric decay toward zero and the whole law is
     * {@code h' = (h decayed by coolRate) + gain}. That one asymmetry is the difference between a law with
     * an interior and a law with only rails, and it was the single balance defect a four-lens review of
     * this layer found:
     *
     * <ul>
     *   <li>A sum of signed constants has <strong>slope exactly 1</strong> from one lap to the next, so its
     *       only fixed points are {@code 0} and {@code 1}. Measured on the shipped sled, every duty cycle
     *       with the throttle held more than a third of the time saturated at the ceiling and every one
     *       below it went out, with nothing in between — the gauge took <strong>2 of its 11 readings</strong>
     *       on a real racing lap and sat at a mean of 0.995. No value of the six keys could change that,
     *       which is why the repair is structural rather than a retune.</li>
     *   <li>Decaying instead gives every style its own fixed point, {@code gain / coolRate}, so a corner
     *       lift costs 33% of the gauge where it used to cost 4%, a full stop from the rail removes 0.886
     *       where it removed 0.204, and the same lap reads <strong>7 of the 11</strong> at a mean of 0.791.
     *       </li>
     *   <li>It also inverted the reward. Against the same chassis with {@link MotorResponse#NONE}, the
     *       furnace used to be worth +13.6% flat out but <strong>+16.2%</strong> to a driver braking into
     *       every corner — it paid the least committed style the most, which is the opposite of what it was
     *       built for. Decayed, the same four runs read +13.6% / +12.5% / +5.6% / +4.2%: monotone in
     *       commitment.</li>
     * </ul>
     *
     * <p>The committed driver is untouched <strong>by arithmetic rather than by luck</strong>: a held
     * forward throttle is neither braking nor coasting, so {@code coolRate} is exactly {@code 0F}, the
     * decay is the identity and the gain is the only term. Every figure a flat-out run produces is
     * bit-identical to the one the summed law produced.
     *
     * <h2>Geometric, not {@code coolRate * heat * ticks}</h2>
     * The naive product is linear in the step and therefore <em>not</em> step-size independent, which is
     * the property this whole class exists for. Measured over 240 ticks from a full furnace at the shipped
     * rate, the geometric form reads {@code 0.0078390} at 1, 2, 4, 8 and 9 ticks a step while the product
     * reads {@code 0.0078390 / 0.0050541 / 0.0067185} — and on a long enough stall the product takes the
     * heat <em>negative</em>, because a loss proportional to the heat but multiplied by an unbounded step
     * can exceed the heat it is a share of. The decay cannot: it is the same closed form the friction and
     * the manual blend use, and it is why {@link MotorResponse#coastCoolPerTick()} and
     * {@link MotorResponse#brakeCoolPerTick()} are refused above {@code 1}.
     *
     * <h2>Published as the average rate over the step, so the caller's arithmetic is unchanged</h2>
     * {@link #advance} still integrates {@code heat + rate * ticks}, and that is still exact:
     * {@code heatBefore + rate * ticks} is {@code cooled + gain * ticks} identically, because the rate is
     * defined as that difference divided by the step. So the published contract — "what the law asked for
     * this step, before the unit clamp" — survives verbatim, and a four-tick step still publishes the
     * figure four single-tick steps would have averaged.
     *
     * <p>The rail asymmetry is here and it replaces a deadband key, and the cold half is now <em>arithmetic
     * rather than a branch</em>: a decay applied to exactly zero heat yields exactly zero, so a cold parked
     * vehicle commands exactly {@code 0F} and reads <em>steady</em> with nothing gating it — the same way
     * {@link MotorResponse#NONE} is the identity by arithmetic rather than by a predicate. Heating is still
     * not skipped at full heat, because sustaining the ceiling is the one fact a driver most wants
     * confirmed. See the class note.
     *
     * @param state    the motion coming into this step, for the heat and the speed
     * @param steering what the rider is asking for
     * @param motor    the coefficients
     * @param drifting whether the side resolved this step names one
     * @param ticks    elapsed ticks, positive — the window the proportional loss decays over, and the
     *                 window the returned rate is the average across
     * @return fractions of full scale per tick, signed
     */
    @Contract(pure = true)
    private static float automaticHeatRate(
            @NotNull VehicleState state,
            @NotNull VehicleSteering steering,
            @NotNull MotorResponse motor,
            boolean drifting,
            float ticks
    ) {
        final float throttle = steering.throttle();
        final boolean braking =
                isBrakingRequest(throttle, state.forwardSpeedBlocksPerTick());

        float gain = 0F;
        if (throttle > 0F && !braking) {
            // Scaled by the throttle, so a half-held one earns half the heat if this layer ever gains an
            // analogue throttle. Today it is exactly one or zero, and it is known positive here, which
            // is why there is no magnitude: see the note above for why asking astern earns nothing.
            gain += motor.throttleHeatPerTick() * throttle;
        }
        if (drifting) {
            gain += motor.driftHeatPerTick();
        }

        // Exhaustive and mutually exclusive by construction, and the third branch is the one that used to
        // read `throttle == 0F` and left a hole exactly the width of the reverse key. Forward power under
        // way is the only regime with no cooling at all, and its rate of exactly 0F makes the decay below
        // the identity — which is what keeps a committed driver bit-identical.
        final float coolRate = braking
                ? motor.brakeCoolPerTick()
                : (throttle <= 0F ? motor.coastCoolPerTick() : 0F);
        final float heatBefore = state.heat();
        final float cooled = blendToward(heatBefore, 0F, coolRate, ticks);
        return ((cooled - heatBefore) + gain * ticks) / ticks;
    }

    /**
     * The boost timer this step, for a profile whose boost is a pulse.
     *
     * <h2>Three phases in one signed float, and four decided properties</h2>
     * Positive is a burst running, negative is its cooldown, zero is ready — so bursting and cooling at
     * once is unrepresentable rather than merely refused.
     *
     * <ol>
     *   <li>The cooldown is armed <strong>when the burst ends</strong>, so "ready" is honest and the two
     *       phases cannot overlap.</li>
     *   <li>The burst's overshoot is <strong>discarded</strong> rather than carried into the cooldown, so
     *       a server that stalled cannot shorten one.</li>
     *   <li>The burst is granted on the arming step and counted from the next, so a duration shorter than
     *       one step still yields exactly one step of boost rather than none — the floor a pulse can be.
     *       </li>
     *   <li>The timer <strong>is</strong> the edge detector: arming requires the incoming timer to be
     *       exactly zero, so there is no "was sprint down last step" field to get stuck, and holding the
     *       key through a whole cooldown does not re-arm early.</li>
     * </ol>
     *
     * @param state    the motion coming into this step, for the incoming timer
     * @param steering what the rider is asking for
     * @param motor    the duration and the cooldown
     * @param ticks    elapsed ticks, positive
     * @return the timer to publish
     */
    @Contract(pure = true)
    private static float boostTimer(
            @NotNull VehicleState state,
            @NotNull VehicleSteering steering,
            @NotNull MotorResponse motor,
            float ticks
    ) {
        final float timer = state.boostTimerTicks();
        if (timer == 0F) {
            return steering.boosting() ? motor.boostDurationTicks() : 0F;
        }
        if (timer > 0F) {
            final float remaining = Math.max(0F, timer - ticks);
            return remaining == 0F ? -motor.boostCooldownTicks() : remaining;
        }
        return Math.min(0F, timer + ticks);
    }

    /**
     * {@code current} moved a {@code blendPerTick} share of the way to {@code target} per tick.
     *
     * <p>Geometric in the tick count rather than linear, for the reason the friction above is: closing a
     * fraction of the <em>remaining</em> difference compounds, so the exponent is the tick count and one
     * step of two ticks agrees with two steps of one. A blend of exactly {@code 1} snaps, which
     * {@link Math#pow(double, double)} gives for free as zero for any positive exponent. The same form
     * the terrain layer blends its angles with, and it is repeated here rather than shared because that
     * one is internal and this function is published.
     *
     * <p>Both ends of the range are identities and both are reached in practice. {@code 1} snaps, which is
     * {@link MotorResponse#manualHeatBlendPerTick()}'s own default; {@code 0} leaves the value exactly
     * where it was, which is what {@link #automaticHeatRate} passes for the one regime that does no
     * cooling at all — and it is exact rather than approximate, because {@code pow(1, ticks)} is exactly
     * {@code 1}. Outside {@code [0, 1]} the base goes negative and a fractional step yields
     * {@code NaN}, which is why the two cooling rates are refused above one where they are declared.
     *
     * @param current      where the value is
     * @param target       where it is being asked to go
     * @param blendPerTick share of the remaining difference closed each tick, in {@code [0, 1]}; both ends
     *                     are identities, and outside the range the result is not a number
     * @param ticks        elapsed ticks, positive
     * @return the value after {@code ticks} of blending
     */
    @Contract(pure = true)
    private static float blendToward(float current, float target, float blendPerTick, float ticks) {
        final float retained = (float) Math.pow(1.0D - blendPerTick, ticks);
        return current + (target - current) * (1F - retained);
    }

    /** {@code value} folded into the unit range heat is measured in. */
    @Contract(pure = true)
    private static float clampUnit(float value) {
        return Math.clamp(value, 0F, 1F);
    }

    /**
     * Which way the vehicle is drifting this step, or {@link TurnSide#NONE}.
     *
     * <h2>Derived, never latched, and that is the design</h2>
     * Four conditions, all of them read from this step's own inputs, so a drift lasts exactly as long as
     * they hold. There is no field to get stuck, nothing to time out, and no state in which a vehicle is
     * drifting for a reason nobody can see. In particular it ends on its own when the rider lets go of
     * either key, when the vehicle slows below the gate, when the seat empties — an empty seat is
     * {@link RiderIntent#NONE}, whose jump flag is false — and when the rider's connection drops.
     *
     * <h2>The steering key is a held condition, not a trigger</h2>
     * The one decision in here worth arguing about. Latching the side at the instant the jump key went
     * down would let a vehicle keep its full drift lean on while travelling in a straight line, which
     * looks like a bug and is not what the requirement says: a drift is "jump <em>plus</em> a direction",
     * and with no direction held there is nothing to drift along. Re-reading the key every step also
     * makes a mid-drift reversal free — the opposite key simply returns the other side, on the same step,
     * with the yaw rate and the lean sign following it — where a latch would have needed an edge detector
     * and a rule for what happens if both are pressed.
     *
     * <p>The cost is that a momentary key release costs a little lean. That is paid for by the blend:
     * the lean eases out and back rather than snapping, so the easing <em>is</em> the grace period, and
     * it needs no key to describe it.
     *
     * @param state    where the vehicle is in its own motion, for the speed gate
     * @param steering what the rider is asking for
     * @param profile  how this vehicle drives, which says whether it drifts at all and how slowly
     * @return the side, or {@link TurnSide#NONE}
     */
    @Contract(pure = true)
    private static @NotNull TurnSide driftSide(
            @NotNull VehicleState state,
            @NotNull VehicleSteering steering,
            @NotNull VehicleProfile profile
    ) {
        if (!profile.drifts() || !steering.jumping()) {
            return TurnSide.NONE;
        }
        final TurnSide steered = steering.steeredSide();
        if (!steered.isSide()) {
            // The requirement, by construction rather than by a branch that could be forgotten: there is
            // no path below this line that produces a side, so the jump key alone can never drift.
            return TurnSide.NONE;
        }
        // The magnitude, so a vehicle reversing fast enough is eligible and one creeping either way is
        // not. A reverse top speed below the gate therefore makes a reverse drift unreachable without
        // the operator lowering the gate, which is the behaviour the profile documents.
        if (Math.abs(state.forwardSpeedBlocksPerTick()) < profile.driftMinSpeedBlocksPerTick()) {
            return TurnSide.NONE;
        }
        return steered;
    }

    /**
     * {@code speed} moved toward {@code target} over {@code ticks}, clamped to the profile's limits.
     *
     * <p>Three regimes, and which one applies is decided by what the change does to the speed's
     * magnitude rather than by the sign of the input. That is what makes a rider who slams from full
     * ahead to full astern get the braking rate until the vehicle has stopped and the acceleration rate
     * afterwards, without the caller having to notice the crossing.
     *
     * @param speed        current speed along this axis
     * @param target       the speed the rider is asking for
     * @param profile      the rates and the friction
     * @param ticks        elapsed ticks
     * @param positiveLimit the profile's whole envelope in the positive direction, boost and a full
     *                      furnace included. Never this step's factor; see the class note, point 3
     * @param negativeLimit the profile's whole envelope in the negative direction, as a positive figure
     * @param torqueFactor what the furnace multiplies the <em>acceleration</em> by at this step's heat.
     *                      Exactly {@code 1F} for an axis the motor does not drive, and exactly
     *                      {@code 1F} at zero heat, so every multiplication below is bit-for-bit what it
     *                      was before the motor existed
     * @return the new speed
     */
    private static float approach(
            float speed,
            float target,
            @NotNull VehicleProfile profile,
            float ticks,
            float positiveLimit,
            float negativeLimit,
            float torqueFactor
    ) {
        final float moved;
        if (target == 0F) {
            // Coasting. Geometric in the tick count, so the result is step-size independent; see the
            // class note. A friction of exactly 1 stops the vehicle dead, which Math.pow gives for
            // free as 0 for any positive exponent.
            moved = speed * (float) Math.pow(1.0D - profile.frictionPerTick(), ticks);
        } else {
            // Positive when the change pushes the speed further from zero, so zero itself counts as
            // accelerating — which is right: a stationary vehicle being asked to move is not braking.
            final boolean gaining = speed * (target - speed) >= 0F;
            // The accelerating branch only. Braking stays cold, so a hot vehicle is not also a better
            // stopper and the stopping distance stays a property of the profile alone — see the class
            // note, point 4.
            final float rate = gaining
                    ? profile.accelerationBlocksPerTickSquared() * torqueFactor
                    : profile.brakingBlocksPerTickSquared();
            final float step = rate * ticks;
            moved = target > speed
                    ? Math.min(target, speed + step)
                    : Math.max(target, speed - step);
        }
        // A rail rather than a shaper: the envelope is what this profile can ever reach, so the only
        // thing it catches is a speed carried over from a profile that has since been narrowed.
        return Math.clamp(moved, -negativeLimit, positiveLimit);
    }
}
