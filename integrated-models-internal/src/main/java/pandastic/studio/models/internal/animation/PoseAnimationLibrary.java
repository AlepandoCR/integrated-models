package pandastic.studio.models.internal.animation;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.animation.PoseAnimation;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Every pose animation this server loaded, by name — and therefore the object that can answer "how long is
 * it" and "does it exist at all".
 *
 * <h2>This is what makes the two published readers real</h2>
 * {@code Model.poseAnimationLengthTicks(String)} and {@code Model.isPoseAnimationLooping(String)} are
 * {@code default}s answering "unknown" on the root, because a component-API model has no rig and no
 * simulation and genuinely cannot carry one. The kinds that answer for real answer <em>from here</em>: the
 * facts are about a loaded <strong>file</strong> rather than about anything playing, which is exactly why
 * they could be delivered before the stage exists and why a boss profile's builder can refuse a typo and a
 * looping attack clip at bind whether or not anything can play one yet.
 *
 * <h2>Names are matched ignoring case and nothing else</h2>
 * Not the rig format's bone normalisation — that strips renderer tag prefixes, which is a fact about bone
 * identifiers in somebody else's asset and has no business deciding what an operator called a file. An
 * animation's name is this plugin's own identifier, so case-insensitive is as lenient as it gets.
 *
 * <p>Immutable and safe from any thread: a reload builds a new one and the holder swaps the reference, the
 * way a configuration snapshot is published. A consumer that captured an animation from the previous
 * library keeps driving it until it is re-fetched, which is the same contract {@code Model.getRig()}
 * already states.
 */
public final class PoseAnimationLibrary {

    /** The library of a server that has loaded nothing, which is what a runtime starts life holding. */
    public static final @NotNull PoseAnimationLibrary EMPTY =
            new PoseAnimationLibrary(Map.of());

    private final @NotNull Map<String, PoseAnimation> byName;

    /**
     * @param byName the animations, keyed by their own name <strong>already lower-cased</strong>. Copied,
     *               so the caller may keep mutating its map
     */
    public PoseAnimationLibrary(@NotNull Map<String, PoseAnimation> byName) {
        // A sorted copy rather than Map.copyOf, so that names() and any report built from it are stable
        // across runs: a HashMap's order depends on the hashes of whatever an operator happened to name
        // their files, which makes a diagnostic that lists them differ between two servers with one folder.
        final Map<String, PoseAnimation> sorted = new TreeMap<>(byName);
        this.byName = Collections.unmodifiableMap(new LinkedHashMap<>(sorted));
    }

    /**
     * The animation called {@code name}, or empty.
     *
     * @param name the name, in any case
     * @return the animation, or empty
     */
    @Contract(pure = true)
    public @NotNull Optional<PoseAnimation> get(@NotNull String name) {
        return Optional.ofNullable(find(name));
    }

    /**
     * How long the animation called {@code name} lasts, in ticks.
     *
     * <p>{@link PoseAnimation#UNKNOWN_LENGTH_TICKS} for a name nothing is loaded under, and at least one
     * for a name that is: the two questions have one answer and cannot disagree. This is the method the
     * published reader of the same name delegates to.
     *
     * @param name the name, in any case
     * @return the duration in ticks, or {@code -1}
     */
    @Contract(pure = true)
    public int lengthTicks(@NotNull String name) {
        final PoseAnimation animation = find(name);
        return animation == null ? PoseAnimation.UNKNOWN_LENGTH_TICKS : animation.durationTicks();
    }

    /**
     * Whether the animation called {@code name} declares {@code loop: true}.
     *
     * @param name the name, in any case
     * @return whether it loops; {@code false} for a name nothing is loaded under
     */
    @Contract(pure = true)
    public boolean isLooping(@NotNull String name) {
        final PoseAnimation animation = find(name);
        return animation != null && animation.isLooping();
    }

    /**
     * Whether anything is loaded under {@code name}.
     *
     * <p>Equivalent to {@code lengthTicks(name) >= 1} and kept beside it for a caller that is asking the
     * existence question outright; the length reader exists because the boss layer wanted one call to
     * answer both.
     *
     * @param name the name, in any case
     * @return whether it exists
     */
    @Contract(pure = true)
    public boolean contains(@NotNull String name) {
        return find(name) != null;
    }

    /**
     * Every loaded name, lower-cased, in a stable order.
     *
     * @return an unmodifiable set
     */
    @Contract(pure = true)
    public @NotNull Set<String> names() {
        return this.byName.keySet();
    }

    /** How many animations loaded. */
    public int size() {
        return this.byName.size();
    }

    /** Whether anything loaded at all. */
    public boolean isEmpty() {
        return this.byName.isEmpty();
    }

    @Override
    public @NotNull String toString() {
        return "PoseAnimationLibrary[" + this.byName.size() + " animation(s)]";
    }

    private @Nullable PoseAnimation find(@NotNull String name) {
        return this.byName.get(name.trim().toLowerCase(Locale.ROOT));
    }
}
