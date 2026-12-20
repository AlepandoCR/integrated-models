package pandastic.studio.models.internal.animation;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * One thing the pose-animation loader has to say about a file it read.
 *
 * <p>The same shape, and for the same two reasons, as
 * {@link pandastic.studio.models.internal.rig.RigDiagnostic}: a file is authored by a human, so one bad
 * keyframe must not hide the next nine — which means the loader has to keep going past a problem, and a
 * thrown exception cannot — and a loader that logs needs a plugin, a logger and a server to be tested at
 * all, whereas one that returns its complaints as data can be tested as a function.
 *
 * <h2>The locus is {@code where} rather than a bone</h2>
 * A rig's problems are all about a bone, so that diagnostic names one. An animation's problems are about a
 * <em>track</em>, a <em>channel</em> of a track, or a <em>keyframe</em> of a channel, and the useful
 * message says which of the three — {@code track 'right_arm', channel 'rotate', keyframe 3}. One field
 * carrying that whole phrase beats three nullable ones, because every reader of it is building a sentence.
 *
 * @param severity whether the animation survived this problem
 * @param source   the file the problem was found in, for a message that can be acted on
 * @param where    what in the file is at fault, as a phrase, or {@code null} for a whole-file problem
 * @param message  what is wrong, and what the loader did about it
 */
public record PoseAnimationDiagnostic(
        @NotNull Severity severity,
        @NotNull String source,
        @Nullable String where,
        @NotNull String message
) {

    /** How badly a problem hurt. */
    public enum Severity {

        /**
         * The animation loaded, with something dropped, defaulted or merely surprising. The author should
         * still hear about it: a value that was silently ignored is a value the author believes is in
         * effect, and half the warnings here are about a file that is correct and will not look the way it
         * reads.
         */
        WARNING,

        /**
         * The animation did not load. Reserved for a file that means nothing until it is fixed — no rig,
         * no track, a channel with no keyframes, a keyframe with no tick, an unknown easing, a duration
         * below the last keyframe.
         */
        ERROR
    }

    public PoseAnimationDiagnostic {
        if (source.isBlank()) {
            throw new IllegalArgumentException("A diagnostic has to name the file it came from");
        }
        if (message.isBlank()) {
            throw new IllegalArgumentException("A diagnostic has to say something");
        }
    }

    /** A problem the animation survived. */
    @Contract(value = "_, _, _ -> new", pure = true)
    public static @NotNull PoseAnimationDiagnostic warning(
            @NotNull String source,
            @Nullable String where,
            @NotNull String message
    ) {
        return new PoseAnimationDiagnostic(Severity.WARNING, source, where, message);
    }

    /** A problem that cost the animation. */
    @Contract(value = "_, _, _ -> new", pure = true)
    public static @NotNull PoseAnimationDiagnostic error(
            @NotNull String source,
            @Nullable String where,
            @NotNull String message
    ) {
        return new PoseAnimationDiagnostic(Severity.ERROR, source, where, message);
    }

    /** Whether this one is why the animation failed to load. */
    public boolean isError() {
        return this.severity == Severity.ERROR;
    }

    /** One line naming the severity, the file and the locus, ready to log or print. */
    public @NotNull String format() {
        final String locus = this.where == null ? ": " : ": " + this.where + ": ";
        return "[" + this.severity + "] " + this.source + locus + this.message;
    }

    @Override
    public @NotNull String toString() {
        return format();
    }
}
