package pandastic.studio.models.api.model.component.decoration;

import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.jetbrains.annotations.NotNull;
import pandastic.studio.models.api.model.component.ModelComponent;

/**
 * The visual state of an {@link pandastic.studio.models.api.model.EntityModel}, as a component.
 *
 * <h2>This and {@code Model}'s flat setters are one vocabulary, not two</h2>
 * Every operation here is reached by exactly one method on
 * {@link pandastic.studio.models.api.model.Model}, and {@code EntityModel} is where the two are tied
 * together. That is the whole contract: {@code model.setGlow(false)} and
 * {@code model.getDecorator().setGlowing(false)} are the same call, and neither is the "real" one.
 *
 * <p>Two names differ on each side and both differences are historical rather than meaningful —
 * {@code setGlow}/{@code setGlowing} and {@code setGlint}/{@code setEnchantmentGlint}. New operations
 * follow the name of their whole-model namesake <em>on this interface</em>, which is why the per-bone
 * outline below is {@code setBoneGlowing} here and {@code setBoneGlow} there: each interface stays
 * internally consistent, and {@code EntityModel} carries the one mapping.
 *
 * <h2>The six at the bottom arrived in 2.1.0, and what their absence cost</h2>
 * Until then this interface expressed ten operations and {@code Model} expressed fourteen plus the
 * per-bone four, so {@code EntityModel} had nothing to route the difference to and left
 * {@code clearTint}, {@code setVisible} and all four per-bone operations at {@code Model}'s no-op
 * default. A consumer calling {@code model.setBoneGlow("lamp", false)} on a component-API model
 * therefore got silence — no effect, no refusal and nothing to point at — which is precisely the shape
 * of failure this project refuses. They are declared here rather than defaulted so that an
 * implementation cannot acquire the same silence by omission.
 *
 * <h2>Threads</h2>
 * Every operation touches renderer state belonging to the model's base entity, so all of them run on
 * the thread that owns that entity. A call on a model with nothing bound is a no-op rather than a
 * failure.
 */
public interface ModelDecorator<BaseEntityType extends Entity> extends ModelComponent<BaseEntityType> {

    void setScale(float scale);

    void setDamageTint(int rgb);

    void setGlowColor(int rgb);

    void setGlowing(boolean glowing);

    void setEnchantmentGlint(boolean enchanted);

    void setBillboard(@NotNull Display.Billboard billboard);

    void setBrightness(int blockLightLevel, int skyLightLevel);

    void setViewRange(float viewRange);

    void setTint(int rgb);

    void setRotation(float x, float y);

    /**
     * Removes the model tint.
     *
     * <p><strong>Not idempotent</strong>, and that is the renderer's own semantics rather than this
     * layer's choice: a clear is an <em>undo</em> of the last tint, so two clears for one tint put the
     * earlier colour back. A caller that needs a reset it can repeat should push the resting colour
     * through {@link #setTint(int)}, which is a plain assignment.
     */
    void clearTint();

    /** Shows or hides every bone of the model, without changing who counts as a viewer of it. */
    void setVisible(boolean visible);

    /**
     * Shows or hides one rendered bone and its children.
     *
     * <p>Named against the renderer's own bone identifiers, matched the way the renderer matches them.
     * A bone the model draws nothing for — a pure grouping node — has no display to hide, so the call
     * reaches its children through the hierarchy and nothing else.
     *
     * @param boneName the bone to hide
     * @param visible  whether it and its children are drawn
     */
    void setBoneVisible(@NotNull String boneName, boolean visible);

    /**
     * Tints one rendered bone and its children. The RGB value uses {@code 0xRRGGBB}.
     *
     * @param boneName the bone to tint
     * @param rgb      the colour
     */
    void setBoneTint(@NotNull String boneName, int rgb);

    /**
     * Removes the tint from one rendered bone and its children.
     *
     * <p>{@link #clearTint()}'s undo semantics, per bone. See there.
     *
     * @param boneName the bone to clear
     */
    void clearBoneTint(@NotNull String boneName);

    /**
     * Enables or disables the glow outline on one rendered bone and its children.
     *
     * <p>{@code false} is a first-class assignment rather than an undo, so an outline turned on by this
     * is turned off by the same call with {@code false} — however many times it was turned on.
     *
     * @param boneName the bone to outline
     * @param glowing  whether it and its children glow
     */
    void setBoneGlowing(@NotNull String boneName, boolean glowing);

}
