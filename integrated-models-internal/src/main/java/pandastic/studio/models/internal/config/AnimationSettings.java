package pandastic.studio.models.internal.config;

import pandastic.studio.core.service.api.config.ConfigFormat;
import pandastic.studio.core.service.api.config.ConfigValue;
import pandastic.studio.core.service.api.config.Configurable;
import pandastic.studio.models.api.animation.PoseAnimationBounds;

/**
 * Declaration of {@code animation.yml}: what a hand-authored pose animation may ask for, and what it
 * inherits when it asks for nothing.
 *
 * <h2>Nothing here is a value a consumer should be setting</h2>
 * An animation's own numbers — its priority, its duration, which bones it moves, how far — are the
 * author's and live in {@code animations/*.yml}. These six are the <em>operator's</em>: two defaults a
 * file inherits and four ceilings on what a file and a model may cost. A priority is not here,
 * deliberately, for the bone hold's own reason: it is a consumer's instruction rather than an operator's
 * calibration.
 *
 * <h2>The key that is not here, and why declaring it early was the wrong call</h2>
 * {@code scaleDirtyEpsilon} — the threshold below which an animated <em>scale</em> multiplier is not
 * re-emitted — was declared here, mapped, validated and round-tripped, and <strong>read by nothing</strong>:
 * the stage computes no scale and no layer publishes a per-bone multiplier, so there was nothing for an
 * epsilon to compare. The reason given for declaring it ahead of its reader was that "a file that already
 * exists never grows a key", which is pandastic-core's behaviour and <em>not this plugin's</em>:
 * {@code ConfigService} reads {@code ConfigInspector} for exactly the keys a file lacks, reports them on
 * {@code ConfigReloadResult.notices()} and writes them back with their comments inside an applied reload. So
 * the cost that justified it does not exist, and what remained was a key an operator could tune to no
 * effect — which this project's own rule calls the defect. It arrives with the phase that publishes a
 * multiplier, carrying the derivation it had: {@code render.yml}'s {@code boneDirtyEpsilonRadians} is in
 * radians and a multiplier is dimensionless, so sharing one would be the category error this project has
 * already paid for once.
 *
 * <h2>Why there is no rate key, and no logging key</h2>
 * An animation does <strong>not</strong> want a faster emission rate. The protocol ceiling is the client's:
 * a display entity consumes its pending-update flags once per client tick, so a second packet inside one
 * tick replaces the target rather than adding a step. What a smoother-looking animation wants is a longer
 * interpolation <em>window</em>, which {@code render.yml} already sends matched to its own interval. And
 * {@code diagnostics.yml} already governs what this plugin may say about files it read, so the loader
 * reports through that channel rather than growing one of its own.
 *
 * <h2>Not to be confused with its namesake</h2>
 * {@link pandastic.studio.models.internal.animation.AnimationLoadSettings} is the assembled,
 * already-validated value the loader is handed for one read; {@link PoseAnimationBounds} is the api half
 * of it. This one is the <em>file</em> — the keys, the comments and
 * the defaults. The project has the same deliberate shadow for render, simulation, binding, view, command,
 * menu, input and boss; nothing outside this package should need to name this interface, because what the
 * rest of the plugin sees is {@link ConfigSnapshot}.
 *
 * @see ConfigMapper
 * @see ConfigSnapshot
 */
@Configurable(name = "AnimationConfig", format = ConfigFormat.YAML)
public interface AnimationSettings {

    /**
     * Ticks over which an animation's weight ramps up, when the file declares none.
     *
     * <p>Three, and the derivation is the emission interval: two ticks is one interval at the shipped
     * {@code emissionHz} of 10, so a two-tick ramp is sampled once and <em>is</em> a snap — which defeats
     * the point of having a ramp. Three gives one interior sample. Lower and the ramp stops being visible
     * as a ramp; higher and a short attack spends a growing share of itself below the amplitude it was
     * drawn at.
     *
     * @return the default blend-in, in ticks
     */
    @ConfigValue(comment = "Ticks over which an animation's weight ramps up, for a file that declares no blend-in-ticks of its own. Three because two ticks is one emission interval at the shipped emissionHz of 10, so a two-tick ramp is sampled once and IS a snap; three gives one interior sample. Zero means no ramp at all, which snaps into the first pose.")
    default int blendInTicks() {
        return 3;
    }

    /**
     * Ticks over which an animation's weight ramps down, when the file declares none.
     *
     * <p>One longer than the ramp up, because the hand-off is the visible half: a {@code replace} track
     * fades back to the gait's own <em>live</em> angle, and the gait is moving while it does. A
     * {@code replace} track that ended at exactly zero would still snap without this, because what it hands
     * back to is the base pose and the base pose is not at zero — which is the correction the visualiser
     * made to this format's first specification, and the single best evidence that the tool earns its keep.
     *
     * @return the default blend-out, in ticks
     */
    @ConfigValue(comment = "Ticks over which an animation's weight ramps down, for a file that declares no blend-out-ticks of its own. One longer than the ramp up, because the hand-off is the visible half: a 'replace' track fades back to the gait's own LIVE angle and the gait is moving while it does. Zero means it snaps on retirement.")
    default int blendOutTicks() {
        return 4;
    }

    /**
     * How many bones one animation file may name.
     *
     * <p>An <strong>input-sanity ceiling</strong> in {@link ConfigMapper}'s own sense — the fourth
     * legitimate-literal category. Nothing reads it to decide how a bone moves; it bounds what a file may
     * say and it catches a generated file. Sixty-four is twice the largest rig this repository ships, so a
     * hand-authored animation cannot reach it even by naming every bone of the biggest model.
     *
     * <p>Tracks past it are <em>dropped</em> from the end with a warning rather than costing the file,
     * which is the rig loader's rule for a bone past its own ceiling and for the same reason: a track is
     * independent of the other tracks.
     *
     * @return the track ceiling
     */
    @ConfigValue(comment = "How many bones one animation file may name. An input-sanity ceiling: nothing reads it to decide how a bone moves, it bounds what a file may say and catches a generated one. 64 is twice the largest rig shipped with this plugin. Tracks past it are dropped from the end with a warning rather than costing the whole file.")
    default int maxTracksPerAnimation() {
        return 64;
    }

    /**
     * How many keyframes one channel of one track may carry.
     *
     * <p>The same shape of ceiling, with the derivation in the other unit: at 128 keyframes over a 44-tick
     * attack a keyframe is sub-tick, which is below anything the emission rate can express — so a file
     * reaching this is describing motion nobody can see.
     *
     * <p>Unlike the track ceiling this is an <strong>error</strong> rather than a truncation, because
     * dropping the tail of a curve changes the motion rather than removing an independent part of it.
     *
     * @return the per-channel keyframe ceiling
     */
    @ConfigValue(comment = "How many keyframes one channel of one track may carry. An input-sanity ceiling: at 128 over a 44-tick attack a keyframe is sub-tick, which is finer than the emission rate can express. A channel past it refuses the file rather than being truncated, because dropping the tail of a curve changes the motion.")
    default int maxKeyframesPerChannel() {
        return 128;
    }

    /**
     * How many animations may be live on one model at once.
     *
     * <p>The one key here that bounds real <strong>per-step</strong> work: the stage walks every live
     * animation's every track on every simulation step, so this times {@link #maxTracksPerAnimation()} is
     * the step's worst case for one model. An operator running a boss arena pays it per boss.
     *
     * <p>Eight because the layering rules make more than that unreadable rather than merely expensive —
     * every {@code add} rotation sums, so eight overlays on one bone is already an angle nobody authored.
     *
     * @return the per-model concurrency ceiling
     */
    @ConfigValue(comment = "How many animations may be live on one model at once. The one key here that bounds per-step work: the stage walks every live animation's every track every step, so this times maxTracksPerAnimation is one model's worst case. Eight because every 'add' rotation sums, and eight overlays on one bone is already an angle nobody authored.")
    default int maxConcurrentAnimations() {
        return 8;
    }

    /**
     * How often, averaged over its own duration, one animation may change a stepped channel.
     *
     * <p>A stepped transition — a glow, a visibility, a tint — is one dispatch onto the owner's region
     * thread plus one renderer metadata update, which is a different and more expensive thing than a pose
     * transform. Eight a second sits under the shipped per-model pose emission rate of ten, so a file
     * cannot make its metadata chatter louder than its own transform stream. <strong>That relation is the
     * derivation of this number and deliberately not a cross-file check</strong>: the two rates do not
     * measure the same thing — one is per model, the other is per dirty bone — so an operator who lowers
     * {@code emissionHz} has not broken anything and must not have {@code animation.yml} refused at them.
     *
     * <p>Checked <strong>at load</strong> against the file's own transition count divided by its duration,
     * and <strong>refused by name</strong> rather than throttled at runtime. A throttle silently drops an
     * author's glow and leaves them with a file that means something it does not do; a load-time refusal
     * names the file. It is checkable at load at all because a transition rate is a static property of the
     * text — the {@code maxDriftTurnMultiplier} shape, <em>"a profile asking for more is refused by
     * name"</em>.
     *
     * <p>Zero is legal and means no stepped channel may change, which is the honest way to turn the three
     * stepped channels off server-wide.
     *
     * @return the transition ceiling, in transitions per second
     */
    @ConfigValue(comment = "How often, averaged over its own duration, one animation may change a stepped channel (glow, visible, tint). Each one is a dispatch onto the owner's region thread plus a renderer metadata update. Eight sits under the shipped pose emission rate of 10, so a file cannot make its metadata chatter louder than its own transform stream. A file past it is refused BY NAME at load rather than throttled, because a throttle would silently drop a transition. Zero forbids stepped channels entirely.")
    default int maxBoneStateTransitionsPerSecond() {
        return 8;
    }
}
