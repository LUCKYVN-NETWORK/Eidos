package me.stella.eidos.platform.bridge;

import org.bukkit.entity.Player;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Checks whether a viewer's client protocol supports Display entities (1.19.4+, protocol >= 762).
 * Uses optional reflection against ProtocolLib so {@code eidos-core} has zero hard dependency on it.
 */
public final class ClientProtocolGate {

    public static final int MINIMUM_DISPLAY_PROTOCOL = 762;

    private static final Method GET_PROTOCOL_MANAGER;
    private static final Method GET_PROTOCOL_VERSION;

    static {
        Method getManager = null;
        Method getVersion = null;
        try {
            Class<?> libClass = Class.forName("com.comphenix.protocol.ProtocolLibrary");
            Class<?> mgrClass = Class.forName("com.comphenix.protocol.ProtocolManager");
            getManager = libClass.getMethod("getProtocolManager");
            getVersion = mgrClass.getMethod("getProtocolVersion", Player.class);
        } catch (Throwable ignored) {
            getManager = null;
            getVersion = null;
        }
        GET_PROTOCOL_MANAGER = getManager;
        GET_PROTOCOL_VERSION = getVersion;
    }

    private final Map<UUID, Boolean> displaySupportCache = new ConcurrentHashMap<>();

    public void observe(Player player) {
        if (player == null) {
            return;
        }
        displaySupportCache.put(player.getUniqueId(), queryProtocolSupported(player));
    }

    public boolean supportsDisplayEntities(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        return displaySupportCache.getOrDefault(playerId, true);
    }

    public void forget(UUID playerId) {
        if (playerId != null) {
            displaySupportCache.remove(playerId);
        }
    }

    public void clear() {
        displaySupportCache.clear();
    }

    private static boolean queryProtocolSupported(Player player) {
        if (GET_PROTOCOL_MANAGER == null || GET_PROTOCOL_VERSION == null) {
            return true;
        }
        try {
            Object manager = GET_PROTOCOL_MANAGER.invoke(null);
            if (manager == null) {
                return true;
            }
            Object version = GET_PROTOCOL_VERSION.invoke(manager, player);
            if (version instanceof Integer proto) {
                return proto < 0 || proto >= MINIMUM_DISPLAY_PROTOCOL;
            }
            return true;
        } catch (Throwable ignored) {
            return true;
        }
    }
}
