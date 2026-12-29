"""Run a hidden Fabric client against an isolated matching server."""
import argparse
import asyncio
import hashlib
import json
import math
import os
from pathlib import Path
import queue
import random
import re
import shutil
import socket
import subprocess
import threading
import time

if __package__:
    from .analysis.landing import on_target, pad_center
else:
    from analysis.landing import on_target, pad_center

ROOT = Path(__file__).resolve().parents[1]
FABRIC = ROOT / "platforms/fabric"
TARGETS = sorted(p.name[3:] for p in FABRIC.glob("mc-*") if (p / "build.gradle").is_file())
CACHE = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle"))
# Pin the tested builds. Never download a server implicitly.
PAPERCLIP = {
    "paper": ("paper-26.2-135.jar", "ef3dbc68b013deafdbbee3bebf1ba351671ebcda94a8f136809b7532d5ba2fe1"),
    "purpur": ("purpur-26.2-2633.jar", "41f7c0535c1cec47ede48d25c8d9bd7f053d4dc44f87293e5a007314dbcfc32c"),
}


def server_jar(name, vanilla):
    manifest = json.loads(vanilla.with_name("mojang_minecraft_info.json").read_text(encoding="utf-8"))
    with vanilla.open("rb") as stream:
        actual = hashlib.file_digest(stream, "sha1").hexdigest()
    if actual != manifest["downloads"]["server"]["sha1"]:
        raise RuntimeError("Unexpected vanilla server jar")
    if name == "vanilla":
        return vanilla
    filename, expected = PAPERCLIP[name]
    path = ROOT / "build/server-jars" / filename
    with path.open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != expected:
            raise RuntimeError(f"Expected {path} with SHA-256 {expected}")
    return path


def start(args, cwd, **kwargs):
    return subprocess.Popen(args, cwd=cwd, stderr=subprocess.STDOUT,
                            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0), **kwargs)


class Server:
    def __init__(self, folder, port, seed, jar, vanilla, args):
        self.mc = args.mc
        if jar != vanilla:
            (folder / "cache").mkdir()
            shutil.copyfile(vanilla, folder / "cache/mojang_26.2.jar")
            (folder / "plugins/bStats").mkdir(parents=True)
            (folder / "plugins/bStats/config.yml").write_text("enabled: false\n")
        self.lines = queue.Queue()
        (folder / "eula.txt").write_text("eula=true\n")
        if seed is None:
            # Scripted takeoffs assume the default four layers, with feet at Y=-60.
            layers = [{"height": height, "block": f"minecraft:{block}"}
                      for height, block in [(1, "bedrock"), (2, "dirt"), (1, "grass_block")]]
            settings = json.dumps({"biome": "minecraft:plains", "layers": layers})
            world = ("level-type=minecraft:flat\nlevel-seed=20261229\ngenerate-structures=false\n"
                     f"generator-settings={settings}")
        else:
            world = f"level-type=minecraft:normal\nlevel-seed={seed}"
        (folder / "server.properties").write_text(
            f"server-ip=127.0.0.1\nserver-port={port}\nmax-players=1\n"
            "online-mode=false\nwhite-list=false\nenforce-secure-profile=false\nenable-rcon=false\nenable-query=false\n"
            f"{world}\n"
            f"difficulty=peaceful\nspawn-protection=0\nview-distance={args.view_distance}\nsimulation-distance=6\n"
            "gamemode=survival\npause-when-empty-seconds=-1\n")
        self.proc = start(["java", "-Xmx1500M", "-jar", str(jar), "nogui"], folder,
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True,
                          encoding="utf-8", errors="replace")
        threading.Thread(target=self.read, args=(folder / "console.log",), daemon=True).start()

    def read(self, path):
        with path.open("w", encoding="utf-8") as log:
            for line in self.proc.stdout:
                log.write(line)
                log.flush()
                self.lines.put(re.sub(r"\x1b\[[\d;]*m", "", line.rstrip()))

    def wait(self, part, timeout=15):
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            if self.proc.poll() is not None:
                raise RuntimeError("Server stopped, see console.log")
            try:
                line = self.lines.get(timeout=0.3)
            except queue.Empty:
                continue
            if part in line:
                return line
        raise TimeoutError(part)

    def send(self, *commands):
        self.proc.stdin.write("\n".join(commands) + "\n")
        self.proc.stdin.flush()

    def observe(self, *paths):
        self.send(*("data get entity @p " + path for path in paths))
        prefix = "has the following entity data: "
        return [self.wait(prefix).split(prefix, 1)[1] for _ in paths]

    def stall(self, milliseconds):
        import psutil
        # Only this run's child process is paused. The client and delay queue keep ticking.
        child = psutil.Process(self.proc.pid)
        start = time.monotonic()
        child.suspend()
        try:
            time.sleep(milliseconds / 1000)
        finally:
            child.resume()
        print("Server stall (ms)", round(1000 * (time.monotonic() - start)), flush=True)

    def stop(self):
        if self.proc.poll() is None:
            self.send("stop")
            self.proc.wait(timeout=45)


class Delay:
    """Apply independent one-way queuing delays on the test loopback connection only."""

    def __init__(self, port, rtt, jitter, seed):
        self.port = port
        rng = random.Random(seed)
        self.delays = [rng.randint(rtt - jitter, rtt + jitter) / 2000 for _ in range(256)]
        # The relay only needs TCP streams. On Windows a reset during
        # disconnect can leave a pending Proactor transport at shutdown.
        self.loop = asyncio.SelectorEventLoop()
        self.listener = self.loop.run_until_complete(
            asyncio.start_server(self.connect, "127.0.0.1", 0))
        self.thread = threading.Thread(target=self.loop.run_forever, daemon=True)
        self.thread.start()

    async def deliver(self, pending, writer):
        # A later reduction in latency may bunch up bytes, never reorder a TCP stream.
        while item := await pending.get():
            at, block = item
            wait = at - self.loop.time()
            if wait > 0:
                await asyncio.sleep(wait)
            writer.write(block)
            await writer.drain()

    async def forward(self, reader, writer, start):
        pending = asyncio.Queue()
        sender = asyncio.create_task(self.deliver(pending, writer))
        try:
            while block := await reader.read(65536):
                if sender.done():
                    break
                now = self.loop.time()
                slot = int((now - start) * 4) % len(self.delays)
                pending.put_nowait((now + self.delays[slot], block))
            pending.put_nowait(None)
            await sender
        except ConnectionError:
            pass
        finally:
            sender.cancel()
            writer.close()

    async def connect(self, client, outgoing):
        incoming, server = await asyncio.open_connection("127.0.0.1", self.port)
        start = self.loop.time()
        await asyncio.gather(self.forward(client, server, start), self.forward(incoming, outgoing, start))

    def close(self):
        self.loop.call_soon_threadsafe(self.loop.stop)
        self.thread.join()
        self.listener.close()
        self.loop.run_until_complete(self.listener.wait_closed())
        pending = asyncio.all_tasks(self.loop)
        for task in pending:
            task.cancel()
        if pending:
            self.loop.run_until_complete(asyncio.gather(*pending, return_exceptions=True))
        self.loop.close()


def natural_trials(path):
    # Reuse sampled endpoints, including unsuccessful flights. Never supply terrain to the client.
    rows = [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines()]
    seed, = {int(r["seed"]) for r in rows if "seed" in r}
    flights = {}
    for row in rows:
        sites = row.get("sites", {})
        if "start" in sites and "goal" in sites:
            flights[f'natural-{int(row["id"])}'] = [
                {k: int(sites[s][k]) for k in "xyz"} for s in ("start", "goal")]
    if not flights:
        raise ValueError("No complete site pairs")
    return seed, flights


def copy_regions(world, target, paperclip, mc):
    # A freshly generated canopy can differ even at the same seed. Only copy
    # the generated terrain from a finished test, never the player or level data.
    relative = Path("region" if mc.startswith("1.") else "dimensions/minecraft/overworld/region")
    build = (FABRIC / f"mc-{mc}" / "build").resolve()
    source = (world / relative).resolve(strict=True)
    if not source.is_relative_to(build):
        raise ValueError("Use an isolated matching test world under the module build directory")
    dest = target / relative
    dest.mkdir(parents=True)
    files = [p for p in source.iterdir() if re.fullmatch(r"r\.-?\d+\.-?\d+\.mca", p.name)
             and not p.is_symlink() and p.is_file()]
    if not files:
        raise ValueError("No region files in the test world")
    if paperclip:
        # Paper expects world generation metadata inside each existing dimension.
        settings = Path("data/minecraft/world_gen_settings.dat")
        original = source.parent / settings
        if not original.is_file():
            original = world / settings
        if not original.resolve(strict=True).is_relative_to(build):
            raise ValueError("World generation settings outside the test directory")
        output = dest.parent / settings
        output.parent.mkdir(parents=True)
        shutil.copyfile(original, output)
    for p in files:
        shutil.copyfile(p, dest / p.name)
    print("Copied", len(files), "region files from", world, flush=True)


def setup(server, name, index, sites, natural_rockets):
    tunnel = name.startswith("divert")
    y = 200 if tunnel else -60
    stock = 2 if tunnel else 16
    outfit = name in ("outfit", "nearby-exit")
    wings = 0 if outfit else 8 if name == "swap" else 432
    if name in ("worn", "unbreaking"):
        wings = 48
    if sites:
        origin, goal = sites
        stock = natural_rockets
    else:
        distance = 150 if tunnel else {"main": 64, "offhand": 160, "pack": 320, "swap": 480,
                                       "outfit": 160, "nearby-exit": 384,
                                       "worn": 1600, "unbreaking": 1600,
                                       "redirect": 320, "resume": 320, "correction": 320, "damage": 320}[name]
        origin, goal = dict(x=0, y=y, z=0), dict(x=0, y=y, z=distance)
    slot = {"offhand": "weapon.offhand", "pack": "inventory.0"}.get(name, "hotbar.0")
    if outfit:
        slot = "inventory.0"
    chest = "diamond_chestplate" if outfit else f"elytra[damage={432-wings}]"
    if name == "unbreaking":
        enchants = '{"minecraft:unbreaking":3}'
        if server.mc == "1.21.1":
            enchants = "{levels:" + enchants + "}"
        chest = f"elytra[damage={432-wings},enchantments={enchants}]"
    server.send("kill @e[type=minecraft:firework_rocket]", "clear @a",
                f"item replace entity @a armor.chest with {chest}",
                f"item replace entity @a {slot} with firework_rocket[fireworks={{flight_duration:1}}] {stock}")
    if outfit:
        server.send("item replace entity @a inventory.1 with elytra")
    if name == "nearby-exit":
        server.send("forceload add 0 384")
        time.sleep(1)
        server.send("setblock 0 -59 384 stone")
    if name == "swap":
        server.send("item replace entity @a inventory.0 with elytra[damage=348]")
    if tunnel:
        server.send("forceload add -10 -12 10 162")
        time.sleep(1)
        server.send("fill -10 199 -12 10 199 162 stone", "fill -10 212 -12 10 212 162 stone",
                    "fill -10 200 -12 -10 211 162 stone", "fill 10 200 -12 10 211 162 stone",
                    "fill -9 200 80 9 211 80 air")
    # An interrupted trial may arrive with outstanding movement. Settle both peers first.
    teleport = f"tp @a {origin['x'] + .5} {origin['y']} {origin['z'] + .5} 0 0"
    server.send(teleport)
    time.sleep(.7)
    server.send(teleport, f"say ready-{index}")
    server.wait(f"ready-{index}")
    return dict(name=name, start=origin, goal=goal, stock=stock, wings=wings,
                timeoutTicks=wings * 20 + 300 if sites else 2100,
                logout=sites is None and name != "divert")


def rocket_stock(stock):
    # Vanilla and Paper print these plain rocket stacks in different field orders.
    stacks = re.findall(r"\{([^{}]+)\}", stock)
    return sum(int(re.search(r"\bcount: (\d+)", item)[1]) for item in stacks
               if 'id: "minecraft:firework_rocket"' in item)


def equipped_wings(equipment):
    # Undamaged wings have no damage component in vanilla entity data.
    if 'id: "minecraft:elytra"' not in equipment:
        return None
    damage = re.search(r'"minecraft:damage": (\d+)', equipment)
    return 432 - int(damage[1] if damage else 0)


def restored(inventory, equipment):
    return ('id: "minecraft:diamond_chestplate"' in equipment
            and inventory.count('id: "minecraft:elytra"') == 1
            and 'id: "minecraft:diamond_chestplate"' not in inventory
            and 'id: "minecraft:elytra"' not in equipment)


def at_diversion(name, summary, server_pos, player_pos):
    # Agreement between peers alone cannot establish that the chosen pad was reached.
    if name == "nearby-exit":
        center = summary.get("nearby", {}).get("selected")
    else:
        diversion = summary.get("diversion", {})
        support = (diversion.get("site") or {}).get("support")
        if diversion.get("status") != "VERIFIED" or not support:
            return False
        center = pad_center(support)
    return (center is not None and on_target(dict(zip("xyz", server_pos)), center, .16)
            and on_target(player_pos, center, .16))


def server_sample(server):
    if server.mc == "1.21.1":
        # Armor and offhand were stored in Inventory before the equipment component.
        pos, inventory, health, ground = server.observe("Pos", "Inventory", "Health", "OnGround")
        stacks = re.split(r"(?<=\}), (?=\{)", inventory[1:-1])
        worn = [s for s in stacks if re.search(r"\bSlot: (102|-106)b", s)]
        equipment = ", ".join(worn)
        inventory = ", ".join(s for s in stacks if s not in worn)
    else:
        pos, inventory, equipment, health, ground = server.observe("Pos", "Inventory", "equipment", "Health", "OnGround")
    position = json.loads(pos.replace("d", ""))
    hp = float(health.rstrip("f"))
    grounded = ground in ("1b", "true")
    print("Server", position, hp, grounded, inventory, equipment, flush=True)
    return position, hp, grounded, inventory, equipment


def run(server, client, game, cases, args):
    def wait(path, seconds):
        until = time.monotonic() + seconds
        while not path.exists():
            if client.poll() is not None or server.proc.poll() is not None:
                raise RuntimeError("Test exited early, see logs")
            if time.monotonic() > until:
                raise TimeoutError(str(path))
            time.sleep(.04)
        return json.loads(path.read_text(encoding="utf-8"))

    wait(game / "0.ready", 160)
    errors = []
    for i, name in enumerate(cases):
        print("Starting", name, flush=True)
        trial = setup(server, name, i, cases[name], args.natural_rockets)
        trial["watchIgnition"] = args.stall_ms > 0 and args.stall_at == "ignition"
        tmp = game / "order.tmp"
        tmp.write_text(json.dumps(trial))
        tmp.rename(game / f"{i}.trial")
        if args.stall_ms and args.stall_at != "touch":
            wait(game / f"{i}.{args.stall_at}", 40)
            server.stall(args.stall_ms)
        if name in ("correction", "damage"):
            wait(game / f"{i}.air", 40)
            server.send("execute as @p at @s run tp @s ~12 ~ ~" if name == "correction"
                        else "damage @p 1 minecraft:fly_into_wall")
        if name.startswith("divert"):
            wait(game / f"{i}.air", 40)
            server.send("fill -9 200 80 9 211 80 stone")
            server.wait("Successfully filled 228 block")
        sample = None
        exit_on_touch = name in ("divert-exit", "nearby-exit")
        # Watch for touchdown for the entire flight, including long glides
        # and reduced TPS. Capture server state before the player logs out.
        deadline = time.monotonic() + 30 + trial["timeoutTicks"] / args.tps
        if exit_on_touch:
            while time.monotonic() < deadline:
                if client.poll() is not None or server.proc.poll() is not None:
                    raise RuntimeError("Test exited before touchdown, see logs")
                if (game / f"{i}.touch").exists():
                    if args.stall_at == "touch":
                        server.stall(args.stall_ms)
                        time.sleep(.2)
                    else:
                        time.sleep(.4)
                    sample = server_sample(server)
                    break
                if (game / f"{i}.result").exists():
                    break
                time.sleep(.05)
        result = wait(game / f"{i}.result", deadline - time.monotonic())
        if result["reason"] == "SETUP_FAILED":
            print(name, "SETUP_FAILED", result["last"]["p"], flush=True)
            errors.append(name + ": setup")
            continue
        summary = wait(game / "logs/elytraverse" / result["run"] / "summary.json", 12)
        p = result["last"]
        expected = "DIVERTED" if name.startswith("divert") or exit_on_touch else "SUCCESS"
        if name in ("worn", "unbreaking"):
            bonus = 51 if name == "unbreaking" else 0
            plan = summary["plan"]
            if plan["wearBonus"] != bonus or plan["tickLimit"] != (trial["wings"] - 3 + bonus) * 20:
                errors.append(name + ": incorrect wear budget")
            if name == "worn":
                expected = "PLAN_ESTIMATE_TIME"
                if summary["ignitions"] or p["wings"] != trial["wings"] or summary.get("started"):
                    errors.append(name + ": rejected route changed inventory or took off")
            elif summary["ticks"] <= (trial["wings"] - 3) * 20:
                errors.append(name + ": flight did not exceed plain wear budget")
        if name == "divert-cancel":
            expected = "CANCELLED"
            wait(game / f"{i}.touch", 1)
        print(name, result["reason"], "left", result["left"], "pos", p["p"], "wings", p["wings"],
              "stock", result["stock"], "used on last leg", summary["ignitions"], flush=True)
        if cases[name]:
            print("Minimum loaded distance sampled ahead", result["minAhead"], flush=True)
        if summary["reason"] != result["reason"] or not summary["remote"] or summary["pauseRequested"]:
            errors.append(name + ": incorrect world type")
        if name in ("correction", "damage"):
            if name == "damage":
                damage = summary.get("damage", {})
                observed = (result["reason"] == "DAMAGE" and damage.get("lastSource") == "flyIntoWall"
                            and damage.get("health") == 19)
            else:
                observed = result["reason"] == "STATE_CHANGED" and p["p"]["x"] >= 10
            if result["left"] or not observed or not p["gliding"] or "disconnectOnDiversion" in summary:
                errors.append(name + ": missed airborne handover")
            continue
        if (result["reason"] != expected or result["left"] != exit_on_touch
                or result["left"] != ("disconnectOnDiversion" in summary)
                or result["left"] and summary["disconnectOnDiversion"]["stable"] < 20):
            errors.append(name + ": result")
        if not p["grounded"] or p["gliding"] or p["health"] < 20:
            errors.append(name + ": unsafe")
        if result["left"]:
            server.wait("left the game")
            if sample is None:
                errors.append(name + ": exit without touchdown")
                break
        else:
            sample = server_sample(server)
        pos, hp, grounded, inventory, equipment = sample
        if name.startswith("divert") or name == "nearby-exit":
            if not at_diversion(name, summary, pos, p["p"]):
                errors.append(name + ": missed diversion pad")
        if result["reason"] == "SUCCESS" and name not in ("redirect", "resume"):
            goal = trial["goal"]
            if (math.hypot(pos[0] - goal["x"] - .5, pos[2] - goal["z"] - .5) > .6
                    or abs(pos[1] - goal["y"]) > .001):
                errors.append(name + ": missed destination")
        remaining = trial["stock"] - summary["ignitions"]
        if name == "nearby-exit":
            previous = wait(game / f"{i}.air", 1)["run"]
            first = wait(game / "logs/elytraverse" / previous / "summary.json", 12)
            remaining -= first["ignitions"]
            if (summary.get("resume", {}).get("previous") != previous
                    or first["plan"]["targetKnown"] or first["reason"] != "REDIRECTED"
                    or math.dist(pos, [.5, -60, 384.5]) > 2.17):
                errors.append(name + ": missed nearby pad")
        if name in ("redirect", "resume"):
            previous = wait(game / f"{i}.air", 1)["run"]
            first = wait(game / "logs/elytraverse" / previous / "summary.json", 12)
            remaining -= first["ignitions"]
            if (first["reason"] != ("REDIRECTED" if name == "redirect" else "CANCELLED")
                    or first["pauseRequested"] or math.dist(pos, [40.5, trial["start"]["y"], 160.5]) > .6):
                errors.append(name + ": changed destination")
        if (math.dist(pos, [p["p"][k] for k in "xyz"]) > .005 or hp < 20 or not grounded
                or not result["left"] and result["stock"] != remaining):
            errors.append(name + ": server state")
        stock = equipment if name == "offhand" else inventory
        if rocket_stock(stock) != remaining:
            errors.append(name + ": server rocket stock")
        if name.startswith("divert") and remaining != 1:
            errors.append(name + ": missing reserve")
        outfit = name in ("outfit", "nearby-exit")
        if outfit:
            if (p["wings"] or not restored(inventory, equipment)
                    or not summary.get("restoreChest", {}).get("restored")):
                errors.append(name + ": armor not restored")
        elif equipped_wings(equipment) != p["wings"]:
            errors.append(name + ": server chest")
        if exit_on_touch and result["left"]:
            (game / "rejoin").touch()
            rejoined = wait(game / f"{i + 1}.rejoined", 40)
            last = rejoined["last"]
            saved_pos, saved_hp, standing, bag, gear = server_sample(server)
            print("Rejoined", last["p"], "stock", rejoined["stock"], flush=True)
            if (not last["grounded"] or last["gliding"] or last["health"] != hp
                    or not at_diversion(name, summary, saved_pos, last["p"])
                    or last["wings"] != p["wings"] or rejoined["stock"] != remaining
                    or math.dist(pos, [last["p"][k] for k in "xyz"]) > .005
                    or math.dist(pos, saved_pos) > .005 or saved_hp != hp or not standing
                    or rocket_stock(bag) != remaining
                    or (not restored(bag, gear) if outfit else equipped_wings(gear) != p["wings"])):
                errors.append(name + ": rejoin")
        if name == "swap" and not 5 < p["wings"] <= 84:
            errors.append(name + ": wings")
    return errors


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--accept-eula", action="store_true", required=True,
                        help="I agree to https://www.minecraft.net/eula for this disposable server")
    parser.add_argument("--mc", choices=TARGETS, default="26.2")
    parser.add_argument("--server", choices=["vanilla", *PAPERCLIP], default="vanilla")
    checks = ["main", "offhand", "pack", "swap", "redirect", "resume", "divert", "divert-cancel", "divert-exit"]
    source = parser.add_mutually_exclusive_group()
    source.add_argument("--cases", nargs="+", default=checks, choices=checks + [
        "outfit", "nearby-exit", "correction", "damage", "worn", "unbreaking"])
    source.add_argument("--natural", type=Path, help="Use site pairs from a matching batch.jsonl")
    parser.add_argument("--natural-rockets", type=int, help="Tier 1 rocket count for natural flights (default 16)")
    parser.add_argument("--terrain", type=Path, help="Reuse terrain from an isolated test world with the same seed")
    parser.add_argument("--rtt", type=int, default=0, help="Added round trip delay in ms (0..300)")
    parser.add_argument("--jitter", type=int, default=0, help="Vary RTT by up to +/- N ms every 250 ms")
    parser.add_argument("--seed", type=int, default=1, help="Delay schedule seed")
    parser.add_argument("--tps", type=int, default=20, help="Vanilla tick rate (10..20)")
    parser.add_argument("--view-distance", type=int, default=12, help="Server view distance in chunks (2..12)")
    parser.add_argument("--stall-ms", type=int, default=0, help="Pause the isolated server once per flight (0..750 ms)")
    parser.add_argument("--stall-at", choices=["ignition", "air", "touch"], default="ignition")
    args = parser.parse_args()
    if not 0 <= args.jitter <= args.rtt <= 300 - args.jitter:
        parser.error("The full RTT range must be between 0 and 300 ms")
    if not 10 <= args.tps <= 20:
        parser.error("TPS must be between 10 and 20")
    if not 2 <= args.view_distance <= 12:
        parser.error("Server view distance must be between 2 and 12")
    if args.natural_rockets is None:
        args.natural_rockets = 16
    elif not args.natural or not 1 <= args.natural_rockets <= 64:
        parser.error("--natural-rockets requires --natural and a count between 1 and 64")
    if args.terrain and not args.natural:
        parser.error("--terrain requires --natural")
    if not 0 <= args.stall_ms <= 750 or (args.stall_at != "ignition" and not args.stall_ms):
        parser.error("Choose a stall between 1 and 750 ms")
    if args.stall_ms:
        if args.natural or (args.stall_at == "touch" and args.cases != ["divert-exit"]):
            parser.error("Stalls require scripted flights, touch requires --cases divert-exit")
        try:
            import psutil
        except ImportError:
            parser.error("--stall-ms requires psutil")
    if len(set(args.cases)) != len(args.cases):
        parser.error("Choose each case once")
    seed, cases = natural_trials(args.natural) if args.natural else (None, dict.fromkeys(args.cases))
    if any(c in args.cases[:-1] for c in ("divert-exit", "nearby-exit", "correction", "damage")):
        parser.error("Exit, correction and damage trials must be last")
    if args.server != "vanilla" and args.mc != "26.2":
        parser.error("Paper and Purpur fixtures are pinned to 26.2")
    vanilla = CACHE / "caches/fabric-loom" / args.mc / "minecraft-server.jar"
    jar = server_jar(args.server, vanilla)
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
        delay = Delay(port, args.rtt, args.jitter, args.seed) if args.rtt else None
    client_port = delay.listener.sockets[0].getsockname()[1] if delay else port
    root = FABRIC / f"mc-{args.mc}" / "build/dedicated" / str(client_port)
    root.mkdir(parents=True)
    print(root, flush=True)
    print(jar.name, "RTT", args.rtt, "+/-", args.jitter, "ms seed", args.seed, "TPS", args.tps,
          "world", seed, "cases", len(cases), "stall", args.stall_ms, args.stall_at, flush=True)
    if args.terrain:
        copy_regions(args.terrain, root / "world", jar != vanilla, args.mc)
    print("Server view distance", args.view_distance, flush=True)
    server = Server(root, port, seed, jar, vanilla, args)
    game = root / "game"
    try:
        server.wait("Done (", 150)
        if args.tps != 20:
            server.send(f"tick rate {args.tps}")
            print(server.wait(f"Set the target tick rate to {args.tps}"), flush=True)
        wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
        with (root / "client.log").open("wb") as log:
            client = start([str(wrapper), "--offline", "--max-workers=3", f"-Pmc={args.mc}", "-PflightTest",
                            f"-PflightServer={client_port}", f":fabric-{args.mc}:runClient"], ROOT, stdout=log)
            try:
                errors = run(server, client, game, cases, args)
            finally:
                if game.exists():
                    (game / "stop").touch()
                client.wait(timeout=60)
            if client.returncode or errors:
                raise RuntimeError(f"Client exit {client.returncode}, failures {errors}")
    finally:
        server.stop()
        if delay:
            delay.close()
    print("Dedicated checks passed")


if __name__ == "__main__":
    main()
