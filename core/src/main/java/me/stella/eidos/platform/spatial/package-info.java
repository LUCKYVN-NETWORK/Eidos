/**
 * Where players are: {@link me.stella.eidos.platform.spatial.PlayerLocator}, a read-only view you get from
 * {@code EidosService#players()}, and {@link me.stella.eidos.platform.spatial.PlayerSnapshot}, one player's last
 * known position.
 * <p>
 * Parameters and return values are non-null unless annotated {@code @Nullable}.
 * <p>
 * The locator answers from a snapshot published about every 100 ms, from any thread, without calling Bukkit; a
 * player who just moved, joined or left may not be reflected until the next refresh. The index behind it and the
 * chunk tracker are engine-only.
 */
package me.stella.eidos.platform.spatial;
