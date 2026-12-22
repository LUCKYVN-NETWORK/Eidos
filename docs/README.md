# Eidos Documentation

Internal design notes for people and agents working on Eidos. Usage guides for plugin authors are in the [wiki](https://github.com/LUCKYVN-NETWORK/Eidos/wiki); coding rules, commit format and performance budgets are in [AGENTS.md](../AGENTS.md).

## Which document

| Question | Read |
|---|---|
| How does Eidos work, and why is it built this way? | [ARCHITECTURE.md](ARCHITECTURE.md) |
| How do I add or change support for a server version? | [NMS_LAYERING.md](NMS_LAYERING.md) |
| How good is SFX synthesis, what was tried, what comes next? | [SFX_RESEARCH.md](SFX_RESEARCH.md) |

## Taking over

1. Read [AGENTS.md](../AGENTS.md), then sections 1 to 3 of [ARCHITECTURE.md](ARCHITECTURE.md), then the section for the area you will touch.
2. Build and test everything offline. The server jars must be in `libs/nms/` (see [NMS_LAYERING.md](NMS_LAYERING.md)):

   ```powershell
   mvn -B -o "-Dcook.skip=true" clean test package
   ```
3. Pick from the open work below.

| Area | Code | Tests to start from |
|---|---|---|
| Lanes, scheduling | `core` · `execution` | `me.stella.eidos.performance` |
| Plugin scopes, reloads | `core` · `platform.lifecycle` | `ScopeRaceStressTest` |
| Virtual entities | `core` · `runtime` | `RenderBudgetStressTest` |
| Packets per server version | `nms/common`, `nms/v*` | `EntityPacketComposerTest`, the `ordering` and `packet` tests |
| Sounds, particles, SFX | `core` · `effects` | `PacketSfxDispatcherTest`, `DictionarySfxCompilerTest` |
| Vanilla sound dictionary | `cook-sfx` | `CookSfxPipelineTest` |

## Open work

| Item | Details |
|---|---|
| CI does not build: one constructor used for 1.21.11 is private in Paper's server jar | [NMS_LAYERING.md](NMS_LAYERING.md#remaining-work) |
| Some `core` tests fail now and then on CI but pass locally; cause unknown | `DeliveryOrderGuardTest.destroyRemovesEveryViewerRecord`, `ClientViewLimitTest.aPositiveCapKeepsOnlyTheNearest`, `ViewerWalkRerankTest` |
| CI and release jars carry no vanilla sound dictionary, so SFX always use the note-block fallback there | [ARCHITECTURE.md 7.7](ARCHITECTURE.md#77-known-gaps) |
| Compiled SFX are not refreshed after vanilla audio fetching is turned on | [ARCHITECTURE.md 7.7](ARCHITECTURE.md#77-known-gaps) |
| Pinned recipes, then porting the better SFX candidate builder | [SFX_RESEARCH.md 8](SFX_RESEARCH.md#8-next-work-in-order) |
| Data layer has registration only: no storage, no lifecycle calls | [ARCHITECTURE.md 10](ARCHITECTURE.md#10-component-based-data-layer) |
| Regression benchmark for packet facet overhead | [NMS_LAYERING.md](NMS_LAYERING.md#remaining-work) |
| Folia is not supported | [NMS_LAYERING.md](NMS_LAYERING.md#open-questions) |

## Keeping this folder useful

- One document per subject. Update the existing one instead of adding a dated report.
- Record decisions, constraints and rejected ideas with the number that settled them. Raw results belong in `sfx_lab/` or in Git history.
- Delete a bug note once the fix and its test are merged.
- When something in the open-work table is finished, remove its row in the same commit.
