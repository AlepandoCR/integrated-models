package pandastic.studio.models.internal.vehicle;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.RiderIntent;
import pandastic.studio.models.api.vehicle.TerrainResponse;
import pandastic.studio.models.api.vehicle.VehicleKind;
import pandastic.studio.models.api.vehicle.VehicleProfile;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Whether a rider arrives where the hull is going, on a vehicle whose own physics is about to move it.
 *
 * <h2>The defect this suite was written for, and it is older than the feature that made it matter</h2>
 * A control step reads the root <em>before</em> the root's own tick, because Folia runs the entity
 * schedulers — which is where a control step is dispatched from — and only then ticks the entities
 * ({@code MinecraftServer.tickServer}: the scheduler loop opens at bytecode 286 with
 * {@code EntityScheduler.executeTick()} at 353, and {@code tickChildren} at 479). Seats are placed from
 * that reading, and a carrier has gravity switched off, so it stays exactly where the pass put it while
 * the hull descends out from under it.
 *
 * <p>So the error is not a drift: it is a <strong>standing</strong> offset of one tick of the root's own
 * vertical movement, in the direction the root is moving. Stepping the platform's own recurrence
 * {@code v ← (v − 0.08) · 0.98} from the {@code −0.0784} a grounded tick leaves, a rider on a vehicle
 * driven off a cliff floats above the hull by
 *
 * <pre>
 *   0.078 blocks on the first airborne tick      0.585 after a two-block drop (8 ticks)
 *   0.447 after one block (5 ticks)              0.905 after five blocks (12 ticks)
 *   1.554 after twenty blocks (24 ticks)         3.920 at terminal velocity
 * </pre>
 *
 * and a rider on one thrown upward sinks into the deck by the climb speed instead. For scale, the roll
 * displacement {@link VehicleSeats#follow} already corrects is 0.57 blocks at the sled's deepest drift
 * lean, and that was judged worth fixing.
 *
 * <h2>Why both halves are here</h2>
 * The arithmetic is {@link VehicleSeats}' and the decision about <em>when</em> to supply it is
 * {@link VehicleImpl}'s, and the second half is where every silent failure lives: reading the pending
 * velocity on a grounded step would push every rider on the server downward every tick, because a
 * supported root carries a pending fall its own collision is about to discard.
 */
@DisplayName("vehicle seats: the root's own vertical carry")
final class VehicleSeatsVerticalCarryTest {

    private static final double EPSILON = 1.0E-9D;

    private static final RiderIntent FORWARD = RiderIntent.ofBits(RiderIntent.FORWARD_BIT);

    /**
     * Where {@link VehicleFixtures#rig()}'s one seat sits above the root, with nothing moving.
     *
     * <p>Half a block of locator, no seat offset at all, and a quarter of a block of the fixture's
     * carrier trim. Named because every assertion below is "the hull, plus this, plus the carry".
     */
    private static final double SEAT_ABOVE_ROOT = 0.5D + 0.25D;

    /** The root's world y at the start of every test here, so the figures read as world coordinates. */
    private static final double GROUND_Y = 64.0D;

    private final FakeVehicleHost host = new FakeVehicleHost();
    private final FakeVehicleVisual visual =
            new FakeVehicleVisual(this.host.sharedJournal()).locators(VehicleFixtures.locators());
    private final VehicleFixtures.SteppableClock clock = new VehicleFixtures.SteppableClock();
    private final SeatSettings settings = VehicleFixtures.seatSettings();
    private final List<Throwable> logged = new ArrayList<>();
    private final AtomicInteger stoppedCount = new AtomicInteger();

    private final Player driver = StubPlayer.named("driver");

    /** The root entity's reading, which every seat position is measured from. */
    private final VehicleSample root = new VehicleSample();

    // ------------------------------------------------------------------ the follow pass

    @Test
    @DisplayName("the carry lands on the seat target and on nothing else")
    void theCarryIsAddedToTheSeatTarget() {
        final VehicleSeats seats = seated();
        final FakeSeatCarrier carrier = this.host.onlyCarrier();

        // About four ticks into a fall.
        seats.follow(this.root, this.settings, 0F, 0F, -0.3D);

        assertAll(
                () -> assertEquals(1, carrier.moves()),
                () -> assertEquals(GROUND_Y - 0.3D + SEAT_ABOVE_ROOT, carrier.y(), EPSILON,
                        "the rider is placed where the hull is going, not where it was read"),
                () -> assertEquals(0D, carrier.x(), EPSILON, "a fall moves nothing horizontally"),
                () -> assertEquals(0D, carrier.z(), EPSILON)
        );
    }

    @Test
    @DisplayName("an upward carry sends the rider up, which is the launch case")
    void anUpwardCarryRaisesTheSeat() {
        // The same defect with the sign reversed, and the one the launch makes routine: a vehicle leaving
        // a forty-five degree ramp at full speed is handed 0.713 blocks per tick upward, so a rider seated
        // from the pre-tick reading alone sinks that far into the deck on the take-off step.
        final VehicleSeats seats = seated();
        final FakeSeatCarrier carrier = this.host.onlyCarrier();

        seats.follow(this.root, this.settings, 0F, 0F, 0.7128D);

        assertEquals(GROUND_Y + 0.7128D + SEAT_ABOVE_ROOT, carrier.y(), EPSILON);
    }

    @Test
    @DisplayName("a zero carry follows exactly as it always did, through all three forms")
    void aZeroCarryIsTheIdentityForEveryOlderForm() {
        // The regression guard the carry has to earn. A grounded vehicle is every vehicle most of the
        // time, and the double it computes has to be the one it always computed.
        final double expected = GROUND_Y + 1D + SEAT_ABOVE_ROOT;
        final double fromTwoArguments = followedY(seats -> seats.follow(this.root, this.settings));
        final double fromFourArguments =
                followedY(seats -> seats.follow(this.root, this.settings, 0F, 0F));
        final double fromExplicitZero =
                followedY(seats -> seats.follow(this.root, this.settings, 0F, 0F, 0.0D));

        assertAll(
                () -> assertEquals(expected, fromTwoArguments,
                        "bit for bit, because a grounded step must compute the identical target"),
                () -> assertEquals(fromTwoArguments, fromFourArguments),
                () -> assertEquals(fromTwoArguments, fromExplicitZero)
        );
    }

    @Test
    @DisplayName("the carry is not turned by the heading or by the roll")
    void theCarryIsNotTurnedByTheHeadingOrTheRoll() {
        // The composition, and the half a plausible-looking fix gets wrong. The roll is a ROTATION of the
        // locator about the model's own forward axis, conjugated through the heading; the carry is a
        // TRANSLATION of the whole model along the world's y. Conjugating the carry as well would claim
        // the root's pending fall is a point on the model, and a leaning vehicle would then carry its
        // riders sideways as it fell: at this heading and this lean, a carry of one block put through
        // rollLocator's arithmetic lands on +Z rather than on y, so z would read +0.5 and y 64.25.
        final VehicleSeats seats = seated(90F);
        final FakeSeatCarrier carrier = this.host.onlyCarrier();

        seats.follow(this.root, this.settings, 0F, 90F, -1.0D);

        assertAll(
                () -> assertEquals(0D, carrier.x(), EPSILON),
                () -> assertEquals(GROUND_Y - 1.0D + 0.25D, carrier.y(), EPSILON,
                        "the quarter-turn put the locator's half block of height onto the axis, and the"
                                + " carry stayed on y"),
                () -> assertEquals(-0.5D, carrier.z(), EPSILON,
                        "the rolled locator, and nothing of the carry")
        );
    }

    @Test
    @DisplayName("the deadband is judged from the corrected target, so a small carry still moves a rider")
    void theDeadbandSeesTheCarry() {
        // Which it has to: the first airborne tick is 0.078 blocks, and a vehicle that has not otherwise
        // moved would have its rider left behind for ever if the carry did not reach this comparison.
        // The fixture's deadband is a deliberately large tenth of a block, so both sides are reachable.
        final VehicleSeats under = seated();
        final FakeSeatCarrier underCarrier = this.host.onlyCarrier();
        under.follow(this.root, this.settings, 0F, 0F, -0.05D);

        final VehicleSeats over = seated();
        final FakeSeatCarrier overCarrier = this.host.carriers().getLast();
        over.follow(this.root, this.settings, 0F, 0F, -0.2D);

        assertAll(
                () -> assertEquals(0, underCarrier.moves(), "below the deadband, left alone"),
                () -> assertEquals(1, overCarrier.moves()),
                () -> assertEquals(GROUND_Y - 0.2D + SEAT_ABOVE_ROOT, overCarrier.y(), EPSILON)
        );
    }

    @Test
    @DisplayName("and so is the teleport ceiling, destination included")
    void theTeleportCeilingSeesTheCarryToo() {
        // The fixture's carrier step ceiling is three blocks and the carry alone is four, so this is the
        // one case where the corrected target changes which of the two ways of moving is used. It is
        // reachable on a real server at speed: terminal velocity is 3.92 blocks a tick.
        final VehicleSeats seats = seated();
        final FakeSeatCarrier carrier = this.host.onlyCarrier();

        seats.follow(this.root, this.settings, 0F, 0F, -4.0D);

        assertAll(
                () -> assertEquals(0, carrier.moves(), "past the ceiling, so not moved in place"),
                () -> assertEquals(1, carrier.teleports()),
                () -> assertEquals(GROUND_Y - 4.0D + SEAT_ABOVE_ROOT, carrier.y(), EPSILON,
                        "and the absolute destination carries it, or the slow path would undo the fix")
        );
    }

    @Test
    @DisplayName("a carrier another region owns is still declined, carry or no carry")
    void aCarrierOwnedElsewhereIsStillDeclined() {
        final VehicleSeats seats = seated();
        final FakeSeatCarrier carrier = this.host.onlyCarrier();
        carrier.owned(false);

        seats.follow(this.root, this.settings, 0F, 0F, -0.3D);

        assertAll(
                () -> assertEquals(0, carrier.moves(),
                        "a cross-region write is silently discarded on this platform, which is why it is"
                                + " checked rather than assumed"),
                () -> assertEquals(0, carrier.teleports())
        );
    }

    // ------------------------------------------------------------------ the step

    @Test
    @DisplayName("a rider on a vehicle driven off a ledge arrives with the hull")
    void aRiderOnAFallingVehicleArrivesWithTheHull() {
        // THE DEFECT, through the real loop. On the build before this the carrier landed at the hull's
        // pre-tick y plus the seat, i.e. 0.3 blocks above where the hull was about to be, and stayed
        // there for the whole flight.
        final VehicleImpl vehicle = driving(VehicleFixtures.profile());
        this.host.onGround(false).verticalVelocity(-0.3D);

        this.clock.advanceTicks(1);
        this.host.runOnce();

        final FakeSeatCarrier carrier = this.host.onlyCarrier();
        assertAll(
                () -> assertTrue(vehicle.isAirborne()),
                () -> assertEquals(1, this.host.verticalVelocityReads(),
                        "asked once per step, beside the one reading of everything else"),
                () -> assertEquals(this.host.y() - 0.3D + SEAT_ABOVE_ROOT, carrier.y(), EPSILON)
        );
    }

    @Test
    @DisplayName("a grounded step does not ask the root what it is about to do")
    void aGroundedStepAsksNothingAndCarriesNothing() {
        // The catastrophic line, and the reason the carry is gated rather than unconditional. A supported
        // root reports a pending -0.0784: its own tick is about to move it by that and its own collision
        // is about to discard it, so a carry read here would push every rider on the server a tenth of a
        // block into the floor, every tick, with nothing anywhere to point at.
        final VehicleImpl vehicle = driving(VehicleFixtures.profile());
        this.host.onGround(true).verticalVelocity(-0.0784D);

        this.clock.advanceTicks(1);
        this.host.runOnce();

        final FakeSeatCarrier carrier = this.host.onlyCarrier();
        assertAll(
                () -> assertFalse(vehicle.isAirborne()),
                () -> assertEquals(0, this.host.verticalVelocityReads(),
                        "not even asked, so a host that answers expensively pays nothing for driving"),
                () -> assertEquals(this.host.y() + SEAT_ABOVE_ROOT, carrier.y(), EPSILON)
        );
    }

    @Test
    @DisplayName("a relocating step asks nothing, because nothing may be read off a root mid-teleport")
    void aRelocatingStepAsksNothing() {
        this.host.localMove(false);
        final VehicleImpl vehicle = driving(VehicleFixtures.profile());
        // The priming drive already relocated once; the destination region reports back so the loop is
        // deciding again rather than waiting behind the gate.
        this.host.completeTeleport(true);
        this.host.onGround(false).verticalVelocity(-0.3D);

        this.clock.advanceTicks(1);
        this.host.runOnce();

        assertAll(
                () -> assertTrue(this.host.hasPendingTeleport(), "no in-place move, so it relocated"),
                () -> assertEquals(0, this.host.verticalVelocityReads()),
                () -> assertFalse(vehicle.isAirborne(), "and the relocation forgot the flight")
        );
    }

    @Test
    @DisplayName("a flyer seats its rider exactly as it always did")
    void aFlyerIsUnaffected() {
        // The followsSlope() gate reaching the seats as well as the speeds. A flyer's root is unsupported
        // for its whole life, so a carry there would be permanent — and a flyer holds its own altitude,
        // so there is nothing to correct for in the first place.
        final VehicleImpl vehicle =
                driving(VehicleFixtures.terrainProfile(VehicleKind.FLYER, TerrainResponse.NONE));
        this.host.onGround(false).verticalVelocity(-0.3D);

        this.clock.advanceTicks(1);
        this.host.runOnce();

        final FakeSeatCarrier carrier = this.host.onlyCarrier();
        assertAll(
                () -> assertFalse(vehicle.isAirborne()),
                () -> assertEquals(0, this.host.verticalVelocityReads()),
                () -> assertEquals(this.host.y() + SEAT_ABOVE_ROOT, carrier.y(), EPSILON)
        );
    }

    @Test
    @DisplayName("the carry is read after the root's own move and before the seats are placed")
    void theCarryIsReadBetweenTheMoveAndTheFollow() {
        // Stated as an ordering because both neighbours matter. After the in-place write, so that
        // Entity.move has already revised whatever it is going to revise about the delta — its y term is
        // guarded by the entity's own verticalCollision flag, so a horizontal write leaves the pending
        // fall alone. And before the follow pass, because that is what consumes it. The launch this
        // phase is a prerequisite for writes the delta between those two, so an ordering that drifted
        // would silently feed the seats the velocity from before the launch.
        driving(VehicleFixtures.profile());
        this.host.onGround(false).verticalVelocity(-0.3D);
        this.host.clearJournal();

        this.clock.advanceTicks(1);
        this.host.runOnce();

        final List<String> journal = this.host.journal();
        assertAll(
                () -> assertTrue(journal.contains("moveLocal"), journal::toString),
                () -> assertTrue(journal.contains("verticalVelocity"), journal::toString),
                () -> assertTrue(journal.indexOf("moveLocal") < journal.indexOf("verticalVelocity"),
                        journal::toString),
                () -> assertTrue(
                        journal.indexOf("verticalVelocity") < journal.indexOf("carrier0.moveLocal"),
                        journal::toString)
        );
    }

    @Test
    @DisplayName("over a whole fall the rider sits on the hull rather than the fall speed above it")
    void theWholeFallKeepsTheRiderOnTheHull() {
        // The quantitative half, which no single step can reach: the error is one tick of a quantity that
        // grows for the whole flight, so a one-step assertion cannot tell a fix from a coincidence. The
        // platform's own recurrence is driven by hand here — v <- (v - 0.08) * 0.98 from the -0.0784 a
        // grounded tick leaves — and the root is moved by v between our steps, which is what the server
        // does between two entity-scheduler ticks. Eight ticks is a two-block drop.
        final VehicleImpl vehicle = driving(VehicleFixtures.profile());
        this.host.holding(RiderIntent.NONE);
        this.host.onGround(false);
        final FakeSeatCarrier carrier = this.host.onlyCarrier();

        double pending = -0.0784D;
        double dropped = 0.0D;
        final List<Double> errors = new ArrayList<>();
        final List<Double> errorsWithoutTheFix = new ArrayList<>();
        for (int tick = 0; tick < 8; tick++) {
            this.host.verticalVelocity(pending);
            this.clock.advanceTicks(1);
            this.host.runOnce();
            // The hull's own tick, which Folia runs after every entity scheduler.
            final double hullAfterItsTick = this.host.y() + pending;
            this.host.at(this.host.x(), hullAfterItsTick, this.host.z(), this.host.yaw());
            errors.add(carrier.y() - (hullAfterItsTick + SEAT_ABOVE_ROOT));
            errorsWithoutTheFix.add(-pending);
            dropped -= pending;
            pending = (pending - 0.08D) * 0.98D;
        }
        final double totalDrop = dropped;

        assertAll(
                () -> assertTrue(vehicle.isAirborne()),
                () -> assertEquals(2.695D, totalDrop, 0.01D,
                        "the seventh tick takes the fall past two blocks, at 2.11, and the eighth brings"
                                + " it to 2.69"),
                () -> errors.forEach(error -> assertEquals(0.0D, error, EPSILON,
                        () -> "the rider should sit on the hull on every tick of the fall, but was off"
                                + " by " + error + " on one of them: " + errors)),
                // And the figure the fix removes, so a reader can see the size of what was wrong.
                () -> assertEquals(0.0784D, errorsWithoutTheFix.getFirst(), 1.0E-4D,
                        "one tick of flight, which is already a tenth of what the roll fix was worth"),
                () -> assertEquals(0.5850D, errorsWithoutTheFix.getLast(), 1.0E-4D,
                        "and 0.585 blocks at the step that takes the fall past two, which is what the"
                                + " uncorrected pass left standing")
        );
    }

    // ------------------------------------------------------------------ fixtures

    /** A seated vehicle's seats at a heading of zero, with one rider aboard and one carrier spawned. */
    private @NotNull VehicleSeats seated() {
        return seated(0F);
    }

    /**
     * A seated vehicle's seats, at a heading.
     *
     * <p>{@link VehicleSeats} directly rather than through a step, because the arithmetic is that class's
     * and the decision about when to supply a carry is {@link VehicleImpl}'s — the second half has its own
     * tests above.
     */
    private @NotNull VehicleSeats seated(float yawDegrees) {
        final VehicleSeats seats = new VehicleSeats(VehicleFixtures.rig(), this.host);
        seats.resolve(VehicleFixtures.locators());
        this.root.set(0D, GROUND_Y, 0D, yawDegrees);
        assertTrue(seats.mount(this.driver, VehicleSeats.ANY_SEAT, this.root, this.settings).isAboard(),
                "the fixture rig declares a driver's seat on a locator the fixture model has");
        return seats;
    }

    /**
     * The carrier's y after one follow pass of the caller's choosing, from a fresh set of seats.
     *
     * <p>The root is displaced a block upward first, or the deadband would leave the carrier where the
     * mount put it and this would be a test about mounting.
     */
    private double followedY(@NotNull Consumer<VehicleSeats> pass) {
        final VehicleSeats seats = seated();
        final FakeSeatCarrier carrier = this.host.carriers().getLast();
        this.root.set(0D, GROUND_Y + 1D, 0D, 0F);
        pass.accept(seats);
        return carrier.y();
    }

    /** A started vehicle whose clock has been seeded by one step at zero elapsed time. */
    private VehicleImpl primed(VehicleProfile profile) {
        this.host.at(0D, GROUND_Y, 0D, 0F);
        final VehicleImpl vehicle = new VehicleImpl(VehicleFixtures.rig(), profile, this.host,
                this.visual, VehicleSettingsSource.fixed(VehicleFixtures.settings()), this.clock,
                (message, thrown) -> this.logged.add(thrown), SeatChartSink.NONE,
                stopped -> this.stoppedCount.incrementAndGet());
        assertTrue(vehicle.start(), "the fixture host should allow a start");
        this.host.runOnce();
        this.host.clearJournal();
        return vehicle;
    }

    /** A primed vehicle with a driver holding forward, stepped once so it is actually travelling. */
    private VehicleImpl driving(VehicleProfile profile) {
        this.host.holding(FORWARD);
        final VehicleImpl vehicle = primed(profile);
        assertTrue(vehicle.board(this.driver).isAboard(),
                "the fixture rig declares a driver's seat on a locator the fixture model has");
        this.clock.advanceTicks(1);
        this.host.runOnce();
        this.host.clearJournal();
        return vehicle;
    }
}
