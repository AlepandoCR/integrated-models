package pandastic.studio.models.internal.model;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pandastic.studio.models.api.model.EntityModel;
import pandastic.studio.models.api.model.component.ModelComponent;
import pandastic.studio.models.api.model.component.decoration.ModelDecorator;
import pandastic.studio.models.api.model.component.scheduled.ModelScheduledComponent;
import pandastic.studio.models.api.rig.Rig;
import pandastic.studio.models.internal.IntegratedModelsPlugin;
import pandastic.studio.models.internal.model.component.decoration.ModelDecoratorImpl;
import pandastic.studio.models.internal.spi.ModelHandle;
import pandastic.studio.models.internal.spi.ModelRenderBackends;
import pandastic.studio.models.internal.util.namespacedkey.IntegratedModelsNamespacedKeys;
import pandastic.studio.models.internal.util.schedule.ScheduledTaskTickerControllerImpl;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The component API's model: a renderer model bound to an entity this class spawns or attaches to.
 *
 * <p>An {@link EntityModel}, and therefore one of the four kinds of
 * {@link pandastic.studio.models.api.model.Model}. It implemented a model interface of its own until the
 * four were given a common root; what it gained in the merge is {@link #getRig()}, a boolean return on
 * {@link #show(Player)} and {@link #hide(Player)}, and — through {@code EntityModel}'s defaults — the
 * flat appearance surface routed into {@link #getDecorator()}.
 *
 * <p>Still abstract, still with no concrete subclass in this project: a consumer is expected to extend
 * it. The rig pipeline's models ({@code RiggedModelImpl}, {@code DecorationImpl}, {@code VehicleImpl})
 * are siblings of this class rather than subclasses, because none of them spawns its own entity or owns
 * an entity-scheduler task per model — they are stepped by one shared off-tick loop.
 */
public abstract class ModelImpl<BaseEntityType extends Entity> extends ScheduledTaskTickerControllerImpl implements EntityModel<BaseEntityType> {

    private final @NotNull Class<BaseEntityType> entityTypeClass;

    private final @NotNull UUID uniqueIdentifier;

    /**
     * The renderer's authored model with none of our bones driven.
     *
     * <p>Built once here rather than per call because {@link pandastic.studio.models.api.model.Model}'s
     * contract is that a rig is fixed for a model's life, and because the rig pipeline compares settings
     * and definitions by identity — a fresh instance per call is the shape that has already cost this
     * project one silent bug.
     */
    private final @NotNull Rig rig;

    private final @NotNull List<ModelComponent<BaseEntityType>> components;

    private final @NotNull IntegratedModelsPlugin plugin;

    private final @NotNull ModelDecoratorImpl<BaseEntityType> modelDecorator;

    private final @NotNull String name;

    /**
     * The renderer's handle on this model, or {@code null} while nothing is bound.
     *
     * <p>Was an {@code EntityTracker} before the rendering backend moved into its own module; it is now
     * the renderer-agnostic {@link ModelHandle}, which carries exactly the sixteen operations this class
     * and its two components perform. The field keeps its name so that the subclasses this project does
     * not contain — {@code ModelImpl} is abstract and consumers are expected to extend it — see the same
     * member they always did.
     */
    protected @Nullable ModelHandle entityTracker;

    private @Nullable BaseEntityType baseEntity;

    protected ModelImpl(
            @NotNull Class<BaseEntityType> entityTypeClass,
            @NotNull String modelId,
            @NotNull IntegratedModelsPlugin plugin
    ) {
        this.entityTypeClass = entityTypeClass;
        // Resolved and discarded: the constructor's only interest is refusing a model the renderer does
        // not have. A definition may not be retained — see ModelDefinition — and createTracker() names
        // the model again when it actually needs it.
        ModelRenderBackends.require().definition(modelId).orElseThrow(() -> new IllegalArgumentException("Model not found: " + modelId));
        this.name = modelId;
        this.rig = Rig.modelOnly(modelId);
        this.plugin = plugin;
        this.uniqueIdentifier = UUID.randomUUID();
        this.components = new CopyOnWriteArrayList<>();
        this.modelDecorator = new ModelDecoratorImpl<>(this);
    }

    @Override
    public void spawn(@NotNull Location location) {
        this.baseEntity = location.getWorld().spawn(location, entityTypeClass);

        this.createTracker();
    }

    @Override
    public void apply(@NotNull BaseEntityType entity) {
        if(this.baseEntity != null || this.entityTracker != null){
            despawn();
        }

        this.baseEntity = entity;

        this.createTracker();
    }

    private void createTracker() {
        if(this.baseEntity == null) return;

        var persistentDataContainer = this.baseEntity.getPersistentDataContainer();

        persistentDataContainer.set(IntegratedModelsNamespacedKeys.MODEL_IDENTIFIER.toNamespacedKey(), PersistentDataType.BOOLEAN, true);

        this.entityTracker = ModelRenderBackends.require().attach(this.baseEntity, this.name);
    }

    @Override
    public void despawn() {
        release(true);
    }

    /**
     * The platform telling us the base entity has been retired — removed, unloaded, or moved out from
     * under its own scheduler.
     *
     * <p>Handed to {@code runAtFixedRate} as the retired callback in {@link #start()}, and <strong>it
     * runs for the first time in this project's history</strong>: before {@link #isSpawned()} was
     * corrected, {@code start()} only ever scheduled a task for a model whose tracker was already
     * closed, so a task was never attached to a live entity and the platform never had one to retire.
     *
     * <p>It is therefore deliberately <em>not</em> {@link #despawn()}. A retired callback runs in
     * critical code that may neither remove entities nor defer — the scheduler that would run the
     * deferred work is the one that has just retired. Both of the things {@code despawn()} does are
     * entity removal: {@link Entity#remove()} on our own base entity, and {@link ModelHandle#close()},
     * which the seam documents as removing whatever real entities the renderer created for hitboxes. So
     * this path performs neither and only drops the two references, which is what takes the model out of
     * {@link #isSpawned()}.
     *
     * <p>Declining the close costs nothing, and that is the same conclusion
     * {@code RiggedModelImpl.release} and {@code VehicleImpl.release} already reached about this renderer
     * on their own retired paths: the renderer's close is latched behind a compare-and-set and it closes
     * its own registry from its entity-removal hook, so the handle is collected either way. Doing it from
     * here would mean removing entities from inside critical code to achieve what has already happened.
     */
    private void onEntityRetired() {
        release(false);
    }

    /**
     * Forgets the entity, and closes the renderer's handle and removes the entity only when allowed to.
     *
     * <p>{@code removeEntity} gates <strong>both</strong> removals rather than only
     * {@link Entity#remove()}, because closing the handle is entity removal too — see
     * {@link ModelHandle#close()}, and {@link #onEntityRetired()} for why the retired path may do
     * neither. The two sibling teardowns in the rig pipeline gate their own renderer release on exactly
     * this flag, for exactly this platform rule.
     *
     * @param removeEntity whether this caller may remove entities at all, which only a retired callback
     *                     may not
     */
    private void release(boolean removeEntity) {
        if (this.entityTracker != null) {
            if (removeEntity) {
                this.entityTracker.close();
            }
            this.entityTracker = null;
        }
        if (this.baseEntity != null) {
            if (removeEntity) {
                this.baseEntity.remove();
            }
            this.baseEntity = null;
        }
    }

    @Override
    public @NotNull ModelDecorator<BaseEntityType> getDecorator() {
        return this.modelDecorator;
    }

    @Override
    public @NotNull UUID getUniqueIdentifier() {
        return this.uniqueIdentifier;
    }

    /**
     * {@inheritDoc}
     *
     * <p>A model-only rig naming this model and driving no bones, which is what a component-API model is:
     * the renderer owns the animation and nothing here poses a bone itself.
     */
    @Override
    public @NotNull Rig getRig() {
        return this.rig;
    }
    @Override
    public @NotNull Optional<BaseEntityType> getBaseEntity() {
        return Optional.ofNullable(this.baseEntity);
    }

    @Override
    public void hideForAllExcept(@NotNull Player player) {
        plugin.getServer().
                getOnlinePlayers()
                .forEach(onlinePlayer -> {
                    if(!onlinePlayer.getUniqueId().equals(player.getUniqueId())){
                        hide(onlinePlayer);
                    }else{
                        show(player);
                    }
                });
    }

    @Override
    public void showForAllExcept(@NotNull Player player) {
        plugin.getServer()
                .getOnlinePlayers()
                .forEach(onlinePlayer -> {
                    if(!onlinePlayer.getUniqueId().equals(player.getUniqueId())){
                        show(onlinePlayer);
                    }else{
                        hide(onlinePlayer);
                    }
                });
    }

    /**
     * {@inheritDoc}
     *
     * <p>Bails out when the model is <strong>not</strong> usable, which is the guard this method's own
     * documentation always claimed and the opposite of the one it carried. It used to open with
     * {@code if (isSpawned()) return false;} over an {@link #isSpawned()} that was itself inverted, so
     * the body ran exactly when both fields could be null and two {@code assert}s stood in for the check
     * — on a server, where assertions are disabled, those were NPE candidates rather than guards. Both
     * halves were corrected together, because correcting one of them in isolation changes what the other
     * does; see {@link #isSpawned()}.
     *
     * <h2>Why the two fields are read into locals</h2>
     * {@link #isSpawned()} reads the same two fields, so asking it and then dereferencing them is two
     * reads with a {@link #despawn()} from another thread possible in between — and {@code despawn()} is
     * documented as safe from any thread. The locals make it one read each: the predicate decides about
     * exactly the values that are then used. That is the part an {@code assert} could not carry even
     * with {@code -ea}.
     */
    @Override
    public boolean hide(@NotNull Player player) {
        final ModelHandle handle = this.entityTracker;
        final BaseEntityType entity = this.baseEntity;
        if (!isSpawned(handle, entity)) return false;

        // Answers false for a player the renderer has never seen, which is what the renderer-side
        // presence check used to express before the backend moved behind ModelHandle.
        handle.hide(player);
        player.hideEntity(plugin, entity);
        return true;
    }

    /**
     * {@inheritDoc}
     *
     * <p>The same corrected guard as {@link #hide(Player)}, read once into locals for the same reason.
     */
    @Override
    public boolean show(@NotNull Player player) {
        final ModelHandle handle = this.entityTracker;
        final BaseEntityType entity = this.baseEntity;
        if (!isSpawned(handle, entity)) return false;

        handle.show(player);
        player.showEntity(plugin, entity);
        return true;
    }

    @Override
    public @NotNull Collection<ModelComponent<BaseEntityType>> getComponents() {
        return this.components;
    }

    @Override
    public @NotNull String getName(){
        return this.name;
    }

    @Override
    public @NotNull <ComponentType extends ModelComponent<BaseEntityType>> Collection<ComponentType> getComponentsByType(@NotNull Class<ComponentType> componentType) {
        return this.components
                .stream()
                .filter(componentType::isInstance)
                .map(componentType::cast)
                .toList();
    }

    @Override
    public void addComponent(@NotNull ModelComponent<BaseEntityType> component) {
        this.components.add(component);
    }

    /**
     * {@inheritDoc}
     *
     * <p>A live handle now reports <strong>spawned</strong>. The third condition used to read
     * {@code if (!this.entityTracker.isClosed()) return false;}, which answered "not spawned" for a live
     * tracker and "spawned" for a closed one, and {@code isAlive()} — which
     * {@link pandastic.studio.models.api.model.Model} defines as an alias of this method — inherited it,
     * so it was one bug under two names. It is corrected together with {@link #hide(Player)},
     * {@link #show(Player)} and {@link #start()}, because all four read this one predicate and
     * correcting any of them alone changes what the others do.
     */
    @Override
    public boolean isSpawned() {
        return isSpawned(this.entityTracker, this.baseEntity);
    }

    /**
     * Whether a handle and an entity together describe a model that is in the world and being driven.
     *
     * <p>The whole of {@link #isSpawned()}, as a function of its two inputs rather than of this
     * object's fields. Two things want it that way. A caller that is about to <em>use</em> both of them
     * — {@link #hide(Player)}, {@link #show(Player)}, {@link #start()} — reads each field once into a
     * local and asks about those, so no concurrent {@code despawn()} can land between the decision and
     * the use. And it is the one part of this class a test can reach: constructing a {@code ModelImpl}
     * needs a resolved renderer backend, a loaded {@code JavaPlugin} and a real entity, none of which
     * exists in a pure JVM suite, while this predicate needs neither — and it is the part that was
     * wrong.
     *
     * @param handle the renderer's handle, or {@code null} while nothing is bound
     * @param entity the base entity, or {@code null} while nothing is bound
     * @return whether the pair describes a spawned model
     */
    static boolean isSpawned(@Nullable ModelHandle handle, @Nullable Entity entity) {
        if (handle == null || entity == null) return false;
        if (handle.isClosed()) return false;
        if (entity.isDead()) return false;
        return entity.isValid();
    }

    /**
     * Starts the one task every {@link ModelScheduledComponent} of this model is ticked from.
     *
     * <p>Scheduled on the base entity's own entity scheduler, which is what makes it Folia-safe: the
     * body only runs while the entity exists and always on the region thread that owns it.
     *
     * <h2>What this now does that it never did</h2>
     * It schedules for a <em>live</em> model. With {@link #isSpawned()} inverted, the guard below only
     * ever passed for a model whose tracker was already closed, so three things in here had never
     * happened on a server:
     *
     * <ol>
     *   <li><strong>The body's own gate fires on a model that was alive and is not any more</strong> —
     *       the ordinary end of a model's life. It used to {@code task.cancel()} and then
     *       <em>fall through</em> to tick the components anyway, which is one pass of consumer code over
     *       a model with no entity and a closed handle. It now returns, and it cancels through
     *       {@link #stop()} as well as through the task it was handed: the first body can run before
     *       {@code start()} has finished storing the task, and then {@code stop()} alone would find
     *       nothing to cancel while the running task would never be cancelled at all.</li>
     *   <li><strong>The retired callback can run</strong>, which is why it is no longer
     *       {@code this::despawn}. See {@link #onEntityRetired()}.</li>
     *   <li><strong>A model can hold a task at all</strong>, so {@link #stop()} and
     *       {@code setTask}'s cleanup have something to cancel.</li>
     * </ol>
     */
    @Override
    // getComponentsByType erases the component's own type parameter, so the cast below cannot be
    // checked. It cannot fail either: every element of the list was added through addComponent, whose
    // parameter is a ModelComponent<BaseEntityType>. Carried over from the source project with the
    // comment that justifies it.
    @SuppressWarnings("unchecked")
    public void start() {
        final BaseEntityType entity = this.baseEntity;
        if (!isSpawned(this.entityTracker, entity)) return;

        var scheduledTask = entity.getScheduler().runAtFixedRate(plugin, task -> {
            if (!isSpawned()) {
                task.cancel();
                stop();
                return;
            }

            this.getComponentsByType(ModelScheduledComponent.class)
                    .forEach(component -> ((ModelScheduledComponent<BaseEntityType>) component).onTick());
        }, this::onEntityRetired, 1L, 1L);

        if (scheduledTask != null) {
            this.setTask(scheduledTask, ScheduledTask::cancel);
        }
    }

    @Override
    public void stop() {
        this.getTask().ifPresent(_ -> this.setTask(null, ScheduledTask::cancel));
    }

    /**
     * The renderer's handle on this model, empty while nothing is bound.
     *
     * <p>Every operation the two components perform is guarded by this returning a value, so a call on an
     * unbound model is a no-op rather than an NPE.
     */
    public @NotNull Optional<ModelHandle> getEntityTracker() {
        return Optional.ofNullable(this.entityTracker);
    }

    public @NotNull IntegratedModelsPlugin getPlugin(){
        return plugin;
    }

    public @NotNull Class<BaseEntityType> getBaseEntityType(){
        return entityTypeClass;
    }
}
