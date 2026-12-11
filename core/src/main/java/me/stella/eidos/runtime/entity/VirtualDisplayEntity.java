package me.stella.eidos.runtime.entity;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.runtime.model.DisplayAppearance;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.model.TextAppearance;
import me.stella.eidos.runtime.model.Transform;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Packet-backed virtual display entity ({@code BLOCK_DISPLAY}, {@code ITEM_DISPLAY} or {@code TEXT_DISPLAY}).
 * Created with {@code EidosScope#entities()}; see {@link VirtualEntity} for visibility, sending and lifecycle
 * rules. Viewers need a 1.19.4 or newer client.
 * <p>
 * Every setter below sends nothing from the calling thread: viewers that already see the entity get the change
 * with the next flush, and viewers that see it later get it in the spawn. Setting a value equal to the current
 * one sends nothing, and all setters are ignored after destroy. Type-specific setters ({@link #setTextAppearance},
 * {@link #setText}, {@link #setBlock}, {@link #setItem}) require the matching display type and throw
 * {@link IllegalStateException} otherwise.
 */
public final class VirtualDisplayEntity extends AbstractVirtualEntity {

    /** Maximum teleport interpolation duration in ticks (clamped to 0..59 by the vanilla client). */
    public static final int MAX_TELEPORT_DURATION = 59;

    private static final ItemDisplay.ItemDisplayTransform[] ITEM_TRANSFORMS = ItemDisplay.ItemDisplayTransform.values();

    private volatile Transform transform;
    /** Diff base of the shared dirty-metadata packet: advanced only by a flush, never by a spawn or resync. */
    private volatile Transform lastFlushedTransform;
    private volatile DisplayAppearance appearance;
    private volatile @Nullable TextAppearance textAppearance;
    private volatile @Nullable Material blockMaterial;
    private volatile @Nullable String blockData;
    private volatile @Nullable ItemStack item;
    private volatile int itemDisplayContext = 8; // FIXED
    private volatile int teleportDuration = 0;

    private volatile boolean transformDirty;
    private volatile boolean appearanceDirty;
    private volatile boolean textDirty;
    private volatile boolean contentDirty;
    private volatile boolean teleportDurationDirty;
    /** Set once the duration changes after construction, so a resync resets a client that saw an older value. */
    private volatile boolean teleportDurationChanged;

    /**
     * What a display shows, fixed when the entity is created so its first spawn already carries it. The display
     * type follows from the content.
     */
    public static final class Content {
        private final VirtualEntityType type;
        private final @Nullable TextAppearance text;
        private final @Nullable Material block;
        private final @Nullable String blockData;
        private final @Nullable ItemStack item;
        private final int itemDisplayContext;

        private Content(VirtualEntityType type, @Nullable TextAppearance text, @Nullable Material block,
                        @Nullable String blockData, @Nullable ItemStack item, int itemDisplayContext) {
            this.type = type;
            this.text = text;
            this.block = block;
            this.blockData = blockData;
            this.item = item;
            this.itemDisplayContext = itemDisplayContext;
        }

        public static Content text(TextAppearance text) {
            return new Content(VirtualEntityType.TEXT_DISPLAY,
                    Objects.requireNonNull(text, "text cannot be null"), null, null, null, 8);
        }

        public static Content block(Material block, @Nullable String blockData) {
            return new Content(VirtualEntityType.BLOCK_DISPLAY, null,
                    Objects.requireNonNull(block, "block cannot be null"), blockData, null, 8);
        }

        public static Content item(ItemStack item, ItemDisplay.ItemDisplayTransform transform) {
            return new Content(VirtualEntityType.ITEM_DISPLAY, null, null, null,
                    Objects.requireNonNull(item, "item cannot be null").clone(), contextId(transform));
        }
    }

    /**
     * The vanilla item display context id for {@code transform}. Bukkit declares the constants in the order of
     * the client's ids (NONE = 0 ... FIXED = 8), so the ordinal is the id.
     */
    private static int contextId(ItemDisplay.ItemDisplayTransform transform) {
        return Objects.requireNonNull(transform, "transform cannot be null").ordinal();
    }

    /** Engine-only; plugins create entities through their scope. */
    @ApiStatus.Internal
    public VirtualDisplayEntity(VirtualEntityManager manager,
                         ScopeId owner,
                         int entityId,
                         Content content,
                         EntityPosition initialPosition,
                         Transform initialTransform,
                         DisplayAppearance initialAppearance) {
        super(manager, owner, entityId, Objects.requireNonNull(content, "content cannot be null").type,
                initialPosition);
        this.transform = Objects.requireNonNull(initialTransform, "initialTransform cannot be null");
        this.lastFlushedTransform = this.transform;
        this.appearance = Objects.requireNonNull(initialAppearance, "initialAppearance cannot be null");
        this.textAppearance = content.text;
        this.blockMaterial = content.block;
        this.blockData = content.blockData;
        this.item = content.item;
        this.itemDisplayContext = content.itemDisplayContext;
    }

    @Override
    public boolean requiresDisplayProtocol() {
        return true;
    }

    /**
     * The current transform.
     *
     * @return an immutable transform
     */
    public Transform transform() {
        return transform;
    }

    /**
     * Sets translation, scale, rotation and interpolation. With a positive interpolation duration the client
     * animates from the previous transform to this one over that many ticks.
     *
     * @param newTransform the new transform, not null
     * @throws NullPointerException if {@code newTransform} is null
     */
    public void setTransform(Transform newTransform) {
        Objects.requireNonNull(newTransform, "newTransform cannot be null");
        if (newTransform.equals(this.transform)) {
            return;
        }
        this.transform = newTransform;
        this.transformDirty = true;
        markMetadataDirty();
    }

    /**
     * The current appearance.
     *
     * @return an immutable appearance
     */
    public DisplayAppearance appearance() {
        return appearance;
    }

    /**
     * Sets billboard, brightness, glow, shadow, view range and culling bounds.
     *
     * @param newAppearance the new appearance, not null
     * @throws NullPointerException if {@code newAppearance} is null
     */
    public void setAppearance(DisplayAppearance newAppearance) {
        Objects.requireNonNull(newAppearance, "newAppearance cannot be null");
        if (newAppearance.equals(this.appearance)) {
            return;
        }
        this.appearance = newAppearance;
        this.appearanceDirty = true;
        markMetadataDirty();
    }

    private void requireType(VirtualEntityType expected, String operation) {
        if (type() != expected) {
            throw new IllegalStateException(
                    operation + " requires " + expected + " (this display is " + type() + ")");
        }
    }

    @Nullable
    /**
     * The current text style of a text display.
     *
     * @return the text appearance, or {@code null} when this is not a text display
     */
    public TextAppearance textAppearance() {
        return textAppearance;
    }

    /**
     * Sets the text and style of a {@code TEXT_DISPLAY}.
     *
     * @param newText the new text appearance, not null
     * @throws IllegalStateException if this entity is not a {@code TEXT_DISPLAY}
     * @throws NullPointerException  if {@code newText} is null
     */
    public void setTextAppearance(TextAppearance newText) {
        requireType(VirtualEntityType.TEXT_DISPLAY, "setTextAppearance");
        Objects.requireNonNull(newText, "newText cannot be null");
        if (newText.equals(this.textAppearance)) {
            return;
        }
        this.textAppearance = newText;
        this.textDirty = true;
        markMetadataDirty();
    }

    /**
     * Replaces the text of a {@code TEXT_DISPLAY} while keeping its current styling (line width, background,
     * opacity and style flags).
     *
     * @param text the new text, not null
     * @throws IllegalStateException if this entity is not a {@code TEXT_DISPLAY}
     * @throws NullPointerException  if {@code text} is null
     */
    public void setText(Component text) {
        requireType(VirtualEntityType.TEXT_DISPLAY, "setText");
        Objects.requireNonNull(text, "text cannot be null");
        TextAppearance current = this.textAppearance;
        setTextAppearance(current != null ? current.withText(text) : TextAppearance.of(text));
    }

    /** The current block material of a block display, or {@code null}. */
    public @Nullable Material blockMaterial() {
        return blockMaterial;
    }

    /** The current Bukkit block-data string of a block display, or {@code null}. */
    public @Nullable String blockData() {
        return blockData;
    }

    /**
     * Sets the block of a {@code BLOCK_DISPLAY} using {@code material}'s default block state (clearing any
     * previous {@code blockData}); {@code null} shows air.
     *
     * @throws IllegalStateException if this entity is not a {@code BLOCK_DISPLAY}
     */
    public void setBlock(@Nullable Material material) {
        setBlock(material, null);
    }

    /**
     * Sets the block of a {@code BLOCK_DISPLAY}; viewers that already see the entity get the new block with the
     * next flush. {@code blockData} wins over {@code material}; both {@code null} shows air.
     *
     * @throws IllegalStateException if this entity is not a {@code BLOCK_DISPLAY}
     */
    public void setBlock(@Nullable Material material, @Nullable String blockData) {
        requireType(VirtualEntityType.BLOCK_DISPLAY, "setBlock");
        if (this.blockMaterial == material && Objects.equals(this.blockData, blockData)) {
            return;
        }
        this.blockMaterial = material;
        this.blockData = blockData;
        this.contentDirty = true;
        markMetadataDirty();
    }

    /** A copy of the current item of an item display, or {@code null} if cleared or not an item display. */
    public @Nullable ItemStack item() {
        ItemStack current = this.item;
        return current == null ? null : current.clone();
    }

    /** The current item display transform of an item display. */
    public ItemDisplay.ItemDisplayTransform itemDisplayTransform() {
        int id = this.itemDisplayContext;
        return id >= 0 && id < ITEM_TRANSFORMS.length
                ? ITEM_TRANSFORMS[id]
                : ItemDisplay.ItemDisplayTransform.FIXED;
    }

    /**
     * Sets the stack of an {@code ITEM_DISPLAY} while keeping its current display transform; {@code null} shows
     * nothing.
     *
     * @throws IllegalStateException if this entity is not an {@code ITEM_DISPLAY}
     */
    public void setItem(@Nullable ItemStack item) {
        requireType(VirtualEntityType.ITEM_DISPLAY, "setItem");
        setItem(item, itemDisplayTransform());
    }

    /**
     * Sets the stack and display transform of an {@code ITEM_DISPLAY}; viewers that already see the entity get
     * the change with the next flush. A {@code null} item shows nothing.
     *
     * @throws IllegalStateException if this entity is not an {@code ITEM_DISPLAY}
     * @throws NullPointerException  if {@code transform} is null
     */
    public void setItem(@Nullable ItemStack item, ItemDisplay.ItemDisplayTransform transform) {
        requireType(VirtualEntityType.ITEM_DISPLAY, "setItem");
        int itemDisplayContext = contextId(transform);
        if (this.itemDisplayContext == itemDisplayContext && Objects.equals(this.item, item)) {
            return;
        }
        this.item = item == null ? null : item.clone();
        this.itemDisplayContext = itemDisplayContext;
        this.contentDirty = true;
        markMetadataDirty();
    }

    /** How long in ticks (0..{@value #MAX_TELEPORT_DURATION}) the client interpolates position changes. */
    public int teleportDuration() {
        return teleportDuration;
    }

    /**
     * Sets how long the client interpolates position changes (teleports) of this display.
     *
     * @param teleportDuration duration in ticks; clamped to {@code 0..59} (the vanilla client limit)
     */
    public void setTeleportDuration(int teleportDuration) {
        int next = Math.max(0, Math.min(MAX_TELEPORT_DURATION, teleportDuration));
        if (next == this.teleportDuration) {
            return;
        }
        this.teleportDuration = next;
        this.teleportDurationChanged = true;
        this.teleportDurationDirty = true;
        markMetadataDirty();
    }

    @Override
    protected int metadataFingerprint() {
        return Objects.hash(transform, appearance, textAppearance, blockMaterial, blockData, item, itemDisplayContext, teleportDuration);
    }

    @Override
    protected List<Object> buildSpawnPackets(EntityPosition at) {
        return bridge.createDisplaySpawnPackets(
                entityId(), entityUuid(), type(), at,
                transform, appearance, textAppearance,
                blockMaterial, blockData, item, itemDisplayContext, teleportDuration
        );
    }

    @Override
    protected List<Object> buildDirtyMetadataPackets() {
        List<Object> packets = new ArrayList<>(3);
        if (transformDirty) {
            transformDirty = false;
            Transform next = this.transform;
            Transform prev = this.lastFlushedTransform;
            Object pkt = bridge.createDisplayTransformPacket(
                    entityId(), prev, next, next.interpolationDuration() > 0
            );
            this.lastFlushedTransform = next;
            if (pkt != null) {
                packets.add(pkt);
            }
        }
        if (appearanceDirty) {
            appearanceDirty = false;
            packets.add(bridge.createDisplayAppearancePacket(entityId(), appearance, transform.interpolationDuration()));
        }
        if (textDirty && type() == VirtualEntityType.TEXT_DISPLAY && textAppearance != null) {
            textDirty = false;
            packets.add(bridge.createDisplayTextPacket(entityId(), textAppearance));
        }
        if (contentDirty) {
            contentDirty = false;
            addContent(packets);
        }
        if (teleportDurationDirty) {
            teleportDurationDirty = false;
            packets.add(bridge.createDisplayTeleportDurationPacket(entityId(), teleportDuration));
        }
        return packets;
    }

    @Override
    protected List<Object> buildResyncMetadataPackets(int recommendedInterpolationTicks) {
        List<Object> packets = new ArrayList<>(3);
        Transform current = this.transform;
        Transform resyncTransform = current.withInterpolationDuration(
                Math.max(current.interpolationDuration(), recommendedInterpolationTicks)
        );
        Object transformPkt = bridge.createDisplayTransformPacket(
                entityId(), null, resyncTransform, resyncTransform.interpolationDuration() > 0
        );
        if (transformPkt != null) {
            packets.add(transformPkt);
        }
        DisplayAppearance currentAppearance = this.appearance;
        if (!DisplayAppearance.DEFAULT.equals(currentAppearance)) {
            packets.add(bridge.createDisplayAppearancePacket(
                    entityId(), currentAppearance, resyncTransform.interpolationDuration()
            ));
        }
        TextAppearance currentText = this.textAppearance;
        if (type() == VirtualEntityType.TEXT_DISPLAY && currentText != null) {
            packets.add(bridge.createDisplayTextPacket(entityId(), currentText));
        }
        addContent(packets);
        if (teleportDuration > 0 || teleportDurationChanged) {
            packets.add(bridge.createDisplayTeleportDurationPacket(entityId(), teleportDuration));
        }
        return packets;
    }

    private void addContent(List<Object> packets) {
        Object content = bridge.createDisplayContentPacket(
                entityId(), type(), blockMaterial, blockData, item, itemDisplayContext
        );
        if (content != null) {
            packets.add(content);
        }
    }
}
