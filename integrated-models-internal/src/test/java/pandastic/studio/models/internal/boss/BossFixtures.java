package pandastic.studio.models.internal.boss;

import org.bukkit.damage.DamageType;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.animation.PoseAnimation;
import pandastic.studio.models.api.binding.BindingOptions;
import pandastic.studio.models.api.binding.ModelBinder;
import pandastic.studio.models.api.binding.RiggedModel;
import pandastic.studio.models.api.boss.ArenaShape;
import pandastic.studio.models.api.boss.BossBounds;
import pandastic.studio.models.api.boss.BossProfile;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.internal.view.ViewerIndex;
import pandastic.studio.models.internal.view.ViewerSnapshot;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The substitutes and the deliberately unusual numbers the boss tests are driven with.
 *
 * <h2>Never the production defaults</h2>
 * {@code VehicleFixtures}' rule, and for its reason: a fixture built from the shipped configuration cannot
 * distinguish a layer that reads its configuration from one that ignores it and agrees with the default by
 * accident. Every figure below is chosen to be wrong if it were hardcoded — a grace window of seven ticks,
 * a conversion of three, a cooldown of four.
 *
 * <p>The one exception the vehicle layer makes — a fixture built from the shipped numbers, so the question
 * "does the tuning an operator will actually drive deliver the ratio the requirement describes" can be
 * asked — has no counterpart here yet, because there is no shipped boss to drive.
 */
final class BossFixtures {

    private BossFixtures() {
    }

    /** A world identifier the arena fixtures agree on. */
    static final @NotNull UUID WORLD = UUID.randomUUID();

    /** Bounds wide enough to admit every fixture profile and narrow enough to be a real check. */
    static @NotNull BossBounds bounds() {
        return new BossBounds(
                1.0E6D,   // maxBasePool
                50,       // maxLevel
                2.0D,     // maxLevelHealthGrowth
                3.0D,     // maxPlayerHealthGrowth
                0.25D,    // minPlayerHealthExponent
                2.0D,     // maxPlayerHealthExponent
                64.0D,    // maxArenaRadiusBlocks
                2L,       // minHitCooldownTicks
                40L,      // maxHitCooldownTicks
                4L,       // defaultHitCooldownTicks
                100.0D,   // maxVanillaToBossDamage
                3.0D,     // maxRecoveryVulnerability
                4,        // maxPhases
                6,        // maxAttacksPerPhase
                3L,       // minAttackCooldownTicks
                400L,     // maxAttackCooldownTicks
                60L,      // maxTelegraphTicks
                40L,      // maxRecoveryTicks
                0.5D,     // maxAttackPoolFractionCost
                3,        // maxLiveModelledProjectilesPerBoss
                30,       // maxLiveVanillaProjectilesPerBoss
                200L,     // maxProjectileLifetimeTicks
                5,        // maxLiveSummonsPerBoss
                12.0D);   // maxSummonSpreadBlocks
    }

    /** The engine values, with a grace window nothing could have guessed. */
    static @NotNull BossSettings settings() {
        return new BossSettings(bounds(), 7, 1, 2, 1_000_000_000L, 3);
    }

    /** The engine values with a different grace window. */
    static @NotNull BossSettings settings(int rosterGraceTicks) {
        return new BossSettings(bounds(), rosterGraceTicks, 1, 2, 1_000_000_000L, 3);
    }

    /**
     * A profile with a 1 000 point base, linear scaling and a conversion of three.
     *
     * <p>The conversion is three rather than one so that a test asserting a pool movement cannot pass
     * against a layer that forgot to convert at all.
     */
    static @NotNull BossProfile profile() {
        return BossProfile.builder()
                .basePool(1_000.0D)
                .levelHealthGrowth(1.0D)
                .playerHealthGrowth(1.0D)
                .playerHealthExponent(1.0D)
                .vanillaToBossDamage(3.0D)
                .hitCooldownTicks(4L)
                .knockbackResistance(0.75D)
                .arena(everywhere())
                .build(bounds());
    }

    /** An arena that contains every point, for a test about something other than the arena. */
    static @NotNull ArenaShape everywhere() {
        return ArenaShape.custom((world, x, y, z) -> true, 10.0D);
    }

    /** An arena that contains nothing, for the outside-the-arena verdict. */
    static @NotNull ArenaShape nowhere() {
        return ArenaShape.custom((world, x, y, z) -> false, 10.0D);
    }

    /**
     * Publishes {@code player} into the position index, as their own sampler would.
     *
     * <p>Needed by every test about an accepted hit, and the reason is a real property rather than
     * ceremony: the arena is evaluated against what the per-viewer index last published, so a player the
     * index has never heard of is <em>outside</em> every arena however permissive its shape. That is the
     * documented first-two-ticks-after-joining behaviour, and a test that forgot it would be asserting
     * against {@code IGNORED_OUTSIDE_ARENA}.
     *
     * @param index  the index the boss layer reads
     * @param player who to publish
     */
    static void seen(@NotNull ViewerIndex index, @NotNull Player player) {
        index.publish(new ViewerSnapshot(
                player.getUniqueId(), WORLD, 0.0D, 64.0D, 0.0D, 0.0D, 0.0D, 1.0D, 10, 0L));
    }

    /** A fault sink that records nothing and reports nowhere. */
    static @NotNull BossFaults faults() {
        return new BossFaults((message, failure) -> { }, BossSettingsSource.fixed(settings()), () -> 0L);
    }

    /**
     * A fault sink that reports into {@code sink}.
     *
     * <p>Both halves of a report, because the real reporter hands the logger both: the sink's own sentence
     * says <em>which</em> body failed and how often, and the throwable says <em>why</em>. A fixture keeping
     * only the first would make every refusal in this layer read identically — "the boss summon threw" tells
     * nobody that the spread exceeded a ceiling.
     */
    static @NotNull BossFaults faults(@NotNull StringBuilder sink) {
        return new BossFaults(
                (message, failure) -> sink.append(message).append(" :: ")
                        .append(failure.getMessage()).append('\n'),
                BossSettingsSource.fixed(settings()), () -> 0L);
    }

    /**
     * A {@code DamageType} reference that exists without a server.
     *
     * <p>A proxy, and deliberately <em>not</em> {@code DamageType.GENERIC}: that constant is a non-constant
     * interface field initialised from the server's own registry, so reading it initialises the interface
     * and needs a running server. Creating a proxy for the interface does not initialise it, which is what
     * makes the whole damage path testable here at all.
     */
    static @NotNull DamageType damageType(@NotNull String name) {
        return (DamageType) Proxy.newProxyInstance(
                BossFixtures.class.getClassLoader(),
                new Class<?>[]{DamageType.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> name.hashCode();
                    case "toString" -> name;
                    default -> throw new AssertionError("The boss layer must not interpret a damage type:"
                            + " it carries one into HitAttribution for a consumer to read and decides"
                            + " nothing from it. A call to " + method.getName() + " means a damage-cause"
                            + " list has reappeared, which is the term-list trap this design refuses by"
                            + " asking one question instead: did a player cause this.");
                });
    }

    /** A {@code Player} reference with an identity and nothing else. */
    static @NotNull Player player(@NotNull String name) {
        final UUID identity = UUID.randomUUID();
        return (Player) Proxy.newProxyInstance(
                BossFixtures.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getUniqueId" -> identity;
                    case "getName" -> name;
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> identity.hashCode();
                    case "toString" -> name;
                    default -> throw new AssertionError("The boss layer reads nothing from a player but"
                            + " their identity: " + method.getName() + " would be a read on a thread this"
                            + " layer cannot reason about, which is what the position index exists to"
                            + " avoid.");
                });
    }

    /** A rigged model that records its own despawn and every animation asked of it. */
    static final class FakeVisual implements RiggedModel {

        private final @NotNull UUID identity = UUID.randomUUID();
        private final @NotNull Rig rig = Rig.modelOnly("fixture");

        /** How many times this visual was despawned. A boss owns its visual's lifetime. */
        int despawns;

        /** How many times it was spawned. A projectile's carrier and a summon both get one. */
        int spawns;

        /**
         * Whether this visual has a live renderer handle.
         *
         * <p>{@code true} by default, because the overwhelming majority of these fixtures stand in for a
         * model that is already showing and nothing about them is about the deferred spawn. {@link
         * #deferred()} is the other case, and it exists because an unspawned rigged model answers
         * <em>differently</em> rather than merely answering less; see {@link #getAnimationNames()}.
         */
        private boolean alive = true;

        /** Whatever the boss last tinted it. The appearance vocabulary is routed, not reimplemented. */
        int tint = -1;

        /**
         * Every animation call, in order, rendered with its own verb.
         *
         * <p>The verb is in the entry on purpose: a looping idle and a one-shot attack clip are different
         * operations on the same name, and a recorder that dropped the verb would pass against a layer that
         * looped an attack — which is the exact failure the bind-time refusal exists to prevent.
         */
        final @NotNull List<String> animations = new ArrayList<>();

        /** The renderer's own clip names, as this model claims them. */
        final @NotNull Set<String> clipNames = new HashSet<>();

        /** Pose animations this model knows, as {@code name -> duration}. */
        final @NotNull Map<String, Integer> poseLengths = new HashMap<>();

        /** Pose animations that declare {@code loop: true}. */
        final @NotNull Set<String> loopingPoses = new HashSet<>();

        @Override
        public @NotNull UUID getUniqueIdentifier() {
            return this.identity;
        }

        @Override
        public @NotNull Rig getRig() {
            return this.rig;
        }

        @Override
        public boolean isSpawned() {
            return this.alive && this.despawns == 0;
        }

        @Override
        public boolean spawn() {
            this.spawns++;
            this.alive = true;
            return true;
        }

        /**
         * Makes this visual one that has been bound and not yet shown, which is what
         * {@code BossBinder.bind}'s own {@code @param visual} calls "spawned or not".
         *
         * @return this visual
         */
        @NotNull FakeVisual deferred() {
            this.alive = false;
            return this;
        }

        @Override
        public void despawn() {
            this.despawns++;
        }

        @Override
        public void setTint(int rgb) {
            this.tint = rgb;
        }

        /**
         * {@inheritDoc}
         *
         * <p>Empty while unspawned, which is {@code RiggedModelImpl}'s own answer and not a simplification:
         * the renderer's clips live on a tracker a model has not created before {@code spawn()}, so there is
         * nothing to ask. A fixture that answered its clip names anyway would make every caller of this
         * method look sound on an unspawned model, which is exactly the state the bind-time check was
         * refusing every boss in.
         */
        @Override
        public @NotNull Set<String> getAnimationNames() {
            return isSpawned() ? Set.copyOf(this.clipNames) : Set.of();
        }

        @Override
        public boolean playAnimation(@NotNull String animationName) {
            this.animations.add("loop(" + animationName + ')');
            return this.clipNames.contains(animationName);
        }

        @Override
        public boolean playAnimationOnce(@NotNull String animationName) {
            this.animations.add("once(" + animationName + ')');
            return this.clipNames.contains(animationName);
        }

        @Override
        public boolean stopAnimation(@NotNull String animationName) {
            this.animations.add("stop(" + animationName + ')');
            return this.clipNames.contains(animationName);
        }

        @Override
        public int poseAnimationLengthTicks(@NotNull String name) {
            final Integer length = this.poseLengths.get(name);
            return length == null ? PoseAnimation.UNKNOWN_LENGTH_TICKS : length;
        }

        @Override
        public boolean isPoseAnimationLooping(@NotNull String name) {
            return this.loopingPoses.contains(name);
        }

        @Override
        public @NotNull Optional<Entity> getEntity() {
            return Optional.empty();
        }

        /** Declares {@code names} as clips the renderer knows. */
        @NotNull FakeVisual knowing(@NotNull String... names) {
            this.clipNames.addAll(Set.of(names));
            return this;
        }
    }

    /**
     * A {@link ModelBinder} that hands out {@link FakeVisual}s and records what it was asked to bind.
     *
     * <p>{@link #refuse} is the half that matters: the real binding layer throws for a rig whose bone names
     * stopped matching its model — a content error somebody caused by renaming a group in their modelling
     * tool — and the two layers that use it here disagree on purpose about what to do then. A projectile with
     * no model is an invisible projectile and is refused; a summon with no model is still a monster and is
     * spawned anyway.
     */
    static final class RecordingBinder implements ModelBinder {

        /** Every rig this binder was asked for, in order. */
        final @NotNull List<Rig> bound = new ArrayList<>();

        /** Every model it handed out, in order. */
        final @NotNull List<FakeVisual> visuals = new ArrayList<>();

        /** Whether to throw, as the real one does for a rig that cannot be bound to its model. */
        boolean refuse;

        @Override
        public @NotNull RiggedModel bind(
                @NotNull Rig rig,
                @NotNull Entity entity,
                @NotNull BindingOptions options
        ) {
            this.bound.add(rig);
            if (this.refuse) {
                throw new IllegalStateException("The model '" + rig.getName() + "' is missing bones this"
                        + " rig names, which is what the real binding layer says and with every unresolved"
                        + " name in the message");
            }
            final FakeVisual visual = new FakeVisual();
            this.visuals.add(visual);
            return visual;
        }
    }
}
