package me.stella.eidos.effects.sfx;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.effects.hud.BossBarPatch;
import me.stella.eidos.effects.sfx.dictionary.ClientSoundMirror;
import me.stella.eidos.effects.sfx.dictionary.EsdxIndex;
import me.stella.eidos.effects.sfx.dictionary.SyntheticDictionaryFixtures;
import me.stella.eidos.effects.sfx.dictionary.VanillaSoundDictionary;
import me.stella.eidos.effects.sfx.dictionary.WaveBankStore;
import me.stella.eidos.effects.sfx.dsp.CompiledSfx;
import me.stella.eidos.effects.sfx.dsp.SfxInstrument;
import me.stella.eidos.effects.sfx.dsp.SfxInstrumentPalette;
import me.stella.eidos.effects.sfx.runtime.PacketSfxDispatcher;
import me.stella.eidos.effects.sfx.runtime.SfxRegistry;
import me.stella.eidos.effects.sound.SoundPriority;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.platform.bridge.PlatformBridge;
import me.stella.eidos.platform.network.ConnectionTrafficShaper;
import me.stella.eidos.platform.network.PacketPriority;
import me.stella.eidos.platform.network.SwiftNetworkProfile;
import me.stella.eidos.platform.network.TrafficShaperConfig;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.runtime.entity.VirtualEntityType;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.DisplayAppearance;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.model.TextAppearance;
import me.stella.eidos.runtime.model.Transform;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class PacketSfxDispatcherTest {

    private record DetailedSound(String key, double x, double y, double z, float volume, float pitch, long seed) {
    }

    /** Delegates to {@link FakePlatformBridge} while recording exact pitch/volume/seed parameters. */
    private static final class RecordingBridge implements PlatformBridge {
        private final FakePlatformBridge delegate;
        private final List<DetailedSound> detailedSounds = new CopyOnWriteArrayList<>();

        private RecordingBridge(FakePlatformBridge delegate) {
            this.delegate = delegate;
        }

        @Override public int protocolKey() { return delegate.protocolKey(); }
        @Override public String targetVersion() { return delegate.targetVersion(); }
        @Override public int nextEntityId() { return delegate.nextEntityId(); }
        @Override public @Nullable Object resolveConnectionHandle(Player viewer) { return delegate.resolveConnectionHandle(viewer); }
        @Override public boolean isHandleConnected(@Nullable Object handle) { return delegate.isHandleConnected(handle); }
        @Override public boolean isHandleWritable(@Nullable Object handle) { return delegate.isHandleWritable(handle); }
        @Override public long pendingOutboundBytes(@Nullable Object handle) { return delegate.pendingOutboundBytes(handle); }
        @Override public int packetCount(@Nullable List<Object> packets) { return delegate.packetCount(packets); }
        @Override public int estimatePacketBytes(@Nullable Object packet) { return delegate.estimatePacketBytes(packet); }
        @Override public void sendPacket(Player viewer, Object packet) { delegate.sendPacket(viewer, packet); }
        @Override public void sendPacketToHandle(@Nullable Object handle, Object packet) { delegate.sendPacketToHandle(handle, packet); }
        @Override public List<Object> coalesce(List<Object> packets) { return delegate.coalesce(packets); }
        @Override public List<Object> coalesceBounded(List<Object> packets, int max) { return delegate.coalesceBounded(packets, max); }
        @Override public Object createAddEntityPacket(int id, UUID u, VirtualEntityType t, double x, double y, double z, float yaw, float p) { return delegate.createAddEntityPacket(id, u, t, x, y, z, yaw, p); }
        @Override public Object createPositionSyncPacket(int id, double x, double y, double z, float yaw, float p) { return delegate.createPositionSyncPacket(id, x, y, z, yaw, p); }
        @Override public Object createRelativeMovePacket(int id, short dx, short dy, short dz, byte yb, byte pb, boolean hp, boolean hr) { return delegate.createRelativeMovePacket(id, dx, dy, dz, yb, pb, hp, hr); }
        @Override public Object createRemoveEntitiesPacket(int[] ids) { return delegate.createRemoveEntitiesPacket(ids); }
        @Override public Object createEntityMotionPacket(int id, double vx, double vy, double vz) { return delegate.createEntityMotionPacket(id, vx, vy, vz); }
        @Override public List<Object> createArmorStandSpawnPackets(int id, UUID u, EntityPosition pos, ArmorStandState s) { return delegate.createArmorStandSpawnPackets(id, u, pos, s); }
        @Override public List<Object> createArmorStandMetadataPackets(int id, ArmorStandState s) { return delegate.createArmorStandMetadataPackets(id, s); }
        @Override public Object createArmorStandScalePacket(int id, double s) { return delegate.createArmorStandScalePacket(id, s); }
        @Override public Object createEquipmentPacket(int id, Map<EquipmentSlot, ItemStack> e) { return delegate.createEquipmentPacket(id, e); }
        @Override public Object createPassengersPacket(int id, int[] p) { return delegate.createPassengersPacket(id, p); }
        @Override public List<Object> createDisplaySpawnPackets(int id, UUID u, VirtualEntityType t, EntityPosition p, Transform tr, DisplayAppearance a, @Nullable TextAppearance tx, @Nullable Material m, @Nullable String bd, @Nullable ItemStack it, int ctx, int td) { return delegate.createDisplaySpawnPackets(id, u, t, p, tr, a, tx, m, bd, it, ctx, td); }
        @Override public @Nullable Object createDisplayTransformPacket(int id, @Nullable Transform prev, Transform next, boolean si) { return delegate.createDisplayTransformPacket(id, prev, next, si); }
        @Override public Object createDisplayAppearancePacket(int id, DisplayAppearance a, int dur) { return delegate.createDisplayAppearancePacket(id, a, dur); }
        @Override public Object createDisplayTextPacket(int id, TextAppearance t) { return delegate.createDisplayTextPacket(id, t); }
        @Override public @Nullable Object createDisplayContentPacket(int id, VirtualEntityType t, @Nullable Material m, @Nullable String bd, @Nullable ItemStack it, int ctx) { return delegate.createDisplayContentPacket(id, t, m, bd, it, ctx); }
        @Override public Object createDisplayTeleportDurationPacket(int id, int td) { return delegate.createDisplayTeleportDurationPacket(id, td); }
        @Override public List<Object> createItemEntitySpawnPackets(int id, UUID u, EntityPosition p, ItemStack it, boolean g) { return delegate.createItemEntitySpawnPackets(id, u, p, it, g); }
        @Override public Object createItemEntityMetadataPacket(int id, ItemStack it, boolean g) { return delegate.createItemEntityMetadataPacket(id, it, g); }
        @Override public @Nullable Object createSoundPacket(Sound s, SoundCategory c, double x, double y, double z, float v, float p, long seed) { return delegate.createSoundPacket(s, c, x, y, z, v, p, seed); }

        @Override
        public @Nullable Object createSoundPacketByKey(String soundKey, SoundCategory category,
                                                       double x, double y, double z,
                                                       float volume, float pitch, long seed) {
            detailedSounds.add(new DetailedSound(soundKey, x, y, z, volume, pitch, seed));
            return delegate.createSoundPacketByKey(soundKey, category, x, y, z, volume, pitch, seed);
        }

        @Override public @Nullable Object createParticlePacket(Particle p, @Nullable Object d, boolean o, boolean a, double x, double y, double z, float dx, float dy, float dz, float s, int c) { return delegate.createParticlePacket(p, d, o, a, x, y, z, dx, dy, dz, s, c); }
        @Override public Object createActionBarPacket(Component t) { return delegate.createActionBarPacket(t); }
        @Override public List<Object> createTitlePackets(Title t) { return delegate.createTitlePackets(t); }
        @Override public Object createClearTitlePacket(boolean r) { return delegate.createClearTitlePacket(r); }
        @Override public Object createBossBarPacket(BossBarPatch p) { return delegate.createBossBarPacket(p); }
        @Override public Object createScreenTintPacket(double cx, double cz, int i) { return delegate.createScreenTintPacket(cx, cz, i); }
        @Override public Object createBorderRevertPacket(World w) { return delegate.createBorderRevertPacket(w); }
        @Override public Object createFakeBlockPacket(int x, int y, int z, Material m, @Nullable String bd) { return delegate.createFakeBlockPacket(x, y, z, m, bd); }
        @Override public Object createHeadRotationPacket(int id, float yaw) { return delegate.createHeadRotationPacket(id, yaw); }
        @Override public Object createChunkRenderDistancePacket(int d) { return delegate.createChunkRenderDistancePacket(d); }
        @Override public Object createSimulationDistancePacket(int d) { return delegate.createSimulationDistancePacket(d); }
        @Override public byte @Nullable [] serializeItemToNamedRootNbt(ItemStack i) { return delegate.serializeItemToNamedRootNbt(i); }
    }

    private final UUID world = UUID.randomUUID();
    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge fakeBridge;
    private RecordingBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private SfxRegistry registry;
    private AtomicLong clock;
    private AtomicInteger pacerCalls;
    private ConnectionTrafficShaper shaper;
    private PacketSfxDispatcher dispatcher;

    @BeforeEach
    void setUp() {
        Logger logger = Logger.getLogger("PacketSfxDispatcherTest");
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(logger, sync, 4);
        fakeBridge = new FakePlatformBridge();
        bridge = new RecordingBridge(fakeBridge);
        spatialIndex = new PlayerSpatialIndex(bridge, engine, logger);
        registry = new SfxRegistry();
        clock = new AtomicLong(10_000L);
        pacerCalls = new AtomicInteger();
        shaper = new ConnectionTrafficShaper(
                bridge,
                TrafficShaperConfig.defaults(),
                SwiftNetworkProfile.DEFAULT,
                clock::get,
                ms -> pacerCalls.incrementAndGet()
        );
        dispatcher = new PacketSfxDispatcher(
                bridge, spatialIndex, engine, shaper, logger,
                registry, SfxConfig.defaults(), null, clock::get, false
        );
    }

    @AfterEach
    void tearDown() {
        dispatcher.shutdown();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    private void publishSequence(SfxId id, int ticks, int voicesPerTick, double freqHz, int salienceBase) {
        SfxInstrumentPalette palette = SfxInstrumentPalette.vanillaHybrid();
        SfxInstrument inst = palette.selectTonal(freqHz, 0.45f);
        assertNotNull(inst);
        int total = ticks * voicesPerTick;
        int[] tickOffsets = new int[ticks + 1];
        byte[] instIdx = new byte[total];
        float[] baseFreqs = new float[total];
        float[] pitches = new float[total];
        float[] volumes = new float[total];
        byte[] sal = new byte[total];
        float[] bright = new float[total];
        long[] seeds = new long[total];

        int idx = 0;
        for (int t = 0; t < ticks; t++) {
            tickOffsets[t] = idx;
            for (int v = 0; v < voicesPerTick; v++) {
                double f = Math.min(2800.0d, freqHz * (1.0d + v * 0.12d));
                SfxInstrument chosen = palette.selectTonal(f, 0.45f);
                instIdx[idx] = chosen.index();
                baseFreqs[idx] = (float) f;
                pitches[idx] = chosen.pitchForFrequency(f);
                volumes[idx] = 0.8f;
                sal[idx] = (byte) Math.max(1, Math.min(100, salienceBase - v * 8));
                bright[idx] = 0.45f;
                seeds[idx] = 1000L + idx;
                idx++;
            }
        }
        tickOffsets[ticks] = idx;
        CompiledSfx compiled = new CompiledSfx(
                id, ticks * 50L, ticks, -6.0f, "sha-" + id.value(),
                CompiledSfx.ANALYZER_VERSION, 1L, palette,
                tickOffsets, instIdx, baseFreqs, pitches, volumes, sal, bright, seeds
        );
        SfxRegistry.LoadToken tok = registry.beginLoad(ScopeId.RUNTIME);
        assertTrue(registry.publish(tok, compiled));
        registry.endLoad(tok);
    }

    private UUID addViewer(Map<UUID, PlayerSnapshot> snap, double x, double y, double z) {
        UUID id = UUID.randomUUID();
        snap.put(id, new PlayerSnapshot(id, world, x, y, z, fakeBridge.createHandle(id)));
        return id;
    }

    @Test
    void singleBundlePerViewerPerTickAndSharedCoalesceDedupAcrossSimultaneousPlaybacks() {
        Map<UUID, PlayerSnapshot> snap = new HashMap<>();
        List<UUID> viewers = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            viewers.add(addViewer(snap, i * 0.5, 64, 0));
        }
        spatialIndex.setSnapshot(snap);

        SfxId s1 = SfxId.shared("one");
        SfxId s2 = SfxId.shared("two");
        publishSequence(s1, 2, 2, 440.0d, 80);
        publishSequence(s2, 2, 2, 660.0d, 70);

        dispatcher.dispense(world, 2, 64, 0, SfxRequest.of(s1), 32.0);
        dispatcher.dispense(world, 2, 64, 0, SfxRequest.of(s2), 32.0);

        dispatcher.tickNow();

        // 4 distinct voices across 2 playbacks -> built ONCE each (4 sound calls total, not 4 * 15)
        assertEquals(4, bridge.detailedSounds.size());
        // 1 coalesceBounded call shared across all 15 identical viewers
        assertEquals(1L, fakeBridge.coalesceCalls());
        // <= 1 bundle delivered per viewer per tick, zero pacer sleep
        for (UUID v : viewers) {
            assertEquals(1, fakeBridge.packetsFor(v).size());
            assertEquals(4, fakeBridge.flattenedPacketsFor(v).size());
        }
        assertEquals(0, pacerCalls.get());
        assertEquals(1L, dispatcher.dispatchedFrames());
        assertEquals(15L * 4L, dispatcher.dispatchedPackets());
    }

    @Test
    void pitchShiftRevoicesAcrossPaletteAndDropsOutOfRangeNotes() {
        Map<UUID, PlayerSnapshot> snap = new HashMap<>();
        UUID viewer = addViewer(snap, 0, 64, 0);
        spatialIndex.setSnapshot(snap);

        // 440 Hz (harp) + 2093 Hz (chime)
        SfxInstrumentPalette palette = SfxInstrumentPalette.vanillaHybrid();
        SfxInstrument harp = palette.selectTonal(440.0d, 0.45f);
        SfxInstrument chime = palette.selectTonal(2093.0d, 0.75f);
        assertNotNull(harp);
        assertNotNull(chime);
        CompiledSfx compiled = new CompiledSfx(
                SfxId.shared("revoice"), 100L, 1, -6.0f, "sha",
                CompiledSfx.ANALYZER_VERSION, 1L, palette,
                new int[]{0, 2},
                new byte[]{harp.index(), chime.index()},
                new float[]{440.0f, 2093.0f},
                new float[]{harp.pitchForFrequency(440.0d), chime.pitchForFrequency(2093.0d)},
                new float[]{0.8f, 0.8f},
                new byte[]{90, 85},
                new float[]{0.45f, 0.75f},
                new long[]{11L, 22L}
        );
        SfxRegistry.LoadToken tok = registry.beginLoad(ScopeId.RUNTIME);
        registry.publish(tok, compiled);
        registry.endLoad(tok);

        // +12 semitones: 440 -> 880 Hz (re-voiced onto flute!), 2093 -> 4186 Hz (> 2960 max -> dropped!)
        dispatcher.dispenseTo(List.of(viewer), SfxRequest.of("eidos:revoice").withPitchShift(12.0f));
        dispatcher.tickNow();

        assertEquals(1, bridge.detailedSounds.size(), "Out-of-range note should drop instead of flat-clamping");
        DetailedSound emitted = bridge.detailedSounds.get(0);
        assertEquals("minecraft:block.note_block.flute", emitted.key());
        assertEquals(739.99d * emitted.pitch(), 880.0d, 4.0d);
    }

    @Test
    void areaPlaybackSkipsViewersBeyondSixteenBlockVanillaAudibleLimit() {
        Map<UUID, PlayerSnapshot> snap = new HashMap<>();
        UUID near = addViewer(snap, 10, 64, 0);
        UUID far = addViewer(snap, 22, 64, 0); // > 16 blocks, even though dispense range=64
        spatialIndex.setSnapshot(snap);

        SfxId id = SfxId.shared("range_test");
        publishSequence(id, 1, 1, 440.0d, 80);

        dispatcher.dispense(world, 0, 64, 0, SfxRequest.of(id), 64.0);
        dispatcher.tickNow();

        assertEquals(1, fakeBridge.packetsFor(near).size());
        assertEquals(0, fakeBridge.packetsFor(far).size());
    }

    @Test
    void salienceSheddingUnderBackpressurePreservesCriticalAndShedsCosmetic() {
        Map<UUID, PlayerSnapshot> snap = new HashMap<>();
        UUID green = addViewer(snap, 0, 64, 0);
        UUID yellow = addViewer(snap, 1, 64, 0);
        UUID red = addViewer(snap, 2, 64, 0);
        UUID critical = addViewer(snap, 3, 64, 0);
        spatialIndex.setSnapshot(snap);

        // Default profile marks: yellow >= 65_536, red >= 524_288, critical >= 2_097_152
        fakeBridge.setPendingOutboundBytes(green, 0L);
        fakeBridge.setPendingOutboundBytes(yellow, 100_000L);     // YELLOW -> 50% of 4 = 2
        fakeBridge.setPendingOutboundBytes(red, 600_000L);        // RED -> top 2
        fakeBridge.setPendingOutboundBytes(critical, 2_500_000L); // CRITICAL -> 0 non-critical

        SfxId ambId = SfxId.shared("amb");
        SfxId critId = SfxId.shared("crit");
        publishSequence(ambId, 1, 4, 440.0d, 80);
        publishSequence(critId, 1, 1, 880.0d, 95);

        dispatcher.dispense(world, 0, 64, 0, SfxRequest.of(ambId).withPriority(SoundPriority.IMPORTANT), 16.0);
        dispatcher.dispense(world, 0, 64, 0, SfxRequest.of(critId).withPriority(SoundPriority.CRITICAL), 16.0);
        dispatcher.tickNow();

        assertEquals(5, fakeBridge.flattenedPacketsFor(green).size());
        assertEquals(3, fakeBridge.flattenedPacketsFor(yellow).size());   // 1 critical + 2/4 important
        assertEquals(3, fakeBridge.flattenedPacketsFor(red).size());      // 1 critical + top 2 important
        assertEquals(1, fakeBridge.flattenedPacketsFor(critical).size()); // 1 critical only
    }

    @Test
    void liveVoiceCapAndTryDeliverPreCoalescedSinglePassAccountingAndUnwritableReject() {
        Map<UUID, PlayerSnapshot> snap = new HashMap<>();
        UUID viewer = addViewer(snap, 0, 64, 0);
        UUID unwritable = addViewer(snap, 1, 64, 0);
        spatialIndex.setSnapshot(snap);
        fakeBridge.setWritable(unwritable, false);

        // 1. Direct tryDeliverPreCoalesced accounting check
        Object bundle = new FakePlatformBridge.CoalescedBundle(List.of(
                new FakePlatformBridge.PacketRecord("SOUND_KEY", -1, "a"),
                new FakePlatformBridge.PacketRecord("SOUND_KEY", -1, "b")
        ));
        int expectedBytes = bridge.estimatePacketBytes(bundle);
        Object writableHandle = snap.get(viewer).connectionHandle();
        Object unwritableHandle = snap.get(unwritable).connectionHandle();
        assertFalse(shaper.tryDeliverPreCoalesced(unwritable, unwritableHandle,
                List.of(bundle), 2, expectedBytes, PacketPriority.NORMAL));
        assertFalse(shaper.tryDeliverPreCoalesced(unwritable, unwritableHandle,
                List.of(bundle), 2, expectedBytes, PacketPriority.COSMETIC));
        assertTrue(shaper.tryDeliverPreCoalesced(viewer, writableHandle,
                List.of(bundle), 2, expectedBytes, PacketPriority.NORMAL));
        assertEquals(expectedBytes, shaper.deliveredBytes(), "Must charge bytes once, never double-charge");
        assertEquals(0, pacerCalls.get());

        // 2. Live-voice cap check (cap=8): 30-tick sequence (1500 ms), 440 Hz harp decay ~631 ms
        SfxConfig smallCap = SfxConfig.builder().maxEstimatedLiveVoicesPerViewer(8).maxVoicesPerViewerPerTick(8).build();
        PacketSfxDispatcher capped = new PacketSfxDispatcher(
                bridge, spatialIndex, engine, shaper, Logger.getLogger("Cap"),
                registry, smallCap, null, clock::get, false);
        SfxId seq = SfxId.shared("capseq");
        publishSequence(seq, 30, 6, 440.0d, 80); // 6 voices per tick across 1500 ms
        capped.dispenseTo(List.of(viewer), SfxRequest.of(seq));

        fakeBridge.clearDeliveries();
        capped.tickNow(); // tick 0 -> emits 6 (live=6)
        assertEquals(6, fakeBridge.flattenedPacketsFor(viewer).size());

        clock.addAndGet(50L);
        fakeBridge.clearDeliveries();
        capped.tickNow(); // tick 1 -> live=6, headroom=2 -> emits only 2!
        assertEquals(2, fakeBridge.flattenedPacketsFor(viewer).size());

        // Advance past ~1085 ms max flute decay window while still inside 1500 ms sequence -> live voices expire
        clock.addAndGet(1200L);
        fakeBridge.clearDeliveries();
        capped.tickNow(); // tick 25 -> headroom restored -> emits all 6 voices of tick 25
        assertEquals(6, fakeBridge.flattenedPacketsFor(viewer).size());
        capped.shutdown();
    }

    @Test
    void dispenseToFixedVsFollowPlayerAndForgetPlayer() throws Exception {
        Map<UUID, PlayerSnapshot> snap = new HashMap<>();
        UUID follower = addViewer(snap, 0, 64, 0);
        UUID fixedViewer = addViewer(snap, 10, 64, 10);
        spatialIndex.setSnapshot(snap);

        SfxId seq = SfxId.shared("follow");
        publishSequence(seq, 3, 1, 440.0d, 80);

        assertEquals(1, dispatcher.dispenseTo(List.of(follower), SfxRequest.of(seq)).get(2, TimeUnit.SECONDS));
        assertEquals(1, dispatcher.dispenseTo(List.of(fixedViewer), world, 5, 70, 5, SfxRequest.of(seq))
                .get(2, TimeUnit.SECONDS));

        dispatcher.tickNow();
        assertTrue(bridge.detailedSounds.stream().anyMatch(s -> s.x() == 0.0 && s.z() == 0.0));
        assertTrue(bridge.detailedSounds.stream().anyMatch(s -> s.x() == 5.0 && s.y() == 70.0 && s.z() == 5.0));

        // Move both players; follower updates emission coords, fixed stays at (5, 70, 5)
        bridge.detailedSounds.clear();
        snap.put(follower, new PlayerSnapshot(follower, world, 42, 68, -9, fakeBridge.createHandle(follower)));
        snap.put(fixedViewer, new PlayerSnapshot(fixedViewer, world, 99, 64, 99, fakeBridge.createHandle(fixedViewer)));
        spatialIndex.setSnapshot(snap);

        clock.addAndGet(50L);
        dispatcher.tickNow();
        assertTrue(bridge.detailedSounds.stream().anyMatch(s -> s.x() == 42.0 && s.y() == 68.0 && s.z() == -9.0));
        assertTrue(bridge.detailedSounds.stream().anyMatch(s -> s.x() == 5.0 && s.y() == 70.0 && s.z() == 5.0));

        // forgetPlayer removes follower from targeted playback
        dispatcher.forgetPlayer(follower);
        assertEquals(1, dispatcher.activePlaybacks());
        dispatcher.forgetPlayer(fixedViewer);
        assertEquals(0, dispatcher.activePlaybacks());
    }

    @Test
    void maxActivePlaybacksEvictionStaleTickDropAndShutdown() {
        Map<UUID, PlayerSnapshot> snap = new HashMap<>();
        UUID viewer = addViewer(snap, 0, 64, 0);
        spatialIndex.setSnapshot(snap);

        SfxConfig tinyPlaybacks = SfxConfig.builder().maxActivePlaybacks(2).build();
        PacketSfxDispatcher limited = new PacketSfxDispatcher(
                bridge, spatialIndex, engine, shaper, Logger.getLogger("Limit"),
                registry, tinyPlaybacks, null, clock::get, false);
        SfxId seq = SfxId.shared("stale");
        publishSequence(seq, 10, 1, 440.0d, 80);

        limited.dispense(world, 0, 64, 0, SfxRequest.of(seq).withPriority(SoundPriority.AMBIENT), 16.0);
        limited.dispense(world, 0, 64, 0, SfxRequest.of(seq).withPriority(SoundPriority.CRITICAL), 16.0);
        // 3rd CRITICAL evicts AMBIENT
        limited.dispense(world, 0, 64, 0, SfxRequest.of(seq).withPriority(SoundPriority.CRITICAL), 16.0);
        assertEquals(2, limited.activePlaybacks());
        assertEquals(0L, limited.droppedPlaybacks());

        // 4th CRITICAL cannot evict CRITICAL -> dropped
        limited.dispense(world, 0, 64, 0, SfxRequest.of(seq).withPriority(SoundPriority.CRITICAL), 16.0);
        assertEquals(2, limited.activePlaybacks());
        assertEquals(1L, limited.droppedPlaybacks());

        // Stale clock jump (+250 ms = tick 5, > 2 ticks lag): emits only tick 5 (2 voices across 2 playbacks), not backlog 0..5
        clock.addAndGet(250L);
        limited.tickNow();
        assertEquals(2, fakeBridge.flattenedPacketsFor(viewer).size());

        // Shutdown clears everything
        limited.shutdown();
        assertEquals(0, limited.activePlaybacks());
        assertFalse(limited.has(seq));
    }

    @Test
    void pitchShiftedDictionaryAreaPlaybackUsesConservativeRangeAndMemoizesRevoice() throws Exception {
        SyntheticDictionaryFixtures.DictionaryBundle bundle =
                SyntheticDictionaryFixtures.buildRichSyntheticDictionary("1.21.11");
        EsdxIndex index = bundle.index();
        AtomicLong dictClock = new AtomicLong(1_000L);
        try (WaveBankStore store = new WaveBankStore(
                index, null, null, false, WaveBankStore.FetchMode.LAZY,
                WaveBankStore.DEFAULT_CDN_BASE_URL, 0L, 0L, 60_000L, null,
                dictClock::get, Logger.getLogger("RevoiceRange"))) {
            VanillaSoundDictionary dict = new VanillaSoundDictionary(
                    index, store, SfxConfig.defaults(), dictClock::get, Logger.getLogger("RevoiceDict"));
            PacketSfxDispatcher dictDispatcher = new PacketSfxDispatcher(
                    bridge, spatialIndex, engine, shaper, Logger.getLogger("RevoiceDisp"),
                    registry, SfxConfig.defaults(), null, dict, clock::get, false);

            // Place viewer at 20 blocks (> 16 block attenuation of original harp leaf 1, <= 24 block attenuation of revoiced chime/flute!)
            Map<UUID, PlayerSnapshot> snap = new HashMap<>();
            UUID viewerAt20 = addViewer(snap, 20, 64, 0);
            spatialIndex.setSnapshot(snap);

            // Compiled voice on harp leaf 1 (attenuationDistance=16, pitchMul=0.8, baseFreq=440 Hz, packetPitch=2.0 -> effPitch=1.6)
            int harpLeaf = 1; // attenuation 16
            assertEquals(16, index.leafAttenuationDistance(harpLeaf));
            CompiledSfx compiled = new CompiledSfx(
                    SfxId.shared("revoice_range"), 150L, 2, -6.0f, "sha-rr",
                    CompiledSfx.ANALYZER_VERSION, 1L, SfxInstrumentPalette.vanillaHybrid(),
                    index.sha256(), false,
                    new int[]{0, 1, 2},
                    new byte[]{2, 2},
                    new int[]{harpLeaf, harpLeaf},
                    new String[]{index.eventKey(index.leafEventId(harpLeaf)), index.eventKey(index.leafEventId(harpLeaf))},
                    new int[]{16, 16},
                    new int[]{200, 200},
                    new float[]{index.leafPitchMultiplier(harpLeaf), index.leafPitchMultiplier(harpLeaf)},
                    new float[]{index.leafVolumeMultiplier(harpLeaf), index.leafVolumeMultiplier(harpLeaf)},
                    new float[]{660.0f, 660.0f},
                    new float[]{ClientSoundMirror.packetPitch(1.6f, index.leafPitchMultiplier(harpLeaf)),
                            ClientSoundMirror.packetPitch(1.6f, index.leafPitchMultiplier(harpLeaf))},
                    new float[]{1.0f, 1.0f},
                    new byte[]{90, 90},
                    new float[]{0.9f, 0.9f},
                    new long[]{index.leafSeed(harpLeaf), index.leafSeed(harpLeaf)}
            );
            SfxRegistry.LoadToken tok = registry.beginLoad(ScopeId.RUNTIME);
            registry.publish(tok, compiled);
            registry.endLoad(tok);

            // +12 semitones forces revoice (1.6 * 2.0 = 3.2 > 2.0) to chime (1320 Hz, attenuationDistance=24 -> reaches 20 blocks!)
            dictDispatcher.dispense(world, 0, 64, 0,
                    SfxRequest.of("eidos:revoice_range").withPitchShift(12.0f), 32.0);
            dictDispatcher.tickNow();
            clock.addAndGet(50L);
            dictDispatcher.tickNow();

            assertEquals(2, fakeBridge.flattenedPacketsFor(viewerAt20).size(),
                    "Viewer at 20 blocks must receive revoiced chime (attenuation 24) across both ticks");
            assertTrue(bridge.detailedSounds.stream().allMatch(s -> "eidos:synth.chime".equals(s.key())));

            // Departing player & shutdown must never resurrect liveVoices
            dictDispatcher.forgetPlayer(viewerAt20);
            spatialIndex.setSnapshot(Map.of());
            dictDispatcher.tickNow();
            dictDispatcher.shutdown();
            assertEquals(0, dictDispatcher.activePlaybacks());
        }
    }
}
