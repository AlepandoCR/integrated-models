package pandastic.studio.models.internal.vehicle;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

/**
 * What the operator says about a vehicle's rider HUD, as one immutable value.
 *
 * <h2>Everything here is about cost, and that is the whole split</h2>
 * What a HUD <em>says</em> — the template, the gauges, the glyphs, the colours — belongs to the plugin
 * that shipped the vehicle, for the reason its messages do: a sled's HUD and a hot-air balloon's say
 * different things and only the consumer knows how many kinds of vehicle exist. What is in this record is
 * the half the server pays for, because the engine performs the send: a styled component per rider per
 * refresh, several times a second, for every occupied vehicle on the server.
 *
 * <p>The same split {@link TerrainSampling} makes, and the same argument {@code view.yml} exists for.
 *
 * <h2>Why the enable switch is here at all</h2>
 * Because an action bar is a <strong>single-slot shared client resource with no ownership in the
 * protocol</strong>. The packet carries one component — no duration, no priority, no sender — so a
 * scoreboard plugin writing its own and a vehicle HUD cannot cooperate: the last send wins, several times
 * a second, and nothing can detect the collision. An operator running three vehicle plugins cannot reach
 * any of their configuration files, so this is their one lever and it is the reason the key exists.
 *
 * <h2>Not to be confused with its namesakes</h2>
 * A consumer-side value, like {@link SeatSettings} and {@link TerrainSampling}: it is carried inside
 * {@link VehicleSettings} so that <em>one</em> snapshot read per control step covers the loop, the seats,
 * the sampling and the HUD alike. The keys, comments and defaults behind it are the {@code hud.*} group of
 * {@link pandastic.studio.models.internal.config.VehicleSettings}.
 *
 * @param enabled           whether a vehicle may send a rider HUD at all. Off silences every vehicle on
 *                          the server in one edit, whatever its consumer shipped
 * @param maxSendsPerSecond the most often a vehicle may re-send. A <em>clamp</em> and not a refusal,
 *                          which is the shape {@code maxStepTicks} has: a rate is a cost the server pays
 *                          rather than behaviour a consumer described, so a consumer asking for more gets
 *                          this instead of an exception
 * @param maxLineWidth      the widest an assembled line may be, measured as plain text with the
 *                          formatting removed. The ceiling on what one third-party contribution can cost
 *                          every rider on the server; the contribution that crosses it is dropped and
 *                          named, and the rest of the line is still sent
 * @param maxElements       the most HUD elements plugins may register in total. An input-sanity ceiling on
 *                          a server-wide registry a third plugin writes to, which is the role
 *                          {@code input.yml}'s binding ceiling plays
 */
public record HudSettings(
        boolean enabled,
        float maxSendsPerSecond,
        int maxLineWidth,
        int maxElements
) {

    /**
     * A HUD nobody may send.
     *
     * <p>The identity for a configuration that says nothing about one, and the right default for the
     * reason every delegating constructor in this project substitutes identities rather than chosen
     * tunings: a caller written before these keys existed described a server where no vehicle sent an
     * action bar, because nothing could. The three figures beside the switch are the smallest legal ones,
     * so that a bundle built this way cannot be mistaken for a configured permission.
     *
     * <p>A shared constant, so two bundles built without a HUD agree by identity.
     */
    public static final @NotNull HudSettings SILENT = new HudSettings(false, 1F, 1, 0);

    public HudSettings {
        if (!Float.isFinite(maxSendsPerSecond) || maxSendsPerSecond <= 0F) {
            throw new IllegalArgumentException("maxSendsPerSecond must be finite and positive but was "
                    + maxSendsPerSecond
                    + "; zero would be a ceiling that permits no send at all, which is what enabled is"
                    + " for");
        }
        if (maxLineWidth < 1) {
            throw new IllegalArgumentException("maxLineWidth must be at least 1 but was " + maxLineWidth
                    + "; a ceiling of zero would drop every contribution on the server");
        }
        if (maxElements < 0) {
            // Zero IS legal and is not the same as disabling the HUD: it permits an operator to refuse
            // third-party contributions while a consumer's own template keeps working.
            throw new IllegalArgumentException("maxElements must not be negative but was " + maxElements);
        }
    }

    /**
     * {@code requested} sends per second, clamped to what this server permits.
     *
     * <p>Here rather than at the call site because the clamp <em>is</em> the contract — see
     * {@link #maxSendsPerSecond()} — and a consumer's requested rate reaching the sender unclamped is the
     * whole of what this key protects against.
     *
     * @param requested what the consumer's template asked for, in sends per second
     * @return the rate in force, never above {@link #maxSendsPerSecond()}
     */
    @Contract(pure = true)
    public float sendsPerSecond(float requested) {
        return Math.min(requested, this.maxSendsPerSecond);
    }
}
