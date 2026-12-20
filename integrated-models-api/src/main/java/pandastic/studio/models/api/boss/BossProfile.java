package pandastic.studio.models.api.boss;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * What one boss <em>is</em>: its pool, how that pool scales, what a hit costs it, and where its fight
 * takes place.
 *
 * <h2>Every coefficient here belongs to the consumer</h2>
 * The numbers below describe a design decision about one encounter, so they live in the consumer's own
 * configuration file — the {@code VehicleNotifications} precedent — and {@code boss.yml} says only what
 * the operator permits. {@link #requireWithin(BossBounds)} is where the two meet, and it is re-run at
 * bind as well as at build, because a profile is built once and may be bound much later, after a reload
 * that tightened something.
 *
 * <h2>Why the conversion is one multiplication and there is no armour model</h2>
 * {@link #vanillaToBossDamage()} is how a twenty-point netherite crit becomes a readable chunk of a forty
 * thousand point pool. It is the only factor on the boss's side, and there is deliberately no armour
 * layer, no resistance band, no elemental table and no per-attack multiplier: every one of those would be
 * a second multiplier that has to enter the cross-file product {@code boss.yml} checks, and this project
 * has already written down what a second unbounded multiplier costs. A consumer that wants one writes it
 * in a {@link BossDamageFilter}, where it is visible and where it can only reduce.
 *
 * <h2>Why the knockback resistance is here and not in {@code boss.yml}</h2>
 * Whether a particular boss can be shoved is a statement about that boss, not an operator's calibration —
 * the same argument that keeps {@code Vehicle.holdStill} out of the configuration. At {@code 1} the
 * platform scales the knockback impulse to nothing; the knockback <em>event</em> still fires, which is
 * correct, because a third plugin watching knockback is entitled to see it.
 *
 * <h2>The phases are a list and a boss with none is an ordinary boss</h2>
 * A profile that declares no {@link BossPhase} is a boss that stands in its arena and is punched to death,
 * which is both the first thing this layer shipped and a perfectly good encounter. Everything the phase and
 * attack layers do is therefore <em>unreachable</em> for it rather than switched off: the step's attack pass
 * returns on an absent phase, no trigger is evaluated, and no coefficient anywhere stands in for the
 * absence.
 *
 * @param phases       the fight's bands, strictly descending, the first exactly {@link BossPhase#FULL}, and
 *                     possibly empty. Every attack id must be unique across <em>all</em> of them, because
 *                     the id is the key a cooldown is remembered under and one cooldown shared by two
 *                     attacks makes the second appear never to be ready
 * @param animationCue how a named animation reaches the model. {@link AnimationCue#PLATFORM} by default,
 *                     which plays the renderer's own clips <strong>once</strong>
 */
public record BossProfile(
        double basePool,
        double levelHealthGrowth,
        double playerHealthGrowth,
        double playerHealthExponent,
        double vanillaToBossDamage,
        long hitCooldownTicks,
        double knockbackResistance,
        @NotNull ArenaShape arena,
        @NotNull BossDamageFilter damageFilter,
        @NotNull BossListener listener,
        @NotNull List<BossPhase> phases,
        @NotNull AnimationCue animationCue
) {

    /**
     * What {@link Builder#hitCooldownTicks(long)} holds until it is set.
     *
     * <p>Structure rather than tuning, in the sense {@code RigBone.NO_PARENT} is: a negative tick count
     * cannot be a cooldown, so the sign carries "not stated" with no second field. {@link Builder#build}
     * substitutes {@link BossBounds#defaultHitCooldownTicks()} for it, which is how a boss that configures
     * nothing ends up feeling like a vanilla mob.
     */
    public static final long UNSET_COOLDOWN = -1L;

    public BossProfile {
        Objects.requireNonNull(arena, "arena");
        Objects.requireNonNull(damageFilter, "damageFilter");
        Objects.requireNonNull(listener, "listener");
        Objects.requireNonNull(animationCue, "animationCue");
        phases = List.copyOf(Objects.requireNonNull(phases, "phases"));
        requirePhaseOrder(phases);
        positive("basePool", basePool);
        notNegative("levelHealthGrowth", levelHealthGrowth);
        notNegative("playerHealthGrowth", playerHealthGrowth);
        notNegative("playerHealthExponent", playerHealthExponent);
        positive("vanillaToBossDamage", vanillaToBossDamage);
        if (hitCooldownTicks < 0L) {
            throw new IllegalArgumentException("hitCooldownTicks must not be negative but was "
                    + hitCooldownTicks + "; use BossProfile.builder() if you mean 'whatever the server"
                    + " configured'");
        }
        if (!Double.isFinite(knockbackResistance) || knockbackResistance < 0.0D
                || knockbackResistance > 1.0D) {
            // The platform multiplies a knockback's strength by (1 - resistance), so anything outside
            // [0, 1] either does nothing or reverses the impulse.
            throw new IllegalArgumentException("knockbackResistance must be a finite fraction between 0"
                    + " and 1 but was " + knockbackResistance);
        }
    }

    /**
     * The pool a boss of {@code level} faced by {@code roster} players is worth.
     *
     * <h2>The law</h2>
     * <pre>
     * total        = basePool × levelFactor × rosterFactor
     * levelFactor  = 1 + levelHealthGrowth  × (level  − 1)
     * rosterFactor = 1 + playerHealthGrowth × (roster − 1) ^ playerHealthExponent
     * </pre>
     *
     * <p><strong>Linear in level</strong>, because a designer asking for level 10 expects "ten times the
     * fight" and a power law in level needs a table to reason about.
     *
     * <p><strong>A power law in the roster</strong>, because party <em>damage</em> is linear in the
     * roster: {@code n} players deal about {@code n} times the damage, so a pool linear in {@code n} keeps
     * the fight the same length at every party size. The exponent is the dial for the question linearity
     * cannot express — below 1 a big party kills faster, above 1 slower — and its neutral reading is 1.
     *
     * <p><strong>{@code (roster − 1)} and not {@code roster}</strong>, so a solo fight is exactly
     * {@code basePool × levelFactor}: the designer's own number, unmultiplied. A law reading {@code roster}
     * makes the single-player case depend on a coefficient, which means tuning a solo encounter tunes two
     * things at once.
     *
     * <p>Note the one arithmetic guard: zero extra players short-circuits the power rather than calling
     * {@code Math.pow(0, e)}, because that answers {@code 1} at an exponent of exactly zero and would make
     * a solo fight {@code 1 + playerHealthGrowth} times the designer's number. A roster of zero is read as
     * a roster of one, since nobody present is nobody extra.
     *
     * <h2>This is the one place the pool is computed</h2>
     * Read by exactly the site that decides a boss's total, for the reason
     * {@code VehicleProfile.turnRateDegreesPerTick} exists: the method is the single definition, so two
     * readers cannot disagree about it.
     *
     * @param level  the level, at least 1
     * @param roster how many players are in the arena
     * @return the pool, always positive
     * @throws IllegalArgumentException if {@code level} is below 1 or {@code roster} is negative
     */
    public double poolFor(int level, int roster) {
        if (level < 1) {
            throw new IllegalArgumentException("A boss level starts at 1 but was " + level);
        }
        if (roster < 0) {
            throw new IllegalArgumentException("A roster cannot be negative but was " + roster);
        }
        final double levelFactor = 1.0D + this.levelHealthGrowth * (level - 1);
        final int extras = Math.max(0, roster - 1);
        final double rosterFactor = extras == 0
                ? 1.0D
                : 1.0D + this.playerHealthGrowth * Math.pow(extras, this.playerHealthExponent);
        return this.basePool * levelFactor * rosterFactor;
    }

    /**
     * The phase a boss at {@code remainingFraction} of its pool is in.
     *
     * <p>The <strong>last</strong> phase whose threshold is at or above the fraction, which with a strictly
     * descending list is the deepest one entered. Empty for a profile that declares none.
     *
     * <h2>This is the one place the phase is resolved</h2>
     * Read by the step and by any consumer that wants to label its own bar, for the reason
     * {@link #poolFor(int, int)} exists: the method is the single definition, so two readers cannot
     * disagree about which phase a boss is in.
     *
     * <p>Note this needs no hysteresis and cannot oscillate — see {@link BossPhase} for the proof — so it
     * is a pure function of the fraction and nothing is carried between calls.
     *
     * @param remainingFraction the fraction of the pool left, in {@code [0, 1]}. Above one the answer is
     *                          empty, which no {@link BossState} can produce: a sealed pool's remaining is
     *                          clamped to its total and an unsealed one publishes exactly one, which the
     *                          first phase's own {@link BossPhase#FULL} threshold matches
     * @return the active phase, or empty
     */
    @Contract(pure = true)
    public @NotNull Optional<BossPhase> phaseFor(double remainingFraction) {
        BossPhase active = null;
        for (final BossPhase phase : this.phases) {
            if (phase.entersAtOrBelowFraction() < remainingFraction) {
                // Strictly descending, so the first threshold below the fraction ends the walk.
                break;
            }
            active = phase;
        }
        return Optional.ofNullable(active);
    }

    /** Whether this profile describes a boss that does anything but stand there. */
    public boolean hasPhases() {
        return !this.phases.isEmpty();
    }

    /**
     * Refuses this profile if the operator's configuration does not admit it.
     *
     * <p>Called by {@link Builder#build(BossBounds)} and again by the binder, because a profile built
     * against one reload's bounds may be bound after another's. Every message names the component and the
     * bound it broke, so the conversation can continue.
     *
     * <p>The level is <em>not</em> checked here: a profile does not carry one. The binder checks
     * {@code 1 <= level <= maxLevel} against the same bounds.
     *
     * @param bounds the live bounds
     * @throws IllegalArgumentException if any coefficient is outside them
     */
    public void requireWithin(@NotNull BossBounds bounds) {
        Objects.requireNonNull(bounds, "bounds");
        atMost("basePool", this.basePool, "maxBasePool", bounds.maxBasePool());
        atMost("levelHealthGrowth", this.levelHealthGrowth,
                "maxLevelHealthGrowth", bounds.maxLevelHealthGrowth());
        atMost("playerHealthGrowth", this.playerHealthGrowth,
                "maxPlayerHealthGrowth", bounds.maxPlayerHealthGrowth());
        atMost("playerHealthExponent", this.playerHealthExponent,
                "maxPlayerHealthExponent", bounds.maxPlayerHealthExponent());
        atLeast("playerHealthExponent", this.playerHealthExponent,
                "minPlayerHealthExponent", bounds.minPlayerHealthExponent());
        atMost("vanillaToBossDamage", this.vanillaToBossDamage,
                "maxVanillaToBossDamage", bounds.maxVanillaToBossDamage());
        atMost("arena extent", this.arena.extentBlocks(),
                "maxArenaRadiusBlocks", bounds.maxArenaRadiusBlocks());
        if (this.hitCooldownTicks < bounds.minHitCooldownTicks()
                || this.hitCooldownTicks > bounds.maxHitCooldownTicks()) {
            throw new IllegalArgumentException("hitCooldownTicks " + this.hitCooldownTicks
                    + " is outside the configured [" + bounds.minHitCooldownTicks() + ", "
                    + bounds.maxHitCooldownTicks() + "] of minHitCooldownTicks/maxHitCooldownTicks");
        }
        if (this.phases.size() > bounds.maxPhases()) {
            throw new IllegalArgumentException("This profile declares " + this.phases.size()
                    + " phases, which exceeds the configured maxPhases of " + bounds.maxPhases());
        }
        for (final BossPhase phase : this.phases) {
            phase.requireWithin(bounds);
        }
    }

    /**
     * Refuses a phase list that is not a fight.
     *
     * <p>Three rules, and each of them is what makes something else provable rather than merely tidy:
     *
     * <ol>
     *   <li><strong>The first threshold is exactly {@link BossPhase#FULL}</strong>, so a boss at full health
     *       is always in a phase. Without it a boss could be between phases at the start of its own fight,
     *       and the step would have no attacks to walk for a fight nobody had damaged yet.</li>
     *   <li><strong>Strictly descending</strong>, which is what lets {@link #phaseFor(double)} stop at the
     *       first threshold below the fraction instead of walking the whole list, and what makes "the last
     *       one at or above" unambiguous. Two phases sharing a threshold would make the active one depend on
     *       declaration order for no reason anybody could see.</li>
     *   <li><strong>Every attack id unique across all phases</strong>, because the id is the key a cooldown
     *       is remembered under. Two attacks sharing one would share one cooldown, and the symptom is the
     *       second one appearing never to be ready — in a different phase, which is the hardest possible
     *       place to notice it.</li>
     * </ol>
     */
    private static void requirePhaseOrder(@NotNull List<BossPhase> phases) {
        if (phases.isEmpty()) {
            return;
        }
        if (phases.getFirst().entersAtOrBelowFraction() != BossPhase.FULL) {
            throw new IllegalArgumentException("The first phase must enter at exactly "
                    + BossPhase.FULL + " but '" + phases.getFirst().id() + "' enters at "
                    + phases.getFirst().entersAtOrBelowFraction()
                    + ", which would leave a boss at full health in no phase at all");
        }
        final Set<String> attackIds = new HashSet<>();
        for (int index = 0; index < phases.size(); index++) {
            final BossPhase phase = phases.get(index);
            if (index > 0 && phase.entersAtOrBelowFraction()
                    >= phases.get(index - 1).entersAtOrBelowFraction()) {
                throw new IllegalArgumentException("Phases must be strictly descending, but '"
                        + phase.id() + "' enters at " + phase.entersAtOrBelowFraction()
                        + " which is not below '" + phases.get(index - 1).id() + "' at "
                        + phases.get(index - 1).entersAtOrBelowFraction());
            }
            for (final BossAttack attack : phase.attacks()) {
                if (!attackIds.add(attack.id())) {
                    throw new IllegalArgumentException("Two phases declare an attack called '"
                            + attack.id() + "'. An attack's id is the key its cooldown is remembered under,"
                            + " so the two would share one cooldown and the second would appear never to be"
                            + " ready");
                }
            }
        }
    }

    /*
     * What this deliberately does NOT check: the product of the base pool and both growth factors at the
     * operator's own ceilings. It is tempting — a base inside maxBasePool can grow past it at level 100
     * with a full arena — and it is refused, because the roster the product would have to be taken at is a
     * figure nobody can derive. Any constant chosen for it would be an undocumented coefficient in the one
     * layer of this project that is not allowed to hold one, and it would refuse profiles sitting exactly
     * on the configured ceilings. The ceiling is therefore a bound on what a profile may DESCRIBE, the
     * growth ceilings are documented with the products they reach, and the headroom between the two is the
     * operator's to keep.
     *
     * The key is called maxBasePool because of this paragraph. It was maxTotalPool for the whole first boss
     * build while bounding exactly the figure it bounds now, so the name, the comment above it in boss.yml
     * and cross-file check A all read as claims about the total that nothing made true — and a bound
     * everybody believes in is worse than one nobody does, because the operator who raises a growth ceiling
     * is reasoning from it. Nothing about what is checked changed with the name.
     */

    /** A builder starting from the neutral reading of every coefficient. */
    @Contract(value = "-> new", pure = true)
    public static @NotNull Builder builder() {
        return new Builder();
    }

    /**
     * Assembles a profile, substituting the operator's defaults for anything not stated.
     *
     * <p>Not thread-safe, and it does not need to be: one builder belongs to one profile.
     */
    public static final class Builder {

        private double basePool = 1.0D;
        private double levelHealthGrowth;
        private double playerHealthGrowth;
        private double playerHealthExponent = 1.0D;
        private double vanillaToBossDamage = 1.0D;
        private long hitCooldownTicks = UNSET_COOLDOWN;
        private double knockbackResistance;
        private @NotNull ArenaShape arena = ArenaShape.NOWHERE;
        private @NotNull BossDamageFilter damageFilter = BossDamageFilter.NONE;
        private @NotNull BossListener listener = BossListener.NONE;
        private @NotNull List<BossPhase> phases = List.of();
        private @NotNull AnimationCue animationCue = AnimationCue.PLATFORM;

        private Builder() {
        }

        /** The pool a solo fight at level 1 is worth, in this plugin's own units. */
        @Contract(value = "_ -> this", mutates = "this")
        public @NotNull Builder basePool(double basePool) {
            this.basePool = basePool;
            return this;
        }

        /** How much of the base pool each level past the first adds. {@code 0} makes level inert. */
        @Contract(value = "_ -> this", mutates = "this")
        public @NotNull Builder levelHealthGrowth(double levelHealthGrowth) {
            this.levelHealthGrowth = levelHealthGrowth;
            return this;
        }

        /** How much of the base pool each player past the first adds. {@code 0} makes the roster inert. */
        @Contract(value = "_ -> this", mutates = "this")
        public @NotNull Builder playerHealthGrowth(double playerHealthGrowth) {
            this.playerHealthGrowth = playerHealthGrowth;
            return this;
        }

        /** The exponent the extra-player count is raised to. {@code 1} is the neutral, linear reading. */
        @Contract(value = "_ -> this", mutates = "this")
        public @NotNull Builder playerHealthExponent(double playerHealthExponent) {
            this.playerHealthExponent = playerHealthExponent;
            return this;
        }

        /** How many pool points one platform damage point costs. {@code 1} is raw platform damage. */
        @Contract(value = "_ -> this", mutates = "this")
        public @NotNull Builder vanillaToBossDamage(double vanillaToBossDamage) {
            this.vanillaToBossDamage = vanillaToBossDamage;
            return this;
        }

        /**
         * How long one attacker waits between accepted hits, in game ticks.
         *
         * <p>Per attacker, not per boss: ten players hitting on the same tick are ten accepted hits.
         * Leave it unset to inherit {@link BossBounds#defaultHitCooldownTicks()}.
         */
        @Contract(value = "_ -> this", mutates = "this")
        public @NotNull Builder hitCooldownTicks(long hitCooldownTicks) {
            this.hitCooldownTicks = hitCooldownTicks;
            return this;
        }

        /** {@code 0} shoves like any mob, {@code 1} is immovable. */
        @Contract(value = "_ -> this", mutates = "this")
        public @NotNull Builder knockbackResistance(double knockbackResistance) {
            this.knockbackResistance = knockbackResistance;
            return this;
        }

        /** Where the fight is. Required in substance: {@link ArenaShape#NOWHERE} accepts no hits. */
        @Contract(value = "_ -> this", mutates = "this")
        public @NotNull Builder arena(@NotNull ArenaShape arena) {
            this.arena = Objects.requireNonNull(arena, "arena");
            return this;
        }

        /** The consumer's chance to refuse a hit the engine accepted. */
        @Contract(value = "_ -> this", mutates = "this")
        public @NotNull Builder damageFilter(@NotNull BossDamageFilter damageFilter) {
            this.damageFilter = Objects.requireNonNull(damageFilter, "damageFilter");
            return this;
        }

        /** Where this boss's lifecycle is reported. */
        @Contract(value = "_ -> this", mutates = "this")
        public @NotNull Builder listener(@NotNull BossListener listener) {
            this.listener = Objects.requireNonNull(listener, "listener");
            return this;
        }

        /**
         * The fight's bands, strictly descending, the first entering at exactly {@link BossPhase#FULL}.
         *
         * <p>Leave it unset for a boss that stands in its arena and is punched to death, which is a
         * perfectly ordinary encounter and the one this layer shipped first.
         */
        @Contract(value = "_ -> this", mutates = "this")
        public @NotNull Builder phases(@NotNull List<BossPhase> phases) {
            this.phases = List.copyOf(Objects.requireNonNull(phases, "phases"));
            return this;
        }

        /**
         * How a named animation reaches the model.
         *
         * <p>{@link AnimationCue#PLATFORM} unless stated, which plays the renderer's own clips once.
         */
        @Contract(value = "_ -> this", mutates = "this")
        public @NotNull Builder animationCue(@NotNull AnimationCue animationCue) {
            this.animationCue = Objects.requireNonNull(animationCue, "animationCue");
            return this;
        }

        /**
         * The profile, validated against {@code bounds}.
         *
         * @param bounds the live bounds, from {@link BossBinder#getBounds()}
         * @return the profile
         * @throws IllegalArgumentException if any coefficient is malformed or outside {@code bounds}
         */
        @Contract(value = "_ -> new", pure = true)
        public @NotNull BossProfile build(@NotNull BossBounds bounds) {
            Objects.requireNonNull(bounds, "bounds");
            final BossProfile profile = new BossProfile(
                    this.basePool,
                    this.levelHealthGrowth,
                    this.playerHealthGrowth,
                    this.playerHealthExponent,
                    this.vanillaToBossDamage,
                    this.hitCooldownTicks == UNSET_COOLDOWN
                            ? bounds.defaultHitCooldownTicks()
                            : this.hitCooldownTicks,
                    this.knockbackResistance,
                    this.arena,
                    this.damageFilter,
                    this.listener,
                    this.phases,
                    this.animationCue);
            profile.requireWithin(bounds);
            return profile;
        }
    }

    private static void positive(@NotNull String name, double value) {
        if (!Double.isFinite(value) || value <= 0.0D) {
            throw new IllegalArgumentException(name + " must be finite and positive but was " + value);
        }
    }

    private static void notNegative(@NotNull String name, double value) {
        if (!Double.isFinite(value) || value < 0.0D) {
            throw new IllegalArgumentException(
                    name + " must be finite and not negative but was " + value);
        }
    }

    private static void atMost(
            @NotNull String name,
            double value,
            @NotNull String boundName,
            double bound
    ) {
        if (value > bound) {
            throw new IllegalArgumentException(name + " is " + value + ", which exceeds the configured "
                    + boundName + " of " + bound);
        }
    }

    private static void atLeast(
            @NotNull String name,
            double value,
            @NotNull String boundName,
            double bound
    ) {
        if (value < bound) {
            throw new IllegalArgumentException(name + " is " + value + ", which is below the configured "
                    + boundName + " of " + bound);
        }
    }
}
