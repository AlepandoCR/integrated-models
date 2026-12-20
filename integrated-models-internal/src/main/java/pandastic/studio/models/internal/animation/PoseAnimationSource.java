package pandastic.studio.models.internal.animation;

import org.jetbrains.annotations.NotNull;

/**
 * Where a bound model reads the two things it needs in order to play a hand-authored animation: what is
 * loaded, and how many of them it may run at once.
 *
 * <p>The sibling of {@code SimulationSettingsSource}, {@code ClipSettingsSource} and
 * {@code BindingSettingsSource}, and a source rather than a value for their reason: both answers are
 * hot-reloadable. An operator who writes an animation and runs {@code /imreload} expects the model that was
 * bound an hour ago to be able to play it, and a model handed a library captured at bind could not — so a
 * model holds this seam and asks it, never a {@link PoseAnimationLibrary} of its own.
 *
 * <h2>Two answers and not one, because they are read at different moments</h2>
 * {@link #library()} is read when a consumer calls {@code playPoseAnimation}, to turn a name into the
 * animation it denotes, and again by the two published readers that answer about a loaded <em>file</em>.
 * {@link #maxConcurrentAnimations()} is read by {@code AnimationHolder} on the same call, to decide whether
 * this model has room for it. Neither is read from a simulation step: the step drains instructions a
 * consumer already made, so nothing in this seam is on the hot path and nothing here owes the
 * once-per-step snapshot discipline the solver's source owes.
 *
 * <h2>No identity obligation, and that is worth stating rather than leaving to be discovered</h2>
 * Nothing compares either answer by identity, so this source does not inherit the hazard
 * {@code ModelRuntime.simulationSettings()} has to memoise against. A {@code PhysicsState} is sized and
 * stability-checked against its solver's step size, which is why "the very same solver" is the only safe
 * thing to keep a state for; a library is a lookup table and the ceiling is an {@code int}. A future
 * reader that <em>does</em> hold state derived from one of these owes the {@code assertSame} test the
 * solver's source owes.
 */
public interface PoseAnimationSource {

    /**
     * A source with nothing loaded.
     *
     * <p>What a model bound by a test or by a binder that was handed no library reads. The ceiling is zero
     * and is <strong>unreachable</strong> rather than chosen: a play is resolved against the library
     * first, an empty library denies every name, and nothing reaches the concurrency question at all. A
     * figure here that looked like a budget would be a tunable written as a literal, which this project
     * calls a defect; zero is the arithmetic statement that no slot exists.
     */
    @NotNull PoseAnimationSource NONE = new PoseAnimationSource() {

        @Override
        public @NotNull PoseAnimationLibrary library() {
            return PoseAnimationLibrary.EMPTY;
        }

        @Override
        public int maxConcurrentAnimations() {
            return 0;
        }

        @Override
        public @NotNull String toString() {
            return "PoseAnimationSource.NONE";
        }
    };

    /**
     * Every pose animation this server has loaded, right now.
     *
     * <p>Safe from any thread: the production implementation is one volatile read of an immutable
     * registry.
     *
     * @return the live library, never {@code null} and possibly {@link PoseAnimationLibrary#EMPTY}
     */
    @NotNull PoseAnimationLibrary library();

    /**
     * {@code animation.yml}'s {@code maxConcurrentAnimations}, right now.
     *
     * <p>Read on every {@code play} rather than captured, which is what makes lowering it on a reload
     * affect the <em>next</em> play and kill nothing already playing — the behaviour
     * {@code AnimationHolder} documents and the only one that does not stop a boss mid-swing because an
     * operator edited a budget.
     *
     * @return the per-model concurrency ceiling
     */
    int maxConcurrentAnimations();
}
