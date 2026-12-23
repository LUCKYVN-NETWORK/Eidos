package me.stella.eidos.nms.v26_3.packet;

import me.stella.eidos.nms.v26_3.PaperBridge263;
import me.stella.eidos.nms.v26_3.testsupport.ServerLibs;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.tracking.RelativeMoveTracker;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket;
import net.minecraft.network.protocol.game.ClientboundSetPassengersPacket;
import net.minecraft.network.protocol.game.VecDelta;
import net.minecraft.network.protocol.game.VecDeltaCodec;
import net.minecraft.world.entity.PositionPath;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import static io.netty.buffer.Unpooled.buffer;
import static org.junit.jupiter.api.Assertions.*;

/** Movement, head rotation and passenger packets through their real stream codecs, as the wire carries them. */
class WireFormat263Test {

    private static final short[][] DELTAS = {
            {1, 2, 3},
            {-1, -2, -3},
            {Short.MIN_VALUE, Short.MAX_VALUE, -4096},
            {Short.MAX_VALUE, Short.MIN_VALUE, 4096},
            {0, -300, 0}
    };
    private static final byte[][] ROTATIONS = {{0, 0}, {64, -16}, {-128, 127}, {127, -128}};

    @BeforeAll
    static void requireServerLibraries() {
        ServerLibs.assumeAvailable();
        ServerLibs.bootRegistries();
    }

    /** Encodes {@code packet}, lets {@code wire} read a copy of the bytes, and returns the decoded packet. */
    private static <T> T roundTrip(StreamCodec<FriendlyByteBuf, T> codec, T packet, Consumer<FriendlyByteBuf> wire) {
        FriendlyByteBuf buf = new FriendlyByteBuf(buffer());
        try {
            codec.encode(buf, packet);
            if (wire != null) {
                FriendlyByteBuf copy = new FriendlyByteBuf(buf.duplicate());
                wire.accept(copy);
                assertEquals(0, copy.readableBytes(), "unexpected trailing bytes");
            }
            T decoded = codec.decode(buf);
            assertEquals(0, buf.readableBytes(), "the decoder left bytes behind");
            return decoded;
        } finally {
            buf.release();
        }
    }

    private static Object move(int id, short[] d, byte[] r, boolean hasPos, boolean hasRot) {
        return new PaperBridge263().createRelativeMovePacket(id, d[0], d[1], d[2], r[0], r[1], hasPos, hasRot);
    }

    private static void assertLinear(ClientboundMoveEntityPacket packet, short[] d) {
        VecDelta.Linear linear = assertInstanceOf(VecDelta.Linear.class, packet.getPositionDelta());
        assertEquals(d[0], linear.xa(), "dx");
        assertEquals(d[1], linear.ya(), "dy");
        assertEquals(d[2], linear.za(), "dz");
        assertEquals(0, linear.stepCount(), "a linear delta carries no path steps");
        assertInstanceOf(PositionPath.Linear.class, linear.decode(new VecDeltaCodec()));
    }

    private static void assertShorts(FriendlyByteBuf wire, short[] d) {
        assertEquals(d[0], wire.readShort(), "wire dx");
        assertEquals(d[1], wire.readShort(), "wire dy");
        assertEquals(d[2], wire.readShort(), "wire dz");
    }

    private static void assertRotation(ClientboundMoveEntityPacket packet, byte[] r) {
        assertEquals(r[0] * 360.0f / 256.0f, packet.getYRot(), 0.0f, "yaw");
        assertEquals(r[1] * 360.0f / 256.0f, packet.getXRot(), 0.0f, "pitch");
    }

    @Test
    void positionOnlyMoveRoundTrips() {
        for (short[] d : DELTAS) {
            ClientboundMoveEntityPacket.Pos decoded = roundTrip(ClientboundMoveEntityPacket.Pos.STREAM_CODEC,
                    (ClientboundMoveEntityPacket.Pos) move(300, d, ROTATIONS[1], true, false), wire -> {
                        assertEquals(300, wire.readVarInt());
                        assertEquals(0, wire.readVarInt(), "off the ground, no path steps");
                        assertShorts(wire, d);
                    });
            assertTrue(decoded.hasPosition());
            assertFalse(decoded.hasRotation());
            assertFalse(decoded.isOnGround());
            assertLinear(decoded, d);
        }
    }

    @Test
    void positionAndRotationMoveRoundTrips() {
        for (short[] d : DELTAS) {
            for (byte[] r : ROTATIONS) {
                ClientboundMoveEntityPacket.PosRot decoded = roundTrip(ClientboundMoveEntityPacket.PosRot.STREAM_CODEC,
                        (ClientboundMoveEntityPacket.PosRot) move(301, d, r, true, true), wire -> {
                            assertEquals(301, wire.readVarInt());
                            assertEquals(0, wire.readVarInt(), "off the ground, no path steps");
                            assertShorts(wire, d);
                            assertEquals(r[0], wire.readByte(), "wire yaw");
                            assertEquals(r[1], wire.readByte(), "wire pitch");
                        });
                assertTrue(decoded.hasPosition());
                assertTrue(decoded.hasRotation());
                assertFalse(decoded.isOnGround());
                assertLinear(decoded, d);
                assertRotation(decoded, r);
            }
        }
    }

    @Test
    void rotationOnlyMoveRoundTrips() {
        for (byte[] r : ROTATIONS) {
            ClientboundMoveEntityPacket.Rot decoded = roundTrip(ClientboundMoveEntityPacket.Rot.STREAM_CODEC,
                    (ClientboundMoveEntityPacket.Rot) move(302, DELTAS[0], r, false, true), wire -> {
                        assertEquals(302, wire.readVarInt());
                        assertFalse(wire.readBoolean(), "off the ground");
                        assertEquals(r[0], wire.readByte(), "wire yaw");
                        assertEquals(r[1], wire.readByte(), "wire pitch");
                    });
            assertFalse(decoded.hasPosition());
            assertTrue(decoded.hasRotation());
            assertFalse(decoded.isOnGround());
            assertRotation(decoded, r);
        }
    }

    @Test
    void positionSyncRoundTripsExactly() {
        double[][] positions = {{0, 0, 0}, {1.5, 64.0625, -2.75}, {-29_999_983.123456789, -64.000001, 29_999_983.9}};
        float[][] rotations = {{0.0f, 0.0f}, {135.5f, -89.9f}, {-721.25f, 90.0f}};
        for (double[] p : positions) {
            for (float[] r : rotations) {
                ClientboundEntityPositionSyncPacket decoded = roundTrip(ClientboundEntityPositionSyncPacket.STREAM_CODEC,
                        (ClientboundEntityPositionSyncPacket) new PaperBridge263()
                                .createPositionSyncPacket(303, p[0], p[1], p[2], r[0], r[1]), null);
                assertEquals(303, decoded.id());
                assertInstanceOf(PositionPath.Linear.class, decoded.position());
                assertEquals(new Vec3(p[0], p[1], p[2]), decoded.position().endPosition());
                assertEquals(r[0], decoded.yRot(), 0.0f, "yaw");
                assertEquals(r[1], decoded.xRot(), 0.0f, "pitch");
                assertFalse(decoded.onGround());
            }
        }
    }

    /**
     * Core's tracker decides between a relative move and a sync, and computes the delta. The server's
     * {@link VecDeltaCodec} must make the same decision and compute the same shorts from the same two positions.
     */
    @Test
    void coreFixedPointEncodingMatchesVecDeltaCodec() {
        PaperBridge263 bridge = new PaperBridge263();
        Random random = new Random(0x263L);
        UUID world = UUID.randomUUID();
        UUID viewer = UUID.randomUUID();
        int relative = 0;
        int absolute = 0;
        for (int i = 0; i < 20_000; i++) {
            double range = i % 2 == 0 ? 1_000.0 : 29_999_000.0;
            Vec3 from = new Vec3(spread(random, range), spread(random, 2_048.0), spread(random, range));
            // Up to 9 blocks each way: both sides of the 8-block limit of a relative move.
            Vec3 to = from.add(spread(random, 9.0), spread(random, 9.0), spread(random, 9.0));
            EntityPosition target = EntityPosition.of(world, to.x, to.y, to.z);

            RelativeMoveTracker tracker = new RelativeMoveTracker();
            tracker.begin(bridge, 1, target, true); // the first batch of a tracker is always a sync
            tracker.anchor(viewer, EntityPosition.of(world, from.x, from.y, from.z));
            Object packet = tracker.begin(bridge, 1, target, true).packetFor(viewer);

            VecDeltaCodec codec = new VecDeltaCodec();
            codec.setBase(from);
            VecDelta expected = codec.tryEncode(to);
            String context = "from " + from + " to " + to;
            if (expected == null) {
                assertInstanceOf(ClientboundEntityPositionSyncPacket.class, packet, context);
                absolute++;
                continue;
            }
            ClientboundMoveEntityPacket moved = assertInstanceOf(ClientboundMoveEntityPacket.class, packet, context);
            assertEquals(expected, moved.getPositionDelta(), context);
            Vec3 landed = moved.getPositionDelta().decode(codec).endPosition();
            assertEquals(to.x, landed.x, 1.0 / 4096.0, context);
            assertEquals(to.y, landed.y, 1.0 / 4096.0, context);
            assertEquals(to.z, landed.z, 1.0 / 4096.0, context);
            relative++;
        }
        assertTrue(relative > 1_000 && absolute > 1_000, "both outcomes exercised: " + relative + "/" + absolute);
    }

    private static double spread(Random random, double range) {
        return (random.nextDouble() * 2.0 - 1.0) * range;
    }

    @Test
    void headRotationRoundTrips() {
        float[] yaws = {0.0f, 1.0f, 90.0f, 179.0f, 180.0f, -90.0f, -1.0f, 359.9f, 725.0f};
        for (float yaw : yaws) {
            byte packed = (byte) Math.floor(yaw * 256.0f / 360.0f);
            ClientboundRotateHeadPacket built =
                    (ClientboundRotateHeadPacket) new PaperBridge263().createHeadRotationPacket(70_000, yaw);
            ClientboundRotateHeadPacket decoded = roundTrip(ClientboundRotateHeadPacket.STREAM_CODEC, built, wire -> {
                assertEquals(70_000, wire.readVarInt());
                assertEquals(packed, wire.readByte(), "packed yaw " + yaw);
            });
            assertEquals(packed * 360.0f / 256.0f, decoded.getYHeadRot(), 0.0f, "yaw " + yaw);
        }
    }

    @Test
    void passengersRoundTripIncludingEmptyAndLargeLists() {
        int[][] lists = {
                {},
                {5},
                {Integer.MAX_VALUE, -1, 128},
                IntStream.range(0, 500).map(i -> Integer.MIN_VALUE + i).toArray()
        };
        for (int[] passengers : lists) {
            ClientboundSetPassengersPacket built = (ClientboundSetPassengersPacket)
                    new PaperBridge263().createPassengersPacket(Integer.MAX_VALUE, passengers);
            ClientboundSetPassengersPacket decoded =
                    roundTrip(ClientboundSetPassengersPacket.STREAM_CODEC, built, wire -> {
                        assertEquals(Integer.MAX_VALUE, wire.readVarInt());
                        assertArrayEquals(passengers, wire.readVarIntArray());
                    });
            assertEquals(Integer.MAX_VALUE, decoded.getVehicle());
            assertArrayEquals(passengers, decoded.getPassengers());
        }
    }
}
