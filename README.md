# CTI Overlay

A Fabric mod for CivMC that marks blocks with their reinforcement material and NameLayer group, using Citadel's replies to your own clicks. Works even if Interpol hides those replies.

For Minecraft 1.21.11. Needs Java 21 and Fabric API.

## Install

1. Build with `./gradlew build`.
2. Copy the jar from `build/libs/` into your `mods` folder.

## Use

- Turn on `/cti` and click blocks to mark them.
- `/ctr` changes to existing reinforcements also update markers.

## Commands

| Command | What it does |
|---|---|
| `/ctio toggle` | markers on/off |
| `/ctio verbose` | show material, health and reading age |
| `/ctio color <group\|default> <color\|reset>` | set group colours |
| `/ctio range <n>` | how far markers show (default 32) |
| `/ctio textrange <n>` | how far text shows (default 12) |
| `/ctio clear` | remove all markers |
| `/ctio clear <r>` or `<x> <y> <z>` | remove nearby markers |
| `/ctio undo` | undo the last clear |
| `/ctio purge confirm` | **permanently** delete this server's markers and history |

Keys for toggle, verbose and clear are under Controls → Miscellaneous (unbound by default).

## Know this

- Markers show the last reply, so they can be out of date.
- Trapdoors, buttons and other partial blocks can look like their markers are floating.
- Readings are saved in `config/cti-overlay/`. It's a map of reinforcements, so **don't share it**.

## What it does and doesn't read

- Markers come from server messages, drawn only where not hidden behind blocks.
- It doesn't read block types or what's under your crosshair.
- It never clicks or sends commands for you.
