package pandastic.studio.models.api.boss;

import org.jetbrains.annotations.NotNull;

/**
 * The ranges a {@link BossProfile} is accepted within: the operator's half of what a plugin may ask a
 * boss to be.
 *
 * <h2>Why a boss is bounded at all</h2>
 * Every number a profile carries multiplies something. A pool is how long a fight lasts; a conversion
 * factor is how much of it one swing removes; an attack count is a trigger evaluation per boss per step;
 * a summon count is a creature plus, if it carries a plan, its own sensor tasks. None is wrong in the
 * abstract and all are wrong at some value, and the person who knows which is which is the operator
 * running the server rather than the plugin that wrote the boss.
 *
 * <p>Every field arrives from {@code boss.yml} and is hot-reloadable. None has a default here: a default
 * would be exactly the hardcoded tunable the project rule forbids, and it would be the hardest kind to
 * notice, because a profile that fits inside it never mentions it.
 *
 * <h2>Why this throws while a rig file clamps</h2>
 * The same split as everywhere else in this project. A profile is written in Java by a programmer, so a
 * profile that exceeds a bound is a bug and is refused with a message naming the bound. A file is written
 * by a human, so a loader is expected to clamp, warn and keep going.
 *
 * <h2>Flat rather than nested, unlike {@code VehicleBounds}</h2>
 * That record nests {@code TerrainBounds}, {@code MotorBounds} and {@code FlightBounds} because each one
 * mirrors a nested component of the profile, so one bounds object is checked against one profile object.
 * Nothing on {@link BossProfile} nests, so a nested form here would be grouping for its own sake and
 * {@link BossProfile#requireWithin} would have to walk into it to say which key broke. This follows
 * {@link pandastic.studio.models.api.ai.AiBounds} instead, which is flat for the same reason.
 *
 * <h2>Every one of these has a reader, which it did not always</h2>
 * The attack, projectile and summon ceilings were declared before the layers they bound, because this
 * project validates bounds before behaviour: a profile refused by name is better than one refused by a
 * symptom, and a key that is declared but unmapped is a tunable an operator cannot reach, which this
 * project's configuration rule makes a defect. This section used to say fourteen of them were read by
 * nothing; the layers have since landed, so each is now read either by {@link BossProfile#requireWithin} and
 * {@link BossPhase#requireWithin}, or — for the two live-projectile ceilings and {@link #maxLevel} — by the
 * engine at the moment the thing they bound is created.
 *
 * <h2>What {@link #maxBasePool} bounds, which is not what it was called</h2>
 * The <strong>base</strong>, which is the only pool figure a profile carries. The total a boss ends up with
 * is {@link BossProfile#poolFor(int, int)} — the base times a level factor times a roster factor — and
 * nothing anywhere bounds that product, deliberately: the roster it would have to be taken at is a figure
 * nobody can derive, and any constant chosen for it would be an undocumented coefficient refusing profiles
 * that sit exactly on the configured ceilings. The component was called {@code maxTotalPool} for the whole
 * first boss build and bounded the base in every one of them, so the name is what changed. The growth
 * ceilings are each documented with the product they reach from a stated base, and the headroom between
 * those products and this ceiling is the operator's to keep.
 *
 * @param maxBasePool                       largest <em>base</em> pool any profile may describe, in this
 *                                          plugin's own units. An input-sanity ceiling catching a misplaced
 *                                          decimal point in a consumer's file; see above for why no bound
 *                                          exists on the total
 * @param maxLevel                          highest level a boss may be bound at. Without a ceiling the
 *                                          level factor is unbounded and no cross-file check could exist
 * @param maxLevelHealthGrowth              largest share of the base pool one level may add
 * @param maxPlayerHealthGrowth             largest share of the base pool one extra player may add
 * @param minPlayerHealthExponent           smallest exponent the roster factor may use. <strong>A floor,
 *                                          and the only one in the file</strong>: at {@code 0} the roster
 *                                          factor is constant, which is legal and meaningless, and below
 *                                          {@code 0} it <em>inverts</em> — a bigger party gets a smaller
 *                                          boss. The floor is where "a bigger party never gets an easier
 *                                          boss" is enforced rather than hoped for
 * @param maxPlayerHealthExponent           largest exponent the roster factor may use
 * @param maxArenaRadiusBlocks              furthest an arena may reach from its own middle. Not a cost
 *                                          bound — the roster is read from an index that is maintained
 *                                          whatever this says — but a <em>correctness</em> bound: an
 *                                          arena wider than the simulation distance counts players who
 *                                          cannot see the fight
 * @param minHitCooldownTicks               fastest one attacker's hits may be accepted
 * @param maxHitCooldownTicks               slowest one attacker's hits may be accepted
 * @param defaultHitCooldownTicks           what a profile that states no cooldown inherits. A
 *                                          <em>default</em> beside the bounds rather than a bound, the
 *                                          way {@code ProfileDefaults} sits beside {@code ProfileBounds},
 *                                          and checked to be inside its own pair
 * @param maxVanillaToBossDamage            largest multiple of the platform's own damage figure one
 *                                          profile may charge a boss. Enters the cross-file product that
 *                                          catches "one hit kills any boss"
 * @param maxRecoveryVulnerability          largest extra multiple a boss may take while recovering from
 *                                          an attack it committed to. Enters the same product
 * @param maxPhases                         how many phases one profile may declare
 * @param maxAttacksPerPhase                how many attacks one phase may hold. The direct multiplier on
 *                                          the per-step cost, since every attack in the active phase is a
 *                                          trigger evaluation per boss per step
 * @param minAttackCooldownTicks            fastest an attack may start again
 * @param maxAttackCooldownTicks            slowest an attack may start again
 * @param maxTelegraphTicks                 longest an attack may wind up for. Also the ceiling on how
 *                                          long a boss can be unable to act, since it is busy for the
 *                                          whole telegraph
 * @param maxRecoveryTicks                  longest an attack may recover for
 * @param maxAttackPoolFractionCost         largest share of its own pool one attack may cost the boss
 * @param maxLiveModelledProjectilesPerBoss how many rigged projectiles one boss may have in flight. Each
 *                                          is a repeating task on a carrier's entity scheduler
 *                                          <em>plus</em> a rendered model
 * @param maxLiveVanillaProjectilesPerBoss  how many platform projectiles one boss may have in flight. One
 *                                          order of magnitude higher because it costs this plugin no task
 *                                          at all, and <strong>the asymmetry is the whole reason there
 *                                          are two keys</strong>
 * @param maxProjectileLifetimeTicks        longest an engine-owned projectile may live. Not optional: an
 *                                          entity scheduler task does not run while its entity is not
 *                                          ticking, so a projectile that lands in an unloaded chunk stops
 *                                          checking its own lifetime
 * @param maxLiveSummonsPerBoss             how many creatures one boss may have out
 * @param maxSummonSpreadBlocks             furthest from itself a boss may place a summon. <strong>A
 *                                          correctness key</strong>: a summon outside the boss's own
 *                                          chunk has to be dispatched through the region scheduler for
 *                                          its location, and on plain Paper the platform's own
 *                                          entity-add thread check <em>ignores the chunk coordinates</em>
 *                                          — so a spawn from the wrong region passes silently there and
 *                                          throws on Folia. This ceiling is load-bearing rather than
 *                                          belt-and-braces
 */
public record BossBounds(
        double maxBasePool,
        int maxLevel,
        double maxLevelHealthGrowth,
        double maxPlayerHealthGrowth,
        double minPlayerHealthExponent,
        double maxPlayerHealthExponent,
        double maxArenaRadiusBlocks,
        long minHitCooldownTicks,
        long maxHitCooldownTicks,
        long defaultHitCooldownTicks,
        double maxVanillaToBossDamage,
        double maxRecoveryVulnerability,
        int maxPhases,
        int maxAttacksPerPhase,
        long minAttackCooldownTicks,
        long maxAttackCooldownTicks,
        long maxTelegraphTicks,
        long maxRecoveryTicks,
        double maxAttackPoolFractionCost,
        int maxLiveModelledProjectilesPerBoss,
        int maxLiveVanillaProjectilesPerBoss,
        long maxProjectileLifetimeTicks,
        int maxLiveSummonsPerBoss,
        double maxSummonSpreadBlocks
) {

    /**
     * Refuses a set of bounds that cannot admit any boss at all.
     *
     * <p>Each check catches a configuration that would make every profile fail with a message about the
     * profile, which is the wrong place to look. {@code ConfigMapper} refuses the same combinations from
     * the file's side with a message naming the keys; both exist because an exception out of a record is
     * a stack trace rather than a sentence an operator can act on, and because a programmatic caller can
     * build these directly.
     */
    public BossBounds {
        positive("maxBasePool", maxBasePool);
        atLeast("maxLevel", maxLevel, 1L);
        notNegative("maxLevelHealthGrowth", maxLevelHealthGrowth);
        notNegative("maxPlayerHealthGrowth", maxPlayerHealthGrowth);
        notNegative("minPlayerHealthExponent", minPlayerHealthExponent);
        notNegative("maxPlayerHealthExponent", maxPlayerHealthExponent);
        positive("maxArenaRadiusBlocks", maxArenaRadiusBlocks);
        atLeast("minHitCooldownTicks", minHitCooldownTicks, 0L);
        atLeast("maxHitCooldownTicks", maxHitCooldownTicks, 0L);
        // One, the neutral multiplier, is the floor for both conversion ceilings: a ceiling below it
        // would refuse every profile including one that converts nothing.
        atLeastOne("maxVanillaToBossDamage", maxVanillaToBossDamage);
        atLeastOne("maxRecoveryVulnerability", maxRecoveryVulnerability);
        atLeast("maxPhases", maxPhases, 1L);
        atLeast("maxAttacksPerPhase", maxAttacksPerPhase, 1L);
        atLeast("minAttackCooldownTicks", minAttackCooldownTicks, 0L);
        atLeast("maxAttackCooldownTicks", maxAttackCooldownTicks, 0L);
        atLeast("maxTelegraphTicks", maxTelegraphTicks, 0L);
        atLeast("maxRecoveryTicks", maxRecoveryTicks, 0L);
        notNegative("maxAttackPoolFractionCost", maxAttackPoolFractionCost);
        atLeast("maxLiveModelledProjectilesPerBoss", maxLiveModelledProjectilesPerBoss, 0L);
        atLeast("maxLiveVanillaProjectilesPerBoss", maxLiveVanillaProjectilesPerBoss, 0L);
        atLeast("maxProjectileLifetimeTicks", maxProjectileLifetimeTicks, 1L);
        atLeast("maxLiveSummonsPerBoss", maxLiveSummonsPerBoss, 0L);
        notNegative("maxSummonSpreadBlocks", maxSummonSpreadBlocks);

        if (maxHitCooldownTicks < minHitCooldownTicks) {
            throw new IllegalArgumentException("maxHitCooldownTicks " + maxHitCooldownTicks
                    + " is below minHitCooldownTicks " + minHitCooldownTicks
                    + ", which leaves no legal per-attacker cooldown");
        }
        if (defaultHitCooldownTicks < minHitCooldownTicks
                || defaultHitCooldownTicks > maxHitCooldownTicks) {
            // The default has to be inside its own range, or a profile that states nothing is refused by
            // the bounds the same configuration supplied — which reads as a bug in this plugin.
            throw new IllegalArgumentException("defaultHitCooldownTicks " + defaultHitCooldownTicks
                    + " is outside [" + minHitCooldownTicks + ", " + maxHitCooldownTicks
                    + "], so a profile that states no cooldown would be refused by the very bounds that"
                    + " supplied its value");
        }
        if (maxPlayerHealthExponent < minPlayerHealthExponent) {
            throw new IllegalArgumentException("maxPlayerHealthExponent " + maxPlayerHealthExponent
                    + " is below minPlayerHealthExponent " + minPlayerHealthExponent
                    + ", which leaves no legal roster exponent");
        }
        if (maxAttackCooldownTicks < minAttackCooldownTicks) {
            throw new IllegalArgumentException("maxAttackCooldownTicks " + maxAttackCooldownTicks
                    + " is below minAttackCooldownTicks " + minAttackCooldownTicks
                    + ", which leaves no legal attack cooldown");
        }
    }

    /**
     * The worst-case number of retained scheduled tasks one boss can reach, given how many sensors a
     * plan may run.
     *
     * <h2>Why this is a method here rather than a figure in a log line</h2>
     * Because it is a product across two files — this one's summon ceiling and {@code ai.yml}'s sensor
     * ceiling — so no single key an operator opens says it, and the start-up capability line and any
     * refusal have to be computed from one place or they can describe different servers. The
     * {@code sayWhatAVehicleMayJump} rule.
     *
     * @param maxSensorsPerPlan {@code ai.yml}'s own ceiling on sensors in one plan
     * @return the retained task count one boss's summons can reach
     */
    public long worstSummonTaskCount(int maxSensorsPerPlan) {
        return (long) this.maxLiveSummonsPerBoss * Math.max(0, maxSensorsPerPlan);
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

    private static void atLeastOne(@NotNull String name, double value) {
        if (!Double.isFinite(value) || value < 1.0D) {
            throw new IllegalArgumentException(name + " must be finite and at least 1, the neutral"
                    + " multiplier, but was " + value);
        }
    }

    private static void atLeast(@NotNull String name, long value, long floor) {
        if (value < floor) {
            throw new IllegalArgumentException(name + " must be at least " + floor + " but was " + value);
        }
    }
}
