package pandastic.studio.models.internal.vehicle;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What {@link EntityVehicleHost#readInto} reports about the root's support when the platform's own flag
 * cannot be trusted.
 *
 * <h2>The dependence these pin the removal of</h2>
 * {@code Entity.move} writes {@code onGround = verticalCollision && movement.y < 0} unconditionally, so
 * the vehicle layer's own flat in-place writes set the flag false on every driven step — and the only
 * thing that ever sets it true again is the platform's per-tick settling move, which runs only while the
 * root's self-tick runs. A root the platform is not self-ticking (activation range with no player in its
 * misc radius, {@code armor-stands.tick: false}, any future throttle) therefore used to read permanently
 * airborne from its first driven step: no friction, no acceleration from rest, no climb, silently. The
 * host now corroborates a false flag against the blocks it already trusts for the probe: a root standing
 * within half a settling tick ({@code (0.08 × 0.98) / 2 = 0.0392} blocks) of the highest collision face
 * below it is standing on it, whatever the flag says.
 *
 * <h2>The healthy server is bit-identical, and the first two tests are that claim</h2>
 * A true flag is trusted outright — the geometry is behind a short-circuit — and a false flag over real
 * air still reads airborne at every height past the tolerance, so a genuine flight, a launch arc and a
 * fall are classified exactly as before. Only the stale case changes, and it is the case that was wrong.
 *
 * <h2>And the root whose flag means nothing at all, which is the second repair these pin</h2>
 * A marker armour stand and a {@code setGravity(false)} one skip the platform's {@code travel} pass
 * entirely, so their flag is not merely stale — it is never written. That case used to be answered with an
 * unconditional <strong>supported</strong>, which is the state an aircraft root is required to be in: every
 * aircraft on the server therefore read as standing on the ground for the whole of its life and took
 * {@code FlightSolver}'s runway branch on every step, losing its pitch, its bank, its coordinated turn and
 * its whole vertical while its airspeed, its braking and its control surfaces all worked. It is asked the
 * blocks now, which keeps the friction and the climb the substitution was protecting — a weightless root
 * standing on something still reads grounded — without claiming it about one that is plainly in the air.
 */
@DisplayName("vehicle host: ground contact corroboration")
final class VehicleGroundContactTest {

    private static final int OWN_X = 8;
    private static final int OWN_Z = 8;

    private final VehicleSample sample = new VehicleSample();

    // ------------------------------------------------------------------ the healthy server, unchanged

    @Test
    @DisplayName("a true support flag is trusted without reading a block")
    void aTrueFlagIsTrusted() {
        // No blocks declared at all: if the geometry were consulted it would find no surface, so the
        // true answer below can only have come from the flag. This is the every-step path of a healthy
        // server, where the platform's settling move restores the flag before each control step reads it.
        final FakeTerrainWorld world = new FakeTerrainWorld().onGround(true);

        assertTrue(world.hostAt(64.0D).readInto(this.sample));
        assertTrue(this.sample.onGround());
    }

    @Test
    @DisplayName("a false flag over real air still reads airborne")
    void realFlightStaysAirborne() {
        // Half a block above the ground: a genuine flight, well past the contact tolerance. The
        // corroboration must not turn a launch arc or a fall into standing, or the airborne carry and
        // the launch would both disappear.
        final FakeTerrainWorld world = new FakeTerrainWorld()
                .cube(OWN_X, 63, OWN_Z)
                .fillUnder(OWN_X, OWN_Z, 63, 4)
                .onGround(false);

        assertTrue(world.hostAt(64.5D).readInto(this.sample));
        assertFalse(this.sample.onGround());
    }

    @Test
    @DisplayName("the platform's own first settling tick is not misread as standing")
    void aFirstTickOfFallIsNotStanding() {
        // 0.0784 blocks is exactly the smallest vertical step the platform's integrator ever takes —
        // the first settle from rest, (0 − 0.08) × 0.98 — so it is the nearest a genuinely falling root
        // ever is to the ground at a step boundary. The tolerance is half of it, so this reads airborne
        // with the same margin a stale standing root reads grounded by.
        final FakeTerrainWorld world = new FakeTerrainWorld()
                .cube(OWN_X, 63, OWN_Z)
                .fillUnder(OWN_X, OWN_Z, 63, 4)
                .onGround(false);

        assertTrue(world.hostAt(64.0784D).readInto(this.sample));
        assertFalse(this.sample.onGround());
    }

    @Test
    @DisplayName("air a block deep under the root reads airborne without a long scan")
    void deepAirIsAirborne() {
        // The scan window is one block down; a surface further below than that cannot be within the
        // tolerance anyway, so the reads are bounded whatever the terrain is.
        final FakeTerrainWorld world = new FakeTerrainWorld()
                .cube(OWN_X, 60, OWN_Z)
                .fillUnder(OWN_X, OWN_Z, 60, 4)
                .onGround(false);

        assertTrue(world.hostAt(64.0D).readInto(this.sample));
        assertFalse(this.sample.onGround());
    }

    // ------------------------------------------------------------------ the stale flag, repaired

    @Test
    @DisplayName("a stale flag on a root standing on a cube reads grounded")
    void staleFlagOnACube() {
        // The live case: a driven root whose self-tick the platform is not running. The last moveLocal
        // clobbered the flag to false and nothing will ever restore it, but the root is standing exactly
        // on the cube's face — which the blocks say, and the blocks are what the probe already trusts.
        final FakeTerrainWorld world = new FakeTerrainWorld()
                .cube(OWN_X, 63, OWN_Z)
                .fillUnder(OWN_X, OWN_Z, 63, 4)
                .onGround(false);

        assertTrue(world.hostAt(64.0D).readInto(this.sample));
        assertTrue(this.sample.onGround());
    }

    @Test
    @DisplayName("a stale flag on a slab reads the slab's real face")
    void staleFlagOnASlab() {
        // The partial-block reading and the contact question composed: the root rests at 64.5 because
        // that is where the slab's collision stops it, and the corroboration has to agree with the same
        // collision-shape arithmetic the probe uses or the two halves of the host would contradict.
        final FakeTerrainWorld world = new FakeTerrainWorld()
                .slab(OWN_X, 64, OWN_Z)
                .fillUnder(OWN_X, OWN_Z, 64, 4)
                .onGround(false);

        assertTrue(world.hostAt(64.5D).readInto(this.sample));
        assertTrue(this.sample.onGround());
    }

    @Test
    @DisplayName("a stale flag on a fence reads the fence's over-cell collision")
    void staleFlagOnAFence() {
        // A fence's collision is a block and a half, taller than its own cell: the root rests at 65.5
        // with the fence block a whole cell below its feet. The one-block scan window exists for exactly
        // this — the block that stops the root is not the block its base is in.
        final FakeTerrainWorld world = new FakeTerrainWorld()
                .put(OWN_X, 64, OWN_Z, 1.5D)
                .fillUnder(OWN_X, OWN_Z, 64, 4)
                .onGround(false);

        assertTrue(world.hostAt(65.5D).readInto(this.sample));
        assertTrue(this.sample.onGround());
    }

    // ------------------------------------------------------------------ the roots the flag never covered

    @Test
    @DisplayName("a root with gravity off is asked the blocks, and over nothing it reads airborne")
    void gravityOffOverNothingIsAirborne() {
        // THE INVERSION THIS CLASS NOW HOLDS THE REPAIR OF. This used to be an unconditional "supported",
        // on the argument that a root nothing can lift must keep its friction and its climb. The
        // conclusion is right and the premise is not universal: an AIRCRAFT root is required to be exactly
        // this — a flying profile's vertical is commanded as a displacement, so its gravity has to be off
        // or the platform's own fall beats it — and this layer lifts that root itself. The substitution
        // therefore told every aircraft on the server it was standing on the ground for the whole of its
        // life, which routed every step through FlightSolver's runway branch: no pitch, no bank, no
        // coordinated turn and a vertical floored at zero, with every coefficient in every file correct.
        final FakeTerrainWorld world = new FakeTerrainWorld().gravity(false).onGround(false);

        assertTrue(world.hostAt(64.0D).readInto(this.sample));
        assertFalse(this.sample.onGround());
    }

    @Test
    @DisplayName("a root with gravity off resting on its column still reads grounded")
    void gravityOffOnItsColumnIsSupported() {
        // The half the substitution was protecting, kept without the premise: the geometry answers
        // "grounded" for a weightless root that really is standing on something, so a ground vehicle on a
        // gravity-off or marker root keeps its friction and its climb exactly as it did.
        final FakeTerrainWorld world = new FakeTerrainWorld()
                .cube(OWN_X, 63, OWN_Z)
                .fillUnder(OWN_X, OWN_Z, 63, 4)
                .gravity(false)
                .onGround(false);

        assertTrue(world.hostAt(64.0D).readInto(this.sample));
        assertTrue(this.sample.onGround());
    }

    @Test
    @DisplayName("a marker armour stand is asked the blocks the same way")
    void markerStandIsAskedTheBlocks() {
        // The other half of physicsOwnsVertical, and it answers identically: the 26.3 server gates
        // ArmorStand.travel on !isMarker() && !isNoGravity(), so both flavours have a support flag nothing
        // writes and both are therefore asked the one question that has an answer.
        final FakeTerrainWorld air = new FakeTerrainWorld().armourStand(true).onGround(false);
        final VehicleSample aloft = new VehicleSample();
        assertTrue(air.hostAt(64.0D).readInto(aloft));

        final FakeTerrainWorld resting = new FakeTerrainWorld()
                .cube(OWN_X, 63, OWN_Z)
                .fillUnder(OWN_X, OWN_Z, 63, 4)
                .armourStand(true)
                .onGround(false);
        assertTrue(resting.hostAt(64.0D).readInto(this.sample));

        assertFalse(aloft.onGround());
        assertTrue(this.sample.onGround());
    }
}
