package pandastic.studio.models.api.locomotion;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.rig.Rig;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * What a rig <em>file</em> says about the gait of the model it describes: which bone fills each limb
 * role, how long the leg segments are, which way the mesh was pointed, and whether the model walks at
 * all.
 *
 * <h2>Why this is not a {@link LocomotionBinding}</h2>
 * A binding holds bone <em>indices</em> and is validated against one rig, so it cannot exist until the
 * rig does. This type holds bone <em>names</em> and is what the rig carries, which is the only form a
 * file can state: the file is read before the {@link Rig} it describes has been built, and the same
 * description then produces a fresh binding per model. It is also deliberately partial — every field is
 * optional — because the layer that builds the binding has two things this type does not: the rig, and
 * the live model to measure.
 *
 * <h2>Everything is optional, and "unstated" is not "zero"</h2>
 * {@link #UNSTATED} is the value of a rig that says nothing about its gait, and it must keep meaning
 * exactly that: the binding layer is free to derive whatever it likes from the bone names it finds.
 * That is why each scalar comes with a {@code states…} companion rather than a sentinel. A facing of
 * {@code 0} is a real statement — "the modeller pointed this mesh the way the gait assumes" — and a rig
 * that merely never mentioned facing has said something different, even though the two produce the same
 * rotation today.
 *
 * <h2>The switch is the load-bearing part</h2>
 * {@link #isEnabled()} is {@code false} only when a file says so, and it is the one thing this type can
 * express that nothing else could. A model whose bones happen to be called {@code torso} and
 * {@code leftleg} is driven by a synthesised walk cycle the moment a convention recognises those names,
 * and for a model that ships its own keyframed walk that is precisely wrong: both writers aim at the
 * same display in the same frame, so the limb flickers between two poses rather than blending. Before
 * this flag there was no way to decline.
 *
 * <h2>Bone names are stored the way a rig matches them</h2>
 * Through {@link Rig#normalise(String)}, so {@link #boneOf(GaitRole)} hands back the key the rig keys
 * on and two roles naming the same bone in different spellings are caught here rather than discovered
 * as a limb that does not move. Note that this is the <em>rig's</em> normalisation — lower-case, tag
 * prefixes stripped, separators kept — and not the rig file format's key canonicalisation, for the
 * reason {@code Rig.normalise} documents: a role's value has to match a bone in a model this library
 * does not own.
 *
 * <h2>Validated here, clamped in the loader</h2>
 * Like every api type in this layer, this one throws: a programmatic caller passing a knee-bend sign of
 * {@code 0.5} has a bug, and a stack trace is the shortest path to it. A rig file gets the other
 * treatment — the reader drops the offending key with a diagnostic naming the file and the key, and the
 * rest of the gait loads.
 */
public final class AuthoredGait {

    /**
     * The gait of a rig that says nothing about one: enabled, with nothing stated.
     *
     * <p>An identity value rather than a default, and the distinction matters. Every rig written before
     * this section existed carries this, and the binding layer's contract is that it derives exactly
     * what it derived then — so changing any field here would silently change the behaviour of every
     * file nobody edited.
     */
    public static final @NotNull AuthoredGait UNSTATED = builder().build();

    private final boolean enabled;

    /** Bone name per {@link GaitRole#ordinal()}, {@code null} where the file stated no bone. */
    private final @Nullable String[] boneByRole;

    private final int statedRoleCount;
    private final @NotNull Map<GaitRole, String> roles;

    private final boolean statesFacing;
    private final float facingDegrees;
    private final boolean statesKneeBendSign;
    private final float kneeBendSign;
    private final boolean statesQuadruped;
    private final boolean quadruped;
    private final boolean statesSegments;
    private final float thighLength;
    private final float shinLength;

    private AuthoredGait(@NotNull Builder builder) {
        this.enabled = builder.enabled;
        this.boneByRole = builder.boneByRole.clone();
        this.statesFacing = builder.statesFacing;
        this.facingDegrees = builder.facingDegrees;
        this.statesKneeBendSign = builder.statesKneeBendSign;
        this.kneeBendSign = builder.kneeBendSign;
        this.statesQuadruped = builder.statesQuadruped;
        this.quadruped = builder.quadruped;
        this.statesSegments = builder.statesSegments;
        this.thighLength = builder.thighLength;
        this.shinLength = builder.shinLength;

        final Map<GaitRole, String> stated = new EnumMap<>(GaitRole.class);
        for (int ordinal = 0; ordinal < GaitRole.COUNT; ordinal++) {
            final String bone = this.boneByRole[ordinal];
            if (bone != null) {
                stated.put(GaitRole.at(ordinal), bone);
            }
        }
        this.statedRoleCount = stated.size();
        // Unmodifiable over the EnumMap rather than Map.copyOf, which would drop the ordinal order the
        // accessor's contract promises.
        this.roles = Collections.unmodifiableMap(stated);
    }

    @Contract(value = "-> new", pure = true)
    public static @NotNull Builder builder() {
        return new Builder();
    }

    /**
     * Whether a gait may run on this rig at all.
     *
     * <p>{@code true} unless a file said otherwise. A rig that declines is not a rig with an empty role
     * table: the binding layer must not fall back to guessing names for it, which is the whole point of
     * being able to say no.
     */
    public boolean isEnabled() {
        return this.enabled;
    }

    /**
     * Whether the file named at least one bone for a role, and therefore owns the role table.
     *
     * <p>The precedence this answers is all-or-nothing on purpose; see the class note on
     * {@link #roles()}.
     */
    public boolean statesRoles() {
        return this.statedRoleCount > 0;
    }

    /** How many roles the file named a bone for. */
    public int statedRoleCount() {
        return this.statedRoleCount;
    }

    /**
     * The bone the file named for {@code role}, normalised, or {@code null} if it named none.
     *
     * <p>Note what {@code null} does <em>not</em> mean: it is not "leave this role unbound". A file that
     * states any role at all states the whole table, so a role missing from it is a role the gait does
     * not drive on this rig — but a file that states no role has said nothing, and then every role is
     * the binding layer's to derive.
     */
    public @Nullable String boneOf(@NotNull GaitRole role) {
        return this.boneByRole[role.ordinal()];
    }

    /**
     * Every role the file named, as an unmodifiable map.
     *
     * <p>Exists for diagnostics and for a consumer that wants to iterate what was stated rather than ask
     * about fourteen roles. Iteration order is {@link GaitRole}'s, not the file's, because the file's
     * order says nothing: a role table is a mapping and the solver reads it by role.
     */
    public @NotNull Map<GaitRole, String> roles() {
        return this.roles;
    }

    /** Whether the file stated which way the mesh was pointed. */
    public boolean statesFacing() {
        return this.statesFacing;
    }

    /**
     * How far the rig's own forward axis is turned from the direction its owner walks in, in degrees.
     *
     * <p>Meaningless unless {@link #statesFacing()}. See {@link LocomotionBinding#facingDegrees()} for
     * what the number means and why it is per-rig data rather than a server setting.
     */
    public float facingDegrees() {
        return this.facingDegrees;
    }

    /** Whether the file stated which way the knees fold. */
    public boolean statesKneeBendSign() {
        return this.statesKneeBendSign;
    }

    /**
     * {@code +1} or {@code -1}. Meaningless unless {@link #statesKneeBendSign()}.
     *
     * @see LocomotionBinding#kneeBendSign()
     */
    public float kneeBendSign() {
        return this.kneeBendSign;
    }

    /** Whether the file stated the model's number of legs on the ground. */
    public boolean statesQuadruped() {
        return this.statesQuadruped;
    }

    /**
     * Whether the model walks on four legs. Meaningless unless {@link #statesQuadruped()}.
     *
     * <p>Worth stating in a file even when a convention can guess it, because the guess is drawn from
     * bone names and a biped whose legs are called {@code left_leg} and {@code right_leg} looks exactly
     * like the front half of a quadruped.
     */
    public boolean quadruped() {
        return this.quadruped;
    }

    /** Whether the file stated the leg's segment lengths. */
    public boolean statesSegments() {
        return this.statesSegments;
    }

    /**
     * Length of the upper leg segment in blocks. Meaningless unless {@link #statesSegments()}.
     *
     * <p>Stated lengths are the rigger's statement about the asset they built, and the binding layer
     * takes them in preference to anything it can measure. They are <em>not</em> range-checked here:
     * the range is {@link BindingBounds}, which is an operator's figure about the scale their models are
     * authored at, and a rig file is a portable description that may be read on a server with another.
     * The check therefore happens where the binding is built, against that server's bounds.
     */
    public float thighLength() {
        return this.thighLength;
    }

    /** Length of the lower leg segment in blocks. Meaningless unless {@link #statesSegments()}. */
    public float shinLength() {
        return this.shinLength;
    }

    /**
     * Whether this description says anything at all, i.e. whether it is {@link #UNSTATED} in substance.
     *
     * <p>The question a binding layer asks to find out whether it is free to derive everything. Compared
     * field by field rather than by identity against {@link #UNSTATED}, because a file that opens a
     * {@code gait} block and writes nothing in it has said as little as a file with no block.
     */
    public boolean isUnstated() {
        return this.enabled
                && this.statedRoleCount == 0
                && !this.statesFacing
                && !this.statesKneeBendSign
                && !this.statesQuadruped
                && !this.statesSegments;
    }

    @Override
    public @NotNull String toString() {
        if (!this.enabled) {
            return "AuthoredGait[disabled]";
        }
        if (isUnstated()) {
            return "AuthoredGait[unstated]";
        }
        return "AuthoredGait[" + this.statedRoleCount + " of " + GaitRole.COUNT + " roles"
                + (this.statesSegments ? ", segments=" + this.thighLength + "/" + this.shinLength : "")
                + (this.statesFacing ? ", facing=" + this.facingDegrees : "")
                + (this.statesQuadruped ? ", quadruped=" + this.quadruped : "")
                + "]";
    }

    /** Accumulates what a file stated and validates the set as a whole. */
    public static final class Builder {

        private boolean enabled = true;
        private final @Nullable String[] boneByRole = new String[GaitRole.COUNT];
        private boolean statesFacing;
        private float facingDegrees;
        private boolean statesKneeBendSign;

        /** Only read when {@link #statesKneeBendSign} is set; {@code +1} is the sign's identity. */
        private float kneeBendSign = 1F;

        private boolean statesQuadruped;
        private boolean quadruped;
        private boolean statesSegments;
        private float thighLength;
        private float shinLength;

        private Builder() {
        }

        /**
         * Says whether a gait may run on this rig.
         *
         * <p>Disabling does not erase what else was stated: a file may keep a role table it has turned
         * off, and reading one back as "stated nothing" would hand the rig to the name convention — the
         * opposite of what the author asked for.
         */
        public @NotNull Builder enabled(boolean enabled) {
            this.enabled = enabled;
            return this;
        }

        /**
         * Names the bone that fills {@code role}.
         *
         * @param boneName any spelling of the bone's name; stored through {@link Rig#normalise(String)}
         * @throws IllegalArgumentException if the name is blank, the role is already stated, or another
         *                                  role already names the same bone
         */
        public @NotNull Builder bone(@NotNull GaitRole role, @NotNull String boneName) {
            final String normalised = Rig.normalise(boneName.trim());
            if (normalised.isBlank()) {
                throw new IllegalArgumentException(
                        "The bone naming " + role + " is blank. Remove the role instead: an unstated"
                                + " role is a role the gait does not drive.");
            }
            if (this.boneByRole[role.ordinal()] != null) {
                throw new IllegalArgumentException(
                        role + " is already filled by '" + this.boneByRole[role.ordinal()] + "'");
            }
            for (int ordinal = 0; ordinal < GaitRole.COUNT; ordinal++) {
                if (normalised.equals(this.boneByRole[ordinal])) {
                    // The same refusal LocomotionBinding makes on indices, made here on names so that a
                    // file is told which two keys collide rather than which two bone numbers did.
                    throw new IllegalArgumentException(
                            "Bone '" + normalised + "' fills both " + GaitRole.at(ordinal) + " and "
                                    + role + ". Locomotion writes absolute rotations, so one would"
                                    + " silently overwrite the other.");
                }
            }
            this.boneByRole[role.ordinal()] = normalised;
            return this;
        }

        /**
         * States how far the rig's forward axis is turned from its owner's, in degrees.
         *
         * <p>No range, for the reason {@link LocomotionBinding.Builder#facing(float)} gives: a bearing
         * wraps, so every finite value names a direction.
         *
         * @throws IllegalArgumentException if the value is not finite
         */
        public @NotNull Builder facing(float degrees) {
            if (!Float.isFinite(degrees)) {
                throw new IllegalArgumentException(
                        "A facing is an angle in degrees and must be finite, got " + degrees
                                + ". Any finite value is legal: a bearing wraps.");
            }
            this.statesFacing = true;
            this.facingDegrees = degrees;
            return this;
        }

        /**
         * States which way the knees fold.
         *
         * @throws IllegalArgumentException unless the value is exactly {@code +1} or {@code -1}
         */
        public @NotNull Builder kneeBendSign(float sign) {
            if (sign != 1F && sign != -1F) {
                throw new IllegalArgumentException(
                        "A bend sign is +1 or -1, got " + sign + ". It selects a direction, not a scale.");
            }
            this.statesKneeBendSign = true;
            this.kneeBendSign = sign;
            return this;
        }

        /** States whether the model walks on four legs. */
        public @NotNull Builder quadruped(boolean quadruped) {
            this.statesQuadruped = true;
            this.quadruped = quadruped;
            return this;
        }

        /**
         * States the real lengths of the leg's two segments, in blocks.
         *
         * <p>Both or neither, because the two-bone solve needs the pair: a thigh with no shin length
         * places an ankle at an unknown distance from the hip, which is not a partial answer but a wrong
         * one.
         *
         * @throws IllegalArgumentException if either length is not finite and positive. The operator's
         *                                 range is checked where the binding is built; see
         *                                 {@link AuthoredGait#thighLength()}
         */
        public @NotNull Builder segments(float thighLength, float shinLength) {
            requireLength(thighLength, "thighLength");
            requireLength(shinLength, "shinLength");
            this.statesSegments = true;
            this.thighLength = thighLength;
            this.shinLength = shinLength;
            return this;
        }

        private static void requireLength(float length, @NotNull String name) {
            if (!Float.isFinite(length) || length <= 0F) {
                throw new IllegalArgumentException(
                        name + " must be finite and positive but was " + length
                                + ". A segment of no length places its far end on its own pivot.");
            }
        }

        /**
         * Validates and freezes the description.
         *
         * <p>Only one cross-field rule, and it is the one {@link LocomotionBinding} would otherwise
         * throw on at bind time: a segment with nothing above it. Note which rule is deliberately
         * <em>absent</em> — a stated shin with no stated segment lengths is legal here, because the
         * binding layer can measure the pair off the live model and this type has no model to measure.
         *
         * @throws IllegalArgumentException if a stated role's upper segment is unstated
         */
        public @NotNull AuthoredGait build() {
            for (int ordinal = 0; ordinal < GaitRole.COUNT; ordinal++) {
                if (this.boneByRole[ordinal] == null) {
                    continue;
                }
                final GaitRole role = GaitRole.at(ordinal);
                final GaitRole upper = role.upperSegment();
                if (upper != null && this.boneByRole[upper.ordinal()] == null) {
                    throw new IllegalArgumentException(
                            role + " names a bone but " + upper + " does not. A segment has nothing to"
                                    + " hang from on its own — state both, or state only " + upper
                                    + " for a one-piece limb.");
                }
            }
            return new AuthoredGait(this);
        }
    }
}
