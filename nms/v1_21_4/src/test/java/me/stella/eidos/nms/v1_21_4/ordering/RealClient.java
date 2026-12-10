package me.stella.eidos.nms.v1_21_4.ordering;

import net.minecraft.core.Rotations;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.VecDeltaCodec;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.phys.Vec3;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * The state a vanilla 1.21.4 client keeps per entity, driven by REAL packet objects in delivery order. It is a
 * transcription of the client's handlers, not a running client: add-entity places the entity and resets its
 * delta codec, a relative move decodes through the real {@link VecDeltaCodec} (base + fixed-point delta) and
 * stores the result as the new base, a position sync stores an absolute position and base, entity data
 * overwrites the listed fields, remove drops the entity, and packets for unknown entities are ignored.
 */
final class RealClient {

    static final class Ent {
        final VecDeltaCodec codec = new VecDeltaCodec();
        Vec3 pos;
        final Map<Integer, String> meta = new TreeMap<>();
    }

    private static final Field MOVE_ENTITY_ID = moveEntityId();

    private final Map<Integer, Ent> entities = new HashMap<>();
    private long sends;
    private long packets;
    private long ignored;
    private long lastReceiveNanos = System.nanoTime();

    private static Field moveEntityId() {
        try {
            Field field = ClientboundMoveEntityPacket.class.getDeclaredField("entityId");
            field.setAccessible(true);
            return field;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    synchronized void receive(Object packet) {
        sends++;
        lastReceiveNanos = System.nanoTime();
        apply((Packet<?>) packet);
    }

    private final java.util.List<String> log = new java.util.ArrayList<>();

    /** Delivery-order description of every packet applied, one entry per (inner) packet. */
    synchronized java.util.List<String> deliveryLog() {
        return new java.util.ArrayList<>(log);
    }

    private static String kind(Packet<?> packet) {
        if (packet instanceof ClientboundAddEntityPacket add) {
            return "ADD#" + add.getId() + "@" + add.getX();
        } else if (packet instanceof ClientboundMoveEntityPacket move) {
            return "DELTA#" + entityId(move) + "(" + move.getXa() + ")";
        } else if (packet instanceof ClientboundEntityPositionSyncPacket sync) {
            return "SYNC#" + sync.id() + "@" + sync.values().position().x;
        } else if (packet instanceof ClientboundSetEntityDataPacket data) {
            StringBuilder b = new StringBuilder("META#" + data.id() + "[");
            for (SynchedEntityData.DataValue<?> value : data.packedItems()) {
                b.append(value.id()).append('=').append(describe(value.value())).append(';');
            }
            return b.append(']').toString();
        } else if (packet instanceof ClientboundRemoveEntitiesPacket remove) {
            return "REMOVE" + remove.getEntityIds();
        }
        return packet.getClass().getSimpleName();
    }

    private void apply(Packet<?> packet) {
        if (!(packet instanceof ClientboundBundlePacket)) {
            log.add(kind(packet));
        }
        packets++;
        if (packet instanceof ClientboundBundlePacket bundle) {
            for (Packet<?> inner : bundle.subPackets()) {
                apply(inner);
            }
        } else if (packet instanceof ClientboundAddEntityPacket add) {
            Ent ent = new Ent();
            ent.pos = new Vec3(add.getX(), add.getY(), add.getZ());
            ent.codec.setBase(ent.pos);
            entities.put(add.getId(), ent);
        } else if (packet instanceof ClientboundMoveEntityPacket move) {
            Ent ent = entities.get(entityId(move));
            if (ent == null) {
                ignored++;
                return;
            }
            if (move.hasPosition()) {
                Vec3 next = ent.codec.decode(move.getXa(), move.getYa(), move.getZa());
                ent.codec.setBase(next);
                ent.pos = next;
            }
        } else if (packet instanceof ClientboundEntityPositionSyncPacket sync) {
            Ent ent = entities.get(sync.id());
            if (ent == null) {
                ignored++;
                return;
            }
            ent.pos = sync.values().position();
            ent.codec.setBase(ent.pos);
        } else if (packet instanceof ClientboundSetEntityDataPacket data) {
            Ent ent = entities.get(data.id());
            if (ent == null) {
                ignored++;
                return;
            }
            for (SynchedEntityData.DataValue<?> value : data.packedItems()) {
                ent.meta.put(value.id(), describe(value.value()));
            }
        } else if (packet instanceof ClientboundRemoveEntitiesPacket remove) {
            for (int i = 0; i < remove.getEntityIds().size(); i++) {
                entities.remove(remove.getEntityIds().getInt(i));
            }
        } else {
            ignored++;
        }
    }

    static String describe(Object value) {
        if (value instanceof Rotations r) {
            return r.getX() + "," + r.getY() + "," + r.getZ();
        }
        return String.valueOf(value);
    }

    private static int entityId(ClientboundMoveEntityPacket move) {
        try {
            return MOVE_ENTITY_ID.getInt(move);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    synchronized boolean has(int id) {
        return entities.containsKey(id);
    }

    synchronized Vec3 position(int id) {
        Ent ent = entities.get(id);
        return ent == null ? null : ent.pos;
    }

    synchronized Map<Integer, String> meta(int id) {
        Ent ent = entities.get(id);
        return ent == null ? null : new TreeMap<>(ent.meta);
    }

    synchronized long sends() {
        return sends;
    }

    synchronized long packets() {
        return packets;
    }

    synchronized long ignored() {
        return ignored;
    }

    synchronized long lastReceiveNanos() {
        return lastReceiveNanos;
    }

    synchronized long millisSinceLastReceive() {
        return (System.nanoTime() - lastReceiveNanos) / 1_000_000L;
    }
}
