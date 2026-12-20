package pandastic.studio.models.api.rig;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.locomotion.ArmSwingAxis;
import pandastic.studio.models.api.locomotion.AuthoredGait;
import pandastic.studio.models.api.locomotion.GaitRole;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

/**
 * An immutable, validated skeleton overlay: which bones of a model this library drives, how they are
 * nested, and what physics each carries.
 *
 * <p>A rig lives in <em>this</em> plugin and names bones in a model it does not own — the model file
 * belongs to the renderer's asset folder. Nothing here resolves those names; that happens once, at
 * bind time, against the live model. What this type guarantees is that the rig is internally coherent
 * before anybody tries.
 *
 * <h2>Bone names are matched loosely, on purpose</h2>
 * Names are stored lower-cased and compared case-insensitively. Renderer bone identifiers routinely
 * carry behavioural tag prefixes, and the identity of a bone is its bare name — so a rig keyed on the
 * raw identifier breaks the moment a rigger adds a tag in their modelling tool, silently and with no
 * error to point at. Matching the bare name case-insensitively is the forgiving half of that contract;
 * the binding layer owns the other half.
 *
 * <h2>Parents come before children</h2>
 * {@link Builder} requires a bone's parent to be declared first, so the bone list is always in
 * topological order. The physics solver reads each bone's ancestors from the pose that the same pass
 * already finished, so an out-of-order chain would read a one-step-stale parent angle — a defect that
 * shows up as a chain lagging its own root by a frame and is invisible in code review. Making the
 * ordering a construction-time requirement removes the failure mode instead of documenting it.
 *
 * <h2>Four things a rig carries besides bones</h2>
 * <ul>
 *   <li>{@link #kind()} — what the rig is for. It gates the rest of the format rather than changing how
 *       anything moves: {@link RigKind#VEHICLE} is the only kind that may declare seats.</li>
 *   <li>{@link #seats()} — where riders sit, in file order, which is the order they are offered.
 *       <strong>Each seat names a locator</strong>, never a bone; see {@link RigSeat}.</li>
 *   <li>{@link #clips()} — which of the model's <em>own</em> animations plays in each locomotion state,
 *       and {@link RigBone#animationOwned()} per bone. Both exist so the layer that composes our pose
 *       with the renderer's animation pass can see where the two overlap instead of racing it.</li>
 *   <li>{@link #gait()} — what the rig says about walking: which bone fills each limb role, the leg
 *       segment lengths, the authored facing, and whether a gait may run on this rig at all. Entirely
 *       optional, and {@link AuthoredGait#UNSTATED} for a rig that says nothing, which is what keeps a
 *       rig written before the section existed meaning what it meant then.</li>
 * </ul>
 */
public final class Rig {

    private static final Set<String> RENDERER_TAGS = Set.of(
            "h", "hi", "b", "ob", "p", "sp", "tag", "mtag", "ptag", "glow",
            "pli", "li", "pri", "ri", "ph", "pra", "prfa", "pla", "plfa", "phip",
            "pw", "pc", "prl", "prfl", "pll", "plfl");

    private final @NotNull String name;
    private final @NotNull String modelId;
    private final @NotNull RigKind kind;
    private final @NotNull List<RigBone> bones;
    private final @NotNull Map<String, Integer> indexByName;
    private final int[] physicsBones;
    private final int[] animationOwnedBones;
    private final @NotNull ArmSwingAxis armSwingAxis;
    private final @NotNull ArmSwingAxis handSwingAxis;
    private final @NotNull List<RigSeat> seats;
    private final @NotNull RigClips clips;
    private final @NotNull AuthoredGait gait;

    /**
     * What this rig says should happen to its own {@code animation-owned} bones, or {@code null} when it
     * says nothing and the server-wide policy applies.
     *
     * <p>Nullable rather than defaulted to {@link AnimationOwnership#RENDERER}, and the distinction is
     * the whole point: "this rig wants the renderer to own its clipped bones" and "this rig has no
     * opinion" are different statements, and only the second one follows a reload of {@code render.yml}.
     * Defaulting here would silently pin every rig to whatever the shipped default happened to be on the
     * day it was written.
     */
    private final @Nullable AnimationOwnership animationOwnership;

    private Rig(
            @NotNull String name,
            @NotNull String modelId,
            @NotNull RigKind kind,
            @NotNull List<RigBone> bones,
            @NotNull Map<String, Integer> indexByName,
            @NotNull ArmSwingAxis armSwingAxis,
            @NotNull ArmSwingAxis handSwingAxis,
            @NotNull List<RigSeat> seats,
            @NotNull RigClips clips,
            @NotNull AuthoredGait gait,
            @Nullable AnimationOwnership animationOwnership
    ) {
        this.animationOwnership = animationOwnership;
        this.name = name;
        this.modelId = modelId;
        this.kind = kind;
        this.bones = List.copyOf(bones);
        this.indexByName = Map.copyOf(indexByName);
        this.armSwingAxis = armSwingAxis;
        this.handSwingAxis = handSwingAxis;
        this.seats = List.copyOf(seats);
        this.clips = clips;
        this.gait = gait;

        int physicsCount = 0;
        int animatedCount = 0;
        for (final RigBone bone : this.bones) {
            if (bone.hasPhysics()) {
                physicsCount++;
            }
            if (bone.animationOwned()) {
                animatedCount++;
            }
        }
        this.physicsBones = new int[physicsCount];
        this.animationOwnedBones = new int[animatedCount];
        int cursor = 0;
        int animatedCursor = 0;
        for (int index = 0; index < this.bones.size(); index++) {
            final RigBone bone = this.bones.get(index);
            if (bone.hasPhysics()) {
                this.physicsBones[cursor++] = index;
            }
            if (bone.animationOwned()) {
                this.animationOwnedBones[animatedCursor++] = index;
            }
        }

    }

    /**
     * Creates a model-only rig that drives no bones.
     *
     * <p>This is used when a consumer wants the renderer's complete authored model without declaring
     * secondary-motion physics. It is intentionally not produced by the YAML rig builder.
     *
     * <p>A {@link RigKind#CREATURE}, like a file that names no kind: a derived rig makes no claim about
     * what the model is for, and creature is the kind that gates nothing.
     */
    public static @NotNull Rig modelOnly(@NotNull String modelId) {
        if (modelId.isBlank()) {
            throw new IllegalArgumentException("A model-only rig needs a model id");
        }
        return new Rig(modelId, modelId, RigKind.CREATURE, List.of(), Map.of(),
                ArmSwingAxis.PITCH, ArmSwingAxis.PITCH, List.of(), RigClips.NONE,
                AuthoredGait.UNSTATED, null);
    }

    /**
     * Creates a render-only rig with one pass-through root, keeping the dirty tracker valid for static
     * assets while declaring no physics or locomotion bones.
     */
    public static @NotNull Rig modelOnly(@NotNull String modelId, @NotNull String rootBone) {
        if (modelId.isBlank()) {
            throw new IllegalArgumentException("A model-only rig needs a model id");
        }
        final String normalized = normalise(rootBone);
        if (normalized.isBlank()) {
            throw new IllegalArgumentException("A model-only rig needs a root bone");
        }
        return new Rig(modelId, modelId, RigKind.CREATURE,
                List.of(new RigBone(normalized, RigBone.NO_PARENT, null, false)),
                Map.of(normalized, 0), ArmSwingAxis.PITCH, ArmSwingAxis.PITCH,
                List.of(), RigClips.NONE, AuthoredGait.UNSTATED, null);
    }

    /**
     * A builder for a rig called {@code name} that drives the model registered as {@code modelId}.
     *
     * @param rigBounds     the structural ceiling a rig is built within
     * @param profileBounds the ranges every bone's physics is accepted within, and the coefficient that
     *                      folds a cloth strip's clearance into a pitch clamp. Taken here because a rig
     *                      compile is where both are needed, and because validating each profile as it
     *                      arrives keeps the "api types throw on a bad coefficient" guarantee intact now
     *                      that {@link PhysicsProfile}'s own constructor cannot reach the ranges
     */
    @Contract(value = "_, _, _, _ -> new", pure = true)
    public static @NotNull Builder builder(
            @NotNull String name,
            @NotNull String modelId,
            @NotNull RigBounds rigBounds,
            @NotNull ProfileBounds profileBounds
    ) {
        return new Builder(name, modelId, rigBounds, profileBounds);
    }

    /**
     * Normalises a bone name to the form this rig keys on.
     *
     * <p>Lower-cases, and <strong>nothing else</strong> — in particular it does not strip {@code -} or
     * {@code _}. That is deliberate and it is worth stating, because the rig <em>file format</em> is
     * lenient about separators in its own keys ({@code collision-radius}, {@code collision_radius} and
     * {@code collisionRadius} are one key) and the inconsistency looks like an oversight.
     *
     * <p>It is not. A key is ours to interpret; a bone name has to match a bone in a model this plugin
     * does not own, and the renderer matches the bare name case-insensitively and no more. Stripping
     * separators here would let {@code cloth_left} satisfy this rig's validation and then fail to resolve
     * against a model whose bone is {@code clothleft} — a rig that loads clean and binds to nothing.
     * Being stricter than the file format is what keeps "the rig validated" and "the rig will bind" the
     * same statement.
     */
    public static @NotNull String normalise(@NotNull String boneName) {
        String normalised = boneName.toLowerCase(Locale.ROOT);
        int separator = normalised.indexOf('_');
        while (separator > 0 && RENDERER_TAGS.contains(normalised.substring(0, separator))) {
            normalised = normalised.substring(separator + 1);
            separator = normalised.indexOf('_');
        }
        return normalised;
    }

    /** This rig's own identifier, for logs and diagnostics. */
    public @NotNull String getName() {
        return this.name;
    }

    /** The identifier of the model whose bones this rig names. */
    public @NotNull String getModelId() {
        return this.modelId;
    }

    /**
     * What this rig is for, which decides whether it may declare seats.
     *
     * <p>{@link RigKind#CREATURE} unless the rig says otherwise, so a rig built before kinds existed
     * means what it always meant.
     */
    public @NotNull RigKind kind() {
        return this.kind;
    }

    /** The authored local axis used by the generic arm gait and attack swing. */
    public @NotNull ArmSwingAxis armSwingAxis() {
        return this.armSwingAxis;
    }

    /** The authored local axis used for the hand's stabilising motion. */
    public @NotNull ArmSwingAxis handSwingAxis() {
        return this.handSwingAxis;
    }

    /** Every bone, in topological order: a bone's parent always precedes it. */
    public @NotNull List<RigBone> getBones() {
        return this.bones;
    }

    /** The number of bones, i.e. the pose width this rig expects. */
    public int boneCount() {
        return this.bones.size();
    }

    /** The bone at {@code index}. */
    public @NotNull RigBone bone(int index) {
        return this.bones.get(index);
    }

    /** The index of {@code boneName}, matched case-insensitively, or empty if this rig has no such bone. */
    public @NotNull OptionalInt indexOf(@NotNull String boneName) {
        final Integer index = this.indexByName.get(normalise(boneName));
        return index == null ? OptionalInt.empty() : OptionalInt.of(index);
    }

    /**
     * Indices of the bones carrying physics, ascending — and therefore also in topological order,
     * which is what lets the solver walk them in one pass.
     *
     * @return a fresh array; callers may keep and mutate it
     */
    public int[] physicsBoneIndices() {
        return this.physicsBones.clone();
    }

    /** How many bones carry physics. */
    public int physicsBoneCount() {
        return this.physicsBones.length;
    }

    /**
     * Indices of the bones a shipped clip keyframes, ascending.
     *
     * <p>The list the composition layer needs: on these bones the renderer is already writing the
     * display every frame an animation plays, so anything this plugin sends has to be composed against
     * that animation rather than against the static bind pose. Everything else can be written
     * absolutely.
     *
     * @return a fresh array; callers may keep and mutate it
     * @see RigBone#animationOwned()
     */
    public int[] animationOwnedBoneIndices() {
        return this.animationOwnedBones.clone();
    }

    /** How many bones a shipped clip keyframes. */
    public int animationOwnedBoneCount() {
        return this.animationOwnedBones.length;
    }

    /** Which of the model's own clips plays in each locomotion state. {@link RigClips#NONE} if none. */
    public @NotNull RigClips clips() {
        return this.clips;
    }

    /**
     * What <em>this rig</em> says should happen to its {@code animation-owned} bones, or empty when it
     * says nothing and the server-wide policy decides.
     *
     * <h2>Why a rig may override a server-wide setting, which almost nothing else here may</h2>
     * {@code render.yml}'s {@code animationOwnedBonePolicy} is a statement about <em>the models a server
     * has installed</em>, and a server with one hand-animated creature pack has exactly one right answer
     * for all of them. A server with two packs does not: the policy is a function of how a particular
     * rigger authored a particular model — whether its clips keyframe the same bones this plugin drives
     * — so pinning every model on the box to one answer means the second pack is wrong whichever answer
     * is chosen, and the only workaround is to not install it.
     *
     * <p>The flag the policy acts on, {@link RigBone#animationOwned()}, is already declared per bone in
     * the rig file. So the rig file is where the rig's own answer belongs, and this is it:
     * {@code animation-ownership: compose} at the top level of a rig file. A rig that omits the key
     * answers empty, which is not {@link AnimationOwnership#RENDERER} — an absent key follows a reload of
     * {@code render.yml} and a declared one does not, and that is the entire difference between the two.
     *
     * @return the rig's own policy, or empty to defer to configuration
     */
    public @NotNull Optional<AnimationOwnership> animationOwnership() {
        return Optional.ofNullable(this.animationOwnership);
    }

    /**
     * {@link #animationOwnership()} resolved against the server-wide policy.
     *
     * <p>The form the emission path wants, declared here as the one copy so that "a rig that says
     * nothing follows configuration" is written down once rather than at every call site that could get
     * the {@code orElse} backwards.
     *
     * @param configured the policy in force for this server, read from the current configuration
     * @return this rig's own policy if it declared one, otherwise {@code configured}
     */
    public @NotNull AnimationOwnership animationOwnershipOr(@NotNull AnimationOwnership configured) {
        return this.animationOwnership != null ? this.animationOwnership : configured;
    }

    /**
     * What this rig says about walking, or {@link AuthoredGait#UNSTATED} if it says nothing.
     *
     * <p>A <em>description</em>, not a gait: it holds bone names and limb geometry, and the layer that
     * binds a model turns it into a {@link pandastic.studio.models.api.locomotion.LocomotionBinding} per
     * model — one of those owns mutable state, so it cannot be shared the way a rig is.
     *
     * <p>Every bone it names is guaranteed to exist in this rig; {@link Builder#build()} refuses one
     * that does not. What is <em>not</em> guaranteed is that the bone exists in the model, like every
     * other name in a rig: that is resolved once, at bind time, against the live model.
     */
    public @NotNull AuthoredGait gait() {
        return this.gait;
    }

    /**
     * Where riders sit, in the order the rig declared them — which is the order they are offered, so
     * that two servers with the same file seat their players the same way.
     *
     * <p>Empty for every kind but {@link RigKind#VEHICLE}, and legitimately empty for a vehicle too: a
     * vehicle rig whose model has no locators yet is a rig that loads and carries nobody.
     *
     * @return an unmodifiable list
     */
    public @NotNull List<RigSeat> seats() {
        return this.seats;
    }

    /** How many seats this rig declares. */
    public int seatCount() {
        return this.seats.size();
    }

    /** The seat a rider controls the vehicle from, or empty if the rig declares none. */
    public @NotNull Optional<RigSeat> driverSeat() {
        for (final RigSeat seat : this.seats) {
            if (seat.driver()) {
                return Optional.of(seat);
            }
        }
        return Optional.empty();
    }

    /** The seat called {@code seatName}, matched case-insensitively, or empty if there is none. */
    public @NotNull Optional<RigSeat> findSeat(@NotNull String seatName) {
        final String key = seatName.trim().toLowerCase(Locale.ROOT);
        for (final RigSeat seat : this.seats) {
            if (seat.name().equals(key)) {
                return Optional.of(seat);
            }
        }
        return Optional.empty();
    }

    @Override
    public @NotNull String toString() {
        return "Rig[" + this.name + " -> " + this.modelId + ", " + this.kind.key() + ", "
                + this.bones.size() + " bones, " + this.physicsBones.length + " simulated, "
                + this.seats.size() + " seats]";
    }

    /** Accumulates bones and validates the rig as a whole. */
    public static final class Builder {

        private final @NotNull String name;
        private final @NotNull String modelId;
        private final @NotNull RigBounds rigBounds;
        private final @NotNull ProfileBounds profileBounds;
        private final @NotNull List<RigBone> bones = new ArrayList<>();
        private final @NotNull Map<String, Integer> indexByName = new HashMap<>();
        private @NotNull ArmSwingAxis armSwingAxis = ArmSwingAxis.PITCH;
        private @NotNull ArmSwingAxis handSwingAxis = ArmSwingAxis.PITCH;

        /**
         * Seeded {@link RigKind#CREATURE}, which is the kind that gates nothing rather than a guess.
         *
         * <p>Not a configurable default: it is what a rig that says nothing about its kind has always
         * meant, so moving it would change the meaning of every file written before the key existed.
         */
        private @NotNull RigKind kind = RigKind.CREATURE;

        private @NotNull RigClips clips = RigClips.NONE;

        /**
         * Seeded {@link AuthoredGait#UNSTATED}, which is a rig that has said nothing about walking
         * rather than a rig that walks a particular way.
         */
        private @NotNull AuthoredGait gait = AuthoredGait.UNSTATED;

        private final @NotNull List<RigSeat> seats = new ArrayList<>();

        /**
         * Null until {@link #animationOwnership(AnimationOwnership)} is called, which is the rig saying
         * nothing rather than the rig asking for the default. See {@link Rig#animationOwnership()}.
         */
        private @Nullable AnimationOwnership animationOwnership;

        /**
         * The operator's seat limits, which only a builder that is given seats needs.
         *
         * <p>Null until {@link #seatBounds(SeatBounds)} supplies them, and {@link #seat(RigSeat)}
         * refuses rather than invents: there is no figure this class could default to that would not be
         * a tunable written as a literal, and a rig with no seats — which is almost all of them — must
         * not be made to carry bounds it has no use for. That is also why they are not a
         * {@link Rig#builder} parameter: every existing caller would have to pass one.
         */
        private @Nullable SeatBounds seatBounds;

        private Builder(
                @NotNull String name,
                @NotNull String modelId,
                @NotNull RigBounds rigBounds,
                @NotNull ProfileBounds profileBounds
        ) {
            if (name.isBlank()) {
                throw new IllegalArgumentException("A rig needs a name");
            }
            if (modelId.isBlank()) {
                throw new IllegalArgumentException("A rig needs a model id to point at");
            }
            this.name = name;
            this.modelId = modelId;
            this.rigBounds = rigBounds;
            this.profileBounds = profileBounds;
        }

        /**
         * Sets what this rig is for.
         *
         * <p>Only {@link RigKind#VEHICLE} may carry seats, and that is checked at {@link #build()}
         * rather than here, so a caller may set the kind and the seats in either order.
         */
        public @NotNull Builder kind(@NotNull RigKind kind) {
            this.kind = kind;
            return this;
        }

        /** Binds the model's own animation clips to locomotion states. */
        /**
         * Declares what this rig wants done with its own {@code animation-owned} bones, overriding the
         * server-wide policy.
         *
         * <p>Not calling this at all is <strong>not</strong> the same as passing
         * {@link AnimationOwnership#RENDERER}; see {@link Rig#animationOwnership()} for why the absence
         * of a statement has to stay representable.
         */
        public @NotNull Builder animationOwnership(@NotNull AnimationOwnership ownership) {
            this.animationOwnership = Objects.requireNonNull(ownership, "ownership");
            return this;
        }

        public @NotNull Builder clips(@NotNull RigClips clips) {
            this.clips = clips;
            return this;
        }

        /**
         * States what this rig says about walking.
         *
         * <p>Whether every bone it names exists is checked at {@link #build()} rather than here, so a
         * caller may set the gait and the bones in either order — the same arrangement {@link #kind(RigKind)}
         * and {@link #seat(RigSeat)} have, and necessary for the loader, which reads the top of a file
         * before it reads the bones.
         */
        public @NotNull Builder gait(@NotNull AuthoredGait gait) {
            this.gait = gait;
            return this;
        }

        /**
         * Supplies the ranges every seat is accepted within. Required before the first
         * {@link #seat(RigSeat)}.
         */
        public @NotNull Builder seatBounds(@NotNull SeatBounds bounds) {
            this.seatBounds = bounds;
            return this;
        }

        /**
         * Adds a seat, after the seats already added — the order riders are offered them in.
         *
         * @throws IllegalStateException    if no {@link #seatBounds(SeatBounds)} were supplied, which is
         *                                  a caller that has not said what this server permits rather
         *                                  than a bad seat
         * @throws IllegalArgumentException if the seat ceiling is reached, if the name duplicates one
         *                                  already added, if a second driver's seat is declared, or if an
         *                                  offset is outside the supplied bounds
         */
        public @NotNull Builder seat(@NotNull RigSeat seat) {
            final SeatBounds bounds = this.seatBounds;
            if (bounds == null) {
                throw new IllegalStateException(
                        "Rig '" + this.name + "' cannot accept the seat '" + seat.name()
                                + "' before seatBounds(...): how many seats and how far a rider may be"
                                + " offset are the operator's figures, and this class has none to assume.");
            }
            if (this.seats.size() >= bounds.maxSeats()) {
                throw new IllegalArgumentException(
                        "Rig '" + this.name + "' exceeds the " + bounds.maxSeats() + "-seat ceiling");
            }
            for (final RigSeat existing : this.seats) {
                if (existing.name().equals(seat.name())) {
                    throw new IllegalArgumentException(
                            "Rig '" + this.name + "' declares the seat '" + seat.name() + "' twice."
                                    + " Seat names are matched case-insensitively, so a consumer asking"
                                    + " for one would get whichever came first.");
                }
                if (existing.driver() && seat.driver()) {
                    throw new IllegalArgumentException(
                            "Rig '" + this.name + "': seats '" + existing.name() + "' and '"
                                    + seat.name() + "' both drive. A vehicle takes its input from one"
                                    + " rider, so the second would never be asked for any.");
                }
            }
            seat.requireWithin(bounds);
            this.seats.add(seat);
            return this;
        }

        /** Sets the authored local axis used for arm locomotion. */
        public @NotNull Builder armSwingAxis(@NotNull ArmSwingAxis axis) {
            this.armSwingAxis = axis;
            return this;
        }

        /** Sets the authored local axis used for hand stabilisation. */
        public @NotNull Builder handSwingAxis(@NotNull ArmSwingAxis axis) {
            this.handSwingAxis = axis;
            return this;
        }

        /** Adds a root bone with no physics — a hierarchy anchor for bones that do have some. */
        public @NotNull Builder root(@NotNull String boneName) {
            return bone(boneName, null, null);
        }

        /** Adds a root bone carrying {@code physics}. */
        public @NotNull Builder root(@NotNull String boneName, @NotNull PhysicsProfile physics) {
            return bone(boneName, null, physics);
        }

        /**
         * Adds a bone parented to {@code parentName}, which must already have been added.
         *
         * @param physics the bone's secondary motion, or {@code null} for a pass-through bone
         * @throws IllegalArgumentException if the name is a duplicate or the parent is unknown
         */
        public @NotNull Builder bone(
                @NotNull String boneName,
                @Nullable String parentName,
                @Nullable PhysicsProfile physics
        ) {
            return bone(boneName, parentName, physics, false);
        }

        /**
         * Adds a bone, saying whether a clip shipped inside the model already keyframes it.
         *
         * @param animationOwned see {@link RigBone#animationOwned()}. Legal together with
         *                       {@code physics}, and suspicious: the two write the same display. A rig
         *                       <em>file</em> that does both gets a warning; a programmatic caller is
         *                       assumed to know what its asset's clip touches
         * @throws IllegalArgumentException if the name is a duplicate or the parent is unknown
         */
        public @NotNull Builder bone(
                @NotNull String boneName,
                @Nullable String parentName,
                @Nullable PhysicsProfile physics,
                boolean animationOwned
        ) {
            final String key = normalise(boneName);
            if (this.indexByName.containsKey(key)) {
                throw new IllegalArgumentException(
                        "Rig '" + this.name + "' declares the bone '" + boneName + "' twice");
            }
            if (this.bones.size() >= this.rigBounds.maxBones()) {
                throw new IllegalArgumentException(
                        "Rig '" + this.name + "' exceeds the " + this.rigBounds.maxBones()
                                + "-bone ceiling");
            }

            final int parentIndex;
            if (parentName == null) {
                parentIndex = RigBone.NO_PARENT;
            } else {
                final Integer resolved = this.indexByName.get(normalise(parentName));
                if (resolved == null) {
                    throw new IllegalArgumentException(
                            "Rig '" + this.name + "': bone '" + boneName + "' is parented to '"
                                    + parentName + "', which has not been declared yet. Parents must be"
                                    + " added before their children.");
                }
                parentIndex = resolved;
            }

            this.indexByName.put(key, this.bones.size());
            this.bones.add(new RigBone(key, parentIndex, compile(physics), animationOwned));
            return this;
        }

        /**
         * Checks a bone's physics against the operator's ranges, then folds a cloth strip's collision
         * cone into a plain pitch clamp so the solver never runs a collision test. A strip hanging from
         * its pivot may not swing further inward than the angle whose chord equals its clearance; past a
         * short strip that approximation stops holding, which is the point at which a real collider
         * would be worth having.
         */
        private @Nullable PhysicsProfile compile(@Nullable PhysicsProfile physics) {
            if (physics == null) {
                return null;
            }
            physics.requireWithin(this.profileBounds);
            if (physics.kind() != PhysicsKind.CLOTH_STRIP || physics.collisionRadius() <= 0F) {
                return physics;
            }
            final float ceiling =
                    physics.collisionRadius() * this.profileBounds.collisionRadiusToRadians();
            return new PhysicsProfile(
                    physics.kind(), physics.stiffness(), physics.damping(), physics.lag(),
                    physics.gravity(), physics.mass(), physics.wind(), physics.collisionRadius(),
                    physics.reachX(), physics.reachY(), physics.reachZ(),
                    physics.limits().withPitchCeiling(ceiling));
        }

        /**
         * Validates and freezes the rig.
         *
         * @throws IllegalArgumentException if the rig has no bones, if it carries seats without being a
         *                                 {@link RigKind#VEHICLE}, or if its gait names a bone this rig
         *                                 does not declare
         */
        public @NotNull Rig build() {
            if (this.bones.isEmpty()) {
                throw new IllegalArgumentException("Rig '" + this.name + "' has no bones");
            }
            for (final Map.Entry<GaitRole, String> role : this.gait.roles().entrySet()) {
                if (!this.indexByName.containsKey(normalise(role.getValue()))) {
                    // Checked here rather than left to the binding layer because the failure is
                    // otherwise invisible until a model spawns: the binding resolves role names against
                    // the rig, so an undeclared bone is a role that silently never moves.
                    throw new IllegalArgumentException(
                            "Rig '" + this.name + "': the gait gives " + role.getKey() + " to bone '"
                                    + role.getValue() + "', which this rig does not declare. A gait role"
                                    + " names a bone of this rig, and a rig only declares the bones it"
                                    + " drives.");
                }
            }
            if (!this.seats.isEmpty() && !this.kind.permitsSeats()) {
                // Not silently dropped and not silently promoted to a vehicle. Either would make the
                // rig mean something the caller did not write, and one of the two means a vehicle that
                // loads with nobody able to board it.
                throw new IllegalArgumentException(
                        "Rig '" + this.name + "' is a " + this.kind.key() + " and declares "
                                + this.seats.size() + " seat(s). Only a " + RigKind.VEHICLE.key()
                                + " may: a seat is a place a rider sits on something that moves under"
                                + " them.");
            }
            return new Rig(this.name, this.modelId, this.kind, this.bones,
                    Collections.unmodifiableMap(this.indexByName), this.armSwingAxis,
                    this.handSwingAxis, this.seats, this.clips, this.gait,
                    this.animationOwnership);
        }
    }
}
