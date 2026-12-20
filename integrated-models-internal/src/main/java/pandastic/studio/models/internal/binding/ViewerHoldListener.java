package pandastic.studio.models.internal.binding;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.model.Model;
import pandastic.studio.models.api.model.ModelManager;

import java.util.Objects;

/**
 * A player who leaves stops being held: the half of a per-viewer bone hold's lifetime that needs an
 * event.
 *
 * <h2>Why there is an event here at all, when the render layer forgets viewers by itself</h2>
 * Because the two halves answer different questions and only one of them is answerable without the
 * platform.
 *
 * <p>The <strong>renderer's</strong> per-viewer resources — one display transformer per bone, a dirty
 * baseline, a staging buffer — are dropped by the emission pass whenever the renderer stops reporting
 * that viewer as able to see the model. That covers a quit, a world change, walking out of range and
 * per-viewer culling with no listener at all, because "is this worth a packet" is exactly the question
 * the renderer already answers every frame.
 *
 * <p>The <strong>commanded angle</strong> is not that question. A player standing behind a wall is still
 * a player a consumer asked for a head to be turned toward, and throwing that instruction away because
 * they cannot see it right now would mean the model snapped back the moment they stepped out. So the
 * angle survives invisibility — and therefore needs something to tell it the difference between
 * invisible and gone. A quit is that something, and it is the <em>only</em> one: it is the moment the
 * platform stops believing the connection, and it covers a clean quit, a kick and a keep-alive timeout
 * alike. The same reasoning {@code InputRuntime}'s quit handler is built on, and the same reason it
 * does not need a world-change handler to go with it.
 *
 * <p>Without it a long-lived model accumulates one map entry per player who has ever been held for it,
 * for ever. That is the leak, and it is the whole of what this class prevents.
 *
 * <h2>Why it walks the registry rather than being told which models matter</h2>
 * {@link ModelManager} is membership — "handed out and not yet despawned" — so it is already the one
 * place that knows every model a consumer could have held a bone on, including models belonging to
 * plugins this one has never heard of. A second index keyed by viewer would be a parallel structure over
 * the same set, free to drift from it, maintained on every hold, in exchange for nothing a human can
 * perceive: a quit happens at human frequency and
 * {@link Model#releaseAllBoneRotations(org.bukkit.entity.Player)} on a model holding nothing for that
 * player is one binary search that finds nothing. The same trade {@code VehicleBoardingListener} makes
 * for the same reason.
 *
 * <h2>Threading</h2>
 * A quit is dispatched on a thread the platform chooses, and every call made from here is safe from any
 * thread: the registry read is a copy of a concurrent map, and a release is one compare-and-set of an
 * immutable value that touches no entity, no tracker and no world. Nothing here may grow a call that is
 * region-bound.
 *
 * <p>{@link EventPriority#MONITOR} and {@code ignoreCancelled} are both deliberately absent-by-default:
 * a quit cannot be cancelled, and this changes no event state, so it runs at the normal priority and
 * reads nothing anybody else could have changed.
 */
public final class ViewerHoldListener implements Listener {

    private final @NotNull ModelManager models;

    /**
     * @param models the live registry; read on every quit rather than captured as a collection, because
     *               membership changes constantly and a captured list would release holds on models that
     *               had already been despawned while missing the ones bound since
     */
    public ViewerHoldListener(@NotNull ModelManager models) {
        this.models = Objects.requireNonNull(models, "models");
    }

    /** Drops every per-viewer bone hold any model is keeping for the player who left. */
    @EventHandler
    public void onQuit(@NotNull PlayerQuitEvent event) {
        for (final Model model : this.models.getModels()) {
            model.releaseAllBoneRotations(event.getPlayer());
        }
    }
}
