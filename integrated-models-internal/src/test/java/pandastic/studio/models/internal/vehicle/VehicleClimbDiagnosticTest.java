package pandastic.studio.models.internal.vehicle;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.RiderIntent;
import pandastic.studio.models.api.vehicle.TerrainResponse;
import pandastic.studio.models.api.vehicle.VehicleKind;
import pandastic.studio.models.api.vehicle.VehicleProfile;
import pandastic.studio.models.internal.sim.SimulationLogger;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bounded climb diagnostic: which steps earn a line, what the line says, and that it shuts up.
 *
 * <h2>Why this diagnostic is tested at all</h2>
 * Because its entire value is on a server nobody can attach a debugger to, and a diagnostic that
 * silently stopped matching its own trigger would be worse than none — the operator reads silence as
 * "the premise never failed". So the trigger set, the field names an operator will be told to read, and
 * the budget's self-announcement are all pinned here, the way {@code command.yml}'s messages are pinned:
 * the console line is the product.
 */
@DisplayName("vehicle: bounded climb diagnostic")
final class VehicleClimbDiagnosticTest {

    private static final double GROUND_Y = 64.0D;

    /** A cart that leans and cannot climb, so a kerb ahead is an eternal opportunity. */
    private static final TerrainResponse FLAT_RESPONSE = new TerrainResponse(20F, 24F, 0F, 0F, 1, 0.2F);

    /** Captures {@link SimulationLogger#note}, which a lambda cannot. */
    private static final class CapturingLogger implements SimulationLogger {

        private final List<String> notes = new ArrayList<>();
        private final List<Throwable> failures = new ArrayList<>();

        @Override
        public void error(@NotNull String message, @NotNull Throwable thrown) {
            this.failures.add(thrown);
        }

        @Override
        public void note(@NotNull String message) {
            this.notes.add(message);
        }
    }

    private final CapturingLogger logger = new CapturingLogger();
    private final FakeVehicleHost host = new FakeVehicleHost();
    private final FakeVehicleVisual visual =
            new FakeVehicleVisual(this.host.sharedJournal()).locators(VehicleFixtures.locators());
    private final VehicleFixtures.SteppableClock clock = new VehicleFixtures.SteppableClock();

    @Test
    @DisplayName("a step facing a rise writes one line naming every premise")
    void aRiseWritesALine() {
        this.host.at(0D, GROUND_Y, 0D, 0F).terrain(GROUND_Y, GROUND_Y + 1.0D);
        final VehicleImpl vehicle = started(terrainProfile());
        drive(vehicle);
        this.clock.advanceTicks(1);
        this.host.runOnce();

        assertFalse(this.logger.notes.isEmpty(), "a kerb ahead is a climb opportunity");
        final String line = this.logger.notes.getFirst();
        assertAll(
                () -> assertTrue(line.contains("climb?"), line),
                () -> assertTrue(line.contains("offGround=false"), line),
                () -> assertTrue(line.contains("airborne=false->false"), line),
                () -> assertTrue(line.contains("rise=1.0"), line),
                () -> assertTrue(line.contains("sample=fresh"), line),
                () -> assertTrue(line.contains("aheadKnown=true"), line),
                () -> assertTrue(line.contains("aheadCarried=false"), line),
                () -> assertTrue(line.contains("viewers="), line),
                () -> assertTrue(line.contains("riders="), line),
                () -> assertTrue(line.contains("speed="), line),
                () -> assertTrue(this.logger.failures.isEmpty(), "and nothing threw")
        );
    }

    @Test
    @DisplayName("a flat cruise writes nothing, so the budget is kept for the steps that matter")
    void aFlatCruiseIsSilent() {
        this.host.at(0D, GROUND_Y, 0D, 0F).terrain(GROUND_Y, GROUND_Y);
        final VehicleImpl vehicle = started(terrainProfile());
        drive(vehicle);

        for (int step = 0; step < 30; step++) {
            this.clock.advanceTicks(1);
            this.host.runOnce();
        }

        assertEquals(List.of(), this.logger.notes,
                "no rise, no climb and no verdict flip is not an opportunity");
    }

    @Test
    @DisplayName("the airborne verdict flipping is an opportunity even over flat ground")
    void aVerdictFlipWritesALine() {
        // The stale-flag failure shape: the support flag goes false and stays false. The flip earns one
        // line — the line that names offGround=true beside airborne=false->true — and the steady state
        // after it earns nothing, because a diagnostic that repeated itself every step would spend the
        // whole budget saying one thing.
        this.host.at(0D, GROUND_Y, 0D, 0F).terrain(GROUND_Y, GROUND_Y);
        final VehicleImpl vehicle = started(terrainProfile());
        drive(vehicle);
        this.clock.advanceTicks(1);
        this.host.runOnce();
        assertEquals(List.of(), this.logger.notes, "grounded flat cruising says nothing");

        this.host.onGround(false);
        this.clock.advanceTicks(1);
        this.host.runOnce();
        this.clock.advanceTicks(1);
        this.host.runOnce();

        assertAll(
                () -> assertEquals(1, this.logger.notes.size(),
                        () -> "the flip and only the flip: " + this.logger.notes),
                () -> assertTrue(this.logger.notes.getFirst().contains("offGround=true"),
                        () -> this.logger.notes.getFirst()),
                () -> assertTrue(this.logger.notes.getFirst().contains("airborne=false->true"),
                        () -> this.logger.notes.getFirst())
        );
    }

    @Test
    @DisplayName("the budget is spent once per vehicle and announces its own last line")
    void theBudgetSpendsItselfAndSaysSo() {
        this.host.at(0D, GROUND_Y, 0D, 0F).terrain(GROUND_Y, GROUND_Y + 1.0D);
        final VehicleImpl vehicle = started(terrainProfile());
        drive(vehicle);

        // Far more opportunities than the budget: the scripted kerb never changes, so every step of
        // this cart that cannot climb is one. The seeding step inside started() already faced the kerb
        // and spent one line before the helper discarded it, which is why the figure below is the
        // compiled budget of 24 less that one.
        for (int step = 0; step < 60; step++) {
            this.clock.advanceTicks(1);
            this.host.runOnce();
        }

        assertAll(
                () -> assertEquals(23, this.logger.notes.size(),
                        "the compiled per-vehicle budget, less the seeding step's line"),
                () -> assertTrue(this.logger.notes.getLast().contains("(last line; budget spent)"),
                        () -> "silence afterwards has to be distinguishable from the symptom never"
                                + " recurring: " + this.logger.notes.getLast()),
                () -> assertFalse(this.logger.notes.get(this.logger.notes.size() - 2)
                                .contains("budget spent"),
                        "and only the last line says so")
        );
    }

    // ------------------------------------------------------------------ helpers

    /** The sampling suite's cart: ground kind, leaning, slope-following, unable to climb. */
    private static VehicleProfile terrainProfile() {
        return VehicleProfile.builder(VehicleFixtures.VEHICLE_BOUNDS)
                .forwardSpeed(0.1F)
                .reverseSpeed(0.1F)
                .acceleration(0.25F)
                .braking(0.5F)
                .friction(0.5F)
                .turnRate(10F)
                .kind(VehicleKind.GROUND)
                .terrain(FLAT_RESPONSE)
                .build();
    }

    /** A started vehicle over this suite's host, reading the ground on every step. */
    private VehicleImpl started(VehicleProfile profile) {
        final VehicleImpl vehicle = new VehicleImpl(VehicleFixtures.rig(), profile, this.host,
                this.visual, VehicleSettingsSource.fixed(
                        VehicleFixtures.settingsWithSampling(TerrainSampling.EVERY_STEP)),
                this.clock, this.logger, SeatChartSink.NONE, stopped -> {
                });
        assertTrue(vehicle.start(), "the fixture host should allow a start");
        // The seeding step, at zero elapsed time; the notes it may write are discarded so every test
        // reads only the steps it scripted.
        this.host.runOnce();
        this.logger.notes.clear();
        return vehicle;
    }

    /** Puts somebody in the driver's seat and has them hold the throttle. */
    private void drive(VehicleImpl vehicle) {
        this.host.holding(RiderIntent.ofBits(RiderIntent.FORWARD_BIT));
        assertTrue(vehicle.board(StubPlayer.named("driver")).isAboard(),
                "the fixture rig declares a driver's seat on a locator the fixture model has");
    }
}
