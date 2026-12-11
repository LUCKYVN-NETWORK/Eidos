package me.stella.eidos.nms.v1_21_11.packet;

import me.stella.eidos.nms.v1_21_11.PaperBridge2111;
import me.stella.eidos.nms.v1_21_11.testsupport.ServerLibs;
import me.stella.eidos.runtime.entity.VirtualEntityType;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A spawned entity looks where its body looks: vanilla seeds the head yaw with the body yaw. */
class SpawnHeadYawTest {

    @BeforeAll
    static void requireServerLibraries() {
        ServerLibs.assumeAvailable();
        ServerLibs.bootRegistries();
    }

    @Test
    void addEntityPacketCarriesTheBodyYawAsHeadYaw() {
        PaperBridge2111 bridge = new PaperBridge2111();
        for (float yaw : new float[]{0.0f, 45.0f, 135.5f, -90.0f, 179.0f}) {
            Object packet = bridge.createAddEntityPacket(7, UUID.randomUUID(), VirtualEntityType.ARMOR_STAND,
                    1.0, 64.0, 2.0, yaw, 10.0f);
            ClientboundAddEntityPacket add = (ClientboundAddEntityPacket) packet;
            assertEquals(add.getYRot(), add.getYHeadRot(), 0.0f, "head yaw for body yaw " + yaw);
        }
        ClientboundAddEntityPacket turned = (ClientboundAddEntityPacket) bridge.createAddEntityPacket(
                7, UUID.randomUUID(), VirtualEntityType.ARMOR_STAND, 1.0, 64.0, 2.0, 135.5f, 10.0f);
        assertTrue(turned.getYHeadRot() != 0.0f, "a turned entity must not spawn facing north");
    }
}
