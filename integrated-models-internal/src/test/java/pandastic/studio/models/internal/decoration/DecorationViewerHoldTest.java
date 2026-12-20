package pandastic.studio.models.internal.decoration;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.bukkit.entity.Player;
import pandastic.studio.models.api.decoration.AmbientMotion;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.internal.sim.SimulationLoop;
import pandastic.studio.models.internal.sim.ViewerBoneHolds;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The publishing seam for a per-viewer bone hold: what reaches the render layer, when, and what does
 * <strong>not</strong>.
 *
 * <p>A per-viewer hold is unlike every other hold in one respect, and it is the respect this test
 * exists for: the per-model holder is shared with the simulation <em>by reference</em>, so a value set
 * at any time is picked up on the next step with nothing to push. The render layer cannot read a holder
 * — it is reached on the emission path, which must not take a consumer's lock — so it keeps a copy, and
 * the handle has to push the value down after every change and once more immediately after a bind.
 * Either push missing is a hold a consumer sets and nothing ever honours.
 */
class DecorationViewerHoldTest {

    private static final UUID ANA = new UUID(1L, 1L);

    private final Rig rig = DecorationFixtures.rig();
    private final DecorationFixtures.Journal journal = new DecorationFixtures.Journal();
    private final FakeDecorationAnchor anchor = new FakeDecorationAnchor(this.journal);
    private final SimulationLoop loop = new SimulationLoop(
            new UnusedScheduler(), new StrictLogger(), DecorationFixtures.simulationSource());
    private final FakeOffTickScheduler driverScheduler = new FakeOffTickScheduler();
    private final DecorationDriverLoop drivers = new DecorationDriverLoop(
            this.driverScheduler,
            new SteppableClock(),
            DecorationSettingsSource.fixed(DecorationFixtures.calmSettings()),
            DecorationFixtures.simulationSource());

    private DecorationImpl decoration() {
        return new DecorationImpl(this.rig, this.anchor, this.loop, this.drivers,
                DecorationFixtures.simulationSource(), DecorationFixtures.PLACEMENT, AmbientMotion.NONE,
                ignored -> {
                });
    }

    /** The first bone of the fixture rig, which is the one the hold names. */
    private @NotNull String bone() {
        return this.rig.bone(0).name();
    }

    @Test
    @DisplayName("a hold set before the spawn is pushed down by the bind, not lost")
    void aHoldSetBeforeSpawnReachesTheRenderLayer() {
        final DecorationImpl decoration = decoration();
        final Player viewer = player(ANA);

        assertAll(
                // Honoured before the spawn, exactly as the per-model hold is: the holder belongs to
                // the handle rather than to the binding, so an angle set early is in force on the first
                // emission rather than lost. What is refused is a hold on a handle that has STOPPED.
                () -> assertTrue(decoration.holdBoneRotation(viewer, bone(), 0F, 30F, 0F)),
                () -> assertTrue(decoration.spawn()),
                // And this is the push that makes that true. Without it the render layer — which keeps
                // its own copy rather than reading the holder — would start out knowing nothing, and
                // the angle would be honoured by nobody until the consumer happened to set it again.
                () -> assertEquals(1, this.anchor.rendering().viewerHolds().size()),
                () -> assertTrue(this.anchor.rendering().viewerHolds().getFirst().isHeld(ANA, 0),
                        "the bind must push the angle that was already in force"));
    }

    @Test
    void aHoldAfterTheSpawnIsPushedDownWithTheViewerAndTheAngle() {
        final DecorationImpl decoration = decoration();
        decoration.spawn();
        final Player viewer = player(ANA);

        assertTrue(decoration.holdBoneRotation(viewer, bone(), 0F, 30F, 0F));

        final List<ViewerBoneHolds> pushed = this.anchor.rendering().viewerHolds();
        assertAll(
                () -> assertEquals(2, pushed.size(), "one push from the bind, one from the hold"),
                () -> assertEquals(1, pushed.getLast().viewerCount()),
                () -> assertTrue(pushed.getLast().isHeld(ANA, 0)),
                () -> assertTrue(decoration.isBoneRotationHeld(viewer, bone())),
                () -> assertFalse(decoration.isBoneRotationHeld(bone()),
                        "the per-model predicate must not answer from the per-viewer map"));
    }

    @Test
    @DisplayName("pushing the same angle again publishes nothing, so a controller may call it every tick")
    void anUnchangedAnglePushesNothing() {
        final DecorationImpl decoration = decoration();
        decoration.spawn();
        final Player viewer = player(ANA);
        decoration.holdBoneRotation(viewer, bone(), 0F, 30F, 0F);
        final int afterFirst = this.anchor.rendering().viewerHolds().size();

        for (int tick = 0; tick < 20; tick++) {
            assertTrue(decoration.holdBoneRotation(viewer, bone(), 0F, 30F, 0F),
                    "the call still succeeds; what it must not do is publish");
        }

        assertEquals(afterFirst, this.anchor.rendering().viewerHolds().size(),
                "twenty identical pushes must reach the render layer zero times, or a stationary model"
                        + " emits its owned subtree to every viewer twenty times a second for ever");
    }

    @Test
    void anUnknownBoneIsDeclinedRatherThanPublished() {
        final DecorationImpl decoration = decoration();
        decoration.spawn();
        final int afterBind = this.anchor.rendering().viewerHolds().size();

        assertAll(
                () -> assertFalse(decoration.holdBoneRotation(player(ANA), "no-such-bone", 0F, 1F, 0F)),
                () -> assertEquals(afterBind, this.anchor.rendering().viewerHolds().size()));
    }

    @Test
    void releasingAndForgettingBothPublishAndBothReportWhatTheyDid() {
        final DecorationImpl decoration = decoration();
        decoration.spawn();
        final Player viewer = player(ANA);
        decoration.holdBoneRotation(viewer, bone(), 0F, 30F, 0F);
        final int afterHold = this.anchor.rendering().viewerHolds().size();

        assertAll(
                () -> assertFalse(decoration.releaseBoneRotation(viewer, "no-such-bone")),
                () -> assertTrue(decoration.releaseBoneRotation(viewer, bone())),
                () -> assertEquals(afterHold + 1, this.anchor.rendering().viewerHolds().size()),
                () -> assertSame(ViewerBoneHolds.NONE,
                        this.anchor.rendering().viewerHolds().getLast()),
                () -> assertEquals(0, decoration.releaseAllBoneRotations(viewer),
                        "and forgetting a viewer who holds nothing publishes nothing either"),
                () -> assertEquals(afterHold + 1, this.anchor.rendering().viewerHolds().size()));
    }

    @Test
    void forgettingAViewerDropsEveryBoneTheyHeld() {
        final DecorationImpl decoration = decoration();
        decoration.spawn();
        final Player viewer = player(ANA);
        decoration.holdBoneRotation(viewer, this.rig.bone(0).name(), 0F, 30F, 0F);
        decoration.holdBoneRotation(viewer, this.rig.bone(1).name(), 0F, 0F, 5F);

        assertAll(
                () -> assertEquals(2, decoration.releaseAllBoneRotations(viewer)),
                () -> assertSame(ViewerBoneHolds.NONE,
                        this.anchor.rendering().viewerHolds().getLast()),
                () -> assertFalse(decoration.isBoneRotationHeld(viewer, this.rig.bone(0).name())));
    }

    /** A player that knows its own identity and nothing else; a hold reads nothing else from one. */
    private static @NotNull Player player(@NotNull UUID identity) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(), new Class<?>[] {Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> identity;
                    case "getName" -> "test-player";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "test-player";
                    default -> throw new UnsupportedOperationException(
                            "A per-viewer hold must not call Player." + method.getName());
                });
    }

    /** A scheduler that fails the test if anything is ever dispatched; these cases drive by hand. */
    private static final class UnusedScheduler
            implements pandastic.studio.models.internal.sim.SimulationScheduler {

        @Override
        public pandastic.studio.models.internal.sim.SimulationTask runAtFixedRate(
                Runnable body,
                long initialDelay,
                long period,
                TimeUnit unit
        ) {
            throw new AssertionError("These tests drive nothing and must not schedule");
        }
    }

    /** A logger that fails the test on anything it is told, since nothing here should go wrong. */
    private static final class StrictLogger
            implements pandastic.studio.models.internal.sim.SimulationLogger {

        @Override
        public void error(String message, Throwable thrown) {
            throw new AssertionError(message, thrown);
        }
    }
}
