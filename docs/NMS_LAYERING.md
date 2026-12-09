# NMS Layering: Composed Bridge

Internal design note for how `nms/common` and the per-version modules divide work.

## Rule

`nms/common` holds **no server internals**. Everything that names `net.minecraft`, `com.mojang`,
CraftBukkit, `PaperAdventure` or Netty lives in a version module and is compiled against that version's
server jar. `ComposedLayerIsolationTest` enforces this for the composed packages.

Why: the shared layer is compiled once but runs on every supported version. NMS code in it is linked by
name at runtime, so a signature or enum change on a newer version is not seen by `javac` and surfaces as
`NoSuchMethodError`, `MatchException`, or a silently wrong packet on a live server.

## Layout

```
nms/common  (version-neutral)
  contract/   facets each version implements
              EntityPackets, MetadataWriter, MetaField, MetaType, BundleCodec,
              HudPackets, WorldPackets, EffectPackets, ConnectionAccess, PacketKind,
              VersionBindings
  compose/    packet sequencing over the facets
              EntityPacketComposer, BundleComposer, PacketBudget, HudComposer
  bridge/     ComposedPlatformBridge implements PlatformBridge from VersionBindings

nms/v1_21_11  (compiled against leaf-1.21.11)
  PaperBridge2111          extends ComposedPlatformBridge, builds VersionBindings
  packet/                  EntityPackets2111, BundleCodec2111, HudPackets2111, WorldPackets2111, EffectPackets2111
  metadata/                MetadataBindings2111 (MetaField -> EntityDataAccessor), MetadataWriter2111
  network/                 Connections2111
  codec/                   Types2111, ItemNbt2111
```

What goes where:

| Concern | Location |
|---|---|
| Which packets a spawn/update consists of, their order, default suppression, transform diffing | `compose` |
| Bundle flattening/chunking, packet counting, size budgets | `compose` (via `BundleCodec`) |
| Title timing, screen-tint geometry, view-distance clamps | `compose` / `ComposedPlatformBridge` |
| Packet constructors, metadata accessors and value types, type converters | version module |
| Connection handles, Netty probes, item NBT codec, entity id counter | version module |

## Hot-path constraints

Measured on Zulu 21 (stand-in packet with an 11-arg constructor; direct `new` = 7.7 ns, 72 B):

| Hand-off | Cost vs. direct |
|---|---|
| Interface call with one loaded implementation (facets) | +0.3 ns, +0 B |
| `MethodHandle` / `VarHandle` / `Field` in a `static final` | ~0 |
| Cached `Constructor.newInstance` (`static final`) | +3.8 ns, +16 B (boxing) |
| `MethodHandle` in a non-final field or fetched from a map per call | +6.6 to +9.5 ns |
| Same call site with 4 implementations (megamorphic) | +23 ns |
| Intent record per packet with mixed packet kinds | +3 to +6 ns, **+34 B** (escape analysis fails) |
| Encode to `ByteBuf` then `STREAM_CODEC.decode` | ~+200 ns |
| `getDeclaredConstructor` / `Class.forName` per call | +42 ns / +535 ns |
| Uncached failed lookup (exception per call) | +1050 ns, +1.4 KB |

Resulting rules:

- Facets expose **one method per packet kind with primitive arguments**; no intent objects on the hot path.
- Facet references are `final` fields; a server loads exactly one version module, so call sites stay
  monomorphic.
- Reflection only for members `javac` cannot reach (private accessors, `Entity.ENTITY_COUNTER`, Netty
  types not on the compile classpath). Resolve once into `static final` fields; never per call; never
  `invokeWithArguments`.
- `MetadataWriter` is allocated per packet (one small object plus the value list the packet needs anyway).
  Do not pool it in a `ThreadLocal`: Eidos runs work on virtual threads.

## Failure model

Each version reports unresolved bindings through `VersionBindings.missingBindings()`.
`ComposedPlatformBridge.verifyCompatibility()` throws at enable time with every missing member listed, and
`PlatformBridgeLoader` then tries the next compatible bridge. Bindings are resolved without throwing from
class initialization, so one renamed accessor no longer turns the whole accessor class into
`NoClassDefFoundError`.

## Divergences found while porting 1.21.11

- `org.bukkit.inventory.EquipmentSlot.SADDLE` exists in the 1.21.11 API but not 1.21.4. The shared
  `NmsTypeConverter.toNmsSlot` switch is compiled against 1.21.4, so on 1.21.8+ a `SADDLE` entry
  throws at runtime. The 1.21.11 module maps it.
- `ClientboundUpdateAttributesPacket(int, List)` is public on 1.21.11; the reflective constructor is only
  needed where it is private.
- `ItemDisplayContext.ON_SHELF` exists on 1.21.11; `putDisplayContext` lets each version clamp ids with
  its own table.
- `Connection` extends a Netty type, so a module without Netty transport on the classpath cannot name it
  in source; `Connections2111` chains the public field getters through one method handle.

## Remaining work

1. Port `v1_21_8` and `v1_21_4` onto `ComposedPlatformBridge` (needs their server jars to compile).
2. Decide how `v1_21_11_folia` reuses the 1.21.11 facets (see open questions).
3. Delete `nms/common/{access,codec,packet}` and `AbstractPaper21Bridge`; remove the `leaf` system
   dependency, `datafixerupper` and `netty-buffer` from `nms/common/pom.xml` so `javac` enforces the rule.
4. Update `AGENTS.md` §3/§4 (package list, `AbstractPaper21Bridge` references) and
   `PackageStructureRuleTest` for the new packages.
5. Add a facet-overhead regression benchmark under `core/src/test/java/me/stella/eidos/performance`.

## Open questions

- **Folia reuse.** `PaperBridge2111.bindings(true)` already produces Folia bindings. Depending on
  `v1_21_11` from the Folia module reuses classes compiled against Leaf on a Canvas server: same Minecraft
  version, so low risk, but not compile-checked against Canvas. Alternative: compile the `v1_21_11`
  sources a second time against the Canvas jar.
- **Duplication across versions.** Leaf facets are near-identical across 1.21.x. If duplication becomes a
  burden, shared facet *source* can be compiled into each version module (each against its own jar);
  a version that diverges then fails to compile and overrides that facet.
- **Head rotation and passengers** still go through encode + `STREAM_CODEC.decode` because their only
  non-`Entity` constructors are private. Worth measuring; a `static final` method handle to the private
  buffer constructor would not avoid the buffer either.
