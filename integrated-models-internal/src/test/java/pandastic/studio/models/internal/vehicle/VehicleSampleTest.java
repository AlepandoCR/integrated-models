package pandastic.studio.models.internal.vehicle;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The scratch buffer a control step fills before deciding anything.
 *
 * <h2>Why a buffer with four getters is worth a suite at all</h2>
 * Because of the compatibility overload. The four-argument {@code set} is the shape this class had
 * before it carried a ground state, and it now has to supply one — so the only question is <em>which</em>
 * value it supplies, and the answer is load-bearing in one direction: {@code true} arms nothing and
 * suppresses nothing, while {@code false} would make a relocated vehicle airborne with no probe behind
 * the claim. A default nobody pinned is a default somebody will flip.
 */
@DisplayName("vehicle sample")
final class VehicleSampleTest {

    private final VehicleSample sample = new VehicleSample();

    @Test
    @DisplayName("the five-argument form writes every field, including the ground state")
    void theFullFormWritesEverything() {
        this.sample.set(1.5D, 64.25D, -3.5D, 90F, false);

        assertAll(
                () -> assertEquals(1.5D, this.sample.x()),
                () -> assertEquals(64.25D, this.sample.y()),
                () -> assertEquals(-3.5D, this.sample.z()),
                () -> assertEquals(90F, this.sample.yawDegrees()),
                () -> assertFalse(this.sample.onGround())
        );
    }

    @Test
    @DisplayName("the four-argument form declares the root supported")
    void theCompatibilityFormWritesSupported() {
        // The conservative reading of a position nobody has probed: a supported vehicle keeps its
        // friction, keeps its climb and is not airborne. Its one production caller leaves the sample
        // describing a teleport destination, and a false there would publish a flight nobody observed.
        this.sample.set(0D, 0D, 0D, 0F, false);
        this.sample.set(2D, 70D, 4D, 180F);

        assertAll(
                () -> assertTrue(this.sample.onGround(), "true, and the overload overwrote the false"),
                () -> assertEquals(2D, this.sample.x()),
                () -> assertEquals(70D, this.sample.y()),
                () -> assertEquals(4D, this.sample.z()),
                () -> assertEquals(180F, this.sample.yawDegrees())
        );
    }

    @Test
    @DisplayName("a fresh buffer reads as not supported, and nothing may trust it")
    void aFreshBufferIsNotYetAnObservation() {
        // Stated rather than relied on: Java's default is false, so an unfilled buffer claims to be
        // airborne. The step never reads one — readInto fills every field before anything is decided and
        // a false return tears the vehicle down — and this is the assertion that says so out loud.
        assertFalse(new VehicleSample().onGround());
    }

    @Test
    @DisplayName("the description carries the ground state, because a log line about a stuck vehicle needs it")
    void toStringCarriesTheFlag() {
        this.sample.set(1D, 2D, 3D, 4F, false);

        assertTrue(this.sample.toString().contains("onGround=false"), this.sample.toString());
    }
}
