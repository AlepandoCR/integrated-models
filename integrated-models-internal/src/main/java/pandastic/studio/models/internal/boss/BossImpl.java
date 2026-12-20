package pandastic.studio.models.internal.boss;

import org.bukkit.damage.DamageType;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.ai.AiPoint;
import pandastic.studio.models.api.ai.CreatureAi;
import pandastic.studio.models.api.binding.ModelBinder;
import pandastic.studio.models.api.binding.RiggedModel;
import pandastic.studio.models.api.boss.AttackContext;
import pandastic.studio.models.api.boss.AttackCost;
import pandastic.studio.models.api.boss.AttackEffect;
import pandastic.studio.models.api.boss.Boss;
import pandastic.studio.models.api.boss.BossAttack;
import pandastic.studio.models.api.boss.BossDamageFilter;
import pandastic.studio.models.api.boss.BossListener;
import pandastic.studio.models.api.boss.BossPhase;
import pandastic.studio.models.api.boss.BossProfile;
import pandastic.studio.models.api.boss.BossProjectile;
import pandastic.studio.models.api.boss.BossState;
import pandastic.studio.models.api.boss.BossSummon;
import pandastic.studio.models.api.boss.Combatant;
import pandastic.studio.models.api.boss.DamageVerdict;
import pandastic.studio.models.api.boss.HitAttribution;
import pandastic.studio.models.api.boss.PauseReason;
import pandastic.studio.models.api.rig.Rig;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * One boss: the pool, the ledger, the hold set, the step and the kill.
 *
 * <h2>What is published and how</h2>
 * {@link BossState} travels in an {@link AtomicReference} and every writer uses a read-modify-write.
 * That is <em>not</em> the {@code VehicleState} shape, which is one volatile field written by one thread,
 * and the difference is the reason: a vehicle's state has exactly one writer — its control step — while a
 * boss's has two. The step and the damage event are both on the creature's own region thread, but
 * {@link #pause} is documented safe from any thread because the most likely caller is a dialog callback.
 * Publishing a value about several things from two threads is a read-modify-write, which is
 * {@code BoneHoldHolder}'s own stated argument for being an {@code AtomicReference} rather than a volatile.
 *
 * <h2>The pool's only arithmetic writer is still the creature's thread</h2>
 * The server's damage routine runs on the region that owns the damaged entity, and a Bukkit listener is
 * called synchronously on whichever thread fired the event — so every charge against the pool, and every
 * step that seals it, happens there. The atomic reference exists for the pause flag, which carries no
 * arithmetic.
 *
 * <h2>The appearance vocabulary is routed, not reimplemented</h2>
 * A boss <em>is</em> a {@link pandastic.studio.models.api.model.Model}, and the model it is made of is the
 * rigged model the consumer bound to the creature. Every setter below hands straight to it, exactly as a
 * vehicle routes the same surface to the model behind its visual, so the component form and the flat form
 * are one operation rather than two. {@link #getEntity()} answers the creature, which is honest: unlike a
 * vehicle, a boss's visual is bound to its root.
 */
public final class BossImpl implements Boss {

    private final @NotNull UUID identity = UUID.randomUUID();
    private final @NotNull BossHost host;
    private final @NotNull RiggedModel visual;
    private final @NotNull BossProfile profile;
    private final @NotNull ArenaRoster roster;
    private final @NotNull BossSettingsSource settings;
    private final @NotNull BossFaults faults;
    private final @NotNull BossPause aiPause;
    private final @NotNull DamageLedger ledger = new DamageLedger();

    /**
     * Which attack is being made and when each one may start again.
     *
     * <p>Owning-thread only, like {@link #highWaterRoster}: written by {@link #step()} and read by
     * {@link #step()} and by {@link #judge}, both of which run on the thread that owns the creature.
     */
    private final @NotNull AttackSequence sequence = new AttackSequence();

    /** Everything this boss has in flight. */
    private final @NotNull BossProjectiles projectiles;

    /** Every creature this boss has out. */
    private final @NotNull BossSummons summons;

    /**
     * Every sub-layer {@link #step()} drives, as the one registration both halves of the step read.
     *
     * <p>An array rather than a {@code List} so that walking it allocates no iterator — this is read on
     * every period of every boss, idle ones included, and the whole point of the step's early return is that
     * an idle fight costs emptiness checks and nothing else. It is never handed out, so the usual argument
     * against an array field does not apply.
     *
     * <p>Adding a sub-layer is one entry here. See {@link BossStepWorker} for why that matters: the gate
     * that skips the step and the loop that performs it read this same array, so a term can no longer be
     * added to one and forgotten in the other.
     */
    private final @NotNull BossStepWorker[] workers;

    /** Called exactly once, by whichever path ends this boss, so a registry can forget it. */
    private final @NotNull Consumer<BossImpl> onStopped;

    private final @NotNull AtomicReference<BossState> state;

    /**
     * Every hold in force, as an immutable set.
     *
     * <p>A set of named reasons and not a boolean, because a boolean makes the second {@code resume} undo
     * the first {@code pause} — and the symptom is a boss that starts swinging in the middle of the
     * explanation because a phase transition happened to finish. {@link PauseReason} is a record over a
     * string, so two instances carrying one key are already one element and the counting needs no help.
     *
     * <p>An {@link AtomicReference} to an immutable set rather than a concurrent set, because taking a
     * hold has to answer "did <em>this</em> call begin the pause" — a read-modify-write of a value about
     * several things, which is {@code BoneHoldHolder}'s own stated argument.
     */
    private final @NotNull AtomicReference<Set<PauseReason>> holds = new AtomicReference<>(Set.of());

    /** Set once a consumer's damage filter has failed often enough. Owning-thread only, like the hit. */
    private boolean filterDisabled;

    /** Set once a consumer's attack trigger has failed often enough. Owning-thread only, like the step. */
    private boolean triggerDisabled;

    /**
     * Whether any trigger has ever thrown for this boss.
     *
     * <p>Why this exists at all: a trigger is asked once per attack in the active phase <em>per step</em>, so
     * reporting a success through the shared, monitor-guarded fault sink on every one of them would take a
     * lock sixteen times a tick per boss on a server where nothing is wrong. The success path only needs to
     * reset a count that exists, so a boss whose triggers have never thrown never touches the sink.
     *
     * <p>The hit path does not need this and does not have it: a filter is asked once per hit, which is rare.
     */
    private boolean triggerFaulted;

    /** Set once a consumer's attack effect has failed often enough. Owning-thread only. */
    private boolean effectDisabled;

    /**
     * Whether the arena shape has ever thrown for this boss.
     *
     * <p>{@link #triggerFaulted}'s argument, one layer over: a custom arena is asked about every published
     * viewer <em>every step</em> for the whole life of a boss with attacks, so reporting a success through the
     * shared, monitor-guarded sink each time would take a lock twenty times a second per boss on a server
     * where nothing is wrong. The success path only needs to reset a count that exists.
     */
    private boolean arenaFaulted;

    /**
     * The phase the last step resolved, or {@code null}.
     *
     * <p>Owning-thread only. Kept so that crossing a boundary can be <em>detected</em> rather than published
     * and re-read: the published {@code phaseId} is a string, and comparing strings would make two phases
     * with one id indistinguishable — which {@link BossProfile} already refuses, but not for this reason.
     */
    private @Nullable BossPhase activePhase;

    /** Set once a consumer's listener has failed often enough. Written from whichever thread paused. */
    private volatile boolean listenerDisabled;

    /**
     * The largest roster count seen since engagement.
     *
     * <p>Owning-thread only: written and read by the step and by nothing else, which is why it is a plain
     * field. Meaningless once the pool is sealed.
     */
    private int highWaterRoster;

    /** The step's handle. Owning-thread only; see {@link BossTask} for why it must be retained. */
    private @Nullable BossTask task;

    /**
     * Whether this boss is still this plugin's.
     *
     * <p>Volatile rather than derived from the creature, because {@code isSpawned()} is documented safe
     * from any thread and reading a creature's liveness is not. Cleared exactly once, by whichever of
     * {@link #despawn()} and the retired callback gets there first.
     */
    private volatile boolean live = true;

    /**
     * @param host      the creature and the thread allowed to touch it
     * @param visual    the rigged model bound to it, whose lifetime this boss now owns
     * @param profile   what this boss is
     * @param level     the level it was bound at, already checked against the live bounds
     * @param roster    who is in the arena, read off the existing position index
     * @param settings  the live configuration
     * @param faults    where a consumer body that threw is reported
     * @param aiPause   the AI half of a pause; {@link BossPause#NONE} while no plan can be installed
     * @param binder    how a model is put on a projectile's carrier or on a summon, or {@code null} on a
     *                  runtime with no renderer
     * @param creatureAi how a summon's plan is installed, or {@code null} on a server with no
     *                  server-internals adapter — in which case a summon carrying one spawns without it
     * @param onStopped what to tell when this boss ends, so a registry can forget it
     */
    public BossImpl(
            @NotNull BossHost host,
            @NotNull RiggedModel visual,
            @NotNull BossProfile profile,
            int level,
            @NotNull ArenaRoster roster,
            @NotNull BossSettingsSource settings,
            @NotNull BossFaults faults,
            @NotNull BossPause aiPause,
            @Nullable ModelBinder binder,
            @Nullable CreatureAi creatureAi,
            @NotNull Consumer<BossImpl> onStopped
    ) {
        this.host = Objects.requireNonNull(host, "host");
        this.visual = Objects.requireNonNull(visual, "visual");
        this.profile = Objects.requireNonNull(profile, "profile");
        this.roster = Objects.requireNonNull(roster, "roster");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.faults = Objects.requireNonNull(faults, "faults");
        this.aiPause = Objects.requireNonNull(aiPause, "aiPause");
        this.onStopped = Objects.requireNonNull(onStopped, "onStopped");
        this.state = new AtomicReference<>(BossState.unengaged(level));
        // The two minion registries are built here rather than handed in, because each needs this boss's own
        // host and this boss's own impact callback. Nothing reads `this` during construction: the callback is
        // a method reference that is only invoked from a flight step, which cannot exist yet.
        this.projectiles = new BossProjectiles(host, roster, profile::arena, faults, binder,
                this::runImpact);
        this.summons = new BossSummons(host, faults, binder, creatureAi);
        // In the order the hand-written sequence called them: the sweep frees slots an effect launched on a
        // previous step, and the drain spawns what an effect queued on this one. Both are named fields as
        // well, because the rest of this class asks them questions a step does not.
        this.workers = new BossStepWorker[] {this.projectiles, this.summons};
    }

    // =================================================================================================
    // Identity and the model surface
    // =================================================================================================

    @Override
    public @NotNull UUID getUniqueIdentifier() {
        return this.identity;
    }

    /**
     * The creature's identity, which is the key the registry and the damage event share.
     *
     * <p>Distinct from {@link #getUniqueIdentifier()} on purpose: that one names the <em>model</em>, and
     * two models on one entity are legal, so an entity's identity cannot name a model.
     *
     * @return the creature's identifier
     */
    public @NotNull UUID creatureId() {
        return this.host.creatureId();
    }

    @Override
    public @NotNull Rig getRig() {
        return this.visual.getRig();
    }

    @Override
    public @NotNull Optional<Entity> getEntity() {
        return this.live ? Optional.of(this.host.mob()) : Optional.empty();
    }

    @Override
    public boolean isSpawned() {
        return this.live;
    }

    @Override
    public boolean show(@NotNull Player player) {
        return this.visual.show(player);
    }

    @Override
    public boolean hide(@NotNull Player player) {
        return this.visual.hide(player);
    }

    @Override
    public void setScale(float scale) {
        this.visual.setScale(scale);
    }

    @Override
    public void setRotation(float pitchDegrees, float yawDegrees) {
        this.visual.setRotation(pitchDegrees, yawDegrees);
    }

    @Override
    public void setTint(int rgb) {
        this.visual.setTint(rgb);
    }

    @Override
    public void clearTint() {
        this.visual.clearTint();
    }

    @Override
    public void setGlow(boolean glow) {
        this.visual.setGlow(glow);
    }

    @Override
    public void setGlowColor(int rgb) {
        this.visual.setGlowColor(rgb);
    }

    @Override
    public void setGlint(boolean glint) {
        this.visual.setGlint(glint);
    }

    @Override
    public void setBrightness(int blockLight, int skyLight) {
        this.visual.setBrightness(blockLight, skyLight);
    }

    @Override
    public void setViewRange(float blocks) {
        this.visual.setViewRange(blocks);
    }

    @Override
    public void setVisible(boolean visible) {
        this.visual.setVisible(visible);
    }

    @Override
    public void setBoneVisible(@NotNull String boneName, boolean visible) {
        this.visual.setBoneVisible(boneName, visible);
    }

    @Override
    public void setBoneTint(@NotNull String boneName, int rgb) {
        this.visual.setBoneTint(boneName, rgb);
    }

    @Override
    public void clearBoneTint(@NotNull String boneName) {
        this.visual.clearBoneTint(boneName);
    }

    @Override
    public void setBoneGlow(@NotNull String boneName, boolean glow) {
        this.visual.setBoneGlow(boneName, glow);
    }

    @Override
    public boolean holdBoneRotation(
            @NotNull String boneName,
            float pitchDegrees,
            float yawDegrees,
            float rollDegrees
    ) {
        return this.visual.holdBoneRotation(boneName, pitchDegrees, yawDegrees, rollDegrees);
    }

    @Override
    public boolean releaseBoneRotation(@NotNull String boneName) {
        return this.visual.releaseBoneRotation(boneName);
    }

    @Override
    public int releaseAllBoneRotations() {
        return this.visual.releaseAllBoneRotations();
    }

    @Override
    public boolean isBoneRotationHeld(@NotNull String boneName) {
        return this.visual.isBoneRotationHeld(boneName);
    }

    @Override
    public boolean holdBoneRotation(
            @NotNull Player viewer,
            @NotNull String boneName,
            float pitchDegrees,
            float yawDegrees,
            float rollDegrees
    ) {
        return this.visual.holdBoneRotation(viewer, boneName, pitchDegrees, yawDegrees, rollDegrees);
    }

    @Override
    public boolean releaseBoneRotation(@NotNull Player viewer, @NotNull String boneName) {
        return this.visual.releaseBoneRotation(viewer, boneName);
    }

    @Override
    public int releaseAllBoneRotations(@NotNull Player viewer) {
        return this.visual.releaseAllBoneRotations(viewer);
    }

    @Override
    public boolean isBoneRotationHeld(@NotNull Player viewer, @NotNull String boneName) {
        return this.visual.isBoneRotationHeld(viewer, boneName);
    }

    @Override
    public @NotNull Set<String> getAnimationNames() {
        return this.visual.getAnimationNames();
    }

    @Override
    public boolean playAnimation(@NotNull String animationName) {
        return this.visual.playAnimation(animationName);
    }

    @Override
    public boolean playAnimationOnce(@NotNull String animationName) {
        return this.visual.playAnimationOnce(animationName);
    }

    @Override
    public boolean stopAnimation(@NotNull String animationName) {
        return this.visual.stopAnimation(animationName);
    }

    @Override
    public boolean replaceAnimation(@NotNull String targetAnimation, @NotNull String newAnimation) {
        return this.visual.replaceAnimation(targetAnimation, newAnimation);
    }

    // =================================================================================================
    // The boss surface
    // =================================================================================================

    @Override
    public @NotNull BossProfile getProfile() {
        return this.profile;
    }

    @Override
    public @NotNull Optional<Mob> getCreature() {
        return this.live ? Optional.of(this.host.mob()) : Optional.empty();
    }

    @Override
    public @NotNull BossState getState() {
        return this.state.get();
    }

    @Override
    public boolean engage() {
        if (!this.live) {
            return false;
        }
        if (!this.host.isOwnedByCurrentThread()) {
            // Dispatched rather than refused, because the likely caller is a command or a match state
            // machine and neither is on the creature's thread. The answer is then "accepted": every
            // condition is re-checked there, so a boss that dies in the meantime engages nothing.
            return this.host.submit(this::engageHere);
        }
        return engageHere();
    }

    /**
     * Engagement, on the creature's own thread.
     *
     * <p>The <strong>first</strong> of exactly two sites that write {@code totalPool}. It publishes the pool
     * the roster right now computes to, so a bar is honest from the first tick; the second site is the step
     * that closes the grace window, and after that nothing writes it ever again.
     *
     * @return whether this call started the fight
     */
    private boolean engageHere() {
        if (!this.live || !this.host.isAlive() || this.state.get().isEngaged()) {
            return false;
        }
        final long gameTime = this.host.gameTime();
        final int rosterNow = countRoster();
        this.highWaterRoster = rosterNow;
        final double pool = this.profile.poolFor(this.state.get().level(), rosterNow);
        // engagedAtGameTime has to be positive for isEngaged() to be true, and a world's game time can
        // legitimately be zero on the first tick of a fresh world. Clamped to one rather than carried,
        // because "the fight has started" must not depend on how old the world is.
        this.state.updateAndGet(current -> current.engaged(pool, Math.max(1L, gameTime)));
        notify(listener -> listener.onEngage(this));
        return true;
    }

    @Override
    public boolean isEngaged() {
        return this.state.get().isEngaged();
    }

    @Override
    public @NotNull Set<UUID> getCombatants() {
        return this.ledger.combatants();
    }

    @Override
    public double damageDealtBy(@NotNull UUID player) {
        return this.ledger.damageDealtBy(player);
    }

    @Override
    public @NotNull Optional<UUID> topDamager() {
        return this.ledger.topDamager();
    }

    /** Everybody's accumulated damage, highest first. Internal: a consumer reads the published surface. */
    public @NotNull Map<UUID, Double> shares() {
        return this.ledger.shares();
    }

    @Override
    public boolean pause(@NotNull PauseReason reason) {
        Objects.requireNonNull(reason, "reason");
        final Set<PauseReason> before = this.holds.getAndUpdate(held -> {
            if (held.contains(reason)) {
                return held;
            }
            final Set<PauseReason> next = new LinkedHashSet<>(held);
            next.add(reason);
            return Set.copyOf(next);
        });
        if (before.contains(reason) || !before.isEmpty()) {
            // Already held under this name, or held under another — either way this call did not begin
            // the pause, and a second reason is not a second pause.
            return false;
        }
        this.state.updateAndGet(current -> current.withPaused(true));
        this.host.submit(this.aiPause::onPaused);
        notify(listener -> listener.onPause(this, reason, true));
        return true;
    }

    @Override
    public boolean resume(@NotNull PauseReason reason) {
        Objects.requireNonNull(reason, "reason");
        final Set<PauseReason> before = this.holds.getAndUpdate(held -> {
            if (!held.contains(reason)) {
                return held;
            }
            final Set<PauseReason> next = new LinkedHashSet<>(held);
            next.remove(reason);
            return Set.copyOf(next);
        });
        if (!before.contains(reason) || before.size() != 1) {
            return false;
        }
        this.state.updateAndGet(current -> current.withPaused(false));
        this.host.submit(this.aiPause::onResumed);
        notify(listener -> listener.onPause(this, reason, false));
        return true;
    }

    @Override
    public boolean isPaused() {
        return !this.holds.get().isEmpty();
    }

    @Override
    public @NotNull Set<PauseReason> pauseReasons() {
        return this.holds.get();
    }

    @Override
    public boolean defeat(@Nullable Player credit) {
        if (!this.live) {
            return false;
        }
        if (!this.host.isOwnedByCurrentThread()) {
            return this.host.submit(() -> defeatHere(credit));
        }
        return defeatHere(credit);
    }

    /**
     * The kill, on the creature's own thread.
     *
     * <p>The listener is told <em>before</em> the creature is killed, so it still exists and the state still
     * carries the pool that was spent. The kill then goes through the platform's own kill path, which fires
     * no damage event — so this engine's own listener is not re-entered and cannot zero the thing that is
     * supposed to end the fight.
     */
    private boolean defeatHere(@Nullable Player credit) {
        if (!this.live) {
            return false;
        }
        final Player credited = credit != null ? credit : resolveTopDamager();
        notify(listener -> listener.onDefeat(this, credited));
        final boolean killed = this.host.kill(credited);
        stop();
        return killed;
    }

    /**
     * The top damager as a live player, when one can be resolved.
     *
     * <p>Answers {@code null} for a top damager who is offline, which is the honest reading: a credit is a
     * reference to somebody the platform has to be able to hand an advancement to, and a disconnected
     * player is not that. The ledger keeps their share either way, so a consumer's reward split still sees
     * them.
     */
    private @Nullable Player resolveTopDamager() {
        return this.ledger.topDamager().map(this.host::onlinePlayer).orElse(null);
    }

    // =================================================================================================
    // The hit
    // =================================================================================================

    /**
     * What one hit was judged to be, with the settings and the clock already read once.
     *
     * @param verdict  what the engine decided
     * @param hit      who landed it and what it is worth, with {@code bossDamage} already converted —
     *                 exactly {@code 0} for every ignored verdict
     * @param gameTime the instant the ledger will record, read once
     */
    public record Judgement(
            @NotNull DamageVerdict verdict,
            @NotNull HitAttribution hit,
            long gameTime
    ) {

        public Judgement {
            Objects.requireNonNull(verdict, "verdict");
            Objects.requireNonNull(hit, "hit");
        }
    }

    /**
     * Decides one hit, without changing anything.
     *
     * <p>Split from {@link #applyHit} on purpose, and the split is the whole of why the platform's own
     * damage is never what kills a boss: the caller zeroes the event <strong>between</strong> the two, so a
     * charge that spends the pool and kills the creature cannot happen while the server is still holding a
     * non-zero amount it is about to subtract from a dead entity.
     *
     * <p>The configuration and the clock are each read exactly once here and the figures are carried in the
     * answer, so the verdict and the charge cannot come from two reload generations or two instants.
     *
     * @param causingPlayer who the platform attributes the hit to, or {@code null}
     * @param directEntity  what actually touched the boss, or {@code null}
     * @param indirect      whether the two are different things
     * @param damageType    the server's own damage type
     * @param platformDamage the figure in force after every other plugin has had its say
     * @return the judgement
     */
    public @NotNull Judgement judge(
            @Nullable Player causingPlayer,
            @Nullable Entity directEntity,
            boolean indirect,
            @NotNull DamageType damageType,
            double platformDamage
    ) {
        Objects.requireNonNull(damageType, "damageType");
        final BossSettings current = this.settings.current();
        final long gameTime = this.host.gameTime();
        final DamageVerdict engineVerdict =
                decide(causingPlayer, gameTime, this.profile.hitCooldownTicks());
        if (!engineVerdict.isAccepted()) {
            return new Judgement(engineVerdict, new HitAttribution(causingPlayer, directEntity, indirect,
                    damageType, platformDamage, 0.0D), gameTime);
        }

        // Two factors, and deliberately only two. A third on the boss's side — an armour model, a resistance
        // band, an elemental table — would have to enter the cross-file product boss.yml checks, and a
        // consumer that wants one writes it in the filter, where it can only reduce.
        //
        // The recovery vulnerability is read from the attack sequence rather than from the state, and the
        // window it covers is exactly "an attack whose effect has fired and whose recovery has not elapsed".
        // Reading it off a telegraph as well would punish a player for a blow that has not landed yet, which
        // inverts the whole point of a telegraph being worth reading. Its neutral value is exactly 1, so a
        // boss with no attacks, or one that is idle, converts at the profile's factor and nothing else.
        final double bossDamage = platformDamage
                * this.profile.vanillaToBossDamage()
                * this.sequence.recoveryVulnerability();
        final HitAttribution accepted = new HitAttribution(causingPlayer, directEntity, indirect,
                damageType, platformDamage, bossDamage);

        final DamageVerdict filtered = applyFilter(accepted);
        if (!filtered.isAccepted()) {
            // The converted figure is dropped with the verdict, so bossDamage is 0 for every ignored
            // outcome including one the consumer chose.
            return new Judgement(filtered, new HitAttribution(causingPlayer, directEntity, indirect,
                    damageType, platformDamage, 0.0D), gameTime);
        }
        return new Judgement(DamageVerdict.ACCEPTED, accepted, gameTime);
    }

    /**
     * Charges the pool, records the hit, tells the consumer, and ends the fight if the pool is spent.
     *
     * <p>Called after the event has been zeroed. Owning-thread only, which the damage event already
     * guarantees.
     *
     * @param judgement what {@link #judge} decided
     */
    public void applyHit(@NotNull Judgement judgement) {
        Objects.requireNonNull(judgement, "judgement");
        if (judgement.verdict().isAccepted()) {
            final Player attacker = judgement.hit().causingPlayer();
            if (attacker != null) {
                this.ledger.record(attacker.getUniqueId(), judgement.hit().bossDamage(),
                        judgement.gameTime());
            }
            this.state.updateAndGet(current -> current.withDamage(judgement.hit().bossDamage()));
        }
        notify(listener -> listener.onHit(this, judgement.hit(), judgement.verdict()));
        if (this.state.get().isSpent()) {
            defeatHere(null);
        }
    }

    /**
     * The engine's own verdict, before the consumer's filter.
     *
     * <p>The order is the cheap tests first and the arena last, because the arena is the only one that
     * walks anything. Every refusal is a distinct verdict rather than a boolean, because every one of them
     * looks identical from the outside — the flash plays, the sound plays, the pool does not move — and
     * "why does hitting it do nothing" is the question this enum exists to answer.
     */
    private @NotNull DamageVerdict decide(
            @Nullable Player causingPlayer,
            long gameTime,
            long cooldownTicks
    ) {
        if (causingPlayer == null) {
            // The single question that excludes fall damage, cactus, drowning, lava, suffocation, the
            // void, fire ticks, cramming, flying into a wall and every custom type a data pack can add —
            // because the one property all of them share is having no causing entity. There is no
            // damage-cause list anywhere in this layer, by proof rather than by omission.
            return DamageVerdict.IGNORED_UNATTRIBUTED;
        }
        if (isPaused()) {
            return DamageVerdict.IGNORED_PAUSED;
        }
        if (!this.state.get().isEngaged()) {
            return DamageVerdict.IGNORED_NOT_ENGAGED;
        }
        if (!this.ledger.isOffCooldown(causingPlayer.getUniqueId(), gameTime, cooldownTicks)) {
            return DamageVerdict.IGNORED_COOLDOWN;
        }
        if (!containsAttacker(causingPlayer.getUniqueId())) {
            return DamageVerdict.IGNORED_OUTSIDE_ARENA;
        }
        return DamageVerdict.ACCEPTED;
    }

    /**
     * The consumer's filter, narrowed and contained.
     *
     * <p>A filter may only turn an accepted hit into an ignored one. A filter that answers
     * {@link DamageVerdict#ACCEPTED} for something the engine refused could re-admit the very damage the
     * attribution rule exists to exclude, so this method is only reached for a hit that was accepted — the
     * widening is unreachable rather than detected.
     *
     * <p>A body that throws keeps the engine's own verdict, because a broken filter must not be able to
     * make a boss invulnerable.
     */
    private @NotNull DamageVerdict applyFilter(@NotNull HitAttribution hit) {
        final BossDamageFilter filter = this.profile.damageFilter();
        if (filter == BossDamageFilter.NONE || this.filterDisabled) {
            // A reference comparison against the identity, which is the shape this project uses instead of
            // a predicate computed from a term list — that one has cost it four builds.
            return DamageVerdict.ACCEPTED;
        }
        try {
            final DamageVerdict answer = filter.filter(hit, DamageVerdict.ACCEPTED);
            this.faults.succeeded(BossFaults.FILTER, describe());
            return answer == null ? DamageVerdict.ACCEPTED : answer;
        } catch (final RuntimeException failure) {
            if (!this.faults.failed(BossFaults.FILTER, describe(), failure)) {
                this.filterDisabled = true;
            }
            return DamageVerdict.ACCEPTED;
        }
    }

    /**
     * Whether the attacker is in the arena, with a custom shape's own arithmetic contained.
     *
     * <p>A shape that throws is treated as containing nobody and is reported: the alternative — treating a
     * broken shape as containing everybody — would scale the fight to the whole server and accept a
     * sniper's hits from the next region.
     */
    private boolean containsAttacker(@NotNull UUID attacker) {
        try {
            final boolean inside = this.roster.contains(this.profile.arena(), attacker);
            arenaSucceeded();
            return inside;
        } catch (final RuntimeException failure) {
            arenaFailed(failure);
            return false;
        }
    }

    /** The roster count, with a custom shape's own arithmetic contained the same way. */
    private int countRoster() {
        try {
            final int inside = this.roster.count(this.profile.arena());
            arenaSucceeded();
            return inside;
        } catch (final RuntimeException failure) {
            arenaFailed(failure);
            return 0;
        }
    }

    // =================================================================================================
    // The step
    // =================================================================================================

    /** Stores the step's handle, which {@code BossRuntime} dispatched once the creature was prepared. */
    void attach(@NotNull BossTask task) {
        this.task = Objects.requireNonNull(task, "task");
    }

    /**
     * One step, on the creature's own thread.
     *
     * <p>The pause is the <strong>first line</strong>, and that is what makes "a cooldown does not advance
     * while paused" structural: nothing below it is reached, so no clock is read, no roster is counted and
     * no trigger will ever be evaluated. Moving the check below either read would leave the pause working
     * and the guarantee false, with nothing to point at.
     *
     * <p>Then the configuration once and the roster once, for the two reasons this project has already
     * written down: a step reading configuration twice can straddle a reload and mix generations, and a
     * step reading the roster twice lets a player's sampler land between two stages so two halves of one
     * step disagree about who is present.
     */
    void step() {
        if (!this.live) {
            cancelTask();
            return;
        }
        if (isPaused()) {
            return;
        }
        final BossSettings current = this.settings.current();
        final BossState before = this.state.get();
        if (!before.isEngaged()) {
            return;
        }

        final boolean sealing = !before.poolSealed();
        final boolean fighting = this.profile.hasPhases();
        if (!sealing && !fighting && !anyWorkerHasWork()) {
            // Nothing a step may write, so neither the clock nor the roster is read. Not merely an
            // optimisation: it is what keeps the per-boss cost of an idle fight to one volatile read and a
            // handful of emptiness checks.
            //
            // Every term here is paired with the body it protects, which is what stops this predicate
            // rotting the way a hand-maintained term list does. The two state terms gate their own bodies
            // below on the very same local; the rest are asked of `workers`, the one array that is also
            // what the dispatch walks. See BossStepWorker.
            return;
        }

        final long gameTime = this.host.gameTime();
        // ONE read of the roster, and the list form only when something is going to look at the distances.
        // A boss with no attacks keeps the allocation-free count, which is the whole reason ArenaRoster has
        // both methods.
        final AiPoint where = fighting ? this.host.position() : AiPoint.ORIGIN;
        final List<Combatant> combatants = fighting ? combatantsNow(where) : List.of();
        final int rosterNow = fighting ? combatants.size() : (sealing ? countRoster() : 0);

        if (sealing) {
            seal(before, current, rosterNow, gameTime);
        }
        if (fighting) {
            // Deliberately after the seal and deliberately not gated on it: the fight is on from engage(),
            // and during the grace window the published remaining fraction is exactly one, so the phase
            // resolved here is the first one. A boss that could not attack until its pool was final would
            // stand still for the first five seconds of every fight.
            fight(current, gameTime, where, combatants);
        }
        // The same array the gate above asked, walked by index so an idle boss allocates no iterator. Both
        // of the step's single reads go to every worker; see BossStepWorker for why that is what keeps them
        // single.
        for (int index = 0; index < this.workers.length; index++) {
            this.workers[index].step(gameTime, current);
        }
    }

    /**
     * Whether any sub-layer of this boss has something for this step to do.
     *
     * <p>Indexed rather than enhanced-for, because this is asked on every period of every boss including
     * every idle one, and an iterator per boss per period is exactly the cost the early return exists to
     * avoid.
     *
     * @return whether at least one worker reports work
     */
    private boolean anyWorkerHasWork() {
        for (int index = 0; index < this.workers.length; index++) {
            if (this.workers[index].hasWork()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Closes the grace window, if this is the step that closes it.
     *
     * <p>Unchanged in substance from the build before the attack layer: the plan is pure arithmetic, the
     * published total is raised only, and the merge is into whatever is live rather than over it — because
     * the published state also carries the pause flag another thread may have changed and the damage every
     * hit in the window landed.
     */
    private void seal(
            @NotNull BossState before,
            @NotNull BossSettings current,
            int rosterNow,
            long gameTime
    ) {
        final BossStepper.Plan plan = BossStepper.plan(before, this.profile, current,
                this.highWaterRoster, rosterNow, gameTime);
        this.highWaterRoster = plan.highWaterRoster();
        if (!plan.sealedThisStep()) {
            return;
        }
        final BossState sealed = this.state.updateAndGet(
                live -> live.sealed(plan.next().totalPool(), plan.next().rosterAtSeal()));
        notify(listener -> listener.onPoolSealed(this, sealed.totalPool(), sealed.rosterAtSeal()));
        if (sealed.isSpent()) {
            // The one case a hit cannot end a fight. isSpent() is gated on the seal — deliberately, because
            // before it the total is still being decided and a boss must not be declared dead against a
            // figure that is about to be raised — so a party that out-damages the opening pool inside the
            // grace window survives it and dies here, on the step that makes the total final. Without this
            // the fight would carry on with a pool already spent and nothing would ever charge it again.
            defeatHere(null);
        }
    }

    /**
     * Resolves the phase and moves the attack sequence on by one step.
     *
     * <p>The order is the design's and each part of it fails silently if got wrong:
     *
     * <ol>
     *   <li><strong>The phase before the attack</strong>, so an attack that only exists in the phase this
     *       step entered is available on the step it entered rather than one later.</li>
     *   <li><strong>The state is published before {@code onTelegraph}</strong>, so a consumer told that an
     *       attack has started can read which attack and how long it has from {@link Boss#getState()} rather
     *       than from the callback's arguments alone.</li>
     *   <li><strong>The self-cost is charged before the effect runs</strong>, for the damage listener's own
     *       reason one level up: an effect may spend the boss's last points through
     *       {@link AttackContext#strike}, and a charge applied afterwards would be a subtraction from a boss
     *       that has already been declared dead.</li>
     *   <li><strong>{@code onAttack} fires after the effect</strong>, so a listener watching a projectile
     *       attack is told about the launch that happened rather than the one that was about to.</li>
     * </ol>
     */
    private void fight(
            @NotNull BossSettings current,
            long gameTime,
            @NotNull AiPoint where,
            @NotNull List<Combatant> combatants
    ) {
        // The state is read again here, after the seal, and that is NOT a second read of the kind this
        // project warns about. The configuration and the roster are each read once per step because a second
        // read of either could straddle a reload or a sampler; the published state is this thread's own, and
        // the seal that may just have run is precisely what changes the remaining fraction the phase is
        // resolved from. Reading the figure from before the seal would resolve the phase against a total that
        // is no longer the total.
        final StepAttackContext context = new StepAttackContext(this, this.state.get(), gameTime, where,
                combatants, null, current);
        enterPhaseIfCrossed(this.profile.phaseFor(context.state().remainingFraction()).orElse(null));

        final AttackSequence.Decision decision = this.sequence.advance(this.activePhase,
                current.stepPeriodTicks(), attack -> isArmed(attack, context));

        this.state.updateAndGet(live -> decision.busyRemainingTicks() > 0L
                ? live.attacking(decision.activeAttackId(), gameTime + decision.busyRemainingTicks())
                : live.idle());

        final BossAttack started = decision.started();
        if (started != null) {
            notify(listener -> listener.onTelegraph(this, started));
            if (started.hasAnimation()) {
                cueAnimation(started.animationName());
            }
        }
        final BossAttack struck = decision.struck();
        if (struck != null && chargeSelfCost(struck.cost()) && runEffect(struck, context)) {
            notify(listener -> listener.onAttack(this, struck));
        }
        if (decision.finished() != null && this.activePhase != null
                && this.activePhase.hasIdleAnimation()) {
            // A one-shot clip leaves the model standing at its last frame, so the idle has to be put back or
            // a boss that attacked once holds that pose for the rest of the fight. One packet per attack.
            this.visual.playAnimation(this.activePhase.idleAnimation());
        }
    }

    /**
     * Enters {@code phase} if it is not the one already active.
     *
     * <p>Entering the <em>first</em> phase is deliberately not a transition and fires no callback: there is no
     * phase to report having left, and {@code onPhase(from, to)} cannot carry a null. What it does do is start
     * the idle clip, which is what makes a boss that has just engaged look like a boss rather than like a mob.
     *
     * <p>It does <strong>not</strong> interrupt a running attack. That attack's own recovery finishes first,
     * because a telegraph that was shown has to be honoured or a player who dodged it is punished for reading
     * it correctly — and because the sequence's early return is what makes that structural rather than a rule
     * somebody has to remember.
     */
    private void enterPhaseIfCrossed(@Nullable BossPhase phase) {
        final BossPhase previous = this.activePhase;
        if (phase == previous) {
            return;
        }
        this.activePhase = phase;
        if (previous != null && previous.hasIdleAnimation()) {
            this.visual.stopAnimation(previous.idleAnimation());
        }
        if (phase != null) {
            this.state.updateAndGet(live -> live.withPhase(phase.id()));
            if (phase.hasIdleAnimation()) {
                this.visual.playAnimation(phase.idleAnimation());
            }
        } else {
            this.state.updateAndGet(live -> live.withPhase(BossState.NO_PHASE));
        }
        if (previous != null && phase != null) {
            notify(listener -> listener.onPhase(this, previous, phase));
        }
    }

    /**
     * Whether one attack's trigger wants to start it, with the consumer's body contained.
     *
     * <p>A trigger that threw answers <strong>not armed</strong>, which is the safe direction: the
     * alternative is a broken trigger firing an attack every tick for ever.
     */
    private boolean isArmed(@NotNull BossAttack attack, @NotNull AttackContext context) {
        if (this.triggerDisabled) {
            return false;
        }
        try {
            final boolean armed = attack.trigger().armed(context);
            if (this.triggerFaulted) {
                // Only reached once something has actually thrown; see the field's own documentation for why
                // the happy path must not take the sink's monitor sixteen times a tick.
                this.triggerFaulted = false;
                this.faults.succeeded(BossFaults.TRIGGER, describe());
            }
            return armed;
        } catch (final RuntimeException failure) {
            this.triggerFaulted = true;
            if (!this.faults.failed(BossFaults.TRIGGER, describe(), failure)) {
                this.triggerDisabled = true;
            }
            return false;
        }
    }

    /**
     * Charges what an attack costs the boss itself.
     *
     * <p>Charged as <em>damage taken</em> and attributed to nobody, which is two decisions. It moves the same
     * stored quantity a player's hit moves, so the remaining fraction stays monotonic and a phase boundary
     * stays crossable at most once; and it does not touch the ledger, so a consumer's reward split does not
     * credit anybody for a boss having spent itself.
     *
     * <p>A self-cost that spends the pool kills the boss here, before its own effect runs — which is right: a
     * desperation move that kills the boss is a desperation move that killed the boss, and running the effect
     * afterwards would be a dead boss attacking.
     *
     * @return whether the attack should go on to run its effect
     */
    private boolean chargeSelfCost(@NotNull AttackCost cost) {
        if (cost.poolFraction() <= 0F) {
            return true;
        }
        final BossState charged = this.state.updateAndGet(
                live -> live.withDamage(live.totalPool() * cost.poolFraction()));
        if (!charged.isSpent()) {
            return true;
        }
        defeatHere(null);
        return false;
    }

    /**
     * Runs one attack's effect, with the consumer's body contained.
     *
     * <p>An effect that threw did not happen, so {@code onAttack} is not fired for it. The attack's recovery
     * still runs, because the boss has already committed to it and a recovery that was skipped would make a
     * failing effect the one move with no punishment window.
     *
     * @return whether the effect ran to completion
     */
    private boolean runEffect(@NotNull BossAttack attack, @NotNull AttackContext context) {
        final AttackEffect effect = attack.effect();
        if (effect == AttackEffect.NONE) {
            // A reference comparison against the identity, which is the shape this project uses instead of a
            // predicate computed from a term list. An attack that does nothing is still a telegraph, a
            // recovery and an animation, so it is reported as having happened.
            return true;
        }
        if (this.effectDisabled) {
            return false;
        }
        try {
            effect.apply(context);
            this.faults.succeeded(BossFaults.EFFECT, describe());
            return true;
        } catch (final RuntimeException failure) {
            if (!this.faults.failed(BossFaults.EFFECT, describe(), failure)) {
                this.effectDisabled = true;
            }
            return false;
        }
    }

    /** This step's combatants, with a custom arena's own arithmetic contained. */
    private @NotNull List<Combatant> combatantsNow(@NotNull AiPoint where) {
        try {
            final List<Combatant> found = this.roster.combatants(this.profile.arena(), where);
            arenaSucceeded();
            return found;
        } catch (final RuntimeException failure) {
            arenaFailed(failure);
            return List.of();
        }
    }

    /** Resets the arena shape's consecutive-failure count, if it has one. See {@link #arenaFaulted}. */
    private void arenaSucceeded() {
        if (this.arenaFaulted) {
            this.arenaFaulted = false;
            this.faults.succeeded(BossFaults.ARENA, describe());
        }
    }

    /** Records one failure of the arena shape. */
    private void arenaFailed(@NotNull RuntimeException failure) {
        this.arenaFaulted = true;
        this.faults.failed(BossFaults.ARENA, describe(), failure);
    }

    // =================================================================================================
    // What an effect body may do
    // =================================================================================================

    /**
     * Plays one animation through this boss's own cue.
     *
     * <p>Package-private rather than public: the published way to animate a boss is {@link Boss}'s own
     * vocabulary, and this is the route an {@link AttackContext} takes so that the cue a profile chose is
     * honoured.
     */
    boolean cueAnimation(@NotNull String animationName) {
        return this.profile.animationCue().play(this, animationName);
    }

    /** Launches a projectile, aimed at this step's nearest combatant. */
    boolean launchFrom(@NotNull StepAttackContext context, @NotNull BossProjectile projectile) {
        final AiPoint target = context.nearestCombatant().map(Combatant::eyePosition).orElse(null);
        return this.projectiles.launch(projectile, target, context.gameTime(), context.settings());
    }

    /** Admits a wave of summons against this boss's live-count ceiling. */
    int admitSummon(@NotNull StepAttackContext context, @NotNull BossSummon summon) {
        return this.summons.admit(summon, context.settings());
    }

    /** Damages a player as this boss, refusing a target in another region. */
    boolean strikeTarget(@NotNull UUID target, double amount) {
        if (!this.live) {
            return false;
        }
        return this.host.strike(target, amount);
    }

    /**
     * Runs a projectile's own effect on this boss's thread.
     *
     * <p>Reached from a carrier's own region or from whichever region fired a platform hit event, so the hop
     * is <strong>here</strong> rather than at the call site: an effect may launch another projectile, summon a
     * wave or read this boss's state, none of which is defined anywhere else.
     *
     * <p>The context it is given carries this boss's live state, the impact point as its position and the
     * victim — which is the one kind of context that has one. Its combatant list is read fresh, because the
     * step that launched the projectile may have been many ticks ago and its roster is no longer a statement
     * about anything.
     */
    private void runImpact(@NotNull AttackEffect onHit, @Nullable UUID victim, @NotNull AiPoint at) {
        if (!this.live || onHit == AttackEffect.NONE) {
            return;
        }
        final Runnable work = () -> {
            if (!this.live) {
                return;
            }
            final BossSettings current = this.settings.current();
            final StepAttackContext context = new StepAttackContext(this, this.state.get(),
                    this.host.gameTime(), at, combatantsNow(at), victim, current);
            if (this.effectDisabled) {
                return;
            }
            try {
                onHit.apply(context);
                this.faults.succeeded(BossFaults.EFFECT, describe());
            } catch (final RuntimeException failure) {
                if (!this.faults.failed(BossFaults.EFFECT, describe(), failure)) {
                    this.effectDisabled = true;
                }
            }
        };
        if (this.host.isOwnedByCurrentThread()) {
            work.run();
        } else {
            this.host.submit(work);
        }
    }

    /**
     * Tells this boss that one of its platform projectiles arrived.
     *
     * <p>Called from whichever region fired the hit event. The registry lookup is concurrent and the effect
     * is hopped onto this boss's own thread by {@link #runImpact}.
     *
     * @param projectileId which projectile
     * @param victim       the player it hit, or {@code null} for a block
     * @param at           where it landed
     */
    void onProjectileLanded(@NotNull UUID projectileId, @Nullable UUID victim, @NotNull AiPoint at) {
        this.projectiles.platformHit(projectileId, victim, at);
    }

    /** Whether one projectile belongs to this boss. For the hit listener's registry. */
    boolean owns(@NotNull UUID projectileId) {
        return this.projectiles.owns(projectileId);
    }

    /** How many projectiles and summons this boss has out. For the status report and a diagnostic. */
    public @NotNull String minionCensus() {
        return this.projectiles.liveVanilla() + " vanilla projectile(s), "
                + this.projectiles.liveModelled() + " modelled, " + this.summons.liveCount()
                + " summon(s) and " + this.summons.pendingCount() + " waiting to be summoned";
    }

    /** The platform's one notification that the creature is gone. Critical code: bookkeeping only. */
    void onCreatureRetired() {
        stop();
    }

    // =================================================================================================
    // Teardown
    // =================================================================================================

    @Override
    public void despawn() {
        if (!this.live) {
            return;
        }
        if (this.host.isOwnedByCurrentThread()) {
            this.host.restore();
        } else {
            // Best effort, and the failure is benign: a creature whose thread has gone keeps an i-frame
            // window of zero and a knockback resistance, both of which die with it.
            this.host.submit(this.host::restore);
        }
        stop();
    }

    /**
     * Ends this boss exactly once, from whichever path gets there first.
     *
     * <p>Order: cancel the step, despawn the visual, tell the registry. The task goes first because a step
     * that ran after the visual had gone would be deciding about a boss nobody can see; the registry goes
     * last for the reason it goes last everywhere in this plugin — every entry in it is reachable by another
     * plugin, and one that outlived the teardown would be handing out a boss whose creature has already been
     * released.
     *
     * <p><strong>The ledger is deliberately not cleared.</strong> It is the one thing about a finished
     * fight that anybody still wants: a consumer's reward split reads {@code damageDealtBy} and
     * {@code getCombatants()} <em>after</em> {@code onDefeat}, which is the whole reason those are published.
     * Dropping it here would make the figures a consumer was told to use empty by the time they looked, and
     * it would buy nothing — the ledger is one small entry per attacker and it dies with this object.
     *
     * <h2>The projectiles and the summons go before the visual, and each on its own thread</h2>
     * Before, because they are dependents of this boss in exactly the sense a vehicle's visual is a dependent
     * of its binder — and the plugin's own shutdown order is reversed for that reason. On <em>their</em> own
     * threads, because the platform checks the thread on an entity's removal path as well as on its add path,
     * and a summon that wandered two regions away is not this boss's to remove. On plain Paper that check
     * ignores the chunk coordinates, so getting it wrong passes silently here and throws on Folia.
     *
     * <p>This is the whole of what "released when the boss dies and when the match ends" means: every path
     * that ends a boss — the pool spent, {@code defeat} called, {@code despawn}, the creature retired by
     * anything at all, and {@code BossRuntime.shutdown()} from {@code onDisable}'s first statement — reaches
     * exactly here, exactly once.
     */
    private void stop() {
        if (!this.live) {
            return;
        }
        this.live = false;
        cancelTask();
        this.projectiles.releaseAll();
        this.summons.releaseAll();
        this.visual.despawn();
        this.onStopped.accept(this);
    }

    private void cancelTask() {
        final BossTask held = this.task;
        if (held != null) {
            held.cancel();
        }
    }

    // =================================================================================================
    // Notification
    // =================================================================================================

    /**
     * Calls one listener method, contained.
     *
     * <p>Every callback a consumer wrote runs inside a region thread's own work, so a body that throws
     * throws there. It is counted, throttled and eventually stopped; the boss carries on without it.
     */
    private void notify(@NotNull Consumer<BossListener> call) {
        final BossListener listener = this.profile.listener();
        if (listener == BossListener.NONE || this.listenerDisabled) {
            return;
        }
        try {
            call.accept(listener);
            this.faults.succeeded(BossFaults.LISTENER, describe());
        } catch (final RuntimeException failure) {
            if (!this.faults.failed(BossFaults.LISTENER, describe(), failure)) {
                this.listenerDisabled = true;
            }
        }
    }

    /** This boss in one short phrase, for a log line or a failure message. */
    public @NotNull String describe() {
        return this.host.describe();
    }

    @Override
    public @NotNull String toString() {
        final BossState published = this.state.get();
        return "BossImpl[" + describe() + ", level " + published.level() + ", "
                + published.remaining() + "/" + published.totalPool()
                + (published.poolSealed() ? " sealed" : " unsealed")
                + (this.live ? "" : ", despawned") + ']';
    }
}
