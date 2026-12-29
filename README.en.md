<p align="center">
  <img src="assets/flight.png" width="100%" alt="Elytraverse, a flight across a mountain lake toward a lit cabin">
</p>

<h1 align="center">Elytraverse</h1>

<p align="center">
  <strong>Pick a landing spot. Let your Elytra take you home.</strong><br>
  Minecraft Java 1.21.1 / 1.21.11 / 26.2 / 26.3 / 26.4 / 26.4.1　·　Fabric client　·　Single-player and multiplayer
</p>

<p align="center">
  <a href="README.md">简体中文</a>　·　
  <a href="https://github.com/Baneik/elytraverse/releases/latest">Download</a>　·　
  <a href="docs/developer/build.md">Build from source</a>　·　
  <a href="research/README.md">Research (中文)</a>
</p>

Take off from the mouth of a cave, clear the ridge and land back at your base. Elytraverse steers, times your rockets and slows down for landing. You can look around freely or pick a new destination mid-flight.

### First flight

Install [Fabric](https://fabricmc.net/use/installer/) for your Minecraft Java version. Put the matching [Elytraverse JAR](https://github.com/Baneik/elytraverse/releases/latest) and [Fabric API](https://modrinth.com/mod/fabric-api) in your instance’s `mods` folder. Pack an Elytra and plain rockets without explosion effects. Wait for all status effects to wear off before takeoff. Elytraverse can equip the wings at takeoff and switch back to your chestplate after landing. Unbreaking extends the estimated flight time. Emergency landings still use the actual durability left. The interface follows your game language and supports English and Simplified Chinese.

| | Default controls |
| --- | --- |
| **Save a destination** | Press <kbd>G</kbd> → Places → Add to save your position or enter coordinates. Y is the height of your feet. |
| **Fly or reroute** | Hold <kbd>&#96;</kbd> below Esc, scroll to a destination, then release. Tap for a searchable list. |
| **Take control** | Double-tap <kbd>Left Ctrl</kbd>. Press <kbd>Esc</kbd> while holding the selector to cancel just the selection. |

> **Automated flight carries a risk of crashes, injury and lost items.** The planner has limited time to check loaded terrain and cannot guarantee a safe landing. Take off with clear space overhead and ahead, away from lava and cliffs. Pick a wide, visible landing spot for your first flight. Flights consume rockets and wing durability. Stay at your computer and be ready to take over.

### Flying on a server

**All six builds support single-player worlds and multiplayer servers. Only the client needs Elytraverse.** You can’t use it on Realms or while hosting a world you’ve opened to LAN.

Server flight is off by default. Check that the server allows automated flight, then enable **G → Flight → Server flight** each time you connect. Places are saved by server address and dimension. If the server switches worlds, check your old coordinates before flying.

You can’t pause a multiplayer world, so stay ready to take over. If you enable **Exit on diversion**, Elytraverse disconnects only after you come to a stop at an alternate landing spot. You stay connected when you reach your destination.

### Beyond the horizon

A saved destination can be outside render distance. Elytraverse adjusts your route as new chunks load. If the destination turns out to be obstructed or unsupported, it first looks for a landing spot close to the requested coordinates.

In the Nether and in caves, Elytraverse can backtrack from a dead end and try another passage. When you take off from the ground and land at your original destination, Elytraverse remembers key points along the way. It can use them to plan new turns and rocket timings for the return trip. Changing dimensions or disconnecting clears this route history.

Single-player worlds use the save’s seed automatically. If your server allows terrain prediction, enter its numeric seed under **G → Flight → World seed**. Elytraverse saves it locally by server address. Clear the field to remove it. The seed is optional and helps estimate which way to go. Flight checks still use loaded blocks. In tight spaces, Elytraverse may decline takeoff, divert or ask you to take over.

Open **Flight** to set a rocket limit or enable **Long-range glide** in the Overworld. Rockets can stay in your backpack, and a spare Elytra can take over when your wings wear out. Already airborne? Wait for unpowered flight to settle and choose a destination as usual.

### How Elytraverse plans a flight

When a ridge comes into view, Elytraverse simulates a few options. Can you glide over it at your current speed, or would it help to fire a rocket or fly around it? The mod carries out just the next step, then checks your position, speed and rocket thrust every game tick to adjust the route.

All six builds share one planner. Three modules work together during each flight.

| Module | Role |
| --- | --- |
| [Fabric integration](platforms/fabric/) | Reads loaded terrain, player state and equipment. Steers and fires rockets in the game. |
| [Navigation](client/) | Manages destinations, runs a preflight simulation and compares the actual flight with the prediction. |
| [Flight core](core/) | Simulates trajectories using the physics of your Minecraft version, checks for collisions and plans takeoff, cruise and landing. |

---

[Architecture and algorithms (中文)](docs/architecture/README.md) · [Contributing](CONTRIBUTING.md) · [License · GPL-3.0-only](LICENSE)
