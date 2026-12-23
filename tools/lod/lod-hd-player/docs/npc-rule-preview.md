# NPC replacements (Developer Documentation)

> **Status:** `v0.1.8-beta` and earlier ship no NPC packages. Built-in NPCs, described below, first ship in a later release.

**Play HD** can replace field NPCs from two sources. Party actors and specialized built-ins remain protected.

| Source | Location | Who changes it |
| --- | --- | --- |
| User rules | `state/user-npc-packages` | The player, with LOD Character Studio. Updates leave this folder alone. |
| Built-in batches | `runtime/assets/npc/<batch>`, listed in `npc_batches` in the release catalog | The release |

- If any user rule matches an actor, it decides, whatever its scope. **Use default** keeps the original actor.
- An actor with no matching user rule uses the built-in NPC, if there is one. Disabling all NPC rules, or a user registry that fails validation, also leaves the built-in NPCs on.
- **Play Native** uses neither source and always shows the original actors.
- Each rule matches the actor's exact model and verified retail texture. If a package cannot be loaded or drawn, the game draws the original actor.
- Built-in NPCs write nothing into `state`, and receipts cover user rules only.
- Both sources are separate from HD Backgrounds, which stay in their own provider files.

## User rules

Create a test package at `state/user-npc-packages/<id>/manifest.json` with `{"schema":"npc-dry-run-package-v1","id":"<id>"}`. Use a lowercase package ID such as `test-villager`. A test package holds no model, so its actor stays original; Studio pins the manifest bytes when saving a rule.

Author a rule from the live actor inspector, Native Actor Library, or Scene Explorer. An NPC that is already drawn in HD by a built-in or user package can be given a new rule. Live selections with a proven placement default to **Placed actor**; offline selections default to **Scene**. Inspect all matching catalog rows before choosing **Global appearance**. Global appearance requires both the model and the verified retail texture to match.

Use **Replacements → NPCs** to inspect the winning rule and matching rules for the last recorded actor, choose **Use default**, roll back to the previous revision, or disable all NPC rules. Relaunch Play HD after editing the registry. A receipt clears when the matching actor leaves or its appearance no longer matches.

## Add a built-in batch

A batch needs no Java changes. Prepare the packages and rules in Studio in a separate state folder, check them in the game, then run:

```
python -I tools/release/add_npc_batch.py <state folder> <batch name> <packages folder>
```

The tool checks every package, copies the batch to `<packages folder>/<batch>`, and adds the file hashes and rules to `release-catalog-v1.json`. Commit the catalog. Model files are not stored in Git; give the packages folder to the release builder with `--npc-packages`.

The release preflight checks every built-in file against the catalog. Package IDs must be unique across batches, and rules that conflict stop the HD preflight, so run `studioUnitTest` after adding a batch.
