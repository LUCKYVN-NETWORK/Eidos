package me.stella.eidos.api;

import me.stella.eidos.data.ComponentRegistry;
import me.stella.eidos.effects.ParticleDispatcher;
import me.stella.eidos.effects.SoundDispatcher;
import me.stella.eidos.execution.EidosExecutor;
import me.stella.eidos.platform.PacketFrame;
import me.stella.eidos.platform.PlatformVersion;
import me.stella.eidos.platform.PlayerSpatialIndex;
import me.stella.eidos.runtime.VirtualEntityManager;

/**
 * Primary public service contract exposed by Eidos to consuming LuckyVN core plugins.
 */
public interface EidosService {

    EidosExecutor executor();

    VirtualEntityManager entities();

    SoundDispatcher sounds();

    ParticleDispatcher particles();

    PlayerSpatialIndex spatialIndex();

    PacketFrame openPacketFrame();

    ComponentRegistry components();

    PlatformVersion platformVersion();

    boolean isRunning();
}
