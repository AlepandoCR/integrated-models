package pandastic.studio.models.internal;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.decoration.DecorationPlacement;
import pandastic.studio.models.api.pose.Pose;
import pandastic.studio.models.api.render.PoseSink;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.internal.decoration.DecorationAnchor;
import pandastic.studio.models.internal.decoration.DecorationRendering;

import java.util.UUID;

/**
 * A world anchor that records its lifecycle events under a name.
 *
 * <p>The decoration layer's counterpart to {@link RecordingEntityAnchor}, and the same contract: it
 * reports the calling thread as the owning one, because which thread may place a decoration belongs to
 * {@code DecorationImplTest} rather than here. What it is for is making "a decoration the runtime
 * handed out was released on disable" a recorded event.
 */
final class RecordingWorldAnchor implements DecorationAnchor {

    private final @NotNull RuntimeFixtures.Journal journal;
    private final @NotNull String name;
    private final @NotNull UUID worldId = RuntimeFixtures.id();

    private @Nullable Rendering rendering;

    RecordingWorldAnchor(@NotNull RuntimeFixtures.Journal journal, @NotNull String name) {
        this.journal = journal;
        this.name = name;
    }

    @Override
    public @NotNull UUID worldId() {
        return this.worldId;
    }

    @Override
    public boolean isOwnedByCurrentThread(@NotNull DecorationPlacement placement) {
        return true;
    }

    @Override
    public boolean submit(@NotNull DecorationPlacement placement, @NotNull Runnable work) {
        work.run();
        return true;
    }

    @Override
    public @NotNull DecorationRendering open(
            @NotNull Rig rig,
            @NotNull DecorationPlacement placement
    ) {
        this.journal.record(this.name + "-open");
        final Rendering opened = new Rendering();
        this.rendering = opened;
        return opened;
    }

    @Override
    public @NotNull String describe() {
        return this.name;
    }

    /** The binding this anchor last opened, or {@code null} if nothing ever bound through it. */
    @Nullable Rendering rendering() {
        return this.rendering;
    }

    /**
     * A renderer-side binding that records the two steps of its release, and every boolean it is handed.
     *
     * <p>Recorded for {@link RecordingEntityAnchor.Rendering}'s reason: until {@code DecorationImpl}
     * implemented the appearance vocabulary, nothing reached this seam at all on a decoration, and a
     * fake that stored nothing could not tell the fix from the hole it closed.
     */
    final class Rendering implements DecorationRendering {

        private boolean closed;

        private @Nullable Boolean glow;
        private @Nullable Boolean boneGlow;
        private @Nullable String bone;

        @Override
        public void moveTo(@NotNull DecorationPlacement placement) {
            // Intentionally empty: these tests never move a decoration.
        }

        @Override
        public boolean show(@NotNull UUID viewer) {
            return true;
        }

        @Override
        public boolean hide(@NotNull UUID viewer) {
            return true;
        }

        @Override
        public @NotNull PoseSink sink() {
            return (Rig rig, Pose pose, int interpolationTicks) -> {
                // Intentionally empty: these tests never step a simulation.
            };
        }

        @Override
        public void detach() {
            RecordingWorldAnchor.this.journal.record(RecordingWorldAnchor.this.name + "-detach");
        }

        @Override
        public void close() {
            this.closed = true;
            RecordingWorldAnchor.this.journal.record(RecordingWorldAnchor.this.name + "-close");
        }

        @Override
        public boolean isClosed() {
            return this.closed;
        }

        @Override
        public void setGlow(boolean glow) {
            this.glow = glow;
        }

        @Override
        public void setBoneGlow(@NotNull String boneName, boolean glow) {
            this.bone = boneName;
            this.boneGlow = glow;
        }

        /** The booleans this binding was handed, {@code null} for a call that never arrived. */
        @Nullable Boolean glow() {
            return this.glow;
        }

        @Nullable Boolean boneGlow() {
            return this.boneGlow;
        }

        @Nullable String bone() {
            return this.bone;
        }
    }
}
