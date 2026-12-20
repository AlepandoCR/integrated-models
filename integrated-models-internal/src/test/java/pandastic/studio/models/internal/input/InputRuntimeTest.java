package pandastic.studio.models.internal.input;

import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pandastic.studio.models.api.input.InputCapability;
import pandastic.studio.models.api.input.InputKey;
import pandastic.studio.models.api.input.InputSnapshot;
import pandastic.studio.models.api.input.PlayerInputController;
import pandastic.studio.models.internal.nms.BrainBridge;
import pandastic.studio.models.internal.nms.BrainInstallRequest;
import pandastic.studio.models.internal.nms.BrainInstallation;
import pandastic.studio.models.internal.nms.InputCaptureBridge;
import pandastic.studio.models.internal.nms.MovementBridge;
import pandastic.studio.models.internal.nms.NavigationBridge;
import pandastic.studio.models.internal.nms.NmsBridge;
import pandastic.studio.models.internal.nms.RiderInputBridge;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The degraded paths, which are the only part of the runtime's assembly that can be got wrong quietly.
 *
 * <h2>Three refusals, three sentences</h2>
 * There are three reasons a server has no packet-level capture and the operator response to each is
 * different: the adapter module was left out of the build, no adapter shipped for this Minecraft
 * version or the one that did cannot reach the connection, or the operator switched it off. A single
 * boolean would collapse them into "it is off" and leave an operator with nothing to act on, which is
 * why the decision returns a sentence and why each of them is asserted here by the part that tells them
 * apart rather than by its whole wording.
 *
 * <h2>What must keep working</h2>
 * All of it except suppressing a movement key and seeing an input early. That is the claim the
 * capability assertions make: a degraded server still observes both families and can still stop an
 * action.
 *
 * <h2>And the player lifecycle, which is now the staleness policy</h2>
 * The second half of this suite. A configured staleness window used to decide when to stop trusting a
 * player's input, and it could not do the job: the age it measured was the age of the last input
 * <em>change</em>, so a rider holding two keys steadily aged out while holding them. What replaced it is
 * four event handlers on this class, and the three decisions they make — drop on leaving, drop on death,
 * re-read on coming back — are exercised directly, because constructing a platform event needs a server
 * and the decisions do not.
 */
@DisplayName("InputRuntime assembly")
final class InputRuntimeTest {

    @Test
    @DisplayName("with no adapter at all, the platform source stands alone and names the build")
    void noAdapter() {
        final List<InputCaptureSource> sources = new ArrayList<>();

        final String reason = InputRuntime.packetSource(
                null,
                InputSettingsSource.fixed(InputFixtures.defaults()),
                new InputFixtures.ManualClock(),
                sources);

        assertEquals(List.of(), sources, "there is nothing to add");
        assertNotNull(reason);
        assertTrue(reason.contains("-PintegratedModels.nms=false"),
                "the sentence has to name the build switch, which is the thing an operator can change");
        assertTrue(reason.contains("cannot be suppressed"));
    }

    @Test
    @DisplayName("with an adapter whose capture bridge declines, the bridge's own reason is quoted")
    void decliningBridge() {
        // The bridge is present, matched to the version, and still unable to reach the connection — a
        // server fork that moved it, or a packet whose shape no longer matches. Only the bridge knows
        // why, so only the bridge can say.
        final List<InputCaptureSource> sources = new ArrayList<>();

        final String reason = InputRuntime.packetSource(
                new FakeNmsBridge(new InputCaptureBridge() {
                    @Override
                    public String describe() {
                        return "QQ-the-packet-shape-moved-QQ";
                    }
                }),
                InputSettingsSource.fixed(InputFixtures.defaults()),
                new InputFixtures.ManualClock(),
                sources);

        assertEquals(List.of(), sources);
        assertNotNull(reason);
        assertTrue(reason.contains("QQ-the-packet-shape-moved-QQ"));
    }

    @Test
    @DisplayName("with the key switched off, the sentence names the key and not the build")
    void switchedOff() {
        final List<InputCaptureSource> sources = new ArrayList<>();

        final String reason = InputRuntime.packetSource(
                new FakeNmsBridge(new AvailableCapture()),
                InputSettingsSource.fixed(InputFixtures.withPacketSourceOff()),
                new InputFixtures.ManualClock(),
                sources);

        assertEquals(List.of(), sources, "an operator switch must not install the source");
        assertNotNull(reason);
        assertTrue(reason.contains("packetSourceEnabled"),
                "an operator who turned it off has to be able to find the key again");
        assertFalse(reason.contains("-PintegratedModels.nms=false"),
                "naming the build switch here would send the operator to rebuild for nothing");
    }

    @Test
    @DisplayName("with an available bridge, the packet source is added and nothing is missing")
    void available() {
        final List<InputCaptureSource> sources = new ArrayList<>();

        final String reason = InputRuntime.packetSource(
                new FakeNmsBridge(new AvailableCapture()),
                InputSettingsSource.fixed(InputFixtures.defaults()),
                new InputFixtures.ManualClock(),
                sources);

        assertNull(reason, "nothing is missing, so there is nothing to log");
        assertEquals(1, sources.size());
        final InputCaptureSource source =
                assertInstanceOf(BridgeInputCaptureSource.class, sources.getFirst());
        assertEquals(
                Set.of(InputCapability.SUPPRESS_MOVEMENT, InputCapability.OBSERVE_BEFORE_SERVER),
                source.capabilities(),
                "the packet source contributes the two capabilities nothing else can");
    }

    @Test
    @DisplayName("the packet source does not claim the observation the platform source already has")
    void capabilitiesDoNotOverlapMisleadingly() {
        // If it claimed OBSERVE_MOVEMENT as its own contribution, the published capability set could no
        // longer distinguish "this server can see movement" from "this server can stop it" — and the
        // whole registration-time check is built on that distinction.
        final InputCaptureSource packets =
                new BridgeInputCaptureSource(new AvailableCapture(), new InputFixtures.ManualClock());

        assertFalse(packets.capabilities().contains(InputCapability.OBSERVE_MOVEMENT));
        assertTrue(packets.capabilities().contains(InputCapability.SUPPRESS_MOVEMENT));
    }

    // ------------------------------------------------------- the player lifecycle

    @Test
    @DisplayName("a player who leaves the server loses their published input, however fresh it was")
    void leavingDropsTheInput() {
        // This is the whole of the connection-liveness policy, and it is what replaced a 1.5-second
        // staleness window that could not tell a held key from a dropped connection — because at the
        // packet level both are the absence of a packet. The platform fires the quit event for a clean
        // quit, a kick and a keep-alive timeout alike, so one handler covers the three ways a
        // connection ends, and it covers them exactly rather than eventually.
        final Harness harness = new Harness();
        final Player player = InputFixtures.player("rider");

        harness.source.retains(InputKey.FORWARD.mask() | InputKey.LEFT.mask(), 0L);
        harness.runtime.resync(player);
        assertTrue(harness.controller().snapshot(player).isDown(InputKey.FORWARD));

        harness.runtime.left(player);

        assertSame(InputSnapshot.IDLE, harness.controller().snapshot(player),
                "a player the server no longer has is not holding anything");
    }

    @Test
    @DisplayName("a player who dies loses their published input but keeps their capture")
    void dyingDropsTheInputAndNotTheHandler() {
        // A client on the death screen sends no input, so the last thing they held is not an instruction
        // any more. The connection is the same one though, which is why this must not detach: a
        // detach-and-reattach per death would put a handler in and out of a live network pipeline for
        // every respawn on the server.
        //
        // And this clear is the ONLY thing that stops a dead rider driving, which is the opposite of
        // what this comment used to claim. ServerPlayer.die on the 26.3 server contains no stopRiding,
        // unRide or ejectPassengers; the unRide() is in ServerPlayer.respawn. So a dead player keeps
        // their seat for the whole death screen and the vehicle layer keeps finding them in it.
        final Harness harness = new Harness();
        final Player player = InputFixtures.player("rider");

        harness.source.retains(InputKey.FORWARD.mask(), 0L);
        harness.runtime.resync(player);
        assertTrue(harness.controller().snapshot(player).isDown(InputKey.FORWARD));

        harness.runtime.died(player);

        assertAll(
                () -> assertSame(InputSnapshot.IDLE, harness.controller().snapshot(player)),
                () -> assertEquals(0L, harness.source.detaches(),
                        "a death is not a disconnection, so nothing comes out of the pipeline")
        );
    }

    @Test
    @DisplayName("a resync re-reads what the server retained rather than clearing it")
    void respawningReReadsRatherThanClears() {
        // The direction is the point. A clear with no re-read is the removed staleness window's bug in
        // miniature: the client reports its input only when it changes, so a player who came back still
        // holding forward would be unobserved until they let go of it.
        //
        // The fixture retains a value across the death because the server does: Folia's respawn reuses
        // the same ServerPlayer — respawn(...) calls unRide(), removes it from the level and calls
        // reset() on that same instance — and lastClientInput has exactly two writes in the class, the
        // constructor and the input packet. Neither reset() nor restoreFrom() touches it.
        final Harness harness = new Harness();
        final Player player = InputFixtures.player("rider");

        harness.runtime.died(player);
        harness.source.retains(InputKey.FORWARD.mask(), 0L);

        harness.runtime.resync(player);

        assertAll(
                () -> assertTrue(harness.controller().snapshot(player).isDown(InputKey.FORWARD),
                        "the server's own retained value is what the player is asking for"),
                () -> assertEquals(1L, harness.source.resyncs()),
                () -> assertEquals(0L, harness.source.attaches(),
                        "a re-read must not reinstall anything; that is why resync is its own seam")
        );
    }

    @Test
    @DisplayName("stopping the packet source takes its handler out of every pipeline, not just the sink")
    void stoppingThePacketSourceDetachesEveryPlayerAndNotOnlyTheSink() {
        // The hazard InputCaptureSource.stop() names, and the packet source failed it: stop() only
        // nulled the sink, so a shutdown left our interceptor in every online player's connection,
        // holding this plugin's classes across the classloader close that happens straight after. The
        // quit handler detaches one player; nothing detached the rest.
        //
        // detachAll rather than a loop over the online players because there is no player to loop over
        // safely from a disable — and no need, since the bridge keys its handlers by channel.
        final CountingCapture capture = new CountingCapture();
        final BridgeInputCaptureSource source =
                new BridgeInputCaptureSource(capture, new InputFixtures.ManualClock());
        final Harness harness = new Harness();
        source.start((InputSink) harness.controller());

        source.stop();

        assertAll(
                () -> assertEquals(1, capture.detachAlls, "the pipelines have to be cleaned up"),
                () -> assertEquals(0, capture.detaches,
                        "and without resolving a Player, which a disable has no safe way to do")
        );
    }

    /** A capture bridge that counts what it was asked to clean up. */
    private static final class CountingCapture implements InputCaptureBridge {

        private int detaches;
        private int detachAlls;

        @Override
        public boolean isAvailable() {
            return true;
        }

        @Override
        public void detach(Player player) {
            this.detaches++;
        }

        @Override
        public void detachAll() {
            this.detachAlls++;
        }
    }

    /** An assembled runtime over one recording source, with no server anywhere. */
    private static final class Harness {

        private final InputFixtures.RecordingSource source = new InputFixtures.RecordingSource();
        private final InputRuntime runtime;

        Harness() {
            this.runtime = InputRuntime.create(
                    InputFixtures.plugin(),
                    InputFixtures.logger(),
                    new InputFixtures.ManualClock(),
                    InputSettingsSource.fixed(InputFixtures.defaults()),
                    List.of(this.source),
                    null,
                    RegionDispatcher.inline(),
                    InputFaultSink.ignoring());
            // start() would register a Bukkit listener and sweep the online players, which needs a
            // server. The sources are started directly, which is the only part of it these tests use.
            this.source.start((InputSink) this.runtime.controller());
        }

        PlayerInputController controller() {
            return this.runtime.controller();
        }
    }

    /** A capture bridge that reports itself installable and does nothing else. */
    private static final class AvailableCapture implements InputCaptureBridge {

        @Override
        public boolean isAvailable() {
            return true;
        }
    }

    /**
     * An {@link NmsBridge} that carries one capture bridge and declines everything else.
     *
     * <p>The other four seams are reached through their declining defaults, which is the whole reason
     * this fixture is four lines: a bridge that has to implement the brain surface to be constructed
     * would make every test of any other seam depend on the AI layer.
     */
    private record FakeNmsBridge(InputCaptureBridge capture) implements NmsBridge {

        @Override
        public String minecraftVersion() {
            return "test";
        }

        @Override
        public BrainBridge brains() {
            return new BrainBridge() {

                @Override
                public boolean supports(Mob mob) {
                    return false;
                }

                @Override
                public List<String> supportedSpecies() {
                    return List.of();
                }

                @Override
                public BrainInstallation install(BrainInstallRequest request) {
                    // A test that reaches this has strayed out of its subject: the input layer does
                    // not install brains and never will.
                    throw new UnsupportedOperationException("not the input layer's business");
                }
            };
        }

        @Override
        public NavigationBridge navigation() {
            return new NavigationBridge() {
            };
        }

        @Override
        public RiderInputBridge riderInput() {
            return new RiderInputBridge() {
            };
        }

        @Override
        public MovementBridge movement() {
            return new MovementBridge() {
            };
        }

        @Override
        public InputCaptureBridge inputCapture() {
            return this.capture;
        }
    }
}
