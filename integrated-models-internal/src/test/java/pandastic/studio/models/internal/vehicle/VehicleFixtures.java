package pandastic.studio.models.internal.vehicle;

import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.rig.ProfileBounds;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.api.rig.RigBounds;
import pandastic.studio.models.api.rig.RigKind;
import pandastic.studio.models.api.rig.RigSeat;
import pandastic.studio.models.api.rig.SeatBounds;
import pandastic.studio.models.api.vehicle.ControlScheme;
import pandastic.studio.models.api.vehicle.MotorBounds;
import pandastic.studio.models.api.vehicle.MotorResponse;
import pandastic.studio.models.api.vehicle.TerrainBounds;
import pandastic.studio.models.api.vehicle.TerrainResponse;
import pandastic.studio.models.api.vehicle.VehicleBounds;
import pandastic.studio.models.api.vehicle.VehicleKind;
import pandastic.studio.models.api.vehicle.Vehicle;
import pandastic.studio.models.api.vehicle.VehicleProfile;
import pandastic.studio.models.api.vehicle.VehicleRiderView;
import pandastic.studio.models.api.vehicle.VehicleSeat;
import pandastic.studio.models.api.vehicle.VehicleState;
import pandastic.studio.models.api.vehicle.VehicleSteering;
import pandastic.studio.models.internal.sim.SimulationClock;

import java.lang.reflect.Proxy;

/**
 * The rig, bounds, profile and settings the vehicle tests in this package share.
 *
 * <h2>Why none of the numbers are the shipped defaults</h2>
 * Because a test built on the production defaults cannot tell a layer that reads its configuration from
 * one that ignores it and happens to agree. Every figure here is deliberately odd — a control period of
 * three ticks, a local-step threshold of two blocks, a rest speed of a twentieth — so that an assertion
 * about it is an assertion about the configuration being honoured.
 */
final class VehicleFixtures {

    static final @NotNull RigBounds RIG_BOUNDS = new RigBounds(64);

    static final @NotNull ProfileBounds PROFILE_BOUNDS =
            new ProfileBounds(0.1F, 100F, 50F, 50F, 8F, 1F, 90F);

    /**
     * Terrain ceilings wide enough for any response a test here describes, so that a refusal in these
     * tests is about the layer under test rather than about the operator's angles.
     */
    static final @NotNull TerrainBounds TERRAIN_BOUNDS =
            new TerrainBounds(30F, 25F, 20F, 1F, 8, 0.05F);

    /**
     * Ceilings wide enough for any profile a test here describes.
     *
     * <p>The drift ceiling is three rather than the shipped two, for the reason every other figure in
     * this class is unusual: a test that happened to agree with the production default could not tell a
     * layer that reads its bounds from one that hardcodes them. Note that it also has to be above one,
     * or every drifting fixture in this package would be refused before the layer under test ran.
     */
    static final @NotNull VehicleBounds VEHICLE_BOUNDS =
            new VehicleBounds(2F, 1F, 45F, 4F, 3F, TERRAIN_BOUNDS);

    /** Heat ratio ceilings wide enough for any motor a test here describes. */
    static final @NotNull MotorBounds MOTOR_BOUNDS = new MotorBounds(2F, 4F);

    /**
     * {@link #VEHICLE_BOUNDS} again, admitting a motor and a profile that keeps an eighth of its turn
     * rate at top speed.
     *
     * <p>Note that {@link #VEHICLE_BOUNDS} is the six-argument compatibility form and therefore carries
     * {@link VehicleBounds#NO_MOTOR}, which admits no furnace at all — so a test that needs one has to
     * say so through these.
     */
    static final @NotNull VehicleBounds HOT_VEHICLE_BOUNDS =
            new VehicleBounds(2F, 1F, 45F, 4F, 3F, 0.125F, TERRAIN_BOUNDS, MOTOR_BOUNDS);

    /**
     * {@link #TERRAIN_BOUNDS} again, permitting a launch.
     *
     * <p>Needed as its own constant rather than widened in place, and that is the point of it: the
     * six-argument {@code TerrainBounds} form supplies a launch ceiling of <strong>zero</strong>, so
     * every existing fixture here refuses a launching response and goes on proving that the grounded
     * path is untouched. A test about a jump has to say so.
     *
     * <p>One rather than something odd, because this is the one ceiling whose own upper bound is one —
     * the api refuses an efficiency above it — so "wide enough for any response a test here describes"
     * and "the production default" are the same number and there is no third value to pick.
     */
    static final @NotNull TerrainBounds LAUNCH_TERRAIN_BOUNDS =
            new TerrainBounds(30F, 25F, 20F, 1F, 8, 0.05F, 1F);

    /** {@link #HOT_VEHICLE_BOUNDS} again, with the terrain ceilings that permit a launch. */
    static final @NotNull VehicleBounds LAUNCH_VEHICLE_BOUNDS =
            new VehicleBounds(2F, 1F, 45F, 4F, 3F, 0.125F, LAUNCH_TERRAIN_BOUNDS, MOTOR_BOUNDS);

    /** Four seats and a blocks-sized trim, so neither ceiling is the thing a seat test is about. */
    static final @NotNull SeatBounds SEAT_BOUNDS = new SeatBounds(4, 2F);

    private VehicleFixtures() {
    }

    /**
     * A rig with one bone and one driver's seat on the locator {@code saddle}.
     *
     * <p>One seat rather than none, because every test about stepping needs somebody whose input is read
     * and the driver's seat is where that somebody sits. The locator's name is deliberately not the
     * bone's: a seat is a locator and a seat naming a bone is the mistake the layer reports rather than
     * honours, so a fixture that blurred the two would make a passing test meaningless.
     */
    static @NotNull Rig rig() {
        return Rig.builder("cart", "cart-model", RIG_BOUNDS, PROFILE_BOUNDS)
                .root("body")
                .kind(RigKind.VEHICLE)
                .seatBounds(SEAT_BOUNDS)
                .seat(RigSeat.of("saddle", "saddle", true))
                .build();
    }

    /**
     * A rig whose four seats cover every outcome a seat can have.
     *
     * <p>In file order, which is the order riders are offered them: the driver's seat on a real locator,
     * a passenger's seat on a real locator with an offset, a seat naming a <em>bone</em> — the rigger's
     * mistake — and a seat naming something the model does not carry at all. Three of the four states
     * matter more than the one that works, because two of them are what an operator will actually meet:
     * no model in this repository contains a locator yet.
     */
    static @NotNull Rig seatedRig() {
        return Rig.builder("coach", "coach-model", RIG_BOUNDS, PROFILE_BOUNDS)
                .root("body")
                .kind(RigKind.VEHICLE)
                .seatBounds(SEAT_BOUNDS)
                .seat(RigSeat.of("driver", "saddle", true))
                .seat(new RigSeat("pillion", "pillion", false, 0.25F, 0.5F, -0.75F))
                .seat(RigSeat.of("crate", "mount", false))
                .seat(RigSeat.of("ghost", "nowhere", false))
                .build();
    }

    /** The locators {@link #rig()}'s single seat resolves against: one, half a block up. */
    static @NotNull FakeSeatLocators locators() {
        return new FakeSeatLocators().locator("saddle", 0D, 0.5D, 0D);
    }

    /**
     * The locators {@link #seatedRig()} resolves against.
     *
     * <p>Two genuine locators, one ordinary bone called {@code mount} — the bone four of this
     * repository's models carry, which is not a seat and must not become one — and nothing at all for the
     * fourth seat.
     */
    static @NotNull FakeSeatLocators seatedLocators() {
        return new FakeSeatLocators()
                .locator("saddle", 0D, 1D, 0.5D)
                .locator("pillion", 0D, 1D, -0.5D)
                .bone("mount");
    }

    /**
     * A vehicle that reaches a block a tick, turns ten degrees a tick and halves its speed each tick
     * while coasting.
     *
     * <p>The friction of a half makes the geometric decay exact in binary, which is what lets a test
     * assert where the vehicle ends up rather than that it ended up roughly there.
     */
    static @NotNull VehicleProfile profile() {
        return VehicleProfile.builder(VEHICLE_BOUNDS)
                .forwardSpeed(1F)
                .reverseSpeed(0.5F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .build();
    }

    /**
     * {@link #profile()} with a kind and a terrain response.
     *
     * <p>The speeds are the same, so a terrain assertion is never also an assertion about how fast the
     * vehicle is: a full-rate turn is ten degrees a tick and full acceleration is a quarter of a block
     * per tick squared, both of which make the fraction of a full-rate input exact rather than
     * approximate.
     *
     * @param kind    the medium, which selects the terms honoured
     * @param terrain the ceilings, which must be inside {@link #TERRAIN_BOUNDS}
     */
    static @NotNull VehicleProfile terrainProfile(
            @NotNull VehicleKind kind,
            @NotNull TerrainResponse terrain
    ) {
        return VehicleProfile.builder(VEHICLE_BOUNDS)
                .forwardSpeed(1F)
                .reverseSpeed(0.5F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .kind(kind)
                .terrain(terrain)
                .build();
    }

    /**
     * {@link #terrainProfile} again, keeping only a quarter of its turn rate at its top speed of one.
     *
     * <p>A quarter so the arithmetic is exact in binary: the authority at half speed is
     * {@code 1 - 0.5 x 0.75 = 0.625} and the rate in force there is 6.25 degrees a tick.
     *
     * @param kind    the medium, which selects the terms honoured
     * @param terrain the ceilings, which must be inside {@link #TERRAIN_BOUNDS}
     */
    static @NotNull VehicleProfile heavySteeringProfile(
            @NotNull VehicleKind kind,
            @NotNull TerrainResponse terrain
    ) {
        return VehicleProfile.builder(HOT_VEHICLE_BOUNDS)
                .forwardSpeed(1F)
                .reverseSpeed(0.5F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .driftTurn(2F)
                .driftMinSpeed(0.1F)
                .turnAuthority(0.25F)
                .kind(kind)
                .terrain(terrain)
                .build();
    }

    /**
     * {@link #terrainProfile} again, with a furnace that doubles the acceleration at full heat.
     *
     * <p>Two rather than the sled's figure because it has to be exact in binary, and the acceleration
     * is the only term the pitch denominator reads.
     *
     * @param kind    the medium, which selects the terms honoured
     * @param terrain the ceilings, which must be inside {@link #TERRAIN_BOUNDS}
     */
    static @NotNull VehicleProfile motoredProfile(
            @NotNull VehicleKind kind,
            @NotNull TerrainResponse terrain
    ) {
        return VehicleProfile.builder(HOT_VEHICLE_BOUNDS)
                .forwardSpeed(1F)
                .reverseSpeed(0.5F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .kind(kind)
                .terrain(terrain)
                .motor(MotorResponse.builder()
                        .throttleHeat(0.004F)
                        .coastCool(0.002F)
                        .brakeCool(0.012F)
                        .speedMultiplier(1.5F)
                        .torqueMultiplier(2F)
                        .build())
                .build();
    }

    /**
     * {@link #strafingProfile()} with a kind and a terrain response, for the bank's other denominator.
     *
     * <p>Under {@link ControlScheme#STRAFING} the lean is scaled by the side speed rather than by the
     * yaw rate, and the two are different code paths with the same ceiling.
     */
    static @NotNull VehicleProfile strafingTerrainProfile(
            @NotNull VehicleKind kind,
            @NotNull TerrainResponse terrain
    ) {
        return VehicleProfile.builder(VEHICLE_BOUNDS)
                .forwardSpeed(1F)
                .strafeSpeed(0.5F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .controls(ControlScheme.STRAFING)
                .kind(kind)
                .terrain(terrain)
                .build();
    }

    /**
     * A response that reaches its angle in one tick, so a test can assert on the target itself.
     *
     * <p>A blend of exactly one snaps, which is legal and is the only setting under which the angle a
     * step produces <em>is</em> the angle the ceilings and the inputs describe. Every other blend makes
     * an assertion about a target also an assertion about the blend.
     *
     * @param bank       the roll at a full-rate turn
     * @param slope      the pitch on the steepest grade
     * @param accel      the pitch under full acceleration
     * @param stepHeight the tallest step, in blocks
     * @param stepTicks  how many ticks a climb is spread over
     */
    static @NotNull TerrainResponse snapping(
            float bank,
            float slope,
            float accel,
            float stepHeight,
            int stepTicks
    ) {
        return new TerrainResponse(bank, slope, accel, stepHeight, stepTicks, 1F);
    }

    /**
     * {@link #snapping} again, with a launch and a run-up rate of its own.
     *
     * <p>The grade blend is a separate argument rather than inheriting the snapping angle blend, because
     * the two are deliberately independent terms and a fixture that shared them could not tell a layer
     * reading the right one from a layer reading the other. Pass {@code 1F} for a run-up that snaps,
     * which is what a test about the launch expression rather than about the run-up wants.
     *
     * @param bank       the roll at a full-rate turn
     * @param slope      the pitch on the steepest grade
     * @param stepHeight the tallest step, in blocks
     * @param stepTicks  how many ticks a climb is spread over
     * @param efficiency the share of its own speed the vehicle redirects upward off a ramp
     * @param gradeBlend the share of the grade difference closed each tick
     */
    static @NotNull TerrainResponse launching(
            float bank,
            float slope,
            float stepHeight,
            int stepTicks,
            float efficiency,
            float gradeBlend
    ) {
        return new TerrainResponse(bank, slope, 0F, stepHeight, stepTicks, 1F, 0F, 1F, 0F, 0,
                efficiency, gradeBlend);
    }

    /**
     * {@link #terrainProfile} again, against the bounds that permit a launch.
     *
     * <p>Every driving figure is the same, so a launch assertion is never also an assertion about how
     * fast the vehicle is: a top speed of one block a tick makes {@code E · speed · sinθ} exactly
     * {@code sinθ}.
     *
     * @param kind    the medium, which gates the launch through {@code followsSlope()}
     * @param terrain the ceilings, which must be inside {@link #LAUNCH_TERRAIN_BOUNDS}
     */
    static @NotNull VehicleProfile launchProfile(
            @NotNull VehicleKind kind,
            @NotNull TerrainResponse terrain
    ) {
        return VehicleProfile.builder(LAUNCH_VEHICLE_BOUNDS)
                .forwardSpeed(1F)
                .reverseSpeed(0.5F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .kind(kind)
                .terrain(terrain)
                .build();
    }

    /** {@link #settings()} against the bounds that permit a launch, with a one-tick control period. */
    static @NotNull VehicleSettings launchSettings() {
        return new VehicleSettings(LAUNCH_VEHICLE_BOUNDS, 1L, 6F, 2F, 0.05F, seatSettings());
    }

    /** The same vehicle under the other control scheme. */
    static @NotNull VehicleProfile strafingProfile() {
        return VehicleProfile.builder(VEHICLE_BOUNDS)
                .forwardSpeed(1F)
                .strafeSpeed(0.5F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .controls(ControlScheme.STRAFING)
                .build();
    }

    /**
     * Settings whose every figure is unusual: a three-tick control period, a six-tick clamp, a two-block
     * local-step threshold and a rest speed of a twentieth of a block a tick.
     */
    static @NotNull VehicleSettings settings() {
        return new VehicleSettings(VEHICLE_BOUNDS, 3L, 6F, 2F, 0.05F, seatSettings());
    }

    /**
     * {@link #settings()} against the bounds that admit a furnace, with a one-tick control period.
     *
     * <p>The bounds matter only to a profile validated through the binder, but carrying the wide ones
     * here keeps a motored fixture's settings and its profile describing the same server. The period is
     * one rather than three because a test that steps by hand and asserts on the heat should not also be
     * asserting about a period.
     */
    static @NotNull VehicleSettings hotSettings() {
        return new VehicleSettings(HOT_VEHICLE_BOUNDS, 1L, 6F, 2F, 0.05F, seatSettings());
    }

    /** The same settings with a different control period, for the reload path. */
    static @NotNull VehicleSettings settingsWithPeriod(long controlPeriodTicks) {
        return new VehicleSettings(VEHICLE_BOUNDS, controlPeriodTicks,
                Math.max(6F, controlPeriodTicks), 2F, 0.05F, seatSettings());
    }

    /**
     * Seat settings whose every figure is as deliberately odd as the rest of this class.
     *
     * <p>A carrier type nobody would default to, a trim of a quarter block, a three-block carrier step
     * ceiling and a tenth-of-a-block deadband — each large enough to be asserted against without a
     * tolerance and none of them the shipped default, so a test that agrees with the configuration is
     * testing that the configuration is read.
     *
     * <p>The chart's labels are plain words rather than the shipped MiniMessage, because a test about
     * alignment and about which state a seat is in should not also be a test of a colour tag.
     */
    static @NotNull SeatSettings seatSettings() {
        return new SeatSettings("MAGMA_CUBE", 0.25F, 3F, 0.1F, true, chartLabels());
    }

    /** The same seat settings with the chart switched off, which is the operator's own verbosity key. */
    static @NotNull SeatSettings silentSeatSettings() {
        return new SeatSettings("MAGMA_CUBE", 0.25F, 3F, 0.1F, false, chartLabels());
    }

    /**
     * The usual settings with a terrain response for every kind that a profile can inherit.
     *
     * <p>Deliberately not inert, because the whole of what the inheritance does is visible only when the
     * default is something: a vehicle whose profile says nothing about terrain and whose server does
     * either keeps behaving exactly as before, or picks the server's answer up, and only a non-identity
     * default can tell the two apart.
     */
    static @NotNull VehicleSettings settingsWithTerrainDefaults() {
        return new VehicleSettings(VEHICLE_BOUNDS, 3L, 6F, 2F, 0.05F, seatSettings(),
                new VehicleSettings.TerrainDefaults(
                        snapping(8F, 20F, 0F, 1F, 3),
                        TerrainResponse.banking(12F, 1F),
                        TerrainResponse.banking(6F, 1F),
                        snapping(10F, 0F, 14F, 0F, 1)));
    }

    /**
     * {@link #settingsWithTerrainDefaults()} again, against bounds that admit a furnace.
     *
     * <p>Needed because the binder validates a consumer's profile against the bounds its <em>settings</em>
     * carry, and {@link #VEHICLE_BOUNDS} is the compatibility form whose motor ceilings admit only the
     * identity. A test about what the terrain inheritance preserves must not be refused before the
     * inheritance happens.
     */
    static @NotNull VehicleSettings hotSettingsWithTerrainDefaults() {
        return new VehicleSettings(HOT_VEHICLE_BOUNDS, 3L, 6F, 2F, 0.05F, seatSettings(),
                new VehicleSettings.TerrainDefaults(
                        snapping(8F, 20F, 0F, 1F, 3),
                        TerrainResponse.banking(12F, 1F),
                        TerrainResponse.banking(6F, 1F),
                        snapping(10F, 0F, 14F, 0F, 1)));
    }

    /**
     * The usual settings with a rule about how often the ground may be read.
     *
     * <p>A one-tick control period rather than the three the rest of this class uses, because a sampling
     * assertion is about how many of a vehicle's <em>steps</em> take a reading and a period of three
     * would make every figure here a question about the period as well. The period only decides how often
     * the platform dispatches the body, and these tests dispatch it by hand.
     *
     * @param sampling how often a reading may be taken
     */
    static @NotNull VehicleSettings settingsWithSampling(@NotNull TerrainSampling sampling) {
        return new VehicleSettings(VEHICLE_BOUNDS, 1L, 6F, 2F, 0.05F, seatSettings(),
                VehicleSettings.TerrainDefaults.INERT, sampling);
    }

    /**
     * The usual settings with a rule about what a rider HUD may cost.
     *
     * <p>A one-tick control period rather than the three the rest of this class uses, because a cadence
     * assertion is about how many of a vehicle's <em>steps</em> send and a period of three would make
     * every figure a question about the period as well. The period only decides how often the platform
     * dispatches the body, and these tests dispatch it by hand.
     *
     * @param hud what the operator permits
     */
    static @NotNull VehicleSettings settingsWithHud(@NotNull HudSettings hud) {
        return new VehicleSettings(VEHICLE_BOUNDS, 1L, 6F, 2F, 0.05F, seatSettings(),
                VehicleSettings.TerrainDefaults.INERT, TerrainSampling.EVERY_STEP, hud);
    }

    /** Settings carrying {@code seats}, for a test about one seat figure. */
    static @NotNull VehicleSettings settingsWithSeats(@NotNull SeatSettings seats) {
        return new VehicleSettings(VEHICLE_BOUNDS, 3L, 6F, 2F, 0.05F, seats);
    }

    /** Chart labels with no markup in them, so an assertion can be about the text. */
    static @NotNull SeatSettings.Chart chartLabels() {
        return new SeatSettings.Chart(
                "top <title>",
                "chart <rig> on <model> (<declared>)",
                "| ",
                "<seat>",
                "LOCATOR",
                "BONE",
                "MISSING",
                "driver",
                "passenger",
                "offset <x> <y> <z>",
                "on-locator",
                "end <usable>/<declared> usable, <unusable> unusable",
                "fix the locator",
                "bottom",
                2);
    }

    /**
     * A {@link Plugin} with a name and an identity, and nothing else.
     *
     * <p>Names are how the HUD registry keys an owner — it deliberately holds no {@link Plugin}
     * reference, because one would pin that plugin's classloader for as long as the entry lived — so a
     * stub needs to answer exactly that and to have a distinct identity.
     *
     * @param name the plugin's name
     * @return the plugin
     */
    static @NotNull Plugin plugin(@NotNull String name) {
        return (Plugin) Proxy.newProxyInstance(
                VehicleFixtures.class.getClassLoader(),
                new Class<?>[]{Plugin.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "StubPlugin[" + name + ']';
                    default -> null;
                });
    }

    /** The driver's seat of {@link #rig()}, with its index. */
    static @NotNull VehicleSeat driverSeat() {
        return new VehicleSeat(0, RigSeat.of("saddle", "saddle", true));
    }

    /** A passenger's seat, for a view that is not the driver's. */
    static @NotNull VehicleSeat passengerSeat() {
        return new VehicleSeat(1, RigSeat.of("pillion", "pillion", false));
    }

    /**
     * One rider's view, for a test about what an element or a dispatch does with one.
     *
     * @param driver whether to put them in the driver's seat
     * @param state  how the vehicle is moving
     * @return the view
     */
    static @NotNull VehicleRiderView view(boolean driver, @NotNull VehicleState state) {
        return new VehicleRiderView(stubVehicle(), StubPlayer.named(driver ? "Driver" : "Passenger"),
                driver ? driverSeat() : passengerSeat(), driver, state, VehicleSteering.NEUTRAL,
                0.25F, 1F);
    }

    /**
     * A {@link Vehicle} that exists only to be a non-null reference in a view.
     *
     * <p>A proxy whose handler throws for anything else, for the reason the api suite's own stub does:
     * the point of a {@link VehicleRiderView} is that an element's facts are already in it.
     */
    static @NotNull Vehicle stubVehicle() {
        return (Vehicle) Proxy.newProxyInstance(
                VehicleFixtures.class.getClassLoader(),
                new Class<?>[]{Vehicle.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "StubVehicle";
                    default -> throw new AssertionError("A HUD element or dispatch read "
                            + method.getName() + " off the vehicle; everything it needs is on the view");
                });
    }

    /**
     * A clock the test advances by hand.
     *
     * <p>Starts at a large negative value on purpose: {@link System#nanoTime()}'s origin is arbitrary and
     * genuinely is negative on some JVMs, so anything that assumed a positive or zero-based reading would
     * pass against a clock starting at zero and fail in production.
     */
    static final class SteppableClock implements SimulationClock {

        private long nanos = -9_000_000_000L;

        @Override
        public long nanoTime() {
            return this.nanos;
        }

        /** Advances by whole server ticks, which is the unit every speed in this layer is in. */
        void advanceTicks(double ticks) {
            this.nanos += Math.round(ticks * (double) VehicleStepper.NANOS_PER_TICK);
        }

        void advanceNanos(long by) {
            this.nanos += by;
        }
    }
}
