package pandastic.studio.models.api.vehicle;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

/**
 * The sled navicraft actually ships, term for term, and the one fixture in this package that uses
 * production defaults on purpose.
 *
 * <h2>Why this contradicts {@link VehicleFixtures}' rule, and why that is right here</h2>
 * {@link VehicleFixtures} states that its figures are "deliberately not the shipped defaults", because a
 * test built on production values cannot tell a layer that reads its configuration from one that ignores
 * it and happens to agree. That rule is about <em>mechanism</em>, and every test that asks a mechanism
 * question must keep following it.
 *
 * <p>The tests built on this fixture ask a different kind of question, and it is one the fixture figures
 * cannot answer: <em>is the tuning the operator will actually drive the tuning the requirement
 * describes?</em> "Braking reduces the heat drastically compared with simply lifting off" is a claim about
 * a ratio between two real rates over the window each one is reachable for, and a ratio measured against
 * round invented numbers proves only that the arithmetic multiplies. So these figures are copied, and the
 * copy is the point: if a shipped default moves, a test here fails and whoever moved it is told what it
 * cost the <em>feel</em> rather than only what it cost an equality.
 *
 * <p>Three files are mirrored, and the split is navicraft's own:
 * <ul>
 *   <li>{@code plugins/navicraft/vehicles/sled.yml} — the chassis, every term of it a constant below.</li>
 *   <li>{@code plugins/navicraft/vehicles/sled_motor.yml} — the furnace, likewise.</li>
 *   <li>{@code SledProfiles.STOCK_BOUNDS}, which itself mirrors the engine's own {@code vehicle.yml}
 *       defaults — so a profile this fixture builds is one the shipped server would admit, and one it
 *       could not build is one {@code /navicraft sled spawn} would refuse by name.</li>
 * </ul>
 *
 * <h2>One fixture, not three</h2>
 * Three separate mirrors of these same numbers existed in this package at one point, each built by a
 * different measurement pass. Two files stating one fact is a drift waiting to happen, so there is one
 * here and {@link VehicleDriveSim} — the one harness — asks it for every profile it drives. The
 * {@code authority} parameter is the only axis any caller needs: the before-and-after radius curves are
 * two profiles off <em>one</em> chassis, and that comparison is the reason speed-sensitive steering can be
 * measured at all.
 */
final class ShippedSledFixture {

    // ------------------------------------------------------------------ sled.yml, the chassis

    /** {@code forward_speed_blocks_per_tick}. */
    static final float TOP_SPEED = 0.42F;

    /** {@code reverse_speed_blocks_per_tick}. */
    static final float REVERSE_SPEED = 0.08F;

    /** {@code acceleration_blocks_per_tick_squared}. */
    static final float ACCELERATION = 0.018F;

    /** {@code braking_blocks_per_tick_squared}. */
    static final float BRAKING = 0.030F;

    /** {@code friction_per_tick}. */
    static final float FRICTION = 0.02F;

    /** {@code turn_rate_degrees_per_tick}. */
    static final float TURN_RATE = 3.5F;

    /** {@code turn_authority_at_top_speed}: the share of the rate kept flat out. */
    static final float TURN_AUTHORITY = 0.45F;

    /**
     * The authority that is no authority at all, which is every vehicle's behaviour before 2.1.0.
     *
     * <p>Structure rather than a tuning: {@code 1} is the multiplicative identity, so a profile carrying
     * it turns at exactly the rate it declares at every speed. It is what the "before" half of every
     * radius comparison is driven with.
     */
    static final float SPEED_BLIND_AUTHORITY = 1F;

    /** {@code boost_multiplier}. */
    static final float BOOST_MULTIPLIER = 1.5F;

    /** {@code drift_turn_multiplier}. */
    static final float DRIFT_TURN_MULTIPLIER = 1.7F;

    /** {@code drift_min_speed_blocks_per_tick}: the gate a drift needs to engage. */
    static final float DRIFT_GATE = 0.12F;

    // ------------------------------------------------------------------ sled_motor.yml, the furnace

    /** {@code heat_throttle_gain_per_tick}. */
    static final float THROTTLE_HEAT = 0.004F;

    /** {@code heat_drift_gain_per_tick}. */
    static final float DRIFT_HEAT = 0.006F;

    /**
     * {@code heat_coast_cool_per_tick}: the share of the <em>current</em> heat a coasting tick removes.
     *
     * <p>The lever that sets the commitment reward, and the one key whose unit changed when the cooling
     * became proportional. A 20-tick corner lift costs 33.2% of the gauge at this value, where the old
     * absolute 0.002 cost 4.0%; the furnace's half-life coasting is 34.3 ticks and it takes 149 ticks —
     * 7.45 s — to fall under 0.05, which is what "it cools down when you stop accelerating for a while"
     * asks for.
     */
    static final float COAST_COOL = 0.020F;

    /**
     * {@code heat_brake_cool_per_tick}: the same share on the brakes, and exactly {@code 6 x} the coast.
     *
     * <p>The only independent dial in the motor: measured, the furnace's own contribution to a minute of
     * commitment is 27.188 blocks at every one of 0.040, 0.060, 0.090, 0.120 and 0.160 — because the
     * comparison never presses the brake — while a racing lap's mean heat moves 0.969 / 0.935 / 0.866 /
     * 0.791 / 0.698. So coast sets the reward and brake sets only what a technical track costs.
     */
    static final float BRAKE_COOL = 0.120F;

    /** {@code heat_boost_impulse}. */
    static final float BOOST_IMPULSE = 0.35F;

    /** {@code boost_duration_ticks}. */
    static final float BOOST_DURATION_TICKS = 30F;

    /** {@code boost_cooldown_ticks}. */
    static final float BOOST_COOLDOWN_TICKS = 100F;

    /** {@code heat_speed_multiplier}: what a full furnace buys on the top speed. */
    static final float HEAT_SPEED_MULTIPLIER = 1.15F;

    /** {@code heat_torque_multiplier}: what it buys on the acceleration. */
    static final float HEAT_TORQUE_MULTIPLIER = 2F;

    // ------------------------------------------------------------------ the engine's own figures

    /**
     * {@code vehicle.yml rest_speed_blocks_per_tick}, a thousandth of a block a tick.
     *
     * <p>Mirrored from {@code internal.config.VehicleSettings.restSpeedBlocksPerTick()} because the one
     * regime boundary a harness cannot otherwise reach is <em>exactly zero speed</em>, and the only
     * producer of an exact zero is the engine's rest snap. See {@link VehicleDriveSim}.
     */
    static final float REST_SPEED = 0.001F;

    /** Ticks in a second of server time. A unit conversion, not a tuning. */
    static final float TICKS_PER_SECOND = 20F;

    private ShippedSledFixture() {
    }

    // ------------------------------------------------------------------ profiles

    /** The sled as it is driven today: the owner's chassis with the owner's furnace. */
    @Contract(value = "-> new", pure = true)
    static @NotNull VehicleProfile sled() {
        return sledWithAuthority(TURN_AUTHORITY, furnace());
    }

    /**
     * The same chassis with {@link MotorResponse#NONE}, which is {@code motor_enabled: false}.
     *
     * <p>The control for every "is the furnace felt" measurement: the two differ in the motor and in
     * nothing else, so a difference between them is the furnace and cannot be anything else. It is also
     * what a <em>cold</em> steady-state sweep needs, because a sled holding the throttle is otherwise
     * earning heat while the measurement is being taken.
     */
    @Contract(value = "-> new", pure = true)
    static @NotNull VehicleProfile sledWithoutMotor() {
        return sledWithAuthority(TURN_AUTHORITY, MotorResponse.NONE);
    }

    /**
     * The shipped chassis and furnace with a chosen steering authority.
     *
     * @param authority the share of the turn rate to keep at top speed; {@link #TURN_AUTHORITY} is
     *                  shipped and {@link #SPEED_BLIND_AUTHORITY} is the pre-2.1.0 behaviour
     * @return the profile
     */
    @Contract(value = "_ -> new", pure = true)
    static @NotNull VehicleProfile sledWithAuthority(float authority) {
        return sledWithAuthority(authority, furnace());
    }

    /**
     * The shipped chassis with a chosen steering authority and a chosen furnace.
     *
     * @param authority the share of the turn rate to keep at top speed
     * @param motor     the furnace to fit
     * @return the profile
     */
    @Contract(value = "_, _ -> new", pure = true)
    static @NotNull VehicleProfile sledWithAuthority(
            float authority,
            @NotNull MotorResponse motor
    ) {
        return VehicleProfile.builder(bounds())
                .forwardSpeed(TOP_SPEED)
                .reverseSpeed(REVERSE_SPEED)
                .acceleration(ACCELERATION)
                .braking(BRAKING)
                .friction(FRICTION)
                .turnRate(TURN_RATE)
                .boost(BOOST_MULTIPLIER)
                .driftTurn(DRIFT_TURN_MULTIPLIER)
                .driftMinSpeed(DRIFT_GATE)
                .turnAuthority(authority)
                .motor(motor)
                .build();
    }

    // ------------------------------------------------------------------ furnaces

    /** {@code sled_motor.yml}, term for term. */
    @Contract(value = "-> new", pure = true)
    static @NotNull MotorResponse furnace() {
        return furnaceBuilder().build();
    }

    /**
     * The shipped furnace with its <em>speed</em> multiplier neutralised.
     *
     * <p>One of the two halves a site-isolation measurement needs: with this fitted, every figure the
     * furnace changes is a figure the <em>torque</em> multiplier changed, so "nothing happened" becomes
     * distinguishable from "one of the two halves happened".
     */
    @Contract(value = "-> new", pure = true)
    static @NotNull MotorResponse furnaceWithTorqueOnly() {
        return furnaceBuilder().speedMultiplier(1F).build();
    }

    /** The shipped furnace with its <em>torque</em> multiplier neutralised; the other isolation half. */
    @Contract(value = "-> new", pure = true)
    static @NotNull MotorResponse furnaceWithSpeedOnly() {
        return furnaceBuilder().torqueMultiplier(1F).build();
    }

    /**
     * The shipped furnace with both multipliers neutralised and all four driving rates left alone.
     *
     * <p>The strong cold-identity control: a furnace that still earns heat and still publishes a rate,
     * but whose heat buys nothing. Anything that differs between this and {@link MotorResponse#NONE} is a
     * path that reads heat somewhere nobody has named.
     *
     * <p>The boost pulse is deliberately dropped with the multipliers, and that is not a weakening of the
     * control. {@link MotorResponse#pulsesBoost()} changes <em>what the sprint key is</em> — a timed burst
     * with a cooldown rather than a key held live — so a profile carrying a burst duration is a different
     * vehicle whatever its heat buys, and including it here would make the identity fail for a reason that
     * has nothing to do with heat. That the two boost shapes differ is pinned on its own by
     * {@code MotorBoostTimerTest}.
     */
    @Contract(value = "-> new", pure = true)
    static @NotNull MotorResponse furnaceThatBuysNothing() {
        return furnaceBuilder()
                .speedMultiplier(1F)
                .torqueMultiplier(1F)
                .boostHeatImpulse(0F)
                .boostDuration(0F)
                .boostCooldown(0F)
                .build();
    }

    /** {@code vehicle.yml}'s shipped ceilings, as {@code SledProfiles.STOCK_BOUNDS} states them. */
    @Contract(value = "-> new", pure = true)
    static @NotNull VehicleBounds bounds() {
        return new VehicleBounds(0.5F, 0.2F, 9.0F, 2.5F, 2.0F, 0.25F,
                new TerrainBounds(45.0F, 45.0F, 30.0F, 1.5F, 10, 0.02F),
                new MotorBounds(HEAT_SPEED_MULTIPLIER, 3.0F));
    }

    private static MotorResponse.Builder furnaceBuilder() {
        return MotorResponse.builder()
                .transmission(MotorTransmission.AUTOMATIC)
                .throttleHeat(THROTTLE_HEAT)
                .driftHeat(DRIFT_HEAT)
                .coastCool(COAST_COOL)
                .brakeCool(BRAKE_COOL)
                .boostHeatImpulse(BOOST_IMPULSE)
                .boostDuration(BOOST_DURATION_TICKS)
                .boostCooldown(BOOST_COOLDOWN_TICKS)
                .speedMultiplier(HEAT_SPEED_MULTIPLIER)
                .torqueMultiplier(HEAT_TORQUE_MULTIPLIER);
    }
}
