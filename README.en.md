<p align="center">
  <img src="assets/flight.png" width="100%" alt="Elytraverse, a flight across a mountain lake toward a lit cabin">
</p>

<h1 align="center">Elytraverse</h1>

<p align="center">
  <strong>Pick a landing spot. Let your Elytra take you home.</strong><br>
  Minecraft Java 1.21.1 / 1.21.11 / 26.2 / 26.3 / 26.4 / 26.4.1　·　Fabric　·　Single-player and multiplayer
</p>

<p align="center">
  <a href="README.md">简体中文</a>　·　
  <a href="https://github.com/Baneik/elytraverse/releases/latest">Download</a>　·　
  <a href="docs/developer/build.md">Build from source</a>　·　
  <a href="research/README.md">Research (中文)</a>
</p>

Take off from the mouth of a cave, clear the ridge and land back at your base. Elytraverse steers, times your rockets and slows down for landing. You can look around freely or pick a new destination mid-flight.

### First flight

Install [Fabric](https://fabricmc.net/use/installer/) for your Minecraft Java version. Put the matching [Elytraverse JAR](https://github.com/Baneik/elytraverse/releases/latest) and [Fabric API](https://modrinth.com/mod/fabric-api) in your instance’s `mods` folder. Pack an Elytra and plain rockets without explosion effects. Elytraverse can equip the wings at takeoff and switch back to your chestplate after landing. Unbreaking extends the estimated flight time. Emergency landings still use the actual durability left. The interface follows your game language and supports English and Simplified Chinese.

| | Default controls |
| --- | --- |
| **Save a destination** | Press <kbd>G</kbd> → Places → Add to save your position or enter coordinates. Y is the height of your feet. |
| **Fly or reroute** | Hold <kbd>&#96;</kbd> below Esc, scroll to a destination, then release. Tap for a searchable list. |
| **Take control** | Double-tap <kbd>Left Ctrl</kbd>. Press <kbd>Esc</kbd> while holding the selector to cancel just the selection. |

> **Automated flight carries a risk of crashes, injury and lost items.** The planner has limited time to check loaded terrain and cannot guarantee a safe landing. Take off with clear space overhead and ahead, away from lava and cliffs. Pick a wide, visible landing spot for your first flight. Flights consume rockets and wing durability. Stay at your computer and be ready to take over.

All six builds support single-player worlds closed to LAN and regular multiplayer servers. Realms and LAN hosting are unsupported.

**Multiplayer** · Install the mod on your client only. On servers that allow automated flight, open **G → Flight → Server flight** each time you connect. **Exit on diversion** optionally disconnects after a confirmed alternate landing. It defaults to off. The server keeps running during menus and emergencies. Stay ready to take over.

### Beyond the horizon

A saved destination can be outside render distance. The planner predicts short sections of your flight using your current momentum and the terrain that has loaded so far. If the destination turns out to be obstructed or unsupported, Elytraverse first looks for a landing spot close to the requested coordinates.

Open **Flight** to set a rocket limit or enable **Long-range glide** in the Overworld. Rockets can stay in your backpack, and a spare Elytra can take over when your wings wear out. Already airborne? Wait for unpowered flight to settle and choose a destination as usual.

[Contributing](CONTRIBUTING.md) · [License · GPL-3.0-only](LICENSE)
