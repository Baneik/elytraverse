<p align="center">
  <img src="assets/flight.png" width="100%" alt="Elytraverse, a flight across a mountain lake toward a lit cabin">
</p>

<h1 align="center">Elytraverse</h1>

<p align="center">
  <strong>Pick a landing spot. Let your Elytra take you home.</strong><br>
  Minecraft Java 1.21.1 / 1.21.11 / 26.2 / 26.3 / 26.4 / 26.4.1　·　Fabric　·　Single-player
</p>

<p align="center">
  <a href="README.md">简体中文</a>　·　
  <a href="docs/developer/build.md">Build from source</a>　·　
  <a href="research/README.md">Research (中文)</a>
</p>

Take off from the mouth of a cave, clear the ridge and land back at your base. Elytraverse steers, times your rockets and slows down for landing. You can look around freely or pick a new destination mid-flight.

### First flight

Install [Fabric](https://fabricmc.net/use/installer/) for your Minecraft Java version. Put the matching [Elytraverse JAR](docs/developer/build.md) and [Fabric API](https://modrinth.com/mod/fabric-api) in your instance’s `mods` folder. Equip an Elytra and pack plain rockets without explosion effects. The interface follows your game language and supports English and Simplified Chinese.

| | Default controls |
| --- | --- |
| **Save a destination** | Press <kbd>G</kbd> → Places → Add to save your position or enter coordinates. Y is the height of your feet. |
| **Fly or reroute** | Hold <kbd>&#96;</kbd> below Esc, scroll to a destination, then release. Tap for a searchable list. |
| **Take control** | Double-tap <kbd>Left Ctrl</kbd>. Press <kbd>Esc</kbd> while holding the selector to cancel just the selection. |

Try a wide, visible landing spot first. Flights consume rockets and wing durability. A blocked route can end in a diversion or a request to pause midair. **Stay nearby and be ready to take over.** The stable release supports single-player worlds closed to LAN.

**26.2 alpha** · On a server that allows automated flight, open **G → Strategy → Server trial** for the current connection. **Exit on diversion** optionally disconnects after a confirmed alternate landing. It defaults to off. The server keeps running during menus and emergencies. Stay ready to take over.

### Beyond the horizon

A saved destination can be outside render distance. The planner predicts short sections of your flight using your current momentum and the terrain that has loaded so far. It checks the landing surface once the destination comes into view.

Open **Flight** to set a rocket limit or enable **Long-range glide** in the Overworld. Rockets can stay in your backpack, and a spare Elytra can take over when your wings wear out. Already airborne? Wait for unpowered flight to settle and choose a destination as usual.

[Contributing](CONTRIBUTING.md) · [License · GPL-3.0-only](LICENSE)
