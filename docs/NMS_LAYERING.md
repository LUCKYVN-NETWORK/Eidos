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

nms/v1_21_4, nms/v1_21_11, nms/v26_3  (each compiled against its own server jar)
  PaperBridge21XX          extends ComposedPlatformBridge, builds VersionBindings
  packet/                  EntityPackets21XX, BundleCodec21XX, HudPackets21XX, WorldPackets21XX, EffectPackets21XX
  metadata/                MetadataBindings21XX (MetaField -> EntityDataAccessor), MetadataWriter21XX
  network/                 Connections21XX
  codec/                   Types21XX, ItemNbt21XX
                           (the 26.3 module uses the suffix 263 in place of 21XX)
```

## Build lines

One code base, two independent builds, selected by the Maven property `mc`:

| | default, or `-Dmc=1.21` | `-Dmc=26` |
|---|---|---|
| JDK and Java release | 21 | 25 |
| Paper API | 1.21.4 | 26.3 |
| Version modules | `nms/v1_21_4`, `nms/v1_21_11` | `nms/v26_3` |
| Output folder | `target/` | `target-26/` |
| Plugin JAR | `global/target/Eidos.jar` | `global/target-26/Eidos-26.jar` |

`core`, `nms/common`, the `cook-*` tools and `global` belong to both lines and are compiled against the line's
Paper API, so an API that a line lacks fails its build. The settings live in the `mc-1.21` and `mc-26` profiles of
the root POM; `nms/pom.xml` and `global/pom.xml` add the version modules under the same activations. Each JAR
contains only its own bridges, and `PlatformBridgeLoader` names the other JAR when it is installed on the wrong
server. Both lines use the same Maven coordinates, so `mvn install` of one overwrites the other in the local
repository.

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
  CI compiles against Paper, so both versions reach it through a `static final` method handle.
- `ItemDisplayContext.ON_SHELF` exists on 1.21.11; `putDisplayContext` lets each version clamp ids with
  its own table.
- `Connection` extends a Netty type, so a module without Netty transport on the classpath cannot name it
  in source; `Connections2111` chains the public field getters through one method handle.

## Divergences found while porting 26.3

- Entity type constants moved from `EntityType` to `EntityTypes`.
- Move packets carry a `VecDelta` and position syncs a `PositionPath`; both can describe several steps. Eidos
  sends single linear ones, which encode and decode at 1/4096 exactly as before.
- `ENTITY_COUNTER` moved from `Entity` to `ServerLevel`, whose `getNextEntityId()` never returns 0;
  `EntityPackets263.nextEntityId()` skips 0 too.
- `ClientboundUpdateAttributesPacket(int, List)` is still public on Leaf and private on Paper.
- Living entities, so armor stands too, queue a 3-tick interpolation step per position packet instead of
  restarting one. A stand moved every tick trails slightly more than on 1.21.11; a real one does the same.
- `SoundCategory.UI` fell through to `MASTER`. 1.21.11 had the same gap; both versions now map it.

## Remaining work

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

## Real-packet tests (version modules)

The tests in the `ordering` and `packet` packages of `me.stella.eidos.nms.{v1_21_4,v1_21_11,v26_3}`
build packets with the real server constructors and apply them to a transcription of the client's handlers
(`RealClient`). Booting the server registries needs each version's server runtime libraries, which are not part
of the build. They are read from `libs/nms/test-libs-<version>/` (1.21.4, 1.21.11, 26.3; git-ignored;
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

   For 26.3 the directory is `libs/nms/test-libs-26.3/`: use JDK 25, compile `cook-nms` with `"-Dmc=26"`, run it
   from `cook-nms/target-26/classes` against the 26.3 bundle.
2. Run `mvn -B -o "-Dcook.skip=true" -pl nms/v1_21_4,nms/v1_21_11 -am test`, or
   `mvn -B -o "-Dmc=26" "-Dcook.skip=true" -pl nms/v26_3 -am test` on JDK 25; the reports show the tests as run
   instead of skipped.

`target/ordering-results.txt`, `ordering-random.txt` and `ordering-stall.txt` list, for each scenario, the
packets the client received in delivery order and the final position and metadata error.
