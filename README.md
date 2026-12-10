# CTI Overlay (Fabric, 1.21.11)

Marks blocks (material icon and group name) using your own Citadel `/cti` replies.

Build: `./gradlew build`, jar in `build/libs/`.

Controls: `/ctio toggle`, `/ctio verbose` (material, health and age on markers), `/ctio clear` (markers), `/ctio clear <r>` or `<x> <y> <z>` (cuboid around you), `/ctio undo` (last clear), `/ctio purge confirm` (markers and history), `/ctio range <4-128>`, `/ctio textrange <0-128>`,
`/ctio color <group|default> <#rrggbb|name|reset>`; toggle and clear keys are unbound by default.
Config: `config/cti-overlay/config.json`. Readings: `config/cti-overlay/cti.db` (SQLite; `blocks` is the
current state, `replies` the full history).

A successful new `/ctr` or `/ctf` sends no message, so it is not recorded until you `/cti` the block.

Limits, to stay within CivMC rules (keep them):
- depth tested, never drawn through walls;
- fed only by server system messages; never sends commands;
- one automatic action: outside combat mode (`/ctio combat`), one blind left click after you use up a
  block in `/ctf` or `/cta` mode. It can break one-hit blocks you are aiming at. It attacks an entity
  you are aiming at. Only combat mode stops it in a fight;
- never reads what is under the crosshair, or anything else about blocks in the world;
- every reading shows its age.
