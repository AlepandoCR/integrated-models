package pandastic.studio.models.internal.vehicle;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.vehicle.MoveKind;
import pandastic.studio.models.api.vehicle.RiderIntent;
import pandastic.studio.models.api.vehicle.TerrainResponse;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The operator's ceilings rather than the sled's: the largest launch {@code vehicle.yml} admits, and what
 * it costs.
 *
 * <h2>Why the biggest arc is the one worth driving</h2>
 * Every threshold this feature had to stay inside is a threshold the <em>fastest</em> vehicle the file
 * permits is nearest to, and all three of them are per step rather than per flight:
 *
 * <ul>
 *   <li>{@code maxLocalStepBlocks}, which decides between an in-place write and a relocation. A flight
 *       must never reach it, because a relocation drops the vertical outright and forgets the climb —
 *       that is the whole reason the launch is a velocity rather than a displacement, and the assertion
 *       is {@code plan.kind() == LOCAL} on <em>every step of every arc</em>.</li>
 *   <li>the climb permission, which gates the launch itself. A step whose write is a relocation launches
 *       nothing, so a flight in which any step lost the permission would produce no jump at all.</li>
 *   <li>the platform's own unsafe-velocity ceiling of four blocks a tick per component, which is what
 *       {@code terrain.maxLaunchEfficiency}'s cross-key check is about.</li>
 * </ul>
 *
 * <p>The vehicle here is therefore not the sled: every speed term is the deployed file's own ceiling, so
 * the figures are what the <em>server</em> permits rather than what the one shipped consumer asks for.
 */
@DisplayName("drive: the operator's own ceilings")
class LaunchCeilingDriveTest {

    /** {@code maxSpeedBlocksPerTick × maxBoostMultiplier × heat.maxSpeedMultiplier} on the live file. */
    private static final float HOTTEST = 0.5F * 3F * 1.6F;

    /** The live {@code maxLocalStepBlocks}, which is the threshold a flight must never reach. */
    private static final float MAX_LOCAL_STEP = 4F;

    /** The platform's own ceiling on a velocity component; see {@code CraftEntity.isUnsafeVelocity}. */
    private static final float MAX_SAFE_VELOCITY = 4F;

    private static final int FLAT_OUT = RiderIntent.FORWARD_BIT | RiderIntent.SPRINT_BIT;

    // ------------------------------------------------------------------ the figure

    @Test
    @DisplayName("the largest launch this file admits is 1.697 blocks a tick, well inside the platform's 4")
    void theWorstLaunchTheFilePermits() {
        final float worst = new TerrainResponse(0F, 0F, 0F, 0F, 1, 1F, 0F, 1F, 0F, 0, 1F, 1F)
                .launchSpeedBlocksPerTick(HOTTEST, TerrainResponse.MAX_GRADE);

        assertAll(
                () -> assertEquals(2.4F, HOTTEST, 1e-6F),
                () -> assertEquals(1.697F, worst, 1e-3F),
                () -> assertTrue(worst < MAX_SAFE_VELOCITY,
                        "a configuration past this buys a stored exception per jump and nothing else"),
                // 58% of headroom, which is the figure the one new cross-key check exists to protect.
                () -> assertEquals(0.58D, 1.0D - (double) worst / (double) MAX_SAFE_VELOCITY, 0.01D)
        );
    }

    @Test
    @DisplayName("and the arc it flies: about fifteen blocks of apex over forty ticks")
    void theArcTheCeilingPermits() {
        final float worst = new TerrainResponse(0F, 0F, 0F, 0F, 1, 1F, 0F, 1F, 0F, 0, 1F, 1F)
                .launchSpeedBlocksPerTick(HOTTEST, TerrainResponse.MAX_GRADE);
        final BallisticFlightSim.Arc arc = BallisticFlightSim.arcFrom(worst,
                BallisticFlightSim.EARTH_GRAVITY_BLOCKS_PER_TICK_SQUARED,
                BallisticFlightSim.EARTH_AIR_DRAG, 0.0D, HOTTEST);

        assertAll(
                () -> assertEquals(14.98D, arc.apexBlocks(), 0.05D),
                () -> assertEquals(41, arc.airTicks()),
                () -> assertEquals(98.4D, arc.distanceBlocks(), 0.1D),
                // Which is the figure terrain.maxLaunchEfficiency's own comment is implicitly about: the
                // ceiling is permissive because one is the physical maximum of the term, and what that
                // costs at this file's own speeds is a ninety-eight-block jump. An operator who finds that
                // too much lowers the ceiling, and the key's comment says a profile asking for more is
                // then refused by name.
                () -> assertTrue(arc.apexBlocks() < 32.0D,
                        "and it is still a jump rather than an orbit")
        );
    }

    // ------------------------------------------------------------------ the three thresholds

    @Test
    @DisplayName("every step of the biggest arc is an in-place write, never a relocation")
    void noStepOfTheBiggestArcIsEverATeleport() {
        // THE structural assertion of the whole feature. A relocation drops the vertical and forgets the
        // climb, so a flight that reached the threshold would snap with every coefficient in it correct —
        // which is exactly what a design that wrote the fall through moveLocal would do at terminal
        // velocity: hypot(3.92, 1.008) = 4.05 against this file's own 4.0.
        final BallisticFlightSim sim = BallisticFlightSim.atTheOperatorsCeiling(0.18F);
        sim.climbRamp(1.0D, 20);
        sim.forceHeat(1F);
        sim.forceSpeed(HOTTEST);
        sim.flyUntil(0.0D, FLAT_OUT, 400);

        assertAll(
                () -> {
                    for (final BallisticFlightSim.Sample taken : sim.trace()) {
                        assertSame(MoveKind.LOCAL, taken.kind(),
                                () -> "step " + taken.tick() + " was a " + taken.kind());
                    }
                },
                () -> assertTrue(sim.airTicks() > 20,
                        "and the flight has to be long enough for that to be worth asserting"),
                () -> assertEquals(1, sim.launchCount(),
                        "the launch fired, which is the observable proof the permission held")
        );
    }

    @Test
    @DisplayName("and no airborne step writes a single block of vertical displacement")
    void noAirborneStepCarriesAVertical() {
        // The second half of the same claim, asserted on the component rather than on the kind: the
        // vertical never reaches a VehicleMove at all, so the threshold cannot see it however long the
        // flight or however fast the vehicle.
        final BallisticFlightSim sim = BallisticFlightSim.atTheOperatorsCeiling(0.18F);
        sim.climbRamp(1.0D, 20);
        sim.forceHeat(1F);
        sim.forceSpeed(HOTTEST);
        sim.flyUntil(0.0D, FLAT_OUT, 400);

        for (final BallisticFlightSim.Sample taken : sim.trace()) {
            if (taken.offGround()) {
                assertEquals(0.0D, taken.deltaY(),
                        () -> "airborne step " + taken.tick() + " wrote " + taken.deltaY());
            }
        }
    }

    @Test
    @DisplayName("the horizontal step of the fastest vehicle is still well inside the threshold")
    void theHorizontalStepIsInsideTheThreshold() {
        final BallisticFlightSim sim = BallisticFlightSim.atTheOperatorsCeiling(0.18F);
        sim.climbRamp(1.0D, 20);
        sim.forceHeat(1F);
        sim.forceSpeed(HOTTEST);
        sim.flyUntil(0.0D, FLAT_OUT, 400);

        assertAll(
                () -> {
                    for (final BallisticFlightSim.Sample taken : sim.trace()) {
                        assertTrue(taken.stepDistance() <= (double) MAX_LOCAL_STEP,
                                () -> "step " + taken.tick() + " moved " + taken.stepDistance());
                    }
                },
                // And the worst case the file as a whole can produce, which is the climbing step rather
                // than a flight: the hottest horizontal against the tallest rise.
                () -> assertEquals(2.830D, Math.hypot(HOTTEST, 1.5D), 5e-3D),
                () -> assertTrue(Math.hypot(HOTTEST, 1.5D) < (double) MAX_LOCAL_STEP)
        );
    }

    @Test
    @DisplayName("a forbidden launch is exactly zero at the ceiling as well as on a profile")
    void aCeilingOfZeroForbidsEveryJump() {
        // The off switch an operator actually has, and it is an exact zero rather than a small number:
        // terrain.maxLaunchEfficiency at zero refuses every profile that asks for a launch by name, and
        // a response at that ceiling produces nothing at any speed and any grade.
        final TerrainResponse forbidden =
                new TerrainResponse(0F, 0F, 0F, 0F, 1, 1F, 0F, 1F, 0F, 0, 0F, 1F);

        assertAll(
                () -> assertEquals(0F, forbidden.launchSpeedBlocksPerTick(HOTTEST, 1F)),
                () -> assertEquals(0F, forbidden.launchSpeedBlocksPerTick(100F, 1F)),
                () -> assertTrue(forbidden.isInert(),
                        "and such a response reads the ground on no step of its vehicle's life")
        );
    }
}
