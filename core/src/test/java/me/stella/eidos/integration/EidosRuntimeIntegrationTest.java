package me.stella.eidos.integration;

import me.stella.eidos.api.EidosConfig;
import me.stella.eidos.api.EidosRuntime;
import me.stella.eidos.api.EidosService;
import me.stella.eidos.data.ComponentKey;
import me.stella.eidos.data.ComponentProvider;
import me.stella.eidos.data.DataComponent;
import me.stella.eidos.data.ThreadPolicy;
import me.stella.eidos.effects.EffectTarget;
import me.stella.eidos.effects.ParticleRequest;
import me.stella.eidos.effects.SoundPriority;
import me.stella.eidos.effects.SoundRequest;
import me.stella.eidos.execution.ExecutionMode;
import me.stella.eidos.platform.PacketFrame;
import me.stella.eidos.platform.PlayerSnapshot;
import me.stella.eidos.runtime.ArmorStandState;
import me.stella.eidos.runtime.EntityPosition;
import me.stella.eidos.runtime.VirtualArmorStandEntity;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.bukkit.Particle;
import org.bukkit.SoundCategory;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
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
                    .spatialSnapshotPeriodMillis(500L)
                    .defaultEntityExecutionMode(ExecutionMode.VIRTUAL)
                    .defaultEffectExecutionMode(ExecutionMode.VIRTUAL)
                    .build();

            EidosRuntime runtime = EidosRuntime.builder(Logger.getLogger("IntegrationTest"), sync, bridge)
                    .config(config)
                    .build();
            runtime.start();
            assertTrue(runtime.isRunning());

            EidosService service = runtime;

            // Plugin A registers a component & provider
            ComponentKey<ManaComponent> manaKey = ComponentKey.of("sulfur:mana", ManaComponent.class, ThreadPolicy.CONCURRENT);
            service.components().registerProvider(new ComponentProvider<ManaComponent>() {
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
            assertThrows(IllegalArgumentException.class, () -> service.components().register(manaKey));
            assertEquals(100, service.components().providerFor(manaKey).orElseThrow()
                    .load(UUID.randomUUID()).get(1, TimeUnit.SECONDS).mana());

            // Seed a viewer
            UUID world = UUID.randomUUID();
            UUID player = UUID.randomUUID();
            service.spatialIndex().setSnapshot(Map.of(
                    player, new PlayerSnapshot(player, world, 0, 64, 0, bridge.createHandle(player))
            ));

            // Plugin B spawns a virtual entity and emits particles + sounds inside one PacketFrame
            VirtualArmorStandEntity entity = service.entities()
                    .createArmorStand(EntityPosition.of(world, 3, 64, 0), ArmorStandState.DEFAULT);
            try (PacketFrame frame = service.openPacketFrame()) {
                entity.addViewer(player);
                service.particles().dispatch(
                        new EffectTarget.Area(world, 3, 64, 0, 16),
                        new ParticleRequest(Particle.END_ROD, 0, 0, 0, 0.05f, 3)
                );
                service.sounds().dispatch(
                        new EffectTarget.Area(world, 3, 64, 0, 16),
                        SoundRequest.ofKey("minecraft:entity.experience_orb.pickup", SoundCategory.PLAYERS, 1.0f, 1.2f, SoundPriority.IMPORTANT)
                );
            }
            service.sounds().flushNow();

            long deadline = System.currentTimeMillis() + 2000;
            while (bridge.flattenedPacketsFor(player).size() < 4 && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
            assertTrue(bridge.flattenedPacketsFor(player).size() >= 4);

            runtime.shutdown();
            assertFalse(runtime.isRunning());
            assertTrue(service.executor().isClosed());
            assertEquals(0, service.entities().activeCount());
        }
    }
}
