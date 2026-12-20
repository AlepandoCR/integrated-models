package pandastic.studio.models.internal.binding;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.locomotion.AuthoredGait;
import pandastic.studio.models.api.locomotion.BindingBounds;
import pandastic.studio.models.api.locomotion.GaitProfile;
import pandastic.studio.models.api.locomotion.GaitRole;
import pandastic.studio.models.api.locomotion.GaitTuning;
import pandastic.studio.models.api.locomotion.LocomotionBinding;
import pandastic.studio.models.api.math.IkTolerance;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.internal.config.ConfigService;
import pandastic.studio.models.internal.config.ConfigSnapshot;
import pandastic.studio.models.internal.locomotion.WalkCycleSolver;
import pandastic.studio.models.internal.render.ModelBone;
import pandastic.studio.models.internal.render.ModelSkeleton;
import pandastic.studio.models.internal.sim.LocomotionStage;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Builds the configured walk cycle for a rig: from what the rig file states, and from the conventional
 * limb names where it states nothing.
 *
 * <p>Locomotion is derived here rather than embedded in {@link Rig} because a
 * {@link LocomotionStage} owns mutable state and so belongs to one model, while a rig is immutable and
 * shared — see {@link LocomotionStageSource}. What a rig <em>can</em> carry is the description, and that
 * is {@link AuthoredGait}.
 *
 * <h2>Precedence, stated once</h2>
 * <ol>
 *   <li>A rig whose {@link AuthoredGait#isEnabled()} is false gets <strong>no gait</strong>. The
 *       convention is not consulted, which is the whole point of being able to decline: a model that
 *       ships a keyframed walk has every limb written by the renderer already, and a synthesised gait on
 *       top of it is a second writer to the same display rather than a blend.</li>
 *   <li>A rig that {@link AuthoredGait#statesRoles() states roles} owns the <strong>whole</strong> role
 *       table; no role is filled by convention. All-or-nothing rather than per role, because the two
 *       tables are not independent — the convention binds a bone the file may have given to another
 *       role, and two roles on one bone is a refusal rather than a blend. One rule also means an author
 *       can predict the result without knowing the convention's name list.</li>
 *   <li>Each scalar the file states — facing, knee bend, quadruped, segment lengths — overrides the
 *       derived or default value on its own, whether or not the role table came from the file. They
 *       cannot collide with anything, so there is nothing to make all-or-nothing.</li>
 *   <li>A rig that states <strong>nothing</strong> behaves exactly as it did before this section
 *       existed: roles by convention, segments measured off the live model, facing zero and knees
 *       bending the way the identity sign bends them.</li>
 * </ol>
 *
 * <h2>Stated segment lengths win, and are checked rather than trusted</h2>
 * The lengths a two-bone solve needs can be measured — {@link ModelSkeleton} knows where every bone's
 * pivot rests — so the file and the model can disagree. The file wins, for two reasons: the rigger built
 * the asset and is stating a fact about it, while the measurement is a pivot-to-pivot distance between
 * two bones somebody has to have identified correctly first. A wrong file is still made visible rather
 * than absorbed: a stated pair is handed to {@link LocomotionBinding.Builder#legSegments(float, float)}
 * <em>unfiltered</em>, so one outside this server's {@link BindingBounds} throws here, at bind time,
 * naming the range and the value — which {@link LocomotionStageSource#stageFor(Rig)} documents as the
 * place a content error surfaces. A <em>measured</em> pair outside the range keeps its old, quiet
 * treatment of degrading the leg to one piece, because a measurement is nobody's typo.
 */
public final class DerivedLocomotionStageSource implements LocomotionStageSource {

    /**
     * The bone names a rig that states no roles is searched for, most-preferred first.
     *
     * <p><strong>Not a tunable.</strong> It is a compatibility fallback: the set of spellings the rigs
     * written before the {@code gait} section existed already use, kept so those files keep behaving
     * the way they behaved. The supported way to name a bone is the rig file's own {@code gait.roles}
     * block, which is per-rig data where this list could only ever be a server-wide guess — and a server
     * that re-spelled this list would change what every rig on it binds without any file saying so.
     */
    private static final String[][] CONVENTIONAL_NAMES = new String[GaitRole.COUNT][];

    /** The names whose presence means the convention found something worth driving at all. */
    private static final String[] LOCOMOTION_NAMES = {
            "body", "torso", "squirrel", "head",
            "left_leg", "right_leg", "leftleg", "rightleg",
            "front_leg1", "front_leg2", "back_leg1", "back_leg2",
            "left_arm", "right_arm"};

    static {
        // Filled first so that a role added to the enum and forgotten here is a role the convention
        // never fills, rather than a null the first rig to load walks into.
        Arrays.fill(CONVENTIONAL_NAMES, new String[0]);
        CONVENTIONAL_NAMES[GaitRole.TORSO.ordinal()] = new String[]{"body", "torso", "squirrel"};
        CONVENTIONAL_NAMES[GaitRole.HEAD.ordinal()] = new String[]{"head", "h_head"};
        CONVENTIONAL_NAMES[GaitRole.LEFT_UPPER_ARM.ordinal()] =
                new String[]{"left_arm", "leftarm", "leftfrontleg", "front_leg1"};
        CONVENTIONAL_NAMES[GaitRole.LEFT_FOREARM.ordinal()] =
                new String[]{"left_forearm", "leftarm_low", "leftfrontleg_low"};
        CONVENTIONAL_NAMES[GaitRole.LEFT_HAND.ordinal()] = new String[]{"left_hand"};
        CONVENTIONAL_NAMES[GaitRole.RIGHT_UPPER_ARM.ordinal()] =
                new String[]{"right_arm", "rightarm", "rightfrontleg", "front_leg2"};
        CONVENTIONAL_NAMES[GaitRole.RIGHT_FOREARM.ordinal()] =
                new String[]{"right_forearm", "rightarm_low", "rightfrontleg_low"};
        CONVENTIONAL_NAMES[GaitRole.RIGHT_HAND.ordinal()] = new String[]{"right_hand"};
        CONVENTIONAL_NAMES[GaitRole.LEFT_THIGH.ordinal()] =
                new String[]{"left_leg", "leftleg", "back_leg1"};
        CONVENTIONAL_NAMES[GaitRole.RIGHT_THIGH.ordinal()] =
                new String[]{"right_leg", "rightleg", "back_leg2"};
        CONVENTIONAL_NAMES[GaitRole.LEFT_SHIN.ordinal()] =
                new String[]{"left_leg_joint", "leftleg_low", "left_leg_low"};
        CONVENTIONAL_NAMES[GaitRole.RIGHT_SHIN.ordinal()] =
                new String[]{"right_leg_joint", "rightleg_low", "right_leg_low"};
        CONVENTIONAL_NAMES[GaitRole.LEFT_FOOT.ordinal()] = new String[]{"left_foot"};
        CONVENTIONAL_NAMES[GaitRole.RIGHT_FOOT.ordinal()] = new String[]{"right_foot"};
    }

    private final @NotNull ConfigService configs;
    private final @NotNull SkeletonSource skeletons;

    /** The production source: the installed renderer's own geometry. */
    public DerivedLocomotionStageSource(@NotNull ConfigService configs) {
        this(configs, SkeletonSource.renderer());
    }

    /**
     * @param skeletons where the live model's rest geometry comes from, which the segment measurement
     *                  needs and which no test can reach through the renderer's static registry
     */
    public DerivedLocomotionStageSource(
            @NotNull ConfigService configs,
            @NotNull SkeletonSource skeletons
    ) {
        this.configs = Objects.requireNonNull(configs, "configs");
        this.skeletons = Objects.requireNonNull(skeletons, "skeletons");
    }

    @Override
    public @Nullable LocomotionStage stageFor(@NotNull Rig rig) {
        Objects.requireNonNull(rig, "rig");
        final AuthoredGait gait = rig.gait();
        if (!gait.isEnabled()) {
            return null;
        }

        final ModelSkeleton skeleton = this.skeletons.skeletonOf(rig.getModelId()).orElse(null);
        if (skeleton == null) {
            return null;
        }

        final String[] roleBones = gait.statesRoles() ? statedRoles(gait) : derivedRoles(rig);
        if (roleBones == null) {
            return null;
        }

        // One snapshot read for the whole bind, like a simulation step: the three values below span two
        // configuration files, and a reload landing between two reads would build a binding from bounds
        // the tuning was never validated against.
        final ConfigSnapshot snapshot = this.configs.snapshot();
        final BindingBounds bounds = snapshot.bindingBounds();

        final LocomotionBinding.Builder binding = LocomotionBinding.builder(rig, bounds);
        binding.armSwingAxis(rig.armSwingAxis());
        binding.handSwingAxis(rig.handSwingAxis());
        if (gait.statesFacing()) {
            binding.facing(gait.facingDegrees());
        }
        if (gait.statesKneeBendSign()) {
            binding.kneeBendSign(gait.kneeBendSign());
        }
        if (gait.statesQuadruped() ? gait.quadruped() : derivedQuadruped(rig)) {
            binding.quadruped();
        }

        bind(binding, roleBones, GaitRole.TORSO);
        bind(binding, roleBones, GaitRole.HEAD);
        bind(binding, roleBones, GaitRole.LEFT_UPPER_ARM);
        bind(binding, roleBones, GaitRole.LEFT_FOREARM);
        bind(binding, roleBones, GaitRole.LEFT_HAND);
        bind(binding, roleBones, GaitRole.RIGHT_UPPER_ARM);
        bind(binding, roleBones, GaitRole.RIGHT_FOREARM);
        bind(binding, roleBones, GaitRole.RIGHT_HAND);
        bind(binding, roleBones, GaitRole.LEFT_THIGH);
        bind(binding, roleBones, GaitRole.RIGHT_THIGH);
        bind(binding, roleBones, GaitRole.LEFT_FOOT);
        bind(binding, roleBones, GaitRole.RIGHT_FOOT);

        final float thigh;
        final float shin;
        if (gait.statesSegments()) {
            thigh = gait.thighLength();
            shin = gait.shinLength();
            // Unfiltered on purpose, and before anything else reads the pair: this is the throw that
            // makes a wrong file visible instead of letting it fall back to a measurement nobody asked
            // for. See the class note.
            binding.legSegments(thigh, shin);
        } else {
            final Map<String, ModelBone> modelBones = byName(skeleton);
            final float measuredThigh = segmentLength(modelBones,
                    roleBones[GaitRole.RIGHT_THIGH.ordinal()], roleBones[GaitRole.RIGHT_SHIN.ordinal()]);
            final float measuredShin = segmentLength(modelBones,
                    roleBones[GaitRole.RIGHT_SHIN.ordinal()], roleBones[GaitRole.RIGHT_FOOT.ordinal()]);
            thigh = measuredThigh;
            // A rig that binds a boot straight onto the shin has nothing to measure the lower segment
            // against, and a leg of two equal segments is a better guess than no knee at all.
            shin = Float.isFinite(measuredShin) ? measuredShin : measuredThigh;
        }

        final boolean segmentsUsable = validSegmentPair(thigh, shin, bounds);
        // The convention measures the pair off the right leg alone, so it may only knee a rig whose two
        // legs are built the same way; a file states each side for itself and is believed about it.
        final boolean symmetric = gait.statesRoles()
                || (roleBones[GaitRole.LEFT_SHIN.ordinal()] != null
                && roleBones[GaitRole.RIGHT_SHIN.ordinal()] != null);
        if (segmentsUsable && symmetric) {
            bind(binding, roleBones, GaitRole.LEFT_SHIN);
            bind(binding, roleBones, GaitRole.RIGHT_SHIN);
            if (!gait.statesSegments()) {
                binding.legSegments(thigh, shin);
            }
        }

        final GaitTuning tuning = snapshot.gait();
        final IkTolerance tolerance = snapshot.ikTolerance();
        GaitProfile profile = GaitProfile.defaults(tuning);
        if (segmentsUsable) {
            final float reach = thigh + shin;
            final float geometryStride = reach / tuning.strideToFootReach();
            final float stride = Math.max(profile.strideLength(),
                    Math.min(bounds.maxStrideLength(), geometryStride));
            profile = profile.withStrideLength(stride);
        }
        profile = profile.requireWithin(bounds);
        return new LocomotionStage(
                new WalkCycleSolver(tuning, tolerance),
                binding.build(),
                profile);
    }

    /**
     * The role table the file stated, indexed by {@link GaitRole#ordinal()}.
     *
     * <p>Every name in it is already known to be a bone of this rig: {@code Rig.Builder.build()} refuses
     * a gait that names one the rig does not declare, so there is nothing left to check here.
     */
    private static @NotNull String[] statedRoles(@NotNull AuthoredGait gait) {
        final String[] roleBones = new String[GaitRole.COUNT];
        for (int ordinal = 0; ordinal < GaitRole.COUNT; ordinal++) {
            roleBones[ordinal] = gait.boneOf(GaitRole.at(ordinal));
        }
        return roleBones;
    }

    /**
     * The role table the conventional names produce for {@code rig}, or {@code null} if the rig has no
     * bone the convention recognises as part of a body.
     */
    private static @Nullable String[] derivedRoles(@NotNull Rig rig) {
        if (!hasLocomotionBones(rig)) {
            return null;
        }
        final String[] roleBones = new String[GaitRole.COUNT];
        for (int ordinal = 0; ordinal < GaitRole.COUNT; ordinal++) {
            roleBones[ordinal] = firstPresent(rig, CONVENTIONAL_NAMES[ordinal]);
        }
        return roleBones;
    }

    private static void bind(
            @NotNull LocomotionBinding.Builder binding,
            @NotNull String[] roleBones,
            @NotNull GaitRole role
    ) {
        final String name = roleBones[role.ordinal()];
        if (name != null) {
            binding.bone(role, name);
        }
    }

    /**
     * Whether the rig's names say it walks on four legs.
     *
     * <p>Three shapes, because the quadrupeds this convention was written for are spelled three ways —
     * and note how little the second one proves, which is why a rig file can now say so for itself: a
     * biped whose legs are called {@code left_leg} and {@code right_leg} matches it exactly.
     */
    private static boolean derivedQuadruped(@NotNull Rig rig) {
        return (rig.indexOf("leftleg").isPresent()
                && rig.indexOf("rightleg").isPresent()
                && rig.indexOf("leftarm").isPresent()
                && rig.indexOf("rightarm").isPresent())
                || (rig.indexOf("left_leg").isPresent()
                && rig.indexOf("right_leg").isPresent())
                || (rig.indexOf("back_leg1").isPresent()
                && rig.indexOf("back_leg2").isPresent()
                && (rig.indexOf("front_leg1").isPresent() || rig.indexOf("front_leg2").isPresent()));
    }

    private static @Nullable String firstPresent(@NotNull Rig rig, @NotNull String... names) {
        for (final String name : names) {
            if (rig.indexOf(name).isPresent()) {
                return name;
            }
        }
        return null;
    }

    private static boolean hasLocomotionBones(@NotNull Rig rig) {
        return firstPresent(rig, LOCOMOTION_NAMES) != null;
    }

    private static @NotNull Map<String, ModelBone> byName(@NotNull ModelSkeleton skeleton) {
        final Map<String, ModelBone> modelBones = new HashMap<>();
        for (final ModelBone bone : skeleton.bones()) {
            modelBones.put(Rig.normalise(bone.name()), bone);
        }
        return modelBones;
    }

    private static float segmentLength(
            @NotNull Map<String, ModelBone> bones,
            @Nullable String from,
            @Nullable String to
    ) {
        if (from == null || to == null) {
            return Float.NaN;
        }
        final ModelBone first = bones.get(Rig.normalise(from));
        final ModelBone second = bones.get(Rig.normalise(to));
        return first == null || second == null
                ? Float.NaN
                : first.restPosition().distance(second.restPosition());
    }

    private static boolean validSegmentPair(float thigh, float shin, @NotNull BindingBounds bounds) {
        return Float.isFinite(thigh) && Float.isFinite(shin)
                && thigh >= bounds.minSegmentLength() && thigh <= bounds.maxSegmentLength()
                && shin >= bounds.minSegmentLength() && shin <= bounds.maxSegmentLength();
    }

    /**
     * Where a model's rest geometry comes from.
     *
     * <p>A seam for the same reason {@link pandastic.studio.models.internal.rig.ModelBoneSource} is one:
     * {@link ModelSkeleton#of(String)} reads the renderer's process-wide registry, which does not exist
     * off a live server, so a segment measurement written against it could not be tested at all — and
     * the measurement is exactly the part of this class that has arithmetic in it.
     */
    @FunctionalInterface
    public interface SkeletonSource {

        /** The skeleton of the model registered as {@code modelId}, or empty if there is no such model. */
        @NotNull Optional<ModelSkeleton> skeletonOf(@NotNull String modelId);

        /** The source that reads the installed renderer's loaded models. */
        static @NotNull SkeletonSource renderer() {
            return ModelSkeleton::of;
        }
    }
}
