# CTI Overlay

A Fabric mod for CivMC that marks blocks with their reinforcement material and NameLayer group, using Citadel's replies to your own clicks. Works even if Interpol hides those replies.

For Minecraft 1.21.11. Needs Java 21 and Fabric API.

## ⚠️ Read first: auto-click is on by default

In `/ctf` or `/cta`, placing a block does one blind left click so that `/cti` reports it. **It can hit players or mobs, or break blocks you're aiming at.**

Turn on combat mode (`/ctio combat`) in any fight or when others are close. Auto-clickers can be bannable, so check with CivMC staff before using it. Use at your own risk.

## Install

1. Build with `./gradlew build`.
2. Copy the jar from `build/libs/` into your `mods` folder.

## Use

- Turn on `/cti` and click blocks to mark them.
- `/ctr` changes to existing reinforcements also update markers.
- After a server restart, or after first installing, run `/ctf` or `/cta` again so the mod knows your mode.

## Commands

| Command | What it does |
|---|---|
| `/ctio toggle` | markers on/off |
| `/ctio verbose` | show material, health and reading age |
| `/ctio combat` | stop or start the auto-click |
| `/ctio color <group\|default> <color\|reset>` | set group colours |
| `/ctio range <n>` | how far markers show (default 32) |
| `/ctio textrange <n>` | how far text shows (default 12) |
| `/ctio clear` | remove all markers |
| `/ctio clear <r>` or `<x> <y> <z>` | remove nearby markers |
| `/ctio undo` | undo the last clear |
| `/ctio purge confirm` | **permanently** delete this server's markers and history |

Keys for toggle, verbose, combat and clear are under Controls → Miscellaneous (unbound by default).

## Know this

- Markers show the last reply, so they can be out of date.
- Trapdoors, buttons and other partial blocks can look like their markers are floating.
- Readings are saved in `config/cti-overlay/`. It's a map of reinforcements, so **don't share it**.

## What it does and doesn't read

- Markers come from server messages, drawn only where not hidden behind blocks.
- It doesn't read block types or what's under your crosshair.
- Apart from the auto-click, it never clicks or sends commands for you.
