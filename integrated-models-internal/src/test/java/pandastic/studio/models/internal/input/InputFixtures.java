package pandastic.studio.models.internal.input;

import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.input.InputCapability;
import pandastic.studio.models.api.input.InputDispatch;
import pandastic.studio.models.api.input.InputKey;
import pandastic.studio.models.api.input.InputTuning;
import pandastic.studio.models.internal.config.ConfigSnapshot;
import pandastic.studio.models.internal.sim.SimulationClock;

import java.lang.reflect.Proxy;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The players, clocks and settings the tests in this package drive the input layer with.
 *
 * <h2>Why the players are proxies</h2>
 * Because the input layer only ever asks a {@link Player} two things — its identity and its name — and
 * both are answerable without a server. Everything else it does with a player it hands to a seam: the
 * region hop goes through {@link RegionDispatcher} and the connection goes through the NMS bridge. A
 * proxy that answers those two and throws for the rest is therefore not a weak fake, it is a proof that
 * nothing in the layer reads a player it is not allowed to.
 *
 * <h2>Why the default settings come from the declared defaults</h2>
 * So that a test asserting "a held binding repeats at the configured interval" is asserting against the
 * number an operator would actually get, and a default that drifted away from what the validator
 * accepts would fail here rather than on a server.
 */
final class InputFixtures {

    private InputFixtures() {
    }

    /** The declared defaults of {@code input.yml}, as the input layer sees them. */
    static @NotNull InputSettings defaults() {
        return ConfigSnapshot.defaults().input();
    }

    /**
     * Settings with explicit windows, for a test that is about one of them.
     *
     * @param tuning the three durations
     * @return settings carrying {@code tuning} and the declared defaults for everything else
     */
    static @NotNull InputSettings withTuning(@NotNull InputTuning tuning) {
        final InputSettings base = defaults();
        return new InputSettings(
                tuning,
                base.packetSourceEnabled(),
                base.actionCaptureEnabled(),
                base.pulseVisibilityNanos(),
                base.maxBindings(),
                base.faultLogIntervalNanos(),
                base.faultsBeforeDisable());
    }

    /**
     * Settings with an explicit binding ceiling.
     *
     * @param maxBindings the ceiling
     * @return settings carrying it and the declared defaults for everything else
     */
    static @NotNull InputSettings withMaxBindings(int maxBindings) {
        final InputSettings base = defaults();
        return new InputSettings(
                base.tuning(),
                base.packetSourceEnabled(),
                base.actionCaptureEnabled(),
                base.pulseVisibilityNanos(),
                maxBindings,
                base.faultLogIntervalNanos(),
                base.faultsBeforeDisable());
    }

    /**
     * Settings with an explicit fault policy.
     *
     * @param faultsBeforeDisable consecutive failures after which a binding is closed
     * @return settings carrying it and the declared defaults for everything else
     */
    static @NotNull InputSettings withFaultLimit(int faultsBeforeDisable) {
        final InputSettings base = defaults();
        return new InputSettings(
                base.tuning(),
                base.packetSourceEnabled(),
                base.actionCaptureEnabled(),
                base.pulseVisibilityNanos(),
                base.maxBindings(),
                base.faultLogIntervalNanos(),
                faultsBeforeDisable);
    }

    /** Settings with the packet source switched off, which is one of the three degraded paths. */
    static @NotNull InputSettings withPacketSourceOff() {
        final InputSettings base = defaults();
        return new InputSettings(
                base.tuning(),
                false,
                base.actionCaptureEnabled(),
                base.pulseVisibilityNanos(),
                base.maxBindings(),
                base.faultLogIntervalNanos(),
                base.faultsBeforeDisable());
    }

    /**
     * A player that knows its identity and its name and nothing else.
     *
     * @param name the name a diagnostic would print
     * @return the player
     */
    static @NotNull Player player(@NotNull String name) {
        return player(name, UUID.randomUUID());
    }

    /**
     * A player with a chosen identity, for a test about a player-scoped binding.
     *
     * @param name     the name
     * @param playerId the identity, which is what every registry here is keyed on
     * @return the player
     */
    static @NotNull Player player(@NotNull String name, @NotNull UUID playerId) {
        return (Player) Proxy.newProxyInstance(
                InputFixtures.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, arguments) -> {
                    switch (method.getName()) {
                        case "getUniqueId":
                            return playerId;
                        case "getName":
                            return name;
                        case "hashCode":
                            return playerId.hashCode();
                        case "equals":
                            return proxy == (arguments == null ? null : arguments[0]);
                        case "toString":
                            return "FakePlayer[" + name + ']';
                        default:
                            // Anything else is the layer reading a player it is not allowed to read
                            // from an input thread. Failing loudly is the point of the fixture.
                            throw new UnsupportedOperationException(
                                    "The input layer must not call Player#" + method.getName());
                    }
                });
    }

    /**
     * A plugin that owns nothing.
     *
     * <p>{@link InputRuntime} keeps one only so that {@link InputRuntime#start()} and
     * {@link InputRuntime#shutdown()} have a listener registry and a scheduler to reach. The lifecycle
     * decisions — forgetting a player who left, re-reading one who respawned — touch neither, which is
     * what makes them testable at all, and a plugin that throws for everything is the proof of it.
     *
     * @return the plugin
     */
    static @NotNull Plugin plugin() {
        return (Plugin) Proxy.newProxyInstance(
                InputFixtures.class.getClassLoader(),
                new Class<?>[]{Plugin.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "equals" -> proxy == (arguments == null ? null : arguments[0]);
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "FakePlugin";
                    default -> throw new UnsupportedOperationException(
                            "a lifecycle decision must not need Plugin#" + method.getName());
                });
    }

    /**
     * A logger that discards everything.
     *
     * <p>Not the real factory, which resolves an Adventure provider over an SLF4J binding the test
     * source set does not have.
     *
     * @return the logger
     */
    static @NotNull ComponentLogger logger() {
        return (ComponentLogger) Proxy.newProxyInstance(
                InputFixtures.class.getClassLoader(),
                new Class<?>[]{ComponentLogger.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "equals" -> proxy == (arguments == null ? null : arguments[0]);
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString", "getName" -> "DiscardingComponentLogger";
                    // A proxy returning null for a primitive return type throws, so the is*Enabled
                    // half of the SLF4J surface has to be answered explicitly.
                    default -> method.getReturnType() == boolean.class ? Boolean.FALSE : null;
                });
    }

    /**
     * A capture source that counts what the player lifecycle asked it to do, and can re-publish.
     *
     * <p>The fixture for the half of the staleness replacement that is about re-reading rather than
     * clearing: a player who respawns or arrives in another world has their published input re-read from
     * what the server retains, because a client reports its input only when it changes and a bare clear
     * would leave somebody holding a key unobserved until they let go. The counts are what separate
     * "re-read" from "re-installed" — a resync must not walk a network pipeline again.
     */
    static final class RecordingSource implements InputCaptureSource {

        private final @NotNull AtomicLong attaches = new AtomicLong();
        private final @NotNull AtomicLong detaches = new AtomicLong();
        private final @NotNull AtomicLong resyncs = new AtomicLong();

        private volatile @NotNull InputSink sink = new NullSink();

        /** What this source republishes when it is resynced, in {@code InputKey}'s layout. */
        private volatile int retainedBits;

        /** A monotonic time for the republication, which a test sets alongside its own clock. */
        private volatile long nowNanos;

        @Override
        public @NotNull String name() {
            return "recording";
        }

        @Override
        public @NotNull Set<InputCapability> capabilities() {
            return Set.of(InputCapability.OBSERVE_MOVEMENT);
        }

        @Override
        public void start(@NotNull InputSink target) {
            this.sink = target;
        }

        @Override
        public void stop() {
            this.sink = new NullSink();
        }

        @Override
        public void attach(@NotNull Player player) {
            this.attaches.incrementAndGet();
            resync(player);
        }

        @Override
        public void detach(@NotNull Player player) {
            this.detaches.incrementAndGet();
        }

        @Override
        public void resync(@NotNull Player player) {
            this.resyncs.incrementAndGet();
            this.sink.movement(
                    InputDelivery.observing(player, this.nowNanos, InputDispatch.PLAYER_REGION),
                    this.retainedBits);
        }

        /** States what the server has retained for the player, as of {@code nowNanos}. */
        void retains(int movementBits, long nowNanos) {
            this.retainedBits = movementBits;
            this.nowNanos = nowNanos;
        }

        long attaches() {
            return this.attaches.get();
        }

        long detaches() {
            return this.detaches.get();
        }

        long resyncs() {
            return this.resyncs.get();
        }

        /** The sink before {@link #start} and after {@link #stop}, so neither needs a null check. */
        private static final class NullSink implements InputSink {

            @Override
            public boolean movement(@NotNull InputDelivery delivery, int movementBits) {
                return false;
            }

            @Override
            public boolean pulse(@NotNull InputDelivery delivery, @NotNull InputKey key) {
                return false;
            }

            @Override
            public boolean hotbarSlot(@NotNull InputDelivery delivery, int slot) {
                return false;
            }

            @Override
            public void forget(@NotNull UUID playerId) {
                // Nothing is published, so there is nothing to forget.
            }
        }
    }

    /**
     * A clock a test advances by hand.
     *
     * <p>Every duration in the input layer is measured against this, so a test about a repeat interval,
     * a hold threshold, or how long a held key survives has to control it rather than sleep: the last of
     * those is asserted over half a minute, which no test may actually take.
     */
    static final class ManualClock implements SimulationClock {

        private final @NotNull AtomicLong nanos = new AtomicLong();

        @Override
        public long nanoTime() {
            return this.nanos.get();
        }

        /** Moves the clock forward. */
        void advance(long byNanos) {
            this.nanos.addAndGet(byNanos);
        }

        /** Sets the clock. */
        void set(long toNanos) {
            this.nanos.set(toNanos);
        }
    }

    /**
     * A settings source that counts how many times it was read.
     *
     * <p>The fixture for the read-once discipline. A dispatcher that read the source per value rather
     * than per observation would pass every behavioural test in this package and still be able to judge
     * one input against two generations of configuration, so the count is the only thing that can
     * detect it.
     */
    static final class CountingSettingsSource implements InputSettingsSource {

        private volatile @NotNull InputSettings settings;
        private final @NotNull AtomicLong reads = new AtomicLong();

        CountingSettingsSource(@NotNull InputSettings settings) {
            this.settings = settings;
        }

        @Override
        public @NotNull InputSettings current() {
            this.reads.incrementAndGet();
            return this.settings;
        }

        /** How many times the source has been read. */
        long reads() {
            return this.reads.get();
        }

        /** Forgets the count, so a test can measure one operation rather than a whole set-up. */
        void resetCount() {
            this.reads.set(0L);
        }

        /** Publishes a new generation, as a reload would. */
        void publish(@NotNull InputSettings replacement) {
            this.settings = replacement;
        }
    }
}
