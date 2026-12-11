/**
 * Entry points of Eidos for plugins: {@link me.stella.eidos.api.EidosService} (what you receive from Eidos),
 * {@link me.stella.eidos.api.EidosScope} (everything one plugin owns, released together) and
 * {@link me.stella.eidos.api.ScopeEntities} (creating virtual entities inside a scope).
 * <p>
 * Parameters and return values are non-null unless annotated {@code @Nullable}.
 * <p>
 * A plugin gets the service from Bukkit's service manager, asks it for its scope once in {@code onEnable}, and
 * creates everything through that scope. The scope owns what it creates: when the plugin disables, Eidos closes
 * the scope (before {@code onDisable}) and with it cancels the plugin's tasks, destroys its entities and
 * unregisters its components. Release your own resources in {@code scope.onClose(...)} hooks, not in
 * {@code onDisable}; asking for the scope again from {@code onDisable} throws {@code IllegalStateException}.
 *
 * <h2>Example: a label that follows a player</h2>
 * <pre>{@code
 * EidosScope scope = eidos.scope(plugin);                       // in onEnable; keep it
 *
 * PlayerSnapshot at = eidos.players().point(playerId);
 * VirtualDisplayEntity label = scope.entities().createTextDisplay(
 *         EntityPosition.of(at.worldId(), at.x(), at.y() + 2.2, at.z()),
 *         TextAppearance.of(Component.text("Hello")));
 * label.addViewer(playerId);                                    // now it can be seen
 *
 * TaskHandle<Void> follow = scope.executor().scheduleAtFixedRate(
 *         ExecutionMode.VIRTUAL, Duration.ofMillis(50), Duration.ofMillis(50), () -> {
 *             PlayerSnapshot now = eidos.players().point(playerId);
 *             if (now != null) {
 *                 label.setPosition(EntityPosition.of(now.worldId(), now.x(), now.y() + 2.2, now.z()));
 *             }
 *         });
 *
 * scope.onClose(() -> label.removeViewer(playerId));            // your own cleanup runs here, first
 * // Nothing to destroy by hand: closing the scope cancels the task and removes the label.
 * }</pre>
 *
 * <h2>Example: handing an entity to another plugin</h2>
 * <pre>{@code
 * EidosScope mine = eidos.scope(pluginA);
 * EidosScope theirs = eidos.scope(pluginB);
 *
 * VirtualDisplayEntity banner = mine.entities().createTextDisplay(
 *         EntityPosition.of(world, 0, 70, 0), TextAppearance.of(Component.text("Event")));
 *
 * mine.entities().transfer(banner, theirs);   // now B owns it: closing A leaves it, closing B destroys it
 * }</pre>
 */
package me.stella.eidos.api;
