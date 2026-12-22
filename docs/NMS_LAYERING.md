# NMS Layering: Composed Bridge

Internal design note for how `nms/common` and the per-version modules divide work.

## Rule

`nms/common` holds **no server internals**. Everything that names `net.minecraft`, `com.mojang`,
CraftBukkit, `PaperAdventure` or Netty lives in a version module and is compiled against that version's
server jar. `ComposedLayerIsolationTest` enforces this for every source in `nms/common` and checks that
the module's POM depends on no server jar.

Why: the shared layer is compiled once but runs on every supported version. NMS code in it is linked by
name at runtime, so a signature or enum change on a newer version is not seen by `javac` and surfaces as
`NoSuchMethodError`, `MatchException`, or a silently wrong packet on a live server.

## Layout

```text
nms/common  (version-neutral)
  contract/   facets each version implements
              EntityPackets, MetadataWriter, MetaField, MetaType, BundleCodec,
              HudPackets, WorldPackets, EffectPackets, ConnectionAccess, PacketKind,
              VersionBindings
  compose/    packet sequencing over the facets
              EntityPacketComposer, BundleComposer, PacketBudget, HudComposer
  bridge/     ComposedPlatformBridge implements PlatformBridge from VersionBindings

nms/v1_21_4, nms/v1_21_11  (each compiled against its own server jar)
  PaperBridge21XX          extends ComposedPlatformBridge, builds VersionBindings
  packet/                  EntityPackets21XX, BundleCodec21XX, HudPackets21XX, WorldPackets21XX, EffectPackets21XX
  metadata/                MetadataBindings21XX (MetaField -> EntityDataAccessor), MetadataWriter21XX
  network/                 Connections21XX
  codec/                   Types21XX, ItemNbt21XX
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

- `org.bukkit.inventory.EquipmentSlot.SADDLE` exists in the 1.21.11 API but not 1.21.4. The former shared
  slot converter was compiled against 1.21.4, so a `SADDLE` entry threw at runtime on newer servers.
  Each version now maps slots against its own API; 1.21.11 maps it.
- `ClientboundUpdateAttributesPacket(int, List)` is public in the Leaf 1.21.11 jar but private in Paper's.
  `EntityPackets2111` calls it directly, so it compiles against Leaf only (see Remaining work).
- `ItemDisplayContext.ON_SHELF` exists on 1.21.11; `putDisplayContext` lets each version clamp ids with
  its own table.
- `Connection` extends a Netty type, so a module without Netty transport on the classpath cannot name it
  in source; `Connections2111` chains the public field getters through one method handle.

## Remaining work

Build `ClientboundUpdateAttributesPacket` in `EntityPackets2111` without the direct constructor call, which
does not compile against Paper 1.21.11 and stops the CI build. A jar built against Leaf is expected to fail
with `IllegalAccessError` on Paper when it sends that packet; this has not been tried on a server.

Add a facet-overhead regression benchmark under `core/src/test/java/me/stella/eidos/performance`.

## Open questions

- **Folia.** Not supported; `plugin.yml` does not declare `folia-supported` and no bridge advertises it. A
  Folia bridge would need its own facets compiled against a Folia server jar and a platform check in the loader.
- **Duplication across versions.** Leaf facets are near-identical across 1.21.x. If duplication becomes a
  burden, shared facet *source* can be compiled into each version module (each against its own jar);
  a version that diverges then fails to compile and overrides that facet.
- **Head rotation and passengers** still go through encode + `STREAM_CODEC.decode` because their only
  non-`Entity` constructors are private. Worth measuring; a `static final` method handle to the private
  buffer constructor would not avoid the buffer either.

## Real-packet tests (`nms/v1_21_4` and `nms/v1_21_11`)

The tests in `me.stella.eidos.nms.v1_21_4.{ordering,packet}` and `me.stella.eidos.nms.v1_21_11.{ordering,packet}`
build packets with the real server constructors and apply them to a transcription of the client's handlers
(`RealClient`). Booting the server registries needs each version's server runtime libraries, which are not part
of the build. They are read from `libs/nms/test-libs-1.21.4/` and `libs/nms/test-libs-1.21.11/` (git-ignored;
`libs/nms/test-libs/` is also recognized as a legacy fallback for 1.21.4) and the tests are **skipped**, not
failed, when `_classpath.jar` is absent, so the normal offline build passes on any machine.

To assemble `test-libs-<version>`:

1. Compile `cook-nms` and run `CookNmsMain` with `-Dcook.testlibs=true` against the Paperclip/Leaper bundle:
   ```powershell
   mvn -B -pl cook-nms "-Dcook.skip=true" compile
   java -cp cook-nms/target/classes "-Dcook.dir=cook-nms" "-Dcook.testlibs=true" me.stella.eidos.cook.nms.cli.CookNmsMain libs/dist-server/paper-1.21.11.jar
   ```
   This unpacks the bundle's `libraries/` tree flat into `cook-nms/nms/test-libs-<version>/` and writes
   `_classpath.jar` with a `META-INF/MANIFEST.MF` `Class-Path:` entry listing every library jar. Move the
   directory to `libs/nms/test-libs-<version>/`. Surefire appends `_classpath.jar` to the test classpath, and
   each version POM excludes overlapping compile/API dependencies so the version's runtime libraries take
   precedence.
2. Run `mvn -B -o "-Dcook.skip=true" -pl nms/v1_21_4,nms/v1_21_11 -am test`; the reports show the tests as
   run instead of skipped.

`target/ordering-results.txt`, `ordering-random.txt` and `ordering-stall.txt` list, for each scenario, the
packets the client received in delivery order and the final position and metadata error.
