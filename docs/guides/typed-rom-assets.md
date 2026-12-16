# Reading a typed ROM asset from PBS

A PBS model defines the field layout. Register each instance as a project asset to give it an ID and a name in the game.

Suppose two enemies have different starting HP. Define the shape once in PBS:

```pbs
rom Enemy {
    hp: int
    name: str
}
```

Create two instances in the Studio project and include both in the cartridge. For example, save the following document as `assets/enemies/wolf/asset.json`. An included instance needs a readable manifest even when the game never reads it. Give each instance a distinct UUID, register its asset root using the existing asset registration action and enable build participation. The packer assigns the ID. Editing the values preserves that ID.

```json
{
  "schema_version": 1,
  "asset_uuid": "b110f299-b770-48d6-8de8-56c022037ac1",
  "name": "wolf",
  "type": "rom",
  "model": "Enemy",
  "values": { "hp": 12, "name": "Lobo" }
}
```

Supply a signed 32-bit integer for `hp` and a JSON string for `name` on each enemy. An empty name is valid. Fields are matched by name and written in PBS declaration order.

| Asset root | Model | Authored HP | Symbol available to PBS |
| --- | --- | ---: | --- |
| `enemies/wolf` | `Enemy` | 12 | `assets.enemies.wolf` |
| `enemies/bandit` | `Enemy` | 30 | `assets.enemies.bandit` |

Read a field directly or pass the instance to a service or function:

```pbs
fn readHp(enemy: Enemy) -> int {
    return enemy.hp;
}

fn wolfName() -> str {
    return assets.enemies.wolf.name;
}

fn wolfHp() -> int {
    let hp = assets.enemies.wolf.hp;
    return hp;
}

fn banditHp() -> int {
    return readHp(assets.enemies.bandit);
}
```

The HP functions return 12 and 30. Changing only the authored name to `"Lobo cinzento"` changes the result of `wolfName()` on the next build. The four-byte field references a ConstantPool string shared with matching literals and other assets. Reading the field after pause and resume reuses that content. The folder supplies the namespace `enemies`. Reading either enemy by name requires only the two assets and their shared model. Iterating enemies in a particular order would require a collection with that order.

During the build, the PBS writer encodes both HP values, and the packer records each asset's byte range. At runtime, evaluating `assets.enemies.wolf` obtains a reference to the wolf's range. Reading `.hp` consults that range using the `Enemy` layout. The game can keep the resulting integer as mutable state, or keep the lightweight reference to read the original starting HP later. Pausing the cartridge preserves the definition.

To check the distinction between type and instance, change only the wolf's authored HP to 17 and rebuild. The same PBS code should return 17 for the wolf and 30 for the bandit. The [typed ROM asset binding specification](../specs/compiler/26.%20Typed%20ROM%20Asset%20Binding%20Specification.md) defines the build and runtime observations that establish where the values came from.

To share the model with another PBS file in the same module, declare `mod rom Enemy;` in `mod.barrel`. Use `pub rom Enemy;` to expose it for import. A consumer can write `import { Enemy as Beast } from @game:models;` and accept `enemy: Beast` in a function. The manifest still names `Enemy`. Declare models in ordinary PBS source files. Keep project asset model names unique so each authoring document identifies one writer.

## Reading an ordered sequence

Add `damageByLevel: rom_array<int>` to the `Enemy` model and supply `"damageByLevel": [3, 8, 13]` in the wolf's values. Supply the field for the other enemies too. Use `[]` for an empty sequence.

```pbs
fn damage(levels: rom_array<int>, index: int) -> int {
    return levels[index];
}

fn wolfDamage() -> int {
    return damage(assets.enemies.wolf.damageByLevel, 1);
}
```

Here `wolfDamage()` returns 8. The function reads the requested element directly from the cart. Retaining the view allows another read after pause and resume. Its `.length` is a `long`. Only indices from zero up to the length exclusive are valid.

## Looking up a value by name

Declare the field in the PBS model and give each included enemy a JSON object for its resistances.

```pbs
rom Enemy { resistances: rom_map<str, int> }

fn resistance(key: str) -> optional int {
    return assets.enemies.wolf.resistances[key];
}
```

```json
{"resistances": {"fire": 0, "ice": -3}}
```

With these fields in the wolf's `values`, looking up `"fire"` returns `some(0)`, `"ice"` returns `some(-3)`, and `"wind"` returns `none`. A key built during play works the same way. Use `{}` for an enemy with no entries. Duplicate keys and values outside the signed 32-bit range fail the build.

## Sharing an enemy between encounters

Register an Enemy asset, then set the `enemy` field of each Encounter asset to the same target UUID. Use the UUID from that enemy's asset document.

```pbs
rom Enemy { hp: int }
rom Encounter { enemy: Enemy }

fn ambushHp() -> int {
    return assets.encounters.forest_ambush.enemy.hp;
}
```

```json
{"enemy": {"asset_uuid": "dc145932-f096-4b26-8d22-753e62498521"}}
```

Place this object under `values` in the encounter document. Include both assets in the build. Changing the enemy's HP updates every referencing encounter on the next build. Moving the enemy in the Studio preserves the UUID. If the target is missing, excluded or has a different model, the build reports the referring encounter and field.

## Choosing several enemies for one encounter

Declare `rom Encounter { enemies: rom_array<Enemy> }`. In the encounter's `values`, write the registered UUID for each position. Here the first two entries select the same wolf and the third selects the boss.

```json
{
  "enemies": [
    {"asset_uuid": "dc145932-f096-4b26-8d22-753e62498521"},
    {"asset_uuid": "dc145932-f096-4b26-8d22-753e62498521"},
    {"asset_uuid": "3ad5f15f-b952-4aa0-9652-9ae89f1d7716"}
  ]
}
```

```pbs
fn enemyHp(encounter: Encounter, index: int) -> int {
    return encounter.enemies[index].hp;
}
```

After editing the wolf's HP and rebuilding, positions 0 and 1 both read the new value. Use `[]` for an empty encounter and check `.length` before indexing. The array and its elements stay in the cartridge.

## Finding an enemy by role

Declare a map whose values have the ROM model of a registered enemy.

```pbs
rom Encounter { roles: rom_map<str, Enemy> }

fn findEnemy(encounter: Encounter, role: str) -> optional Enemy {
    return encounter.roles[role];
}
```

In the encounter's `values`, put the UUID of the target under each role.

```json
{
  "roles": {
    "sentry": {"asset_uuid": "dc145932-f096-4b26-8d22-753e62498521"},
    "backup": {"asset_uuid": "dc145932-f096-4b26-8d22-753e62498521"},
    "boss": {"asset_uuid": "3ad5f15f-b952-4aa0-9652-9ae89f1d7716"}
  }
}
```

Here `sentry` and `backup` share one enemy. After editing that enemy's HP and rebuilding, both roles see the new HP. Looking up a role that is absent returns `none`. An invalid UUID in the document fails the build and identifies the referring field and key. Use `{}` for an encounter without roles.
