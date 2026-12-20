package pandastic.studio.models.internal.boss;

import org.bukkit.entity.Mob;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.ai.CreatureAi;
import pandastic.studio.models.api.animation.PoseAnimation;
import pandastic.studio.models.api.binding.ModelBinder;
import pandastic.studio.models.api.binding.RiggedModel;
import pandastic.studio.models.api.boss.AnimationCue;
import pandastic.studio.models.api.boss.Boss;
import pandastic.studio.models.api.boss.BossAttack;
import pandastic.studio.models.api.boss.BossBinder;
import pandastic.studio.models.api.boss.BossBounds;
import pandastic.studio.models.api.boss.BossPhase;
import pandastic.studio.models.api.boss.BossProfile;
import pandastic.studio.models.api.model.Model;
import pandastic.studio.models.api.model.ModelManager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Every boss this server has up, the one door a consumer reaches, and the teardown.
 *
 * <h2>Why the registry is here and not in the plugin class</h2>
 * Because the damage listener's whole cost on a quiet server is one lookup in it, and because
 * {@link #shutdown()} has to be able to empty it. A registry whose lifetime outlived this runtime would be
 * handing out bosses whose creatures had already been released — the hazard {@code onDisable} calls
 * {@code shutdown()} first for.
 *
 * <h2>What a bind does, in order</h2>
 * <ol>
 *   <li>Everything that needs no creature is checked <strong>on the calling thread</strong> and throws
 *       there: the profile against the live bounds, the level against {@code maxLevel}. A refusal naming a
 *       key is worth having where the caller is.</li>
 *   <li>Everything that touches the creature is dispatched to <strong>its own thread</strong>: the three
 *       bind writes and the step's dispatch. The platform has no thread checking for any of them, so this
 *       layer will not trust a caller to have arranged it — {@code CreatureAi.install}'s own stated
 *       reason.</li>
 *   <li>The boss is entered in the registry <em>before</em> its step is dispatched, so a hit that lands on
 *       the same tick as the bind is already attributable. It removes itself as the last step of its own
 *       teardown, so membership is exactly "handed out and not yet despawned".</li>
 * </ol>
 */
public final class BossRuntime implements BossBinder {

    /**
     * Keyed by <em>creature</em> identity rather than by the boss's own, because that is the key the damage
     * event arrives with. A boss's own identity is what the model registry stores it under.
     */
    private final @NotNull Map<UUID, BossImpl> bosses = new ConcurrentHashMap<>();

    private final @NotNull BossHostFactory hosts;
    private final @NotNull ArenaRoster roster;
    private final @NotNull BossSettingsSource settings;
    private final @NotNull BossFaults faults;
    private final @NotNull BossPause.Factory pauses;

    /**
     * Where every boss this runtime hands out is published, or {@code null} for a runtime with no registry
     * to borrow.
     *
     * <p>A boss contributes <em>one</em> entry here. Its visual contributes its own, entered by the model
     * binder that produced it — which is the same arithmetic a vehicle's two entries follow.
     */
    private final @Nullable ModelManager models;

    /**
     * How a model is put on a projectile's carrier or on a summon, or {@code null} on a runtime with no
     * renderer.
     *
     * <p>The same binder a consumer reaches through {@code getModelBinder()}, deliberately: a boss's
     * projectile is a rigged model on an entity, which is exactly what that layer already does, and a second
     * path would be a second way to do one thing.
     */
    private final @Nullable ModelBinder binder;

    /** How a summon's plan is installed, or {@code null} on a server with no server-internals adapter. */
    private final @Nullable CreatureAi creatureAi;

    /** Guarded by {@code this}. See {@link #shutdown()} for why a latch rather than nothing. */
    private boolean stopped;

    /**
     * @param hosts     how a creature becomes something this layer may drive
     * @param roster    who is in an arena, read off the existing per-viewer position index
     * @param settings  the live configuration
     * @param faults    where a consumer body that threw is reported
     * @param pauses    the AI half of a pause; {@link BossPause.Factory#NONE} while no plan can be installed
     * @param binder    how a model is put on a projectile's carrier or on a summon, or {@code null}
     * @param creatureAi how a summon's plan is installed, or {@code null}
     * @param models    where every boss is published, or {@code null}
     */
    public BossRuntime(
            @NotNull BossHostFactory hosts,
            @NotNull ArenaRoster roster,
            @NotNull BossSettingsSource settings,
            @NotNull BossFaults faults,
            @NotNull BossPause.Factory pauses,
            @Nullable ModelBinder binder,
            @Nullable CreatureAi creatureAi,
            @Nullable ModelManager models
    ) {
        this.hosts = Objects.requireNonNull(hosts, "hosts");
        this.roster = Objects.requireNonNull(roster, "roster");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.faults = Objects.requireNonNull(faults, "faults");
        this.pauses = Objects.requireNonNull(pauses, "pauses");
        this.binder = binder;
        this.creatureAi = creatureAi;
        this.models = models;
    }

    @Override
    public @NotNull CompletableFuture<Boss> bind(
            @NotNull RiggedModel visual,
            @NotNull BossProfile profile,
            @NotNull Mob creature,
            int level
    ) {
        Objects.requireNonNull(visual, "visual");
        Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(creature, "creature");

        final BossSettings current = this.settings.current();
        // Re-validated here as well as at build, because a profile is built once and may be bound much
        // later, after a reload that tightened something. On the calling thread, where the caller is.
        profile.requireWithin(current.bounds());
        if (level < 1 || level > current.bounds().maxLevel()) {
            throw new IllegalArgumentException("A boss level must be between 1 and the configured maxLevel"
                    + " of " + current.bounds().maxLevel() + " but was " + level);
        }
        requireAnimationsExist(profile, visual);
        synchronized (this) {
            if (this.stopped) {
                throw new IllegalStateException("The boss layer has been shut down; no further boss may be"
                        + " bound. This is a plugin disabling, so the right response is to stop binding.");
            }
        }

        final BossHost host = this.hosts.hostFor(creature);
        final BossImpl boss = new BossImpl(host, visual, profile, level, this.roster, this.settings,
                this.faults, this.pauses.pauseFor(host), this.binder, this.creatureAi, this::forget);

        final CompletableFuture<Boss> binding = new CompletableFuture<>();
        final Runnable prepare = () -> {
            if (!host.prepare(profile.knockbackResistance())) {
                // The creature vanished between the call and the dispatch — the one race a caller cannot
                // avoid and cannot act on, which is why it is a value rather than a failure.
                boss.despawn();
                binding.complete(boss);
                return;
            }
            // Registered before the step is dispatched, so a hit landing on the same tick as the bind is
            // already attributable. Nothing between here and the dispatch can throw.
            this.bosses.put(host.creatureId(), boss);
            if (this.models != null) {
                this.models.addModel(boss);
            }
            final BossTask task = host.repeat(boss::step, boss::onCreatureRetired,
                    current.stepPeriodTicks());
            if (task == null) {
                // The creature went between prepare() and the dispatch. Neither callback will ever run, so
                // this layer owns the unwind.
                boss.despawn();
                binding.complete(boss);
                return;
            }
            boss.attach(task);
            binding.complete(boss);
        };

        if (host.isOwnedByCurrentThread()) {
            prepare.run();
        } else if (!host.submit(prepare)) {
            // There is no thread that may touch it any more, so prepare will never run.
            boss.despawn();
            binding.complete(boss);
        }
        return binding;
    }

    /**
     * Refuses a profile that names an animation its own model does not have.
     *
     * <h2>Why this is at bind and not at the step that plays it</h2>
     * Because the failure it catches is invisible at the step: a cue answers {@code false} for a name the
     * model does not know, the attack goes on winding up and firing, and the only symptom is a boss that
     * silently never animates — which looks like a rendering problem and is a typo. A refusal here names the
     * attack, the name and everything the model <em>does</em> know, which is the
     * {@code ModelBinder.bind} precedent: the person fixing it is working from that one line.
     *
     * <h2>Two vocabularies are asked and each refusal is one it can prove</h2>
     * <ul>
     *   <li><strong>A looping pose animation is refused outright</strong>, which is what "an attack clip that
     *       loops is a boss stuck mid-swing" means in code. {@link Model#isPoseAnimationLooping} answers
     *       {@code false} for a model that cannot answer at all, so this check can never produce a false
     *       refusal — only a true one.</li>
     *   <li><strong>A name neither vocabulary knows is refused as a typo</strong>, and only of a model that
     *       can answer the question. See {@link #requireAnimationExists} for the one it cannot.</li>
     * </ul>
     *
     * <p>An idle clip is checked for existence the same way and for a sharper reason than an attack's: it is
     * played on entering a phase and a mistyped one leaves a boss standing in its bind pose for a whole phase
     * with nothing in any log. It is <strong>not</strong> checked for looping, and that asymmetry is the
     * point rather than an oversight: an idle is the one clip this layer plays <em>looping</em>, so a cycle is
     * what it is for.
     *
     * <p>Nothing is checked for a profile whose cue is {@link AnimationCue#SILENT}: a boss that animates
     * nothing has no names to get wrong, and refusing one would be refusing a consumer that said so.
     */
    private static void requireAnimationsExist(
            @NotNull BossProfile profile,
            @NotNull RiggedModel visual
    ) {
        if (profile.animationCue() == AnimationCue.SILENT) {
            return;
        }
        for (final BossPhase phase : profile.phases()) {
            if (phase.hasIdleAnimation()) {
                requireAnimationExists(visual, phase.idleAnimation(),
                        "the idle animation of phase '" + phase.id() + "'", true);
            }
            for (final BossAttack attack : phase.attacks()) {
                if (attack.hasAnimation()) {
                    requireAnimationExists(visual, attack.animationName(),
                            "the animation of attack '" + attack.id() + "'", false);
                }
            }
        }
    }

    /**
     * One name, against both of a model's animation vocabularies.
     *
     * <h2>The two questions are asked of different things, and only one of them survives an unspawned
     * visual</h2>
     * {@link Model#poseAnimationLengthTicks} and {@link Model#isPoseAnimationLooping} are facts about a
     * <em>file this server read</em>, so a rigged model answers both whether or not it has spawned — which
     * is stated on {@code RiggedModelImpl}'s overrides, naming this method as the caller that needs it.
     * {@link Model#getAnimationNames()} is a fact about a <em>live renderer handle</em>: there is no handle
     * before {@code spawn()}, so the implementation answers the empty set, and an empty set there means
     * <strong>"cannot answer"</strong> rather than "knows nothing".
     *
     * <p>Reading it as the second thing is what refused every boss this check was built for.
     * {@link BossBinder#bind}'s own {@code @param visual} says "spawned or not", so a consumer that binds the
     * boss before showing it — the ordinary order, because the fight's entity exists before the fight starts
     * — named a renderer clip, fell through the pose lookup to an empty set and was told its model could not
     * play a clip it has. The question is wrong rather than the ordering: there is nothing later in this
     * layer to move the check to, since the boss layer never spawns a boss's own visual (it owns only its
     * teardown), and asking a model that does not exist yet what it can do has no right answer.
     *
     * <p>So the renderer half is asked only of a model that can answer it. <strong>The named residual</strong>:
     * a mistyped <em>renderer</em> clip on a visual that has not spawned at bind is not refused, and surfaces
     * as the silent "the boss never animates" this check exists to remove. It is bounded on both sides — a
     * mistyped <em>pose</em> animation is still refused, spawned or not, and a consumer that spawns before
     * binding gets the full check — and it cannot be closed from here: it would take a renderer-clip reader
     * that answers off the model definition rather than off a tracker, which is a change to the rendering
     * seam and not to this layer.
     */
    private static void requireAnimationExists(
            @NotNull RiggedModel visual,
            @NotNull String animationName,
            @NotNull String what,
            boolean loopingIsLegal
    ) {
        if (!loopingIsLegal && visual.isPoseAnimationLooping(animationName)) {
            throw new IllegalArgumentException(what + ", '" + animationName + "', is a pose animation that"
                    + " declares loop: true. An attack or a telegraph is timed by this engine's own clock, so"
                    + " a clip that never ends leaves the boss standing in the middle of it with the clock"
                    + " long since moved on and nothing anywhere to point at. Make it a one-shot, or use it"
                    + " as a phase's idle animation instead, which is the one place a loop belongs.");
        }
        if (visual.poseAnimationLengthTicks(animationName) != PoseAnimation.UNKNOWN_LENGTH_TICKS) {
            return;
        }
        if (!visual.isSpawned()) {
            // The renderer half is unanswerable: its clips live on a tracker this model has not created
            // yet, so the empty set below would mean "cannot answer" and refusing on it would refuse every
            // boss bound before its visual was shown. See this method's documentation for the residual.
            return;
        }
        final Set<String> known = visual.getAnimationNames();
        if (known.contains(animationName)) {
            return;
        }
        throw new IllegalArgumentException(what + ", '" + animationName + "', is not something this model"
                + " can play. It is not one of the renderer's own clips " + known + " and no pose animation"
                + " is loaded under that name. Refused here rather than at the step that would have played"
                + " it, because a cue answers false for a name it does not know and the only symptom is a"
                + " boss that silently never animates.");
    }

    @Override
    public @NotNull BossBounds getBounds() {
        return this.settings.current().bounds();
    }

    @Override
    public @NotNull Collection<Boss> live() {
        return List.copyOf(this.bosses.values());
    }

    @Override
    public @NotNull Optional<Boss> byCreature(@NotNull UUID creatureId) {
        Objects.requireNonNull(creatureId, "creatureId");
        return Optional.ofNullable(this.bosses.get(creatureId));
    }

    /**
     * The boss on one creature, as the damage listener needs it.
     *
     * <p>Narrower than {@link #byCreature} on purpose: the listener runs on every damage event on the
     * server and must not allocate an {@link Optional} for the overwhelming majority of them that are not a
     * boss at all.
     *
     * @param creatureId the damaged entity's identity
     * @return the boss, or {@code null}
     */
    public @Nullable BossImpl bossOn(@NotNull UUID creatureId) {
        return this.bosses.get(creatureId);
    }

    /**
     * The listener that makes a boss's health this plugin's.
     *
     * <p>Handed out rather than registered here, because this class takes no {@code Plugin} — which is what
     * lets a test build a whole runtime with no server, and registering an event from a constructor would
     * end that.
     *
     * @return the listener, to register once
     */
    public @NotNull BossDamageListener listener() {
        return new BossDamageListener(this::bossOn);
    }

    /**
     * The listener that tells a boss its platform projectile arrived.
     *
     * <p>A second listener rather than a second handler on the first, because they watch different events and
     * take <em>opposite</em> priorities for the same reason: the damage listener has to modify its event so it
     * cannot be {@code MONITOR}, and this one modifies nothing so it should be.
     *
     * @return the listener, to register once
     */
    public @NotNull BossProjectileListener projectileListener() {
        return new BossProjectileListener(this::bossForProjectile);
    }

    /**
     * The boss whose platform projectile {@code projectileId} is, or {@code null}.
     *
     * <h2>A walk rather than a second registry, and the cost is where it needs to be</h2>
     * Zero iterations on a server with no boss up, which is the case every arrow on the server pays for. With
     * a fight running it is one concurrent-map read per live boss per projectile hit event, which at the
     * handful of bosses an arena holds is cheaper than maintaining a second map written on every launch and
     * swept on every expiry — and that second map would be a place for a projectile's ownership to disagree
     * with the boss that actually holds its effect.
     *
     * @param projectileId the projectile's identity
     * @return the boss, or {@code null}
     */
    private @Nullable BossImpl bossForProjectile(@NotNull UUID projectileId) {
        for (final BossImpl boss : this.bosses.values()) {
            if (boss.owns(projectileId)) {
                return boss;
            }
        }
        return null;
    }

    /** How many bosses are up. For the status report and the shutdown summary. */
    public int count() {
        return this.bosses.size();
    }

    /**
     * Ends every boss.
     *
     * <p>Reached from {@code ModelRuntime.shutdown()}, which is {@code onDisable}'s first statement. Each
     * boss cancels its own step, drops its ledger, despawns its visual and removes itself from the
     * registry; the iteration is over a copy, because the removal happens inside it.
     *
     * <p>Idempotent and safe from any thread.
     *
     * @return how many bosses were ended
     */
    public int shutdown() {
        synchronized (this) {
            if (this.stopped) {
                return 0;
            }
            this.stopped = true;
        }
        final List<BossImpl> ending = new ArrayList<>(this.bosses.values());
        for (final BossImpl boss : ending) {
            boss.despawn();
        }
        // Belt and braces: a boss whose despawn could not reach its own thread has not removed itself.
        this.bosses.clear();
        return ending.size();
    }

    /**
     * What a boss may field on this server, as one sentence for the enable log.
     *
     * <h2>Why a line rather than leaving the keys to speak for themselves</h2>
     * Because the figure that matters is a <em>product across two files</em> — this layer's summon ceiling
     * and {@code ai.yml}'s sensor ceiling — so no single key an operator opens says it. It is computed by
     * {@link BossBounds#worstSummonTaskCount(int)}, which is also what any refusal would read, so the line
     * and the complaint cannot describe different servers. The {@code sayWhatAVehicleMayJump} rule.
     *
     * <p>It says both halves, for the jump line's reason. The second half is no longer "nothing fields any of
     * this": the attack, phase, projectile and summon layers are all live, so what an operator needs to
     * recognise is the <em>shape of the bill</em> — which is a retained task per summon beyond its plan's
     * sensors, and a retained task per modelled projectile on top.
     *
     * @param maxSensorsPerPlan {@code ai.yml}'s own sensor ceiling
     * @return the sentence
     */
    public @NotNull String sayWhatABossMayField(int maxSensorsPerPlan) {
        final BossSettings current = this.settings.current();
        final BossBounds bounds = current.bounds();
        return "Bosses: up to level " + bounds.maxLevel() + ", base pools to " + bounds.maxBasePool()
                + ", arenas to " + bounds.maxArenaRadiusBlocks() + " blocks, stepped every "
                + current.stepPeriodTicks() + " tick(s), with the pool sealed "
                + current.rosterGraceTicks() + " tick(s) after a fight starts. One boss may run "
                + bounds.maxPhases() + " phase(s) of " + bounds.maxAttacksPerPhase()
                + " attack(s) each — that many trigger evaluations per boss per step — and may have "
                + bounds.maxLiveVanillaProjectilesPerBoss() + " platform projectile(s) in flight for no task"
                + " of ours, " + bounds.maxLiveModelledProjectilesPerBoss()
                + " modelled one(s) at one task each, and " + bounds.maxLiveSummonsPerBoss()
                + " summon(s) at one task each plus up to " + maxSensorsPerPlan
                + " sensors apiece from ai.yml, for " + (bounds.worstSummonTaskCount(maxSensorsPerPlan)
                        + bounds.maxLiveSummonsPerBoss() + bounds.maxLiveModelledProjectilesPerBoss())
                + " retained scheduled tasks at the worst case. Summons reach at most "
                + bounds.maxSummonSpreadBlocks() + " blocks from the boss, "
                + current.summonSpawnBudgetPerStep() + " per step: that one is a correctness ceiling, not a"
                + " balance one.";
    }

    /** Removes one boss, as the last step of its own teardown. */
    private void forget(@NotNull BossImpl boss) {
        this.bosses.remove(boss.creatureId(), boss);
        if (this.models != null) {
            this.models.removeModel(boss);
        }
    }

    @Override
    public @NotNull String toString() {
        return "BossRuntime[" + this.bosses.size() + " boss(es)" + (this.stopped ? ", stopped" : "") + ']';
    }
}
