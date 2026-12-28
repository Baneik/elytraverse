"""Run a hidden Fabric client against an isolated, unmodified 26.2 server."""
import argparse
import asyncio
import hashlib
import json
import math
import os
from pathlib import Path
import queue
import re
import socket
import subprocess
import threading
import time

ROOT = Path(__file__).resolve().parents[1]
FABRIC = ROOT / "platforms/fabric/mc-26.2"
CACHE = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle"))
VANILLA = CACHE / "caches/fabric-loom/26.2/minecraft-server.jar"


def start(args, cwd, **kwargs):
    return subprocess.Popen(args, cwd=cwd, stderr=subprocess.STDOUT,
                            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0), **kwargs)


class Server:
    def __init__(self, folder, port, seed):
        self.lines = queue.Queue()
        (folder / "eula.txt").write_text("eula=true\n")
        world = ("level-type=minecraft:flat\nlevel-seed=20261229\ngenerate-structures=false"
                 if seed is None else f"level-type=minecraft:normal\nlevel-seed={seed}")
        (folder / "server.properties").write_text(
            f"server-ip=127.0.0.1\nserver-port={port}\nmax-players=1\n"
            "online-mode=false\nenforce-secure-profile=false\nenable-rcon=false\nenable-query=false\n"
            f"{world}\n"
            "difficulty=peaceful\nspawn-protection=0\nview-distance=12\nsimulation-distance=6\n"
            "gamemode=survival\npause-when-empty-seconds=-1\n")
        self.proc = start(["java", "-Xmx1500M", "-jar", str(VANILLA), "nogui"], folder,
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True,
                          encoding="utf-8", errors="replace")
        threading.Thread(target=self.read, args=(folder / "console.log",), daemon=True).start()

    def read(self, path):
        with path.open("w", encoding="utf-8") as log:
            for line in self.proc.stdout:
                log.write(line)
                log.flush()
                self.lines.put(line.rstrip())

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

    def observe(self, path):
        self.send("data get entity @p " + path)
        return self.wait("has the following entity data: ").split("entity data: ", 1)[1]

    def stop(self):
        if self.proc.poll() is None:
            self.send("stop")
            self.proc.wait(timeout=45)


class Delay:
    """Apply independent one-way queuing delays on the test loopback connection only."""

    def __init__(self, port, rtt):
        self.port = port
        self.delay = rtt / 2000
        self.loop = asyncio.new_event_loop()
        self.listener = self.loop.run_until_complete(
            asyncio.start_server(self.connect, "127.0.0.1", 0))
        self.thread = threading.Thread(target=self.loop.run_forever, daemon=True)
        self.thread.start()

    async def forward(self, reader, writer):
        try:
            while block := await reader.read(65536):
                # Schedule delivery without serializing the delay across consecutive reads.
                self.loop.call_later(self.delay, writer.write, block)
            await asyncio.sleep(self.delay)
        except ConnectionError:
            pass
        finally:
            writer.close()

    async def connect(self, client, outgoing):
        incoming, server = await asyncio.open_connection("127.0.0.1", self.port)
        await asyncio.gather(self.forward(client, server), self.forward(incoming, outgoing))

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


def setup(server, name, index, sites):
    tunnel = name.startswith("divert")
    y = 200 if tunnel else -60
    stock = 2 if tunnel else 16
    wings = 8 if name == "swap" else 432
    if sites:
        origin, goal = sites
    else:
        distance = 150 if tunnel else {"main": 64, "offhand": 160, "pack": 320, "swap": 480,
                                       "redirect": 320, "resume": 320, "correction": 320}[name]
        origin, goal = dict(x=0, y=y, z=0), dict(x=0, y=y, z=distance)
    slot = {"offhand": "weapon.offhand", "pack": "inventory.0"}.get(name, "hotbar.0")
    server.send("kill @e[type=minecraft:firework_rocket]", "clear @a",
                f"item replace entity @a armor.chest with elytra[damage={432-wings}]",
                f"item replace entity @a {slot} with firework_rocket[fireworks={{flight_duration:1}}] {stock}")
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
    return dict(name=name, start=origin, goal=goal, stock=stock, wings=wings, logout=name != "divert")


def server_sample(server):
    position = json.loads(server.observe("Pos").replace("d", ""))
    inventory = server.observe("Inventory")
    equipment = server.observe("equipment")
    hp = float(server.observe("Health").rstrip("f"))
    grounded = server.observe("OnGround") in ("1b", "true")
    print("Server", position, hp, grounded, inventory, equipment, flush=True)
    return position, hp, grounded, inventory, equipment


def run(server, client, game, cases):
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
        trial = setup(server, name, i, cases[name])
        tmp = game / "order.tmp"
        tmp.write_text(json.dumps(trial))
        tmp.rename(game / f"{i}.trial")
        if name == "correction":
            wait(game / f"{i}.air", 40)
            server.send("execute as @p at @s run tp @s ~12 ~ ~")
        if name.startswith("divert"):
            wait(game / f"{i}.air", 40)
            server.send("fill -9 200 80 9 211 80 stone")
            server.wait("Successfully filled 228 block")
        sample = None
        if name == "divert-exit":
            for _ in range(500):
                if (game / f"{i}.touch").exists():
                    time.sleep(.4)
                    sample = server_sample(server)
                    break
                if (game / f"{i}.result").exists():
                    break
                time.sleep(.05)
        result = wait(game / f"{i}.result", 120)
        summary = wait(game / "logs/elytraverse" / result["run"] / "summary.json", 12)
        expected = "DIVERTED" if name.startswith("divert") else "SUCCESS"
        if name == "divert-cancel":
            expected = "CANCELLED"
            wait(game / f"{i}.touch", 1)
        p = result["last"]
        print(name, result["reason"], "left", result["left"], "pos", p["p"], "wings", p["wings"],
              "stock", result["stock"], "used", summary["ignitions"], flush=True)
        if summary["reason"] != result["reason"] or not summary["remote"] or summary["pauseRequested"]:
            errors.append(name + ": incorrect world type")
        if name == "correction":
            if (result["left"] or result["reason"] != "STATE_CHANGED" or not p["gliding"]
                    or p["p"]["x"] < 10 or "disconnectOnDiversion" in summary):
                errors.append(name + ": missed airborne handover")
            continue
        if (result["reason"] != expected or result["left"] != (name == "divert-exit")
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
        remaining = trial["stock"] - summary["ignitions"]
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
        if not re.search(r'count: %d, (?:Slot: -?\d+b, )?id: "minecraft:firework_rocket"' % remaining, stock):
            errors.append(name + ": server rocket stock")
        if f'"minecraft:damage": {432 - p["wings"]}' not in equipment:
            errors.append(name + ": server chest")
        if name == "swap" and not 5 < p["wings"] <= 84:
            errors.append(name + ": wings")
    return errors


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--accept-eula", action="store_true", required=True,
                        help="I agree to https://www.minecraft.net/eula for this disposable server")
    checks = ["main", "offhand", "pack", "swap", "redirect", "resume", "divert", "divert-cancel", "divert-exit"]
    source = parser.add_mutually_exclusive_group()
    source.add_argument("--cases", nargs="+", default=checks, choices=checks + ["correction"])
    source.add_argument("--natural", type=Path, help="Use site pairs from a 26.2 batch.jsonl")
    parser.add_argument("--rtt", type=int, default=0, help="Added round trip delay in ms (0..300)")
    args = parser.parse_args()
    if not 0 <= args.rtt <= 300:
        parser.error("RTT must be between 0 and 300 ms")
    if len(set(args.cases)) != len(args.cases):
        parser.error("Choose each case once")
    seed, cases = natural_trials(args.natural) if args.natural else (None, dict.fromkeys(args.cases))
    if any(c in args.cases[:-1] for c in ("divert-exit", "correction")):
        parser.error("divert-exit or correction must be last")
    manifest = json.loads(VANILLA.with_name("mojang_minecraft_info.json").read_text(encoding="utf-8"))
    if hashlib.sha1(VANILLA.read_bytes()).hexdigest() != manifest["downloads"]["server"]["sha1"]:
        raise RuntimeError("Unexpected vanilla server jar")
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
        delay = Delay(port, args.rtt) if args.rtt else None
    client_port = delay.listener.sockets[0].getsockname()[1] if delay else port
    root = FABRIC / "build/dedicated" / str(client_port)
    root.mkdir(parents=True)
    print(root, flush=True)
    server = Server(root, port, seed)
    game = root / "game"
    try:
        server.wait("Done (", 150)
        wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
        with (root / "client.log").open("wb") as log:
            client = start([str(wrapper), "--offline", "--max-workers=3", "-Pmc=26.2", "-PflightTest",
                            f"-PflightServer={client_port}", ":fabric-26.2:runClient"], ROOT, stdout=log)
            try:
                errors = run(server, client, game, cases)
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
