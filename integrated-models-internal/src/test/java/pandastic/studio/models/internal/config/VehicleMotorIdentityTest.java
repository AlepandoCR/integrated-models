package pandastic.studio.models.internal.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The debt every new configuration value owes: two reads with the configuration unchanged hand back the
 * same object.
 *
 * <h2>Why this is a test and not a comment</h2>
 * Because the worst bug this project has had was a settings source that satisfied its declaration and
 * destroyed the thing it fed. A consumer comparing a value by identity against a source that allocates
 * per call sees a new generation every step, so it rebuilds everything derived from it every step — and
 * nothing throws, nothing logs, and no test of either side notices, because tests use fixed sources.
 *
 * <p>The two new values divide along the line the existing ones already do, and the division is the
 * point: {@link pandastic.studio.models.api.vehicle.MotorBounds} gets its stability <em>for free</em>,
 * because it is nested inside the {@code VehicleBounds} the snapshot stores whole, while
 * {@link pandastic.studio.models.internal.vehicle.HudSettings} only gets it because
 * {@code ConfigMapper} builds it once per reload and {@code ModelRuntime}'s vehicle source hands it
 * <em>through</em> rather than rebuilding it. The first half would have passed untouched; the second is
 * the one a careless wiring would have broken.
 */
class VehicleMotorIdentityTest {

    @TempDir
    Path directory;

    @Test
    void twoReadsHandBackTheSameMotorBounds() {
        // Nested inside the bounds the snapshot carries, so this is free — and asserted anyway, because
        // "it happens to be free" is one refactor away from "it was free".
        final ConfigService service = ConfigService.inDirectory(this.directory.toFile());
        assertTrue(service.reloadNow().applied());

        assertAll(
                () -> assertSame(service.snapshot().vehicleBounds(),
                        service.snapshot().vehicleBounds()),
                () -> assertSame(service.snapshot().vehicleBounds().motor(),
                        service.snapshot().vehicleBounds().motor())
        );
    }

    @Test
    void twoReadsHandBackTheSameHudSettings() {
        // Stored whole by the snapshot, which is what makes the hand-through in the vehicle layer's
        // settings source possible. Rebuilt per read it would hand a fresh object to every control step.
        final ConfigService service = ConfigService.inDirectory(this.directory.toFile());
        assertTrue(service.reloadNow().applied());

        assertAll(
                () -> assertSame(service.snapshot().vehicle(), service.snapshot().vehicle()),
                () -> assertSame(service.snapshot().vehicle().hud(),
                        service.snapshot().vehicle().hud())
        );
    }

    @Test
    void aReloadThatChangedNothingStillPublishesOneObjectPerGeneration() {
        // Two generations, each internally stable. The figure that matters is not that the two reloads
        // produce different objects — they are allowed to — but that a reader between them never sees two
        // objects for one generation.
        final ConfigService service = ConfigService.inDirectory(this.directory.toFile());
        assertTrue(service.reloadNow().applied());
        final ConfigSnapshot first = service.snapshot();

        assertTrue(service.reloadNow().applied());
        final ConfigSnapshot second = service.snapshot();

        assertAll(
                () -> assertSame(first.vehicle().hud(), first.vehicle().hud()),
                () -> assertSame(second.vehicle().hud(), second.vehicle().hud()),
                () -> assertSame(first.vehicleBounds().motor(), first.vehicleBounds().motor()),
                () -> assertSame(second.vehicleBounds().motor(), second.vehicleBounds().motor()),
                // And the two generations agree about the values, since nothing was edited between them.
                () -> assertEquals(first.vehicle().hud(), second.vehicle().hud()),
                () -> assertEquals(first.vehicleBounds().motor(), second.vehicleBounds().motor())
        );
    }

    @Test
    void aRefusedReloadLeavesBothValuesAtTheGenerationStillInForce() {
        // The other half, and the moment it matters: an operator has broken a file and the server is
        // still running. The previous snapshot stays live by identity, so nothing derived from it is
        // rebuilt and no consumer sees a generation no file describes.
        final ConfigService service = ConfigService.inDirectory(this.directory.toFile());
        assertTrue(service.reloadNow().applied());
        final ConfigSnapshot live = service.snapshot();

        ConfigFixture.corrupt(this.directory, ConfigFile.VEHICLE);
        assertFalse(service.reloadNow().applied());

        assertAll(
                () -> assertSame(live, service.snapshot()),
                () -> assertSame(live.vehicle().hud(), service.snapshot().vehicle().hud()),
                () -> assertSame(live.vehicleBounds().motor(),
                        service.snapshot().vehicleBounds().motor())
        );
    }
}
