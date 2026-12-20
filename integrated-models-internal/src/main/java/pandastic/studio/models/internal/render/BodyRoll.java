package pandastic.studio.models.internal.render;

import org.jetbrains.annotations.NotNull;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * A whole-model roll, and the arithmetic that folds it into one bone's absolute transform.
 *
 * <h2>Why a roll has to come through the pose sink at all</h2>
 * The renderer's own whole-model rotation carries two components. BetterModel 3.6.0's
 * {@code ModelRotation} is a {@code record ModelRotation(float x, float y)} — a pitch and a yaw, packed
 * into the two rotation bytes an entity's orientation travels in — and
 * {@code RenderedBone#rotate(ModelRotation, PacketBundler)} forwards it to
 * {@code ModelDisplay#rotate(...)}, which sets each bone display's <em>own</em> yaw and pitch. There is no
 * third field, so a bank angle written there is discarded on the way to the wire.
 *
 * <p>What this plugin writes instead is each bone's display <strong>transformation</strong>: a position, a
 * scale and a <em>quaternion</em>. A quaternion carries roll. So the one place a whole-model roll can
 * reach a client is the transform the pose sink already sends — which is what this class is for.
 *
 * <h2>It is a rigid rotation of the whole model, not a bone's own motion</h2>
 * The client composes a bone display as {@code R_entity · (translation + R_rotation · S · vertex)}, with
 * {@code R_entity} the display's own yaw and pitch — i.e. the whole-model rotation — applied
 * <em>outside</em> the transformation, about the display's position. Inserting a roll at the same place
 * therefore means pre-multiplying the transformation's two rotated parts:
 *
 * <pre>
 *   position' = R_roll ⊗ position
 *   rotation' = R_roll · rotation
 * </pre>
 *
 * which gives {@code R_entity · R_roll · (translation + R_rotation · S · vertex)}. Every bone is rotated
 * by the same {@code R_roll} about the same point, so this is a rigid-body rotation of the assembled
 * model: no parent-child offset changes, no bone leaves its pivot, and the renderer's own pitch and yaw
 * keep the pivot they already had. That is why the roll does <em>not</em> go into a {@link
 * pandastic.studio.models.api.pose.Pose} — a pose is rotation-only per bone and this is neither per bone
 * nor rotation-only, since it moves every bone's position around the model origin.
 *
 * <h2>The axis, and the order it ends up in</h2>
 * Roll is a rotation about the model's own forward axis, which in the authored frame is {@code +Z}: a
 * model at yaw zero faces south, and south is {@code +Z} in Minecraft's right-handed {@code (east, up,
 * south)} basis. A positive rotation about {@code +Z} carries {@code +X} toward {@code +Y}, so it carries
 * {@code −X} — the model's right-hand side when it faces {@code +Z} — downward. Positive is therefore
 * right side down, which is the sign {@code VehicleVisual#setBodyRotation} documents.
 *
 * <p>Because {@code R_roll} lands inside {@code R_entity}, the total orientation is
 * {@code R_yaw · R_pitch · R_roll}: the intrinsic yaw-then-pitch-then-roll order an aircraft attitude is
 * defined in, so the bank is about the nose <em>after</em> it has been aimed. It is not interchangeable
 * with any other order — a model that both pitches and rolls would sit differently under, say,
 * {@code R_roll · R_yaw · R_pitch} — which is the same trap {@link PoseQuaternions} documents for a bone's
 * own Euler triple, one level up.
 *
 * <h2>Immutable, because it is published across threads</h2>
 * The angle is decided by a vehicle's control step on the thread that owns its root entity and is read by
 * the renderer's own worker on the emission path. So it travels the way everything else in this plugin's
 * off-tick work travels: as an immutable value behind one volatile reference, written whole and read
 * whole. The quaternion is derived once here, in the setter's thread, so the emission path does no
 * trigonometry and the two threads never have to agree about anything but a reference.
 *
 * <p>Nothing compares one of these by identity — {@link #isVisiblyDifferentFrom} compares angles — so this
 * is not a settings source and owes no identity-stability guarantee.
 */
public final class BodyRoll {

    /**
     * No roll at all.
     *
     * <p>An <strong>identity value</strong>, which is why it is a constant rather than configuration: a
     * model nobody is banking is level, and {@link #apply} on this returns without touching its arguments
     * so that a sink with no roll performs character for character the arithmetic it performed before a
     * roll was expressible. {@link #ofDegrees} answers it for an angle of zero, so the common case does
     * not allocate either.
     */
    public static final @NotNull BodyRoll LEVEL = new BodyRoll(0F, 0F);

    /**
     * Radians per degree.
     *
     * <p>A <strong>mathematical fact</strong>, like {@code TAU}: the vehicle layer speaks degrees because
     * the server measures rotations in degrees, and every angle inside the render layer is radians because
     * that is what a trigonometric function takes. Nothing about the conversion is tunable.
     */
    private static final float DEGREES_TO_RADIANS = (float) (Math.PI / 180.0);

    private final float degrees;
    private final float radians;

    /**
     * Derived once, in the constructor, and never mutated afterwards.
     *
     * <p>Not exposed by reference for that reason: {@link #rotation(Quaternionf)} copies, so a caller
     * cannot accidentally rotate the shared value of a {@code BodyRoll} that several threads are reading.
     */
    private final @NotNull Quaternionf rotation;

    private BodyRoll(float degrees, float radians) {
        this.degrees = degrees;
        this.radians = radians;
        this.rotation = new Quaternionf().rotationZ(radians);
    }

    /**
     * A roll of {@code degrees}, positive with the model's right side down.
     *
     * <p>Any finite angle is legal and none is clamped: a bank wraps, and the layer that decided the
     * angle has already bounded it against the profile the operator configured. What is refused is a value
     * that is not a number at all, because a {@code NaN} quaternion reaches the client as a bone that
     * vanishes or swallows the screen — the same reason {@link BoneDirtyTracker#admit} refuses one.
     *
     * @param degrees the roll in degrees; {@code 0} answers {@link #LEVEL} without allocating
     * @throws IllegalArgumentException if {@code degrees} is not finite
     */
    public static @NotNull BodyRoll ofDegrees(float degrees) {
        if (!Float.isFinite(degrees)) {
            throw new IllegalArgumentException("Body roll must be finite, got " + degrees);
        }
        if (degrees == 0F) {
            return LEVEL;
        }
        return new BodyRoll(degrees, degrees * DEGREES_TO_RADIANS);
    }

    /** This roll in degrees, positive with the model's right side down. */
    public float degrees() {
        return this.degrees;
    }

    /** This roll in radians, which is the unit the render layer compares angles in. */
    public float radians() {
        return this.radians;
    }

    /**
     * Whether this is no roll at all.
     *
     * <p>Exact rather than epsilon-based, deliberately: it is the switch that decides whether {@link
     * #apply} touches a transform, and the guarantee it underwrites is that an unrolled model is
     * transformed <em>identically</em> to one on a build with no roll in it. An epsilon here would make
     * that guarantee approximate, which is not the same promise.
     */
    public boolean isLevel() {
        return this.radians == 0F;
    }

    /** This roll as a quaternion, written into {@code dest}. */
    public @NotNull Quaternionf rotation(@NotNull Quaternionf dest) {
        return dest.set(this.rotation);
    }

    /**
     * Whether moving from {@code previous} to this roll changes what a client would draw.
     *
     * <h2>Why the sink has to ask, rather than just applying the newest value</h2>
     * Because a roll changes every bone's absolute transform while changing no bone's own angles, and the
     * dirty tracker judges a bone by its own angles. A model whose pose has settled stages nothing, so a
     * roll that arrived on its own would be computed and never sent — the second silent discard this whole
     * path exists to stop. The sink answers it by forgetting every baseline when this returns
     * {@code true}, which re-emits the rig once at the new attitude.
     *
     * <p>Judged against the render layer's own dirty epsilon rather than against the rotation-byte
     * granularity the renderer's pitch and yaw are gated on. Those two are packed into a byte by the
     * protocol, so a sub-byte change there genuinely cannot be drawn; a roll travels in a float
     * quaternion, where it can. The configured epsilon is the threshold that describes <em>this</em>
     * channel.
     *
     * @param previous      the roll the staged transforms were computed for
     * @param epsilonRadians the angular change the render layer treats as movement
     */
    public boolean isVisiblyDifferentFrom(@NotNull BodyRoll previous, float epsilonRadians) {
        return Math.abs(this.radians - previous.radians) > epsilonRadians;
    }

    /**
     * Rolls one bone's absolute transform in place.
     *
     * <p>Allocation-free and trigonometry-free, because the quaternion was derived in the constructor:
     * this is one vector rotation and one quaternion multiply per bone. A {@link #LEVEL} roll returns
     * immediately, so a model nobody is banking pays one comparison for the whole feature.
     *
     * <p>{@code position} must already be the complete translation the transform will carry, including
     * whatever constant offset the renderer adds at the end of its own — the roll shares its pivot with
     * the renderer's pitch and yaw, which rotate the whole translation about the display's position.
     *
     * @param position the bone's absolute position, rotated about the model origin in place
     * @param rotation the bone's absolute rotation, pre-multiplied by the roll in place
     */
    public void apply(@NotNull Vector3f position, @NotNull Quaternionf rotation) {
        if (isLevel()) {
            return;
        }
        position.rotate(this.rotation);
        // roll · rotation, into rotation: the roll is applied in model space, after everything the pose,
        // the clip and the hierarchy walk already composed. JOML evaluates all four components before it
        // writes the destination, so aliasing the destination with the right-hand operand is safe — the
        // same property RigBindPose#compose already relies on.
        this.rotation.mul(rotation, rotation);
    }

    @Override
    public @NotNull String toString() {
        return "BodyRoll[" + this.degrees + "°]";
    }
}
