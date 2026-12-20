package pandastic.studio.models.internal.config;

import org.jetbrains.annotations.NotNull;
import pandastic.studio.core.service.api.config.ConfigFormat;
import pandastic.studio.core.service.api.config.ConfigValue;
import pandastic.studio.core.service.api.config.Configurable;
import pandastic.studio.models.api.rig.AnimationOwnership;

/**
 * Declaration of {@code render.yml}: how often a pose leaves the server, and how little a bone has to
 * move before it is worth a packet.
 *
 * <p>The emission rate is the one value in this project where turning it <em>up</em> makes things
 * worse. A display entity consumes its pending-update flags exactly once per client tick, so a second
 * packet inside the same tick does not add an interpolation step — it only replaces the target the
 * single step will aim at. Sixty updates a second therefore produce no more visible state changes than
 * twenty; they discard two thirds and pay full bandwidth for it. The protocol ceiling of twenty is a
 * fact about the client, not a preference, which is why it stays a constant in the api and only shows
 * up here as the bound {@link ConfigMapper} refuses to let {@link #emissionHz()} cross.
 *
 * <h2>Not to be confused with its namesake</h2>
 * {@link pandastic.studio.models.internal.render.RenderSettings} is a different type with the same
 * simple name: it is the narrow, already-validated value the render package reads once per step. This
 * one is the <em>file</em> — the keys, the comments and the defaults. Nothing outside this package
 * should ever need to name this interface; what the rest of the plugin sees is
 * {@link ConfigSnapshot.RenderOptions}.
 *
 * @see ConfigMapper
 * @see ConfigSnapshot
 */
@Configurable(name = "RenderConfig", format = ConfigFormat.YAML)
public interface RenderSettings {

    /**
     * Pose updates sent per second.
     *
     * <p>Capped at the client tick rate, because that is how often a display entity can start a new
     * interpolation at all. Lowering it costs nothing visible as long as the interpolation window
     * stretches to match: the client re-evaluates interpolation progress every rendered frame using
     * the partial tick, so one update spread over a window yields as many intermediate poses as the
     * viewer's monitor can draw.
     *
     * @return the emission rate, in hertz
     */
    @ConfigValue(comment = "Pose updates sent per second. Capped at the client tick rate of 20, above which extra packets are discarded unseen. Lower is cheaper and, with a matched window, looks identical.")
    default int emissionHz() {
        return 10;
    }

    /**
     * Per-viewer bone updates sent per second, to each viewer.
     *
     * <h2>Why this is a second rate and not {@link #emissionHz()}</h2>
     * Because it is paid for differently. {@link #emissionHz()} buys one packet per <em>model</em>; this
     * buys one per <em>viewer per model</em>, and the whole point of a per-viewer bone hold — a
     * shopkeeper whose head turns toward whoever is looking at it — is that forty players each get their
     * own answer. The protocol ceiling is the same twenty, for the same reason, and the window still
     * covers the interval; what differs is the bill, so an operator who finds a crowded market square
     * expensive can slow this down without slowing every model on the server down with it.
     *
     * <p>It must divide {@link #emissionHz()} and must not exceed it: a per-viewer pass happens inside a
     * pose emission and nowhere else, so its interval is counted in pose emissions, and a rate that did
     * not divide cleanly would make the interval alternate between two lengths while the interpolation
     * window — sized once — covered only one of them. {@link ConfigMapper} refuses both rather than
     * letting the cadence throw downstream, exactly as it does for {@code emissionHz} against
     * {@code loopRateHz}.
     *
     * <p>Equal to {@link #emissionHz()} by default, which is the cheapest arrangement that is not also
     * a reduction: a per-viewer hold then reaches its viewer on the same emission the rest of the model
     * does, so nothing is held back and nothing extra is sent.
     *
     * @return the per-viewer emission rate, in hertz
     */
    @ConfigValue(comment = "Per-viewer bone updates sent per second, to each viewer. Only models a plugin is holding bones on per player pay this. Must divide emissionHz and not exceed it. Lowering it is how a crowded area gets cheaper without slowing every model down.")
    default int viewerEmissionHz() {
        return 10;
    }

    /**
     * Smallest interpolation window that still interpolates, in client ticks.
     *
     * <p>Zero would mean "snap", which is a different mode rather than a shorter window, so this is
     * the floor rather than a tuning value.
     *
     * @return the minimum interpolation window, in ticks
     */
    @ConfigValue(comment = "Smallest interpolation window in client ticks. Zero would mean 'snap', which is a different mode rather than a shorter window, so one is the floor.")
    default int minInterpolationTicks() {
        return 2;
    }

    /**
     * Largest interpolation window worth sending, in client ticks.
     *
     * <p>The server re-sends an entity's position unprompted every 60 ticks, restarting the client's
     * countdown, so a window at or beyond that can never complete. Raising this past 59 buys a window
     * the client will always abandon.
     *
     * @return the maximum interpolation window, in ticks
     */
    @ConfigValue(comment = "Largest interpolation window in client ticks. The server re-sends an entity's position every 60 ticks and restarts the countdown, so a window of 60 or more never completes.")
    default int maxInterpolationTicks() {
        return 59;
    }

    /**
     * Whether to send an interpolation window one tick longer than the emission interval.
     *
     * <p>Matching the window to the interval is optimal; one tick over buys tolerance for a late packet
     * at the cost of a tick of lag. Off by default because the lag is paid on every update and the
     * tolerance is only used when a packet is late.
     *
     * @return {@code true} to overshoot the window by one tick
     */
    @ConfigValue(comment = "Send an interpolation window one tick longer than the emission interval. Buys tolerance for a late packet at the cost of a tick of lag on every update.")
    default boolean jitterTolerance() {
        return false;
    }

    /**
     * Angular change below which a bone counts as unmoved and is not re-emitted, in radians.
     *
     * <p>Roughly 0.006 degrees, which at a one-block lever arm displaces the bone by about 1e-4 blocks
     * — two orders of magnitude below anything a client can draw. It must sit at or above the solver's
     * per-substep rest threshold in {@code physics.yml}, so that a rig the physics considers settled is
     * a rig this tracker considers silent even after several substeps of float noise;
     * {@link ConfigMapper} enforces that across the two files.
     *
     * @return the dirty-tracking epsilon, in radians
     */
    @ConfigValue(comment = "Angular change in radians below which a bone is not re-emitted. Must stay at or above restEpsilonRadians in physics.yml, or a settled model keeps sending packets forever.")
    default float boneDirtyEpsilonRadians() {
        return 1.0E-4F;
    }

    /**
     * How many model bone names an unbindable-rig message lists before it summarises the rest.
     *
     * <p>A bone resolution failure is reported with the model's actual bone names, because the useful
     * half of "bone 'tail' is missing" is the list of names that are not missing. A model with hundreds
     * of bones would otherwise put a page of text in the console for one typo.
     *
     * @return the number of names to list in full
     */
    @ConfigValue(comment = "How many model bone names a rig binding error lists before summarising the rest. Enough to spot a typo, few enough not to put a page of text in the console.")
    default int boneNamesInMessage() {
        return 32;
    }

    /**
     * What to do with a bone one of the model's own animation clips already keyframes, by name.
     *
     * <p>The setting that decides whether an animated model moves cleanly. A bone's display transform is
     * absolute and two writers send it — the renderer's animation pass and this plugin's pose sink — so
     * on a bone a clip keyframes the display shows whichever packet arrived last and the bone alternates
     * between the two answers at the emission rate. {@code animation-owned} in a rig file is where a
     * rigger declares which bones those are; this is what the render layer does about it.
     *
     * <p>A {@code String} rather than the enum because the generated configuration class reads a key
     * through {@code getString}; {@link ConfigMapper} resolves it and <strong>refuses the reload</strong>
     * when it names no policy, rather than falling back — an operator who wrote {@code render} meant
     * {@code renderer}, and silently substituting a default would leave them believing a policy is in
     * force that is not.
     *
     * @return the policy's name
     * @see pandastic.studio.models.api.rig.AnimationOwnership
     */
    @ConfigValue(comment = "What to do with a bone the model's own animation clips keyframe (a rig file's animation-owned flag). renderer: never write it, so the authored clip plays untouched. compose: add our physics on top of the clip's live rotation (rotation only; the clip's position keyframes are not reproduced). override: write it absolutely and let the two writers race, which is the pre-3.6 behaviour and makes an animated bone flicker.")
    default @NotNull String animationOwnedBonePolicy() {
        return AnimationOwnership.RENDERER.key();
    }
}
