<div align="center">
  <img src="https://raw.githubusercontent.com/LUCKYVN-NETWORK/Eidos/main/public/logo.png" alt="Eidos Logo" width="140" />
  <h1>Eidos Wiki</h1>
  <p><strong>Tutorials, guides, and configuration reference for LuckyVN's Paper and Leaf toolkit</strong></p>
</div>

**Eidos** is the shared toolkit behind LuckyVN's Paper and Leaf plugins. It gives every plugin one simple way to show fake (packet-only) entities, play sounds and particles without touching the main server thread, run tasks on the right thread, and keep player connections smooth during busy scenes.

> [!IMPORTANT]
> **Eidos `2026.12` is in beta.** The public API and configuration are stabilizing, though small adjustments may land before a stable release. Test updates on a test server before rolling them out to players.

## Requirements at a Glance

| Requirement | Supported | Notes |
|---|---|---|
| **Java** | Java 21 or newer | Required for virtual threads |
| **Server** | Paper or Leaf `1.21.4` and `1.21.11+` | Verified offline and on live servers (Paper `1.21.4` & Leaf `1.21.11`); Folia is **not** supported |
| **ProtocolLib** | Optional | Used only to check whether a player's client is `1.19.4+` so they can see display entities |

---

## Learning Path

These pages start simple and build up gradually. Read them in order if you are new to Eidos, or jump straight to the topic you need.

| Level | Guide | What you will learn |
|---|---|---|
| **Start** | [Getting Started](Getting-Started) | Install Eidos, add it to your project, and show your first floating text label |
| **Start** | [Scopes & Reloading](Scopes-and-Reloading) | How Eidos tracks what your plugin owns and cleans it up automatically on reload |
| **Everyday** | [Virtual Entities](Virtual-Entities) | Armor stands, text/block/item displays, and dropped items without server tick cost |
| **Everyday** | [Sounds & Particles](Sounds-and-Particles) | Play area and player-targeted effects safely from any thread |
| **Experimental** | [Synthesized SFX](Synthesized-SFX) | Compile `.wav`, `.ogg`, and `.mp3` files into vanilla sound sequences with dynamic loading and `.esfx` caching |
| **Everyday** | [Running Tasks & Lanes](Running-Tasks-and-Lanes) | Run work on the main thread, worker pool, or virtual threads and hop cleanly between them |
| **Everyday** | [Player Positions & Components](Player-Positions-and-Components) | Look up where players are from any thread, and register shared component keys |
| **Deeper** | [Packet Frames & Performance](Packet-Frames-and-Performance) | Group entity updates and particles into one send per player, and avoid common bottlenecks |
| **Operations** | [Configuration & Server Setup](Configuration-and-Server-Setup) | Plain-English guide to `config.yml` for server owners |
| **Reference** | [Troubleshooting & FAQ](Troubleshooting-and-FAQ) | Quick answers for common mistakes and honest limits of what Eidos does |
| **Contributors** | [Contributing & Version Support](Contributing-and-Version-Support) | Build Eidos from source and see how Minecraft version adapters are structured |

---

## Quick Links by Role

* **I am writing a plugin:** start with [Getting Started](Getting-Started), then read [Scopes & Reloading](Scopes-and-Reloading).
* **I run a Minecraft server:** jump to [Configuration & Server Setup](Configuration-and-Server-Setup) and [Troubleshooting & FAQ](Troubleshooting-and-FAQ).
* **I want to contribute to Eidos:** read [Contributing & Version Support](Contributing-and-Version-Support).
