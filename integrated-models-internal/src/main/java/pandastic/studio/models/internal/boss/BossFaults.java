package pandastic.studio.models.internal.boss;

import org.jetbrains.annotations.NotNull;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * Lets one report per consumer body per interval through, counts the rest, and stops a body that keeps
 * throwing.
 *
 * <h2>Why both halves are necessary</h2>
 * A boss's step runs every tick and its damage filter runs on every hit, so a body that throws throws at
 * that rate. Two different things go wrong with that and they need two different answers.
 *
 * <p>The <strong>log</strong> goes first: twenty stack traces a second per boss fills the disk, pushes
 * every other line out of the console, and costs more time formatting traces than the fight costs running.
 * One line per interval, with the suppressed count carried into the next one, because "this failed 1 800
 * times" and "this failed once" call for different responses and look identical without the number.
 *
 * <p>The <strong>boss</strong> goes second. A filter that cannot run is still asked on every hit and a
 * listener that cannot run is still called; neither can be skipped silently, because the engine's own
 * verdict is what it falls back to and a consumer that believes its filter is in force would be wrong about
 * its own fight. So after a configured number of consecutive failures the body is stopped and the boss
 * carries on without it — a boss whose consumer is not being told things rather than a frozen one.
 *
 * <h2>Why this is not {@code ai.yml}'s sink</h2>
 * Because the count is <em>consecutive</em>, so two questions sharing a counter each reset the other's. A
 * boss's listener and a creature's behaviour are different questions and they get different keys, which is
 * the argument {@code InputFaultSink} already makes for the three separate HUD keys.
 *
 * <h2>Keyed by question, and one boss's bodies are counted apart from another's</h2>
 * The key is the kind of body <em>and</em> the boss it belongs to, so a broken filter on one boss does not
 * spend another boss's budget — and so a report names which fight it came from. Entries are removed on
 * success, so a healthy server's map is empty.
 *
 * <h2>Threading</h2>
 * Shared across every region thread that has a boss on it, so the counters are held under a monitor. That
 * is affordable precisely because the only path reaching them is one where something is already broken;
 * the success path takes the same monitor but does nothing except a map removal, and only for a body that
 * had previously failed.
 */
public final class BossFaults {

    /** The damage filter a consumer put on the profile. */
    public static final @NotNull String FILTER = "boss damage filter";

    /** The lifecycle listener a consumer put on the profile. */
    public static final @NotNull String LISTENER = "boss listener";

    /** The arena shape, which for a custom one is a consumer's own arithmetic. */
    public static final @NotNull String ARENA = "boss arena shape";

    /**
     * An attack's trigger, asked once per attack per step while the boss is idle.
     *
     * <p>Its own counter rather than the effect's, because the two are asked at wildly different rates — a
     * trigger every step, an effect once per attack — so sharing one counter would let a trigger that throws
     * every tick spend the budget an effect that throws once a minute would need to be noticed by.
     */
    public static final @NotNull String TRIGGER = "boss attack trigger";

    /** An attack's effect, run once when its wind-up elapses. */
    public static final @NotNull String EFFECT = "boss attack effect";

    /**
     * Launching a projectile: a bad figure, a rig whose bones stopped matching, a carrier that would not
     * spawn.
     */
    public static final @NotNull String PROJECTILE = "boss projectile";

    /** Summoning: a bad figure, a failed bind, or a plan with no adapter to install it with. */
    public static final @NotNull String SUMMON = "boss summon";

    /** What to do with a report that got past the throttle. */
    @FunctionalInterface
    public interface Reporter {

        /**
         * Reports one failure.
         *
         * @param message a complete sentence naming the kind, the boss and the suppressed count
         * @param failure what was thrown
         */
        void report(@NotNull String message, @NotNull Throwable failure);
    }

    /** Per-body state, guarded by the enclosing monitor. */
    private static final class Fault {

        private long consecutive;
        private long suppressed;
        private long lastReportNanos;
        private boolean reportedOnce;
    }

    private final @NotNull Reporter reporter;
    private final @NotNull BossSettingsSource settings;
    private final @NotNull LongSupplier clock;

    /** Guarded by {@code this}. */
    private final @NotNull Map<String, Fault> faults = new HashMap<>();

    /**
     * @param reporter where a report that got past the throttle goes
     * @param settings consulted per decision, so an operator can retune during an incident
     * @param clock    a monotonic nanosecond clock, injected so the throttling is testable without sleeping
     */
    public BossFaults(
            @NotNull Reporter reporter,
            @NotNull BossSettingsSource settings,
            @NotNull LongSupplier clock
    ) {
        this.reporter = Objects.requireNonNull(reporter, "reporter");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Records one failure and says whether the body should keep being called.
     *
     * @param kind    one of {@link #FILTER}, {@link #LISTENER} or {@link #ARENA}
     * @param boss    which boss it belongs to, for the message and for the counter's identity
     * @param failure what was thrown
     * @return whether the body should keep being called
     */
    public synchronized boolean failed(
            @NotNull String kind,
            @NotNull String boss,
            @NotNull Throwable failure
    ) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(boss, "boss");
        Objects.requireNonNull(failure, "failure");

        final BossSettings current = this.settings.current();
        final Fault fault = this.faults.computeIfAbsent(key(kind, boss), ignored -> new Fault());
        fault.consecutive++;

        final boolean keepRunning = fault.consecutive < current.faultsBeforeDisable();
        final long now = this.clock.getAsLong();

        // A body that is being stopped is always reported, whatever the throttle says: it is the last thing
        // anybody will hear about it, and suppressing that line would leave a consumer believing a filter
        // is in force when it is not.
        if (!keepRunning || admits(fault, now, current.faultLogIntervalNanos())) {
            this.reporter.report(describe(kind, boss, fault, keepRunning), failure);
            fault.lastReportNanos = now;
            fault.reportedOnce = true;
            fault.suppressed = 0L;
        } else {
            fault.suppressed++;
        }

        if (!keepRunning) {
            // Nothing will call failed() for this body again, so the entry is dead weight.
            this.faults.remove(key(kind, boss));
        }
        return keepRunning;
    }

    /**
     * Resets one body's consecutive count, after it returned normally.
     *
     * <p>Cheap for the overwhelmingly common case: a body that has never failed has no entry, so this is a
     * map lookup that misses.
     *
     * @param kind the kind of body
     * @param boss which boss it belongs to
     */
    public synchronized void succeeded(@NotNull String kind, @NotNull String boss) {
        this.faults.remove(key(kind, boss));
    }

    /**
     * How many consecutive failures one body currently has.
     *
     * <p>For tests and for a diagnostic. Zero for a body that has never failed or has since succeeded.
     *
     * @param kind the kind of body
     * @param boss which boss it belongs to
     * @return the consecutive failure count
     */
    public synchronized long consecutiveFailures(@NotNull String kind, @NotNull String boss) {
        final Fault fault = this.faults.get(key(kind, boss));
        return fault == null ? 0L : fault.consecutive;
    }

    /**
     * Whether the throttle lets this report through.
     *
     * <p>The first failure of a body always goes through, because the whole point of a throttle is to
     * suppress repeats and the first one is not a repeat.
     */
    private static boolean admits(@NotNull Fault fault, long now, long intervalNanos) {
        return !fault.reportedOnce || now - fault.lastReportNanos >= intervalNanos;
    }

    private static @NotNull String key(@NotNull String kind, @NotNull String boss) {
        return kind + '/' + boss;
    }

    /** One sentence carrying the kind, the boss, the suppressed count and the verdict. */
    private static @NotNull String describe(
            @NotNull String kind,
            @NotNull String boss,
            @NotNull Fault fault,
            boolean keepRunning
    ) {
        final StringBuilder message = new StringBuilder("The ").append(kind).append(" of ")
                .append(boss).append(" threw");
        if (fault.suppressed > 0L) {
            message.append(" (").append(fault.suppressed)
                    .append(" further failure(s) suppressed since the last report)");
        }
        if (keepRunning) {
            message.append(". It will keep being called; failure ").append(fault.consecutive);
        } else {
            message.append(". It has now failed ").append(fault.consecutive)
                    .append(" times in a row and will not be called again for this boss, so the fight")
                    .append(" carries on with the engine's own answer");
        }
        return message.toString();
    }
}
