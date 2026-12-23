package me.stella.eidos.integration;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.api.EidosConfig;
import me.stella.eidos.api.EidosRuntime;
import me.stella.eidos.api.EidosService;
import me.stella.eidos.data.contract.ComponentKey;
import me.stella.eidos.data.contract.ComponentProvider;
import me.stella.eidos.data.contract.DataComponent;
import me.stella.eidos.data.contract.ThreadPolicy;
import me.stella.eidos.effects.particle.ParticleRequest;
import me.stella.eidos.effects.sound.SoundPriority;
import me.stella.eidos.effects.sound.SoundRequest;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.platform.network.PacketFrame;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.entity.VirtualArmorStandEntity;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.bukkit.Particle;
import org.bukkit.SoundCategory;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class EidosRuntimeIntegrationTest {

    private record ManaComponent(ComponentKey<ManaComponent> key, int mana) implements DataComponent {
    }

    @Test
    void multipleConsumersShareRuntimeAndComponentsCleanly() throws Exception {
        try (FakeSyncDispatcher sync = new FakeSyncDispatcher()) {
            FakePlatformBridge bridge = new FakePlatformBridge();
            EidosConfig config = EidosConfig.builder()
                    .asyncThreads(4)
                    .clientViewLimit(20)
                    // Long period: without a server every refresh captures no players and would replace the
                    // viewer seeded below.
                    .spatialSnapshotPeriodMillis(60_000L)
                    .defaultEntityExecutionMode(ExecutionMode.VIRTUAL)
                    .defaultEffectExecutionMode(ExecutionMode.VIRTUAL)
                    .build();

            EidosRuntime runtime = EidosRuntime.builder(Logger.getLogger("IntegrationTest"), sync, bridge)
                    .config(config)
                    .build();
            PlayerSpatialIndex index = (PlayerSpatialIndex) runtime.players();
            CountDownLatch firstRefresh = new CountDownLatch(1);
            index.setSnapshotListener(snapshot -> {
                runtime.entityManager().onSnapshotPublished(snapshot);
                firstRefresh.countDown();
            });
            runtime.start();
            assertTrue(runtime.isRunning());
            // The refresh start() fires would drop the seeded viewer if it captured after the seed.
            assertTrue(firstRefresh.await(5, TimeUnit.SECONDS), "the first spatial refresh publishes");

            EidosService service = runtime;

            // Plugin A registers a component & provider
            ComponentKey<ManaComponent> manaKey = ComponentKey.of("sulfur:mana", ManaComponent.class, ThreadPolicy.CONCURRENT);
            runtime.scope("PluginA").registerProvider(new ComponentProvider<ManaComponent>() {
                @Override
                public ComponentKey<ManaComponent> key() {
                    return manaKey;
                }

                @Override
                public CompletableFuture<ManaComponent> load(UUID ownerId) {
                    return CompletableFuture.completedFuture(new ManaComponent(manaKey, 100));
                }

                @Override
                public CompletableFuture<Void> save(UUID ownerId, ManaComponent component) {
                    return CompletableFuture.completedFuture(null);
                }
            });
            assertThrows(IllegalArgumentException.class, () -> runtime.scope("PluginB").register(manaKey));
            assertEquals(100, service.components().providerFor(manaKey).orElseThrow()
                    .load(UUID.randomUUID()).get(1, TimeUnit.SECONDS).mana());

            // Seed a viewer
            UUID world = UUID.randomUUID();
            UUID player = UUID.randomUUID();
            index.setSnapshot(Map.of(
                    player, new PlayerSnapshot(player, world, 0, 64, 0, bridge.createHandle(player))
            ));

            // Plugin B spawns a virtual entity and emits particles + sounds inside one PacketFrame
            VirtualArmorStandEntity entity = runtime.scope("PluginB").entities()
                    .createArmorStand(EntityPosition.of(world, 3, 64, 0), ArmorStandState.DEFAULT);
            try (PacketFrame frame = service.openPacketFrame()) {
                entity.addViewer(player);
                service.particles().dispense(world, 3, 64, 0, ParticleRequest.of(Particle.END_ROD, 3, 0, 0, 0, 0.05f), 16);
                service.sounds().dispense(world, 3, 64, 0,
                        SoundRequest.ofKey("minecraft:entity.experience_orb.pickup", 1.0f, 1.2f).withCategory(SoundCategory.PLAYERS).withPriority(SoundPriority.IMPORTANT), 16);
            }

            long deadline = System.currentTimeMillis() + 2000;
            while (bridge.flattenedPacketsFor(player).size() < 4 && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
            assertTrue(bridge.flattenedPacketsFor(player).size() >= 4);

            runtime.shutdown();
            assertFalse(runtime.isRunning());
            assertTrue(runtime.engine().isClosed());
            assertEquals(0, service.activeEntityCount());
        }
    }
}
