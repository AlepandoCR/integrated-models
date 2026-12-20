package pandastic.studio.models.internal.animation;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.animation.PoseAnimation;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.StringJoiner;

/**
 * What came out of reading one animation file: the animation, or nothing, and everything the loader
 * noticed on the way.
 *
 * <p>Mirrors {@link pandastic.studio.models.internal.rig.RigLoadResult}, including why the diagnostics are
 * part of the result rather than a side effect: an animation that loaded is only interesting until it looks
 * wrong, at which point the three warnings about segments shorter than an emission interval are the whole
 * explanation.
 *
 * <p>One behaviour is worth stating because it is the reason animations live in their own files at all:
 * <strong>an animation that fails to load is absent, and the rig still binds.</strong> That is only
 * possible because they are separate documents, and it is the same behaviour a rig among rigs already has.
 */
public final class PoseAnimationLoadResult {

    private final @Nullable PoseAnimation animation;
    private final @NotNull List<PoseAnimationDiagnostic> diagnostics;

    private PoseAnimationLoadResult(
            @Nullable PoseAnimation animation,
            @NotNull List<PoseAnimationDiagnostic> diagnostics
    ) {
        this.animation = animation;
        this.diagnostics = List.copyOf(diagnostics);
    }

    /** An animation that loaded, warnings and all. */
    @Contract(value = "_, _ -> new", pure = true)
    static @NotNull PoseAnimationLoadResult success(
            @NotNull PoseAnimation animation,
            @NotNull List<PoseAnimationDiagnostic> diagnostics
    ) {
        return new PoseAnimationLoadResult(animation, diagnostics);
    }

    /**
     * An animation that did not load. Its diagnostics carry at least one
     * {@link PoseAnimationDiagnostic.Severity#ERROR}.
     */
    @Contract(value = "_ -> new", pure = true)
    static @NotNull PoseAnimationLoadResult failure(
            @NotNull List<PoseAnimationDiagnostic> diagnostics
    ) {
        return new PoseAnimationLoadResult(null, diagnostics);
    }

    /** Whether an animation came out of this load. */
    public boolean isSuccess() {
        return this.animation != null;
    }

    /** The loaded animation, or empty if the file was too broken to build one. */
    public @NotNull Optional<PoseAnimation> animation() {
        return Optional.ofNullable(this.animation);
    }

    /**
     * The loaded animation, for a caller that treats a broken file as fatal — which a test does and a
     * server deliberately does not.
     *
     * @return the animation
     * @throws IllegalStateException if it failed to load, with every error in the message
     */
    public @NotNull PoseAnimation animationOrThrow() {
        if (this.animation == null) {
            final StringJoiner joined = new StringJoiner("; ");
            for (final PoseAnimationDiagnostic diagnostic
                    : diagnostics(PoseAnimationDiagnostic.Severity.ERROR)) {
                joined.add(diagnostic.format());
            }
            throw new IllegalStateException("The animation did not load: " + joined);
        }
        return this.animation;
    }

    /** Everything the loader noticed, in the order it noticed it. */
    public @NotNull List<PoseAnimationDiagnostic> diagnostics() {
        return this.diagnostics;
    }

    /** Everything the loader noticed at exactly {@code severity}. */
    public @NotNull List<PoseAnimationDiagnostic> diagnostics(
            @NotNull PoseAnimationDiagnostic.Severity severity
    ) {
        final List<PoseAnimationDiagnostic> filtered = new ArrayList<>();
        for (final PoseAnimationDiagnostic diagnostic : this.diagnostics) {
            if (diagnostic.severity() == severity) {
                filtered.add(diagnostic);
            }
        }
        return List.copyOf(filtered);
    }

    /** Whether the loader had anything to say about a file it nonetheless accepted. */
    public boolean hasWarnings() {
        return !diagnostics(PoseAnimationDiagnostic.Severity.WARNING).isEmpty();
    }

    /**
     * This result with {@code extra} appended to its diagnostics.
     *
     * <p>Exists because the checks that need a rig or the operator's emission rate run <em>after</em>
     * reading, and have to be re-run on every reload rather than frozen into the read — so they arrive as a
     * second batch rather than as part of the first. An error among them withdraws the animation, which is
     * the one case where a later check can change the outcome: a file naming a model its rig does not drive
     * is a file about a different model.
     *
     * @param extra the later diagnostics
     * @return a result carrying both batches, in order
     */
    @Contract(value = "_ -> new", pure = true)
    public @NotNull PoseAnimationLoadResult with(@NotNull List<PoseAnimationDiagnostic> extra) {
        if (extra.isEmpty()) {
            return this;
        }
        final List<PoseAnimationDiagnostic> combined =
                new ArrayList<>(this.diagnostics.size() + extra.size());
        combined.addAll(this.diagnostics);
        combined.addAll(extra);
        for (final PoseAnimationDiagnostic diagnostic : extra) {
            if (diagnostic.isError()) {
                return new PoseAnimationLoadResult(null, combined);
            }
        }
        return new PoseAnimationLoadResult(this.animation, combined);
    }

    @Override
    public @NotNull String toString() {
        return "PoseAnimationLoadResult["
                + (this.animation == null ? "failed" : this.animation.toString())
                + ", " + this.diagnostics.size() + " diagnostics]";
    }
}
