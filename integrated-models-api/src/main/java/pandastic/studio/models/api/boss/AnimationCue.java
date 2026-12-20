package pandastic.studio.models.api.boss;

import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.animation.PoseAnimation;
import pandastic.studio.models.api.model.Model;

/**
 * What plays a named animation on a boss, so an attack need not know how.
 *
 * <h2>Two methods, and the second one is a question rather than a promise</h2>
 * {@link #play} is the whole of what the engine needs in order to animate an attack. {@link #lengthTicks}
 * exists so that the day a cue <em>can</em> answer it, attack timing can follow the clip
 * <strong>without {@link BossAttack} moving</strong> — which is the entire reason this is an interface
 * instead of a direct {@code model.playAnimationOnce(...)} call at the one site that animates.
 *
 * <h2>Why an attack names its animation with a {@code String}</h2>
 * Not with an object from some animation framework: a type of theirs in {@link BossAttack}'s signature
 * would couple the two releases, and a string is what {@link Model#getAnimationNames()} and
 * {@code animations/*.yml} both already speak. If a richer handle ever ships, a consumer resolves it to a
 * name and nothing in {@link BossAttack} changes.
 *
 * <h2>The two vocabularies are different and a cue picks one</h2>
 * {@link Model#playAnimation(String)} names one of the <em>renderer's</em> clips, resolved inside the
 * {@code .bbmodel}. {@link Model#poseAnimationLengthTicks(String)} names an {@code animations/*.yml} file
 * this plugin loaded. They are separate namespaces on a model that may have both, and the name is the only
 * thing that says which — so a cue is where that choice is made once, rather than at every attack.
 *
 * <p>{@link #PLATFORM} is the renderer's, and in this build it is the only one: there is no published
 * operation that <em>plays</em> a pose animation yet, only ones that ask about it. A cue over the pose
 * vocabulary arrives with the stage that can play one, and is a new constant here rather than a change to
 * anything that reads this interface.
 *
 * <h2>Why the timing is still the engine's clock</h2>
 * A boss's telegraph and recovery are counted in ticks by {@link BossAttack}, and the animation is a
 * <em>presentation</em> of that clock rather than the clock itself. The honest consequence while
 * {@link #lengthTicks} answers {@link #UNKNOWN_LENGTH}: a clip longer than
 * {@code telegraphTicks + recoveryTicks} is cut off by whatever plays next, and the engine does not know it
 * happened.
 */
public interface AnimationCue {

    /**
     * No answer.
     *
     * <p>Deliberately the same figure {@link PoseAnimation#UNKNOWN_LENGTH_TICKS} is, so a caller holding
     * both cannot be looking at two different sentinels for one idea. Structure rather than tuning, in the
     * sense {@code RigBone.NO_PARENT} is: a negative tick count cannot be a duration, so the sign carries
     * "not known" with no second field.
     */
    long UNKNOWN_LENGTH = -1L;

    /**
     * Plays {@code animationName} on {@code model}.
     *
     * <p>Called on the thread that owns the boss's creature, from inside the boss's own step.
     *
     * @param model         the boss's model
     * @param animationName the clip, never blank — the engine skips the call for
     *                      {@link BossAttack#NO_ANIMATION}
     * @return whether anything was played; {@code false} means the model does not know the name
     */
    boolean play(@NotNull Model model, @NotNull String animationName);

    /**
     * How many ticks {@code animationName} occupies on {@code model}.
     *
     * <p>Defaulted to {@link #UNKNOWN_LENGTH} because a cue that cannot answer it is the common case and
     * because nothing in the engine's own timing depends on it today.
     *
     * @param model         the boss's model
     * @param animationName the clip
     * @return the duration in ticks, or {@link #UNKNOWN_LENGTH}
     */
    default long lengthTicks(@NotNull Model model, @NotNull String animationName) {
        return UNKNOWN_LENGTH;
    }

    /**
     * The renderer's own clips, played <strong>once</strong>.
     *
     * <p>{@link Model#playAnimationOnce(String)} and not {@link Model#playAnimation(String)}, and that is
     * not a preference: a clip that loops leaves a boss stuck mid-swing, with the engine's own clock long
     * since moved on and nothing anywhere to point at. The looping form is reachable through the
     * appearance vocabulary a consumer already has on {@link Boss}, for an idle pose that genuinely should
     * cycle — which is what {@link BossPhase#idleAnimation()} is played with.
     *
     * <p>Answers {@link #UNKNOWN_LENGTH}, because nothing in the renderer's vocabulary returns a duration.
     */
    @NotNull AnimationCue PLATFORM = new AnimationCue() {

        @Override
        public boolean play(@NotNull Model model, @NotNull String animationName) {
            return model.playAnimationOnce(animationName);
        }

        @Override
        public @NotNull String toString() {
            return "AnimationCue.PLATFORM";
        }
    };

    /**
     * The identity: plays nothing and says so.
     *
     * <p>For a boss whose attacks are timed by the engine and shown by something else entirely — a
     * consumer driving particles from {@link BossListener#onTelegraph}, say. A reference comparison
     * against it is how "this boss animates nothing" is asked, which is the shape this project uses
     * instead of a predicate computed from a term list.
     */
    @NotNull AnimationCue SILENT = new AnimationCue() {

        @Override
        public boolean play(@NotNull Model model, @NotNull String animationName) {
            return false;
        }

        @Override
        public @NotNull String toString() {
            return "AnimationCue.SILENT";
        }
    };
}
