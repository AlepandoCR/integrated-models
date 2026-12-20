package pandastic.studio.models.internal.animation;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.animation.BlendMode;
import pandastic.studio.models.api.animation.Easing;
import pandastic.studio.models.api.animation.Keyframe;
import pandastic.studio.models.api.animation.PoseAnimation;
import pandastic.studio.models.api.animation.PoseChannel;
import pandastic.studio.models.api.animation.PoseTrack;
import pandastic.studio.models.api.locomotion.GaitRole;
import pandastic.studio.models.api.rig.AnimationOwnership;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.api.rig.RigBone;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalInt;
import java.util.StringJoiner;
import java.util.stream.Stream;

/**
 * Turns a YAML pose-animation file into a validated {@link PoseAnimation}, or into an explanation of why it
 * could not.
 *
 * <h2>The format</h2>
 * <pre>
 * name: slam                 # optional; defaults to the file's base name
 * rig: krampus               # REQUIRED - a bone name means nothing without a skeleton
 * model: krampus             # optional assertion; an error if it disagrees with the rig's
 *
 * duration: 44               # optional; defaults to the largest t, may only EXTEND it
 * loop: false                # default false
 * priority: 20               # default 0
 * blend-in-ticks: 3          # default from animation.yml
 * blend-out-ticks: 4         # default from animation.yml
 *
 * tracks:
 *   right_arm:
 *     blend: replace         # default add; governs the rotate channel ONLY
 *     rotate:                # degrees; unmentioned axes are ZERO
 *       - { t: 0,  pitch: 0 }
 *       - { t: 14, value: [78, 0, 0], ease: ease-out }
 *     scale:                 # a multiplier on the bind scale; unmentioned components are ONE
 *       - { t: 0, value: 1 }
 *       - { t: 6, x: 1.2, y: 1.2, z: 1.2, ease: ease-out }
 *     glow:                  # stepped
 *       - { t: 12, value: true }
 *     visible:               # stepped
 *       - { t: 0, value: false }
 *     tint:                  # stepped; '#rrggbb' or none. QUOTE the colour
 *       - { t: 25, value: "#ff5a2b" }
 * </pre>
 *
 * Keys are canonicalised the way the rig format canonicalises its own — lower-cased with {@code -} and
 * {@code _} stripped — so {@code blend-in-ticks}, {@code blend_in_ticks} and {@code blendInTicks} are one
 * key. Bone names under {@code tracks} are <strong>not</strong>: they go through
 * {@link Rig#normalise(String)}, which keeps separators, because a bone name has to match a bone in a model
 * this plugin does not own.
 *
 * <h2>There is no reference constant here, unlike {@code RigLoader.EXAMPLE}</h2>
 * The rig loader carries a complete commented file as a constant because nothing in the repository is a
 * reference rig. This format has two, in {@code animations/}, and both are loaded by
 * {@code ShippedAnimationsTest} through this loader and asserted clean — so a third copy here would be the
 * one that drifts, which is precisely what that constant exists to prevent.
 *
 * <h2>Reading and checking are two operations, deliberately</h2>
 * {@link #loadText}, {@link #loadSection} and {@link #loadFile} are a pure function of the text and the
 * ceilings. {@link #check} is everything that depends on the operator's emission rate or on another
 * document — the rig — and it is separate because those have to be re-evaluated on <strong>every
 * reload</strong> rather than frozen into the animation at load. A caller that has both runs one then the
 * other and combines them with {@link PoseAnimationLoadResult#with(List)}; {@link #load} does exactly that
 * and is what a runtime wants.
 *
 * <h2>What it checks</h2>
 * Errors, in the reader: no {@code rig}, no {@code tracks}, a track with no channel, a channel with no
 * keyframes, a keyframe with no {@code t}, a fractional or negative {@code t}, two keyframes at one
 * {@code t}, keyframes out of ascending order, an unknown easing or blend mode, a {@code duration} below
 * the last keyframe, a scale component at or below zero, a {@code tint} that is neither {@code none} nor
 * {@code #rrggbb}, a {@code glow}/{@code visible} that is not a boolean, and a stepped-transition rate past
 * the operator's ceiling.
 *
 * <p>Warnings, split between the reader and {@link #check}: an unknown key, a repeated key, an
 * {@code ease} on a stepped channel, a {@code replace} with no rotate channel, a segment shorter than one
 * emission interval, a rotation of 180 degrees or more per emission, a one-shot with no blend-out whose
 * tail is not neutral or any of whose tracks is {@code replace}, two ramps longer than the duration, a
 * track naming a bone the rig does not declare, a track on an {@code animation-owned} bone while the policy
 * in force is {@code renderer}, and a rotation on a bone the gait drives.
 *
 * <p>Nothing here logs and nothing throws per problem: every complaint is collected into the
 * {@link PoseAnimationLoadResult} so that one bad keyframe cannot hide the next nine and so the whole
 * loader is testable as a plain function. The single exception is a caller that supplies no source name,
 * which is a programming error rather than a file problem.
 */
public final class PoseAnimationLoader {

    /**
     * The turn, in degrees, at or above which a bone interpolates the other way round.
     *
     * <p>A <strong>mathematical fact</strong> about the client rather than a tunable: a bone transform
     * interpolates as a quaternion along the shortest path, so half a turn or more between two packets is
     * visibly a turn in the opposite direction. The rig format already carries this bound in a rigger's own
     * words for a propeller.
     */
    private static final float HALF_TURN_DEGREES = 180F;

    /** The file extension an animation is written in, which {@link #loadDirectory} lists by. */
    public static final @NotNull String EXTENSION = ".yml";

    private PoseAnimationLoader() {
    }

    /**
     * Reads an animation from a YAML document held in memory.
     *
     * @param source       where the text came from, used only to make diagnostics actionable
     * @param yaml         the document
     * @param settings     the ceilings and blend defaults this read is performed against
     * @return the animation, or the diagnostics explaining why there is none
     */
    public static @NotNull PoseAnimationLoadResult loadText(
            @NotNull String source,
            @NotNull String yaml,
            @NotNull AnimationLoadSettings settings
    ) {
        requireSource(source);
        final YamlConfiguration configuration = new YamlConfiguration();
        try {
            // loadFromString rather than YamlConfiguration.loadConfiguration, for RigLoader's reason: the
            // latter swallows a parse failure, logs it through Bukkit's own logger and hands back a blank
            // configuration - which would surface here as "has no rig key" instead of "line 7 is not YAML".
            configuration.loadFromString(yaml);
        } catch (final InvalidConfigurationException invalid) {
            return PoseAnimationLoadResult.failure(List.of(PoseAnimationDiagnostic.error(
                    source, null, "is not readable YAML: " + rootCause(invalid))));
        }
        return loadSection(source, configuration, settings);
    }

    /**
     * Reads an animation from an already-parsed configuration.
     *
     * @param source   where the configuration came from, used only in diagnostics
     * @param section  the section holding {@code rig} and {@code tracks}
     * @param settings the ceilings and blend defaults this read is performed against
     * @return the animation, or the diagnostics explaining why there is none
     */
    public static @NotNull PoseAnimationLoadResult loadSection(
            @NotNull String source,
            @NotNull ConfigurationSection section,
            @NotNull AnimationLoadSettings settings
    ) {
        requireSource(source);
        return new PoseAnimationFileReader(source, fallbackName(source), settings).read(section);
    }

    /**
     * Reads an animation from a file, naming it in diagnostics by its file name.
     *
     * <p>An unreadable file is an error like any other rather than a thrown {@link IOException}: a caller
     * walking a directory of animations wants to report the one that failed and load the rest.
     *
     * @param file     the file
     * @param settings the ceilings and blend defaults this read is performed against
     * @return the animation, or the diagnostics explaining why there is none
     */
    public static @NotNull PoseAnimationLoadResult loadFile(
            @NotNull Path file,
            @NotNull AnimationLoadSettings settings
    ) {
        final String source =
                file.getFileName() == null ? file.toString() : file.getFileName().toString();
        final String yaml;
        try {
            yaml = Files.readString(file, StandardCharsets.UTF_8);
        } catch (final IOException unreadable) {
            return PoseAnimationLoadResult.failure(List.of(PoseAnimationDiagnostic.error(
                    source, null, "could not be read: " + rootCause(unreadable))));
        }
        return loadText(source, yaml, settings);
    }

    /**
     * Reads a file and then runs the checks that depend on configuration and on the rig.
     *
     * @param file     the file
     * @param settings the ceilings and blend defaults this read is performed against
     * @param context  the emission rate, the rig and the ownership policy in force
     * @return the animation and every diagnostic from both halves
     */
    public static @NotNull PoseAnimationLoadResult load(
            @NotNull Path file,
            @NotNull AnimationLoadSettings settings,
            @NotNull AnimationCheckContext context
    ) {
        final PoseAnimationLoadResult read = loadFile(file, settings);
        final PoseAnimation animation = read.animation().orElse(null);
        if (animation == null) {
            return read;
        }
        final String source =
                file.getFileName() == null ? file.toString() : file.getFileName().toString();
        return read.with(check(source, animation, context));
    }

    /**
     * The checks that are not facts about the file: the emission rate's, and the rig's.
     *
     * <p>Separate from reading so that they are re-run on every reload; see {@link AnimationCheckContext}.
     * They take an animation that has already been built, so everything here is a question about a valid
     * document rather than about whether it is one — with the single exception of a model assertion that
     * disagrees with the rig's, which is an error because the file is then about a different model.
     *
     * @param source    the file name, which every diagnostic quotes
     * @param animation the animation that was read
     * @param context   the emission rate, the rig and the ownership policy in force
     * @return the diagnostics, in the order they were found
     */
    public static @NotNull List<PoseAnimationDiagnostic> check(
            @NotNull String source,
            @NotNull PoseAnimation animation,
            @NotNull AnimationCheckContext context
    ) {
        requireSource(source);
        final List<PoseAnimationDiagnostic> found = new ArrayList<>();
        final int interval = context.emissionIntervalTicks();

        for (final PoseTrack track : animation.tracks()) {
            checkSegments(source, track, interval, context.emissionHz(), found);
            checkHandOff(source, animation, track, found);
        }
        checkRamps(source, animation, found);

        final Rig rig = context.rig();
        if (rig == null) {
            return List.copyOf(found);
        }
        checkAgainstRig(source, animation, rig, context.animationOwnership(), found);
        return List.copyOf(found);
    }

    /**
     * Every animation under {@code directory}, by name, with every diagnostic any of them produced.
     *
     * <p>A failure costs that animation and nothing else, which is the behaviour animations live in their
     * own files for: an animation that does not load is <em>absent</em>, and the rig still binds.
     *
     * <p>The rig for each animation is looked up by the name the file declares, from whatever the caller
     * has loaded. An animation naming a rig nobody loaded is <strong>not</strong> an error — animations are
     * readable long before the renderer has its assets, and a server with a model pack uninstalled would
     * otherwise refuse every animation written against it — so the rig-dependent checks are simply skipped
     * and the animation still loads.
     *
     * @param directory          the folder to list
     * @param settings           the ceilings and blend defaults every file is read against
     * @param emissionHz         the pose emission rate, from {@code render.yml}
     * @param rigsByName         the rigs this server has loaded, keyed by {@link Rig#normalise(String)} of
     *                           the rig's own name — which is exactly how the runtime's own rig registry
     *                           is keyed, so a caller hands that map in rather than re-keying it. Using the
     *                           rig's normalisation rather than a plain lower-case is what keeps the two
     *                           sides agreeing about a rig whose name carries a renderer tag prefix
     * @param configuredOwnership the server-wide policy, which a rig overrides if it declares one
     * @return the library, and every diagnostic
     */
    public static @NotNull Directory loadDirectory(
            @NotNull Path directory,
            @NotNull AnimationLoadSettings settings,
            int emissionHz,
            @NotNull Map<String, Rig> rigsByName,
            @NotNull AnimationOwnership configuredOwnership
    ) {
        final List<PoseAnimationDiagnostic> diagnostics = new ArrayList<>();
        final List<Path> files = new ArrayList<>();
        try (Stream<Path> listing = Files.list(directory)) {
            listing.filter(file -> file.getFileName() != null
                            && file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(EXTENSION))
                    .sorted()
                    .forEach(files::add);
        } catch (final IOException unreadable) {
            return new Directory(PoseAnimationLibrary.EMPTY, List.of(PoseAnimationDiagnostic.error(
                    directory.toString(), null, "could not be listed: " + rootCause(unreadable))));
        }

        final Map<String, PoseAnimation> loaded = new HashMap<>();
        for (final Path file : files) {
            final PoseAnimationLoadResult read = loadFile(file, settings);
            diagnostics.addAll(read.diagnostics());
            final PoseAnimation animation = read.animation().orElse(null);
            if (animation == null) {
                continue;
            }
            final String name = file.getFileName() == null
                    ? file.toString() : file.getFileName().toString();
            final Rig rig = rigsByName.get(Rig.normalise(animation.rigName()));
            final List<PoseAnimationDiagnostic> checked = check(name, animation,
                    new AnimationCheckContext(emissionHz, rig,
                            rig == null ? configuredOwnership
                                    : rig.animationOwnershipOr(configuredOwnership)));
            diagnostics.addAll(checked);
            boolean refused = false;
            for (final PoseAnimationDiagnostic diagnostic : checked) {
                refused |= diagnostic.isError();
            }
            if (refused) {
                continue;
            }
            final PoseAnimation previous =
                    loaded.put(animation.getName().toLowerCase(Locale.ROOT), animation);
            if (previous != null) {
                // Reported rather than silently last-one-wins: two files claiming one name is a rename
                // somebody forgot to finish, and a consumer playing that name would get whichever the
                // directory listing happened to reach second.
                diagnostics.add(PoseAnimationDiagnostic.warning(name, null,
                        "declares the animation name '" + animation.getName() + "', which another file in"
                                + " this folder already declared; this one replaces it. Animation names"
                                + " are matched ignoring case."));
            }
        }
        return new Directory(new PoseAnimationLibrary(loaded), List.copyOf(diagnostics));
    }

    /**
     * What one pass over {@code animations/} produced.
     *
     * @param library     every animation that loaded, by name
     * @param diagnostics everything the loader noticed, across every file, in file order
     */
    public record Directory(
            @NotNull PoseAnimationLibrary library,
            @NotNull List<PoseAnimationDiagnostic> diagnostics
    ) {
    }

    // ------------------------------------------------------------------------------------------
    // The rate-dependent checks
    // ------------------------------------------------------------------------------------------

    /**
     * Two bounds an author has to respect, both derived from the emission rate and neither visible in the
     * file.
     *
     * <ul>
     *   <li><strong>A segment shorter than one emission interval is a snap.</strong> It is sampled at most
     *       once, so it reaches the client as a step whatever its easing says. {@link Easing#STEP} is
     *       exempt, because a file that says "snap" is not surprised by one.</li>
     *   <li><strong>A rotation of half a turn or more per emission turns the other way.</strong> Checked on
     *       the <em>sum of the three per-axis deltas</em>, which is sufficient rather than merely
     *       indicative: the angular metric on SO(3) is bi-invariant, so the geodesic distance between two
     *       composed rotations is at most the sum of the per-axis distances. A file that passes the sum
     *       check cannot violate the real bound.</li>
     * </ul>
     */
    private static void checkSegments(
            @NotNull String source,
            @NotNull PoseTrack track,
            int interval,
            int emissionHz,
            @NotNull List<PoseAnimationDiagnostic> found
    ) {
        for (final Map.Entry<PoseChannel, List<Keyframe>> entry : track.channels().entrySet()) {
            final PoseChannel channel = entry.getKey();
            if (channel.isStepped()) {
                continue;
            }
            final String where = "track '" + track.boneName() + "', channel '" + channel.key() + "'";
            final List<Keyframe> keyframes = entry.getValue();
            for (int index = 1; index < keyframes.size(); index++) {
                final Keyframe from = keyframes.get(index - 1);
                final Keyframe to = keyframes.get(index);
                final int span = to.tick() - from.tick();
                if (to.easing() != Easing.STEP && span < interval) {
                    found.add(PoseAnimationDiagnostic.warning(source, where,
                            "the segment from t=" + from.tick() + " to t=" + to.tick() + " is " + span
                                    + " tick(s) long, shorter than the " + interval
                                    + "-tick emission interval at " + emissionHz + " Hz, so it is sampled"
                                    + " at most once and reaches the client as a snap. Either lengthen it"
                                    + " or write `ease: step`, which says so."));
                }
                if (channel != PoseChannel.ROTATE
                        || !(from instanceof Keyframe.Vector start)
                        || !(to instanceof Keyframe.Vector end)) {
                    continue;
                }
                final float summed = Math.abs(end.x() - start.x())
                        + Math.abs(end.y() - start.y())
                        + Math.abs(end.z() - start.z());
                final float perEmission = span == 0 ? summed : summed / span * interval;
                if (perEmission >= HALF_TURN_DEGREES) {
                    found.add(PoseAnimationDiagnostic.warning(source, where,
                            "the segment from t=" + from.tick() + " to t=" + to.tick() + " turns "
                                    + summed + " degrees, which is " + perEmission + " degrees per "
                                    + interval + "-tick emission. A bone transform interpolates as a"
                                    + " quaternion along the shortest path, so anything at or above "
                                    + HALF_TURN_DEGREES + " degrees per emission visibly turns the other"
                                    + " way."));
                }
            }
        }
    }

    /**
     * Whether a one-shot hands the bone back continuously when it is retired.
     *
     * <p>Only asked of an animation with <strong>no blend-out at all</strong>, because the ramp is what
     * makes the hand-off continuous and it is applied to a one-shot's own tail as well as to an early stop.
     * The two cases are asymmetric: a {@link BlendMode#REPLACE} track snaps whatever its last keyframe says,
     * because what it hands back to is the base pose and the gait is not at zero; an {@link BlendMode#ADD}
     * track only snaps if its own tail is away from the channel's neutral value.
     */
    private static void checkHandOff(
            @NotNull String source,
            @NotNull PoseAnimation animation,
            @NotNull PoseTrack track,
            @NotNull List<PoseAnimationDiagnostic> found
    ) {
        if (animation.isLooping() || animation.blendOutTicks() > 0) {
            return;
        }
        final List<Keyframe> rotate = track.channel(PoseChannel.ROTATE);
        if (rotate == null) {
            return;
        }
        final String where = "track '" + track.boneName() + "'";
        if (track.blend() == BlendMode.REPLACE) {
            found.add(PoseAnimationDiagnostic.warning(source, where,
                    "is `blend: replace`, does not loop, and has no blend-out. When it is retired the bone"
                            + " snaps from its last keyframe back to whatever the gait and the physics say."
                            + " Give it blend-out-ticks, or loop it."));
            return;
        }
        if (!(rotate.getLast() instanceof Keyframe.Vector last)) {
            return;
        }
        if (last.x() != 0F || last.y() != 0F || last.z() != 0F) {
            found.add(PoseAnimationDiagnostic.warning(source, where,
                    "ends with the bone " + last.x() + "/" + last.y() + "/" + last.z() + " degrees from"
                            + " rest, does not loop, and has no blend-out, so it snaps when it is retired."
                            + " Add a final keyframe at zero, or give it blend-out-ticks."));
        }
    }

    /** Whether the two ramps leave any of the animation playing at the amplitude it was authored at. */
    private static void checkRamps(
            @NotNull String source,
            @NotNull PoseAnimation animation,
            @NotNull List<PoseAnimationDiagnostic> found
    ) {
        final int ramps = animation.blendInTicks() + animation.blendOutTicks();
        if (ramps <= animation.durationTicks()) {
            return;
        }
        found.add(PoseAnimationDiagnostic.warning(source, null,
                "blends in over " + animation.blendInTicks() + " ticks and out over "
                        + animation.blendOutTicks() + ", which is more than its "
                        + animation.durationTicks() + "-tick duration: the two ramps overlap and the"
                        + " animation never reaches full weight, so nothing in it ever plays at the"
                        + " amplitude it was authored at."));
    }

    // ------------------------------------------------------------------------------------------
    // The rig-dependent checks
    // ------------------------------------------------------------------------------------------

    /** Everything that needs the skeleton: the model assertion, the bones, the ownership and the gait. */
    private static void checkAgainstRig(
            @NotNull String source,
            @NotNull PoseAnimation animation,
            @NotNull Rig rig,
            @NotNull AnimationOwnership ownership,
            @NotNull List<PoseAnimationDiagnostic> found
    ) {
        final String declaredModel = animation.modelId();
        if (declaredModel != null && !declaredModel.equalsIgnoreCase(rig.getModelId())) {
            // The one check here that is an ERROR: the file asserts it is written for a model, and the rig
            // says that rig drives another. One of the two names is wrong and nothing can tell which, so
            // loading it would animate a model nobody wrote this for.
            found.add(PoseAnimationDiagnostic.error(source, null,
                    "names model '" + declaredModel + "' but rig '" + rig.getName() + "' drives '"
                            + rig.getModelId() + "'. Correct whichever of the two is wrong, or drop the"
                            + " 'model' key - it is an assertion, and the rig is what names the model."));
            return;
        }

        final Map<String, String> gaitBones = gaitBonesOf(rig);
        for (final PoseTrack track : animation.tracks()) {
            final String where = "track '" + track.boneName() + "'";
            final OptionalInt index = rig.indexOf(track.boneName());
            if (index.isEmpty()) {
                // Dropped rather than fatal, which is the rig loader's own rule for a seat naming a bone: a
                // typo in one of twelve tracks must not cost the other eleven. It is reported on every load
                // and every reload, so it cannot decay into silence.
                found.add(PoseAnimationDiagnostic.warning(source, where,
                        "names a bone rig '" + rig.getName() + "' does not declare, so nothing this track"
                                + " says can reach the renderer; the track is dropped. The rig declares: "
                                + boneNames(rig) + "."));
                continue;
            }
            final RigBone bone = rig.bone(index.getAsInt());
            if (bone.animationOwned() && ownership == AnimationOwnership.RENDERER) {
                // The one thing a user of this feature trips over, and it is invisible from the animation
                // file: six of the twelve rigs shipped with this plugin mark nearly every bone
                // animation-owned, and none of them declares a policy, so they all follow render.yml - whose
                // shipped default is `renderer`.
                found.add(PoseAnimationDiagnostic.warning(source, where,
                        "names a bone the rig marks 'animation-owned', and the policy in force is '"
                                + AnimationOwnership.RENDERER.key() + "', so the bone is never written by"
                                + " this plugin: everything this track computes is discarded. Set"
                                + " `animation-ownership: " + AnimationOwnership.COMPOSE.key()
                                + "` in the rig, or clear the flag on this bone."));
            }

            final String role = gaitBones.get(track.boneKey());
            if (role == null || !track.rotates()) {
                continue;
            }
            // Stated for every such track rather than guessed at, because the loader cannot tell an overlay
            // from a pose and the author can. Both answers are legitimate and the failure of each is silent:
            // an `add` that meant a pose reads as the gait being wrong, and a `replace` that meant an
            // overlay reads as the limb stopping.
            if (track.blend() == BlendMode.ADD) {
                found.add(PoseAnimationDiagnostic.warning(source, where,
                        "rotates '" + track.boneName() + "', which the gait drives as '" + role
                                + "'. With `blend: add` your angle is an OFFSET from whatever the stride is"
                                + " doing - correct for an overlay such as a breath or a flinch, wrong if"
                                + " the pose is meant to be the one you drew. Say `blend: replace` for"
                                + " that."));
            } else if (animation.isLooping()) {
                found.add(PoseAnimationDiagnostic.warning(source, where,
                        "is a looping `blend: replace` on '" + track.boneName() + "', which the gait drives"
                                + " as '" + role + "'. For as long as this plays, that limb stops"
                                + " walking."));
            }
        }
    }

    /**
     * The bones this rig's gait drives, keyed the way a track is, valued by the role's own name.
     *
     * <p>Read from the rig's stated {@code gait.roles} table and from <strong>nothing else</strong>. A rig
     * with a gait and no role table is driven by the conventional limb names, and this deliberately does
     * not reproduce that convention: a second copy of it here could drift from the engine's silently, and a
     * wrong "the gait drives this bone" is worse than no answer. Such a rig therefore gets the honest
     * nothing.
     */
    private static @NotNull Map<String, String> gaitBonesOf(@NotNull Rig rig) {
        if (!rig.gait().isEnabled() || !rig.gait().statesRoles()) {
            return Map.of();
        }
        final Map<GaitRole, String> roles = rig.gait().roles();
        final Map<String, String> byBone = HashMap.newHashMap(roles.size());
        for (final Map.Entry<GaitRole, String> entry : roles.entrySet()) {
            byBone.put(Rig.normalise(entry.getValue().trim()), entry.getKey().key());
        }
        return byBone;
    }

    /** Every bone the rig declares, for a message an author can compare their track names against. */
    private static @NotNull String boneNames(@NotNull Rig rig) {
        final StringJoiner joined = new StringJoiner(", ");
        for (final RigBone bone : rig.getBones()) {
            joined.add(bone.name());
        }
        return joined.toString();
    }

    // ------------------------------------------------------------------------------------------
    // Primitives
    // ------------------------------------------------------------------------------------------

    private static void requireSource(@NotNull String source) {
        if (source.isBlank()) {
            throw new IllegalArgumentException("An animation load needs a source name: every diagnostic"
                    + " has to say which file it is about");
        }
    }

    /** An animation name derived from the file name, for a file that does not name itself. */
    static @NotNull String fallbackName(@NotNull String source) {
        String base = source.trim();
        final int separator = Math.max(base.lastIndexOf('/'), base.lastIndexOf('\\'));
        if (separator >= 0) {
            base = base.substring(separator + 1);
        }
        final int dot = base.lastIndexOf('.');
        if (dot > 0) {
            base = base.substring(0, dot);
        }
        // PoseAnimation.Builder refuses a blank name, so this last resort has to be non-blank.
        return base.isBlank() ? "unnamed" : base;
    }

    /** The innermost message of a wrapped failure, which is the only part that names a line number. */
    private static @NotNull String rootCause(@NotNull Throwable thrown) {
        Throwable cursor = thrown;
        while (cursor.getCause() != null && cursor.getCause() != cursor) {
            cursor = cursor.getCause();
        }
        final String message = cursor.getMessage();
        return message == null || message.isBlank() ? cursor.getClass().getSimpleName() : message;
    }
}
