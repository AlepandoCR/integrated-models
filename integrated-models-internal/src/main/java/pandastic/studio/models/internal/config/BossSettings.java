package pandastic.studio.models.internal.config;

import pandastic.studio.core.service.api.config.ConfigFormat;
import pandastic.studio.core.service.api.config.ConfigValue;
import pandastic.studio.core.service.api.config.Configurable;

/**
 * Declaration of {@code boss.yml}: how much of a fight one boss may be, and what this plugin is allowed to
 * spend running it.
 *
 * <h2>Why a boss is bounded at all</h2>
 * Because a boss is the one thing in this plugin whose cost is multiplied by a <em>party</em> rather than
 * by a model count. A pool decides how long a fight lasts; a conversion factor decides how much of it one
 * swing removes; an attack count is a trigger evaluation per boss per step; a summon count is a creature
 * plus, if it carries a plan, its own repeating sensor tasks. None of those figures is wrong in the
 * abstract and all of them are wrong at some value, and the person who knows which is which is the
 * operator running the server rather than the plugin that wrote the boss.
 *
 * <p>So this file is the operator's half of a negotiation, exactly as {@code ai.yml} is: a consumer's
 * {@link pandastic.studio.models.api.boss.BossProfile} declares what it wants, these keys say what it may
 * have, and a refusal names the key so the conversation can continue. Every per-boss coefficient — the
 * base pool, the growths, the conversion, the cooldown, the knockback resistance — lives in the
 * <em>consumer's</em> own configuration file and is bounded by this one.
 *
 * <h2>Where the money goes, in order</h2>
 * <ol>
 *   <li>{@link #maxLiveSummonsPerBoss()} — multiplied by {@code ai.yml}'s {@code maxSensors} it is the
 *       retained scheduled-task count one boss can reach, which no single key says. The start-up
 *       capability line states the product.</li>
 *   <li>{@link #maxLiveModelledProjectilesPerBoss()} — one repeating task on a carrier's entity scheduler
 *       <em>plus</em> a rendered model, each.</li>
 *   <li>{@link #maxAttacksPerPhase()} — a trigger evaluation per boss per step, for every attack in the
 *       active phase.</li>
 *   <li>{@link #stepPeriodTicks()} — the divisor on all of the above.</li>
 * </ol>
 * Everything else bounds what a fight <em>is</em> rather than what it costs.
 *
 * <h2>Fourteen of these keys are read by nothing in this build, and that is the build order</h2>
 * The attack, projectile and summon ceilings are declared, mapped, validated and round-tripped before the
 * layers they bound exist, because this project validates bounds before behaviour and because a key that
 * is declared and not mapped is a tunable an operator cannot reach — which the configuration rule makes a
 * defect rather than a gap. What is missing is the clause in each feature's validator that reads one; that
 * clause arrives with the feature.
 *
 * <h2>Not to be confused with its namesake</h2>
 * {@link pandastic.studio.models.internal.boss.BossSettings} is a different type with the same simple
 * name: that one is the assembled, already-validated bundle the boss layer reads, and this one is the
 * <em>file</em> — the keys, the comments and the defaults. The project has the same deliberate shadow for
 * render, simulation, view, binding, command, menu and input; wiring code needs one qualified name.
 *
 * @see ConfigMapper
 * @see ConfigSnapshot
 */
@Configurable(name = "BossConfig", format = ConfigFormat.YAML)
public interface BossSettings {

    // =================================================================================================
    // Pool and scaling
    // =================================================================================================

    /**
     * Largest <strong>base</strong> pool any boss profile may describe.
     *
     * <p>An input-sanity ceiling, catching a misplaced decimal point in a consumer's own file. The pool is
     * a {@code double}; at {@code 1e9} a hit of {@code 1e-6} still moves it, so nothing a player can land
     * is lost to representation.
     *
     * <p>The base and not the total, and the name says so because the old one did not: a boss's total is
     * its base times a level factor times a roster factor, and <strong>nothing bounds that product</strong>.
     * That absence is argued on {@link pandastic.studio.models.api.boss.BossBounds} — the roster it would
     * have to be taken at is underivable — and the growth ceilings below are each documented with the
     * product they reach from a stated base instead. This key was called {@code maxTotalPool} while
     * bounding exactly the same figure, which made every sentence that reasoned from it, including the
     * cross-file check, a claim about the total that nothing made true.
     *
     * @return the base-pool ceiling
     */
    @ConfigValue(comment = "Largest BASE pool any boss may describe, in this plugin's own health units - not Minecraft's, which caps at whatever spigot.yml's settings.attribute.maxHealth.max says and clamps silently. An input-sanity ceiling: the pool is a double, so at 1e9 a hit worth a millionth of a point still moves it. The base and NOT the total: a boss's total is this times a level factor times a roster factor, and nothing bounds that product, because the roster it would have to be taken at cannot be derived. The growth ceilings below each state the product they reach instead.")
    default double maxBasePool() {
        return 1.0E9D;
    }

    /**
     * Highest level a boss may be bound at.
     *
     * <p>Without a ceiling the level factor below is unbounded and no sanity statement about the pool
     * could exist at all.
     *
     * @return the level ceiling
     */
    @ConfigValue(comment = "Highest level a boss may be summoned at. Without a ceiling the level growth factor is unbounded, so nothing could be said about the pool it reaches. A level is ONLY ever a factor in the pool - it multiplies no damage, no speed and no attack rate.")
    default int maxLevel() {
        return 100;
    }

    /**
     * Largest share of the base pool one level past the first may add.
     *
     * <p>At {@code g = 1} and level 100 the level factor is 100, so a ten thousand point base reaches
     * {@code 1e6} — inside {@link #maxBasePool()} with three orders of magnitude to spare.
     *
     * @return the per-level growth ceiling
     */
    @ConfigValue(comment = "Largest share of its base pool one level past the first may add. At 1.0 and level 100 the pool is 100 times the base, so a 10 000 point base reaches a million - three orders of magnitude inside maxBasePool. The law is linear in level on purpose: a designer asking for level 10 expects ten times the fight, and a power law needs a table to reason about.")
    default double maxLevelHealthGrowth() {
        return 1.0D;
    }

    /**
     * Largest share of the base pool one extra player may add.
     *
     * <p>At 2.0 a ten-player party faces nineteen times a solo boss, which is beyond any party's damage
     * scaling. A ceiling nobody can usefully reach is the right shape for a sanity ceiling.
     *
     * @return the per-player growth ceiling
     */
    @ConfigValue(comment = "Largest share of its base pool one player past the first may add. At 2.0 a party of ten faces 19 times a solo boss, which is well past any party's own damage scaling - a ceiling nobody can usefully reach, which is what a sanity ceiling should be. The law is a power of (players - 1), so a SOLO fight is exactly the designer's own base times the level factor, unmultiplied.")
    default double maxPlayerHealthGrowth() {
        return 2.0D;
    }

    /**
     * Smallest exponent the roster factor may use. <strong>A floor, and the only one in this file.</strong>
     *
     * <p>At {@code 0} the roster factor is constant, which is legal and meaningless. Below {@code 0} it
     * <em>inverts</em> — a bigger party gets a smaller boss. The floor is where "a bigger party never gets
     * an easier boss" is enforced rather than hoped for.
     *
     * @return the roster exponent floor
     */
    @ConfigValue(comment = "Smallest exponent the extra-player count may be raised to. A FLOOR, and the only one in this file: at 0 the roster factor is a constant, which is legal and meaningless, and below 0 it inverts so a bigger party gets a SMALLER boss. Party damage is linear in the party size, so 1.0 is the neutral reading; below 1 a big party kills faster, which is a reward for organising.")
    default double minPlayerHealthExponent() {
        return 0.25D;
    }

    /**
     * Largest exponent the roster factor may use.
     *
     * <p>Symmetric sanity ceiling; at 2.0 a ten-player party faces eighty-two times a solo boss.
     *
     * @return the roster exponent ceiling
     */
    @ConfigValue(comment = "Largest exponent the extra-player count may be raised to. At 2.0 a party of ten faces 82 times a solo boss, which is the symmetric counterpart of maxPlayerHealthGrowth: a figure past any real party.")
    default double maxPlayerHealthExponent() {
        return 2.0D;
    }

    /**
     * Furthest an arena may reach from its own middle.
     *
     * <p>Eight chunks, the scale of the default simulation distance. <strong>Not a cost bound</strong> —
     * the roster is read from a position index this plugin maintains whatever this says — but a
     * <em>correctness</em> bound: an arena wider than the view distance counts players who cannot see the
     * fight, so the pool is scaled for a party that is not really in it.
     *
     * @return the arena extent ceiling, in blocks
     */
    @ConfigValue(comment = "Furthest a boss arena may reach from its own middle, in blocks. 128 is eight chunks, the scale of a default simulation distance. Not a cost bound - the roster is read from a position index this plugin maintains anyway - but a correctness one: an arena wider than the view distance counts players who cannot see the fight, so the pool is scaled for a party that is not in it.")
    default double maxArenaRadiusBlocks() {
        return 128.0D;
    }

    /**
     * How long after engagement the pool may still be decided, in ticks.
     *
     * <p>Five seconds: longer than a party's spread entering a door, shorter than any meaningful phase, and
     * the <strong>only</strong> window in which the total can still change — which is what makes "two
     * writes and then never again" a provable statement rather than a hope.
     *
     * <p>Checked against {@code view.yml}'s {@code sampleIntervalTicks}, and that check is the one whose
     * absence would have been silent: the window has to contain at least one roster sample or the pool is
     * decided from the count at engagement and this key is read by nothing.
     *
     * @return the grace window, in ticks
     */
    @ConfigValue(comment = "How long after a fight starts the boss keeps watching the arena before its total health is sealed, in ticks. 100 is five seconds: longer than a party's spread walking through a door, shorter than any phase, and the ONLY window in which the total can still change - after it, nothing (a join, a leave, a death, a disconnect, a reload) ever moves it again. The high-water count during the window is what the pool is computed from, so somebody who came and left still counts. Must be at least sampleIntervalTicks in view.yml, or the window contains no roster sample and this key does nothing.")
    default int rosterGraceTicks() {
        return 100;
    }

    // =================================================================================================
    // The hit
    // =================================================================================================

    /**
     * Fastest one attacker's hits may be accepted, in ticks.
     *
     * <p>One means "every hit counts", which is what a ten-player fight needs and what vanilla
     * structurally cannot give: its own invulnerability window is shared by the whole arena.
     *
     * @return the per-attacker cooldown floor, in ticks
     */
    @ConfigValue(comment = "Fastest one attacker's hits may be accepted, in ticks. 1 means every hit counts. The engine's cooldown is PER ATTACKER, unlike vanilla's invulnerability window, which is shared by the whole arena and is what makes a ten-player fight read as a solo fight.")
    default int minHitCooldownTicks() {
        return 1;
    }

    /**
     * Slowest one attacker's hits may be accepted, in ticks.
     *
     * <p>Five seconds is longer than any weapon's own attack cooldown, so above it a player is hitting a
     * boss that ignores them with nothing to see.
     *
     * @return the per-attacker cooldown ceiling, in ticks
     */
    @ConfigValue(comment = "Slowest one attacker's hits may be accepted, in ticks. 100 is five seconds, which is longer than any weapon's own attack cooldown - above it a player is swinging at a boss that is ignoring them with nothing on screen to say so.")
    default int maxHitCooldownTicks() {
        return 100;
    }

    /**
     * What a profile that states no cooldown inherits, in ticks.
     *
     * <p>Exactly vanilla's own {@code invulnerableDuration / 2} — the threshold the server's damage
     * routine tests against, with its default window of twenty — so a boss that configures nothing feels
     * like a vanilla mob while no longer starving the second attacker.
     *
     * @return the inherited per-attacker cooldown, in ticks
     */
    @ConfigValue(comment = "What a boss that states no per-attacker cooldown inherits, in ticks. 10 is exactly half of vanilla's own 20-tick invulnerability window, which is the threshold the server's damage routine actually tests - so a boss configuring nothing feels like a vanilla mob while no longer throwing away nine of every ten hits in a party fight. Must be between minHitCooldownTicks and maxHitCooldownTicks.")
    default int defaultHitCooldownTicks() {
        return 10;
    }

    /**
     * Largest multiple of the platform's own damage figure one profile may charge a boss.
     *
     * <p>Enters the cross-file product that catches "one hit kills any boss". A netherite axe with
     * Sharpness V and a critical is about twenty platform points; {@code 1000 × 20 = 20 000} against a
     * {@code 1e9} pool ceiling, so no single hit can kill any boss a file may describe.
     *
     * @return the conversion ceiling
     */
    @ConfigValue(comment = "Largest multiple of the server's own damage figure a boss may charge its pool. 1 is raw platform damage; a large figure is how a 20-point crit becomes a readable chunk of a 40 000 point pool. Checked as a product against maxRecoveryVulnerability and a plausible player hit, so no single swing can kill any boss this file admits.")
    default double maxVanillaToBossDamage() {
        return 1000.0D;
    }

    /**
     * Largest extra multiple a boss may take while recovering from an attack it committed to.
     *
     * <p>It multiplies the conversion, so it enters the same product. At four times, a punished attack
     * costs the boss four times the usual rate; above it the telegraph stops being a window and becomes the
     * whole fight.
     *
     * @return the recovery vulnerability ceiling
     */
    @ConfigValue(comment = "Largest extra multiple a boss may take while recovering from an attack it committed to - what makes a telegraph worth dodging. 1 is no extra damage. It multiplies the conversion, so it enters the same product; above about 4 the recovery window stops being a window and becomes the whole fight. Read by the attack layer.")
    default double maxRecoveryVulnerability() {
        return 4.0D;
    }

    // =================================================================================================
    // Attacks
    // =================================================================================================

    /**
     * How many phases one profile may declare.
     *
     * <p>Unlike {@code ai.yml}'s {@code maxActivities} this is <strong>not</strong> a cardinality — phases
     * are this plugin's own and could be any number — so the ceiling is a judgement and says so.
     *
     * @return the phase ceiling
     */
    @ConfigValue(comment = "How many phases one boss may declare. Unlike ai.yml's maxActivities this is not a cardinality the server imposes - phases are this plugin's own and could be any number - so it is a judgement: past a handful a fight stops having a shape a player can learn. Read by the phase layer.")
    default int maxPhases() {
        return 8;
    }

    /**
     * How many attacks one phase may hold.
     *
     * <p>{@code ai.yml}'s {@code maxBehavioursPerActivity} argument exactly: every attack in the active
     * phase is a trigger evaluation per boss per step. The direct multiplier on the per-step cost.
     *
     * @return the per-phase attack ceiling
     */
    @ConfigValue(comment = "How many attacks one phase may hold. Every attack in the active phase is a trigger evaluation per boss per step, so this is the direct multiplier on the per-step cost - ai.yml's maxBehavioursPerActivity, for the same reason. Read by the attack layer.")
    default int maxAttacksPerPhase() {
        return 16;
    }

    /**
     * Fastest an attack may start again, in ticks.
     *
     * <p>An attack that can start every tick starts again before its own telegraph has been seen; the
     * symptom is a boss that appears to do nothing but flicker.
     *
     * @return the attack cooldown floor, in ticks
     */
    @ConfigValue(comment = "Fastest an attack may start again, in ticks. An attack that can restart every tick starts before its own telegraph has been seen, and the symptom is a boss that appears to do nothing but flicker. Read by the attack layer.")
    default int minAttackCooldownTicks() {
        return 5;
    }

    /**
     * Slowest an attack may start again, in ticks.
     *
     * <p>Five minutes. An attack rarer than that is one a player will never see, and the consumer meant
     * "never" — which is expressed by leaving it out.
     *
     * @return the attack cooldown ceiling, in ticks
     */
    @ConfigValue(comment = "Slowest an attack may start again, in ticks. 6000 is five minutes; an attack rarer than that is one no player will ever see, and a consumer that meant 'never' expresses it by leaving the attack out. Must be at least maxTelegraphTicks plus maxRecoveryTicks, or the cooldown is never the binding constraint and the configured number is not the number in force. Read by the attack layer.")
    default int maxAttackCooldownTicks() {
        return 6000;
    }

    /**
     * Longest an attack may wind up for, in ticks.
     *
     * <p>Ten seconds. The boss is <em>busy</em> for the whole telegraph — one attack at a time, by
     * construction — so this is also the ceiling on how long a boss can be unable to act; longer and it
     * reads as a pause nobody asked for.
     *
     * @return the telegraph ceiling, in ticks
     */
    @ConfigValue(comment = "Longest an attack may wind up for, in ticks. 200 is ten seconds. A boss is busy for the whole wind-up and the whole recovery - one attack at a time, by construction rather than by a check - so this is also the ceiling on how long a boss can be unable to act, and past it the telegraph reads as a pause nobody asked for. Read by the attack layer.")
    default int maxTelegraphTicks() {
        return 200;
    }

    /**
     * Longest an attack may recover for, in ticks.
     *
     * <p>The same argument as the telegraph, the other side of the attack.
     *
     * @return the recovery ceiling, in ticks
     */
    @ConfigValue(comment = "Longest an attack may recover for, in ticks. The same argument as maxTelegraphTicks, the other side of the attack: the boss is busy for it, and the recovery is also the window maxRecoveryVulnerability applies in. Read by the attack layer.")
    default int maxRecoveryTicks() {
        return 200;
    }

    /**
     * Largest share of its own pool one attack may cost the boss.
     *
     * <p>At 0.25 four uses of a desperation move kill the boss outright, so above it the attack <em>is</em>
     * the fight's clock rather than a move in it.
     *
     * @return the per-attack self-cost ceiling, as a fraction of the pool
     */
    @ConfigValue(comment = "Largest share of its own pool one attack may cost the boss - a desperation move that hurts to use. At 0.25 four uses kill it outright, so above that the attack IS the fight's clock rather than a move in it. 0 is a free attack. Read by the attack layer.")
    default double maxAttackPoolFractionCost() {
        return 0.25D;
    }

    /**
     * Ticks between two boss steps.
     *
     * <p>The telegraph and the recovery are counted in ticks, so a period above one quantises them. The key
     * exists so an operator running forty bosses can halve the bill and knows exactly what it costs: the
     * telegraph's resolution.
     *
     * @return the step period, in ticks
     */
    @ConfigValue(comment = "Ticks between two decisions about what a boss is doing. 1 is every tick. The telegraph and the recovery are counted in ticks, so a period above one quantises them - which is exactly what raising this costs, and the reason the key says so rather than being tuned silently. One repeating task per boss, on that boss's own entity scheduler.")
    default int stepPeriodTicks() {
        return 1;
    }

    // =================================================================================================
    // Projectiles and summons
    // =================================================================================================

    /**
     * How many rigged projectiles one boss may have in flight.
     *
     * <p>Each one is a repeating task on a carrier's entity scheduler <strong>plus</strong> a rendered
     * model. The task count is the bill, and {@code ai.yml}'s {@code maxSensors} names that same lever in
     * the same words.
     *
     * @return the modelled projectile ceiling
     */
    @ConfigValue(comment = "How many MODELLED projectiles one boss may have in flight. Each is a repeating task on a carrier's own entity scheduler plus a rendered model, so the task count is the bill - the same lever ai.yml's maxSensors describes. Read by the projectile layer.")
    default int maxLiveModelledProjectilesPerBoss() {
        return 8;
    }

    /**
     * How many platform projectiles one boss may have in flight.
     *
     * <p>A vanilla projectile costs this plugin no task at all — the platform integrates its arc, its
     * collision and its hit — so the ceiling is an order of magnitude higher. <strong>The asymmetry is the
     * whole reason there are two keys</strong>, and collapsing them is how an operator ends up paying
     * modelled prices for arrows.
     *
     * @return the vanilla projectile ceiling
     */
    @ConfigValue(comment = "How many VANILLA projectiles one boss may have in flight. One costs this plugin no task at all - the server integrates the arc, the collision and the hit, and one listener reads the stamp - so the ceiling is an order of magnitude above the modelled one. That asymmetry is the whole reason there are two keys; collapsing them is how an operator ends up paying modelled prices for arrows. Read by the projectile layer.")
    default int maxLiveVanillaProjectilesPerBoss() {
        return 64;
    }

    /**
     * Longest an engine-owned projectile may live, in ticks.
     *
     * <p>Thirty seconds. A projectile that has not hit anything by then is in an unloaded chunk or stuck in
     * geometry, and <strong>an entity scheduler task does not run while its entity is not ticking</strong>
     * — so the lifetime is the only thing that can end it and it has to be short enough that an orphan is
     * noticed.
     *
     * @return the projectile lifetime ceiling, in ticks
     */
    @ConfigValue(comment = "Longest a projectile this plugin owns may live, in ticks. 600 is thirty seconds. One that has not hit anything by then is in an unloaded chunk or stuck in geometry - and an entity scheduler task does not run while its entity is not ticking, so its own lifetime check stops running too. Short enough that an orphan is noticed is the whole requirement. Read by the projectile layer.")
    default int maxProjectileLifetimeTicks() {
        return 600;
    }

    /**
     * How many creatures one boss may have out.
     *
     * <p>Each is a creature, and one with a plan is also a plan install with its own sensor tasks. The real
     * bill is the product against {@code ai.yml}'s {@code maxSensors}, which no single key says — see the
     * start-up capability line.
     *
     * @return the summon ceiling
     */
    @ConfigValue(comment = "How many creatures one boss may have out at once. Each is an entity, and one carrying a plan is also a brain rebuild with its own repeating sensor tasks - so the real bill is this times maxSensors in ai.yml, which no single key states. The plugin says the product out loud at start-up. Read by the summon layer.")
    default int maxLiveSummonsPerBoss() {
        return 16;
    }

    /**
     * Furthest from itself a boss may place a summon, in blocks.
     *
     * <p><strong>A correctness key, and the only one in this file besides the grace window's relationship
     * to the sampler.</strong> A summon outside the boss's own chunk has to be dispatched through the
     * region scheduler for its location, and on plain Paper the platform's own entity-add thread check
     * <em>ignores the chunk coordinates</em> — it is literally "am I a tick thread" — while on Folia it
     * resolves real region ownership. So a spawn from the wrong region passes silently on the server in
     * front of us and throws on the one an operator migrates to, which is the worst ordering available.
     * Sixteen blocks is one chunk: the unit a region owns, and the granularity the AI layer's own owned
     * radius already answers in.
     *
     * @return the summon spread ceiling, in blocks
     */
    @ConfigValue(comment = "Furthest from itself a boss may place a summon, in blocks. 16 is one chunk - the unit a region owns. A CORRECTNESS key: a summon outside the boss's own chunk has to be spawned through the region scheduler for its location, and on plain Paper the server's own entity-add thread check ignores the chunk coordinates entirely, so a wrong-region spawn passes silently here and throws on Folia. Read by the summon layer.")
    default double maxSummonSpreadBlocks() {
        return 16.0D;
    }

    /**
     * How many summons one step may spawn.
     *
     * <p>{@code view.yml}'s {@code spawnBudgetPerViewer} precedent. A wave of sixteen in one tick is sixteen
     * entity adds plus sixteen model binds on one region thread.
     *
     * @return the per-step spawn budget
     */
    @ConfigValue(comment = "How many summons one boss step may spawn. A wave of sixteen in one tick is sixteen entity adds plus sixteen model binds on one region thread, so the wave is spread - view.yml's spawnBudgetPerViewer, for the same reason. Read by the summon layer.")
    default int summonSpawnBudgetPerStep() {
        return 4;
    }

    // =================================================================================================
    // Faults
    // =================================================================================================

    /**
     * Seconds between repeat reports of one failing consumer body.
     *
     * <p>A consumer-supplied damage filter, listener, trigger or effect runs inside a boss's step or inside
     * the damage event, on a region thread, and has exactly the containment problem a behaviour has: a body
     * that throws throws every step.
     *
     * <p><strong>Why these two are not {@code ai.yml}'s.</strong> The failure count is
     * <em>consecutive</em>, so two questions sharing a key each reset the other's. A boss's listener and a
     * creature's behaviour are different questions.
     *
     * @return the minimum interval between reports, in seconds
     */
    @ConfigValue(comment = "Seconds between repeat reports of one failing boss callback - a damage filter, a listener, a trigger or an effect the consumer wrote. A body that throws throws every step, which without a throttle is twenty stack traces a second per boss. Deliberately NOT ai.yml's key: the failure count is consecutive, so two questions sharing a counter each reset the other's.")
    default float faultLogIntervalSeconds() {
        return 5F;
    }

    /**
     * Consecutive failures after which one consumer body is stopped.
     *
     * <p>The half that is about the boss rather than the log: a filter that cannot run is still asked on
     * every hit and nothing below it gets a turn. A success resets the count.
     *
     * @return the consecutive failure limit
     */
    @ConfigValue(comment = "Consecutive failures after which one boss callback is stopped. A body that cannot run is still called on every hit or every step, so leaving it in place keeps the fight noisy and the consumer uninformed either way; stopping it leaves a boss whose consumer is not being told things rather than a frozen one. A success resets the count.")
    default int faultsBeforeDisable() {
        return 5;
    }
}
