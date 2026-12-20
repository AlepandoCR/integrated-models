package pandastic.studio.models.internal.render;

import org.jetbrains.annotations.NotNull;

import java.util.Objects;
import pandastic.studio.models.api.rig.AnimationOwnership;
import pandastic.studio.models.api.render.EmissionCadence;

/**
 * Everything the render layer reads out of configuration, as one immutable snapshot.
 *
 * <h2>Why a snapshot rather than a setting per call site</h2>
 * The emission path reads these values once per simulation step, and a step that read the configuration
 * reference several times could straddle a reload and mix old values with new ones. For the dirty
 * epsilon that is not a cosmetic inconsistency: {@link BoneDirtyTracker} resolves "my parent was
 * admitted, so my absolute transform changed" in a single ascending pass, so a pass whose first bones
 * were judged against one threshold and whose last bones were judged against another can admit a parent
 * and reject its child — which is the one combination the propagation exists to make impossible.
 * Reading one snapshot and using it for the whole pass removes the window instead of narrowing it.
 *
 * <p>Every field is deliberately operator-facing. None has a default here: a default would be the
 * hardcoded value this type exists to remove, and a render layer that silently fell back to one would
 * hide a missing configuration key behind a model that merely looks slightly wrong. That is also why
 * adding a field to this record is a compile error at every construction site rather than a quietly
 * inherited value, and why it is left that way.
 *
 * @param dirtyEpsilonRadians     angular change below which a bone counts as unmoved. This is the
 *                                bandwidth lever: at zero every bone whose angles differ at all is
 *                                re-emitted, and a value far above the motion in a rig emits nothing
 *                                after the first pass. It belongs in configuration because the right
 *                                figure is a function of how large the models are and how close players
 *                                get to them — the displacement a given angle produces scales with the
 *                                bone's lever arm, so a threshold invisible on a player-sized model is
 *                                a visible stutter on a thirty-block one
 * @param diagnosticBoneNameLimit how many model bone names a bind failure lists before it summarises the
 *                                rest. Operator-facing because it trades a log an operator can read
 *                                against a log that names the bone they are looking for: a console with
 *                                a short scrollback wants a handful, and somebody debugging a 256-bone
 *                                model against a file wants all of them
 * @param animationOwnership      what the emission path does with a bone one of the model's own clips
 *                                already keyframes. Operator-facing because the three answers are
 *                                different trade-offs rather than degrees of one, and which is wanted
 *                                depends on the models installed — see {@link AnimationOwnership},
 *                                which documents the two-writer defect this setting resolves. Note it is
 *                                the <em>server-wide</em> answer: a rig may declare its own, and the
 *                                emission path resolves the two through
 *                                {@code Rig#animationOwnershipOr}
 * @param viewerCadence           how often a <em>per-viewer</em> bone hold reaches one player, and with
 *                                what interpolation window. A second cadence rather than a reuse of the
 *                                pose cadence because the two are paid for differently: the pose
 *                                cadence costs one packet per model, this one costs one per <em>viewer
 *                                per model</em>, so an operator with forty players round a shopkeeper
 *                                may want it slower without slowing anything else down. Built against
 *                                the pose emission rate rather than the loop rate — a per-viewer pass
 *                                happens inside a pose emission and nowhere else, so the pose rate is
 *                                what its interval is counted in, and {@code EmissionCadence}'s own
 *                                clean-multiple rule then means the two never drift apart. Its window
 *                                covers its own interval, which is the whole protocol argument restated
 *                                one level down
 */
public record RenderSettings(
        float dirtyEpsilonRadians,
        int diagnosticBoneNameLimit,
        @NotNull AnimationOwnership animationOwnership,
        @NotNull EmissionCadence viewerCadence
) {

    public RenderSettings {
        Objects.requireNonNull(animationOwnership, "animationOwnership");
        Objects.requireNonNull(viewerCadence, "viewerCadence");
        if (!Float.isFinite(dirtyEpsilonRadians) || dirtyEpsilonRadians < 0F) {
            // Zero is legitimate and documented — it means "emit every change" — but a negative or NaN
            // threshold makes every comparison in the tracker answer "unchanged", so a model would
            // freeze after its first emission with nothing in the log.
            throw new IllegalArgumentException(
                    "dirtyEpsilonRadians must be finite and at least 0 but was " + dirtyEpsilonRadians);
        }
        if (diagnosticBoneNameLimit < 1) {
            throw new IllegalArgumentException(
                    "diagnosticBoneNameLimit must be at least 1 but was " + diagnosticBoneNameLimit
                            + "; a failure message that names no bone at all cannot be acted on");
        }
    }
}
