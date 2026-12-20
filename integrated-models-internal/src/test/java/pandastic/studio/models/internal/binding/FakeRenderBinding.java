package pandastic.studio.models.internal.binding;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.bukkit.entity.Player;
import pandastic.studio.models.api.pose.Pose;
import pandastic.studio.models.api.render.PoseSink;
import pandastic.studio.models.api.rig.Rig;

import java.util.Collections;
import java.util.Set;

/**
 * A renderer-side binding that records what was done to it instead of sending packets.
 *
 * <p>Its sink models the real one's one load-bearing behaviour: after {@code detach} it accepts nothing.
 * That is what makes "detach happened before the tracker was released" checkable from out here — the
 * real pose sink in the backend module gates on a volatile flag for exactly this reason, and a fake that kept
 * accepting poses after detaching would let a teardown ordering bug pass.
 */
final class FakeRenderBinding implements RenderBinding {

    private final @NotNull BindingFixtures.Journal journal;
    private final @NotNull RecordingSink poseSink = new RecordingSink();

    private boolean closed;
    private float rollDegrees = Float.NaN;
    private int rollCount;

    /**
     * Every boolean this binding was handed, {@code null} until the call arrives.
     *
     * <p>Recorded rather than dropped, and the three-valued field is the whole of why. A boolean is the
     * one argument a delegation can discard without changing anything a counting fake could see: a
     * {@code setGlow} that ignored its parameter and always sent {@code true} records the same call as a
     * correct one, so "the string {@code setGlow} was seen" is not a test of the value. Keeping
     * {@code null} for "never called" is what separates <em>glow was turned off</em> from <em>glow was
     * never mentioned</em>, which is exactly the distinction a stuck outline is a report about.
     */
    private @Nullable Boolean glow;
    private @Nullable Boolean glint;
    private @Nullable Boolean visible;
    private @Nullable Boolean boneGlow;
    private @Nullable Boolean boneVisible;

    /** The bone the last per-bone call named, so a value cannot be asserted against the wrong one. */
    private @Nullable String bone;

    FakeRenderBinding(@NotNull BindingFixtures.Journal journal) {
        this.journal = journal;
    }

    @Override
    public @NotNull PoseSink sink() {
        return this.poseSink;
    }

    @Override
    public void detach() {
        this.journal.record("detach");
        this.poseSink.attached = false;
    }

    @Override
    public void close() {
        this.journal.record("close");
        this.closed = true;
    }

    @Override
    public boolean isClosed() {
        return this.closed;
    }

    @Override public void setScale(float scale) {}
    @Override public void setRotation(float pitchDegrees, float yawDegrees) {}

    /**
     * Recorded rather than ignored, because this is the one appearance call whose <em>route</em> is the
     * behaviour: a roll that reached the renderer's own rotation instead of the sink would be discarded,
     * so a test needs to see that it arrived here at all.
     */
    @Override
    public void setBodyRoll(float rollDegrees) {
        this.journal.record("roll(" + rollDegrees + ")");
        this.rollDegrees = rollDegrees;
        this.rollCount++;
    }

    @Override public void setTint(int rgb) {}
    @Override public void clearTint() {}
    @Override public void setGlow(boolean glow) { this.glow = glow; }
    @Override public void setGlowColor(int rgb) {}
    @Override public void setGlint(boolean glint) { this.glint = glint; }
    @Override public void setBrightness(int blockLight, int skyLight) {}
    @Override public void setViewRange(float blocks) {}
    @Override public void setVisible(boolean visible) { this.visible = visible; }

    @Override
    public void setBoneVisible(@NotNull String boneName, boolean visible) {
        this.bone = boneName;
        this.boneVisible = visible;
    }

    @Override public void setBoneTint(@NotNull String boneName, int rgb) { this.bone = boneName; }
    @Override public void clearBoneTint(@NotNull String boneName) { this.bone = boneName; }

    @Override
    public void setBoneGlow(@NotNull String boneName, boolean glow) {
        this.bone = boneName;
        this.boneGlow = glow;
    }
    @Override public @NotNull Set<String> animationNames() { return Collections.emptySet(); }
    @Override public boolean playAnimation(@NotNull String animationName, boolean loop) { return false; }
    @Override public boolean stopAnimation(@NotNull String animationName) { return false; }
    @Override public boolean replaceAnimation(@NotNull String targetAnimation, @NotNull String newAnimation) { return false; }
    @Override public boolean hide(@NotNull Player player) { return false; }
    @Override public boolean show(@NotNull Player player) { return false; }

    boolean isDetached() {
        return !this.poseSink.attached;
    }

    /** The booleans this binding was handed, {@code null} for a call that never arrived. */
    @Nullable Boolean glow() {
        return this.glow;
    }

    @Nullable Boolean glint() {
        return this.glint;
    }

    @Nullable Boolean visible() {
        return this.visible;
    }

    @Nullable Boolean boneGlow() {
        return this.boneGlow;
    }

    @Nullable Boolean boneVisible() {
        return this.boneVisible;
    }

    /** The bone the last per-bone call named. */
    @Nullable String bone() {
        return this.bone;
    }

    /** The last roll the sink was handed, and how many times it was handed one. */
    float rollDegrees() {
        return this.rollDegrees;
    }

    int rollCount() {
        return this.rollCount;
    }

    /** How many poses reached the sink, and how many were refused after detaching. */
    int accepted() {
        return this.poseSink.accepted;
    }

    int refused() {
        return this.poseSink.refused;
    }

    /** The last window the simulation asked for, which proves the cadence reached the sink. */
    int lastInterpolationTicks() {
        return this.poseSink.lastInterpolationTicks;
    }

    private static final class RecordingSink implements PoseSink {

        private boolean attached = true;
        private int accepted;
        private int refused;
        private int lastInterpolationTicks = -1;

        @Override
        public void accept(@NotNull Rig rig, @NotNull Pose pose, int interpolationTicks) {
            if (!this.attached) {
                this.refused++;
                return;
            }
            this.accepted++;
            this.lastInterpolationTicks = interpolationTicks;
        }
    }
}
