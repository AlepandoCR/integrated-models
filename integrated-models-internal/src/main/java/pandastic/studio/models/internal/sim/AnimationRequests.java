package pandastic.studio.models.internal.sim;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.animation.PoseAnimation;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * What a consumer has asked a model's animation stage to do, and what the stage last reported it is doing:
 * one immutable value, swapped whole.
 *
 * <h2>Why both halves live in one value</h2>
 * The obvious arrangement is two fields — an {@link java.util.concurrent.atomic.AtomicReference} of pending
 * instructions the stage drains, beside a volatile set of live names it republishes. It has a race, and the
 * race is visible to a consumer: the stage drains the instructions at the top of a step and reports the live
 * set at the bottom, so between those two writes a just-played animation is in <em>neither</em> and
 * {@code isPoseAnimationPlaying} answers {@code false} about an animation that is about to play. A consumer
 * polling that to decide whether to start one would start it twice.
 *
 * <p>Carrying the two together makes the window unrepresentable: {@link #drained()} applies the pending
 * instructions to the live set in the same value the drain stores, so the instant {@link AnimationHolder#play}
 * returns, the name reads as playing and keeps reading that way through the drain. The stage then
 * {@linkplain AnimationHolder#report reports} its authoritative set at the end of the step, which is where a
 * refusal and a retirement are accounted for.
 *
 * <h2>Append-only, because two plays in one step are ordinary</h2>
 * The instruction list is appended to and drained with one {@code getAndSet}-shaped exchange, which is
 * {@code Vehicle.addHeat}'s shape for {@code addHeat}'s stated reason: two plugins starting two animations
 * inside one simulation step is an ordinary thing to happen, and last-write-wins would drop one of them
 * silently. It is also why a {@code play} of an animation that is <em>already</em> playing is an instruction
 * rather than a no-op — a boss swinging twice wants the second swing — which is the one place this seam
 * deliberately differs from {@link BoneHolds}, whose whole contract is that an unchanged hold publishes
 * nothing.
 *
 * <p>There is consequently no identity-stability guarantee on a {@code play}. There does not need to be: a
 * hold is pushed every tick by a controller integrating an angle, whereas an animation is started by an
 * event. What <em>is</em> identity-stable is {@link #playingKeys()}, so a consumer reading
 * {@code playingPoseAnimations()} every tick allocates nothing and a quiet model's requests value is never
 * replaced at all.
 *
 * <h2>Names are keyed exactly as the library keys them</h2>
 * {@link #key(String)} is {@code trim().toLowerCase(Locale.ROOT)}, which is
 * {@code PoseAnimationLibrary}'s own lookup. It is written again here rather than borrowed because that
 * method is private to the library; {@code AnimationHolderTest} pins the agreement behaviourally — it fetches
 * an animation from a real library under one spelling and stops it under another — rather than by trusting
 * two copies of one expression to stay equal.
 */
public final class AnimationRequests {

    /** No instruction pending and nothing playing: what a model that has never animated holds. */
    public static final @NotNull AnimationRequests NONE =
            new AnimationRequests(new Request[0], Set.of());

    private final Request[] requests;
    private final @NotNull Set<String> live;

    private AnimationRequests(Request[] requests, @NotNull Set<String> live) {
        this.requests = requests;
        this.live = live;
    }

    /**
     * One instruction, in the order a consumer gave it.
     *
     * <p>Sealed with a record per kind rather than one record with a nullable animation, for
     * {@code Keyframe}'s reason: "a stop carrying an animation" is then unrepresentable rather than merely
     * unused, and the stage switches on the shape instead of on a null check.
     *
     * <p>There is deliberately <strong>no stop-all instruction</strong>. {@link AnimationHolder#stopAll()}
     * appends one {@link Stop} per live name in a single publication, which has the same effect and keeps the
     * stage's drain a two-case switch — and which is correct against a {@code play} that lands after the
     * stop-all, because that play is appended after the stops and therefore wins, exactly as a consumer
     * calling the two methods in that order would expect.
     */
    public sealed interface Request permits Request.Play, Request.Stop {

        /**
         * The animation this instruction is about, keyed the way {@link AnimationRequests#key(String)} keys
         * it.
         *
         * @return the key
         */
        @NotNull String key();

        /**
         * Start {@code animation}, or restart it if it is already playing.
         *
         * @param animation the animation to play, resolved from the library on the caller's own thread so
         *                  that a typo is refused synchronously rather than discovered by the stage
         * @param priority  which animation wins when two want one bone through
         *                  {@code pandastic.studio.models.api.animation.BlendMode#REPLACE} or through a
         *                  stepped channel. The file's own unless a caller overrode it
         */
        record Play(@NotNull PoseAnimation animation, int priority) implements Request {

            public Play {
                Objects.requireNonNull(animation, "animation");
            }

            @Override
            public @NotNull String key() {
                return AnimationRequests.key(this.animation.getName());
            }
        }

        /**
         * Stop the animation keyed {@code key}, blending out over its own {@code blendOutTicks}.
         *
         * @param key the animation's key. Already canonical, because the holder canonicalises at the door
         */
        record Stop(@NotNull String key) implements Request {

            public Stop {
                Objects.requireNonNull(key, "key");
            }
        }
    }

    /**
     * The key an animation called {@code name} is matched by.
     *
     * <p>Case-insensitive and nothing else — deliberately <em>not</em> the rig format's bone normalisation,
     * which strips renderer tag prefixes and is a fact about identifiers in an asset this plugin does not
     * own. An animation's name is this plugin's own.
     *
     * @param name the name, in any case
     * @return the key
     */
    @Contract(pure = true)
    public static @NotNull String key(@NotNull String name) {
        return name.trim().toLowerCase(Locale.ROOT);
    }

    /** How many instructions are waiting to be drained. */
    public int pendingCount() {
        return this.requests.length;
    }

    /** Whether there is nothing for the stage to consume. The common case, and it costs the step nothing. */
    public boolean isEmpty() {
        return this.requests.length == 0;
    }

    /**
     * Instruction {@code index}, in the order it was given.
     *
     * @param index the position
     * @return the instruction
     */
    public @NotNull Request requestAt(int index) {
        return this.requests[index];
    }

    /**
     * Every animation playing, accounting for instructions the stage has not drained yet.
     *
     * <p>The stage's reported set when nothing is pending, which is the overwhelmingly common case and is
     * what lets {@code playingPoseAnimations()} hand it straight out: allocation-free, and identity-stable
     * while the stage reports the same thing. With an instruction pending it is the projection, which
     * allocates — once, on the step a consumer started something.
     *
     * @return an unmodifiable set of keys
     */
    @Contract(pure = true)
    public @NotNull Set<String> playingKeys() {
        return isEmpty() ? this.live : projectedLive();
    }

    /**
     * Whether {@code key} is playing, accounting for instructions the stage has not drained yet.
     *
     * <p>The pending instructions are replayed over the reported set, so the answer is what will be playing
     * once the stage has caught up. That is the honest reading of the question a consumer is asking — "did my
     * play take" — and it is what removes the one-step window an unprojected answer would have.
     *
     * @param key the animation's key
     * @return whether it is, or is about to be, playing
     */
    @Contract(pure = true)
    public boolean isPlaying(@NotNull String key) {
        boolean playing = this.live.contains(key);
        for (final Request request : this.requests) {
            if (request.key().equals(key)) {
                playing = request instanceof Request.Play;
            }
        }
        return playing;
    }

    /**
     * How many animations are, or are about to be, playing.
     *
     * <p>What {@link AnimationHolder} checks a ceiling against, so a play is refused at the door rather than
     * dropped by the stage. Counting the projection rather than the reported set is what makes the ceiling
     * hold for a model whose simulation has not stepped yet — a deferred spawn, say — where the reported set
     * is empty and every play is still pending.
     *
     * @return the projected count
     */
    @Contract(pure = true)
    public int projectedCount() {
        return playingKeys().size();
    }

    /**
     * This value with {@code request} appended.
     *
     * @param request the instruction
     * @return a new value
     */
    @Contract(value = "_ -> new", pure = true)
    public @NotNull AnimationRequests with(@NotNull Request request) {
        final Request[] appended = Arrays.copyOf(this.requests, this.requests.length + 1);
        appended[this.requests.length] = request;
        return new AnimationRequests(appended, this.live);
    }

    /**
     * This value with every instruction consumed and the live set advanced as though they had been.
     *
     * <p>What the drain stores. The stage may then correct the set through {@link #reporting(Set)} once it
     * has decided what it actually started and retired.
     *
     * @return a new value with no pending instruction
     */
    @Contract(value = "-> new", pure = true)
    public @NotNull AnimationRequests drained() {
        return new AnimationRequests(NONE.requests, projectedLive());
    }

    /**
     * This value with the live set replaced by what the stage says is playing.
     *
     * <p>Keeps any instruction that arrived since the drain, so a play racing a report is not lost.
     *
     * @param playing the keys the stage has live
     * @return a new value, or <strong>{@code this}</strong> when the set has not changed — which is what
     *         keeps a steadily playing model from replacing this reference sixty times a second
     */
    @Contract(pure = true)
    public @NotNull AnimationRequests reporting(@NotNull Set<String> playing) {
        if (this.live.equals(playing)) {
            return this;
        }
        return new AnimationRequests(this.requests, Set.copyOf(playing));
    }

    /** The reported set with every pending instruction applied, in order. */
    private @NotNull Set<String> projectedLive() {
        final Set<String> projected = new LinkedHashSet<>(this.live);
        for (final Request request : this.requests) {
            if (request instanceof Request.Play) {
                projected.add(request.key());
            } else {
                projected.remove(request.key());
            }
        }
        return Set.copyOf(projected);
    }

    @Override
    public @NotNull String toString() {
        return "AnimationRequests[" + this.requests.length + " pending, live " + this.live + "]";
    }
}
