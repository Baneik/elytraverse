"""Run a hidden singleplayer suite and require evidence from this invocation."""
import argparse
import os
from pathlib import Path
import re
import subprocess

import batch


ROOT = Path(__file__).resolve().parents[2]
SUITES = {
    "Ui": {"NAVIGATION CHECKS passed": 1, "WALK PASSED key=": 4},
    "Equipment": {"OUTFIT VERIFIED " + case: 1 for case in (
        "PACK", "EMPTY", "OFFHAND", "MOVED", "AMBIGUOUS", "FILLED", "EXTERNAL",
        "OPEN_MAIN", "OPEN_OFFHAND", "OPEN_PACK", "TAKEOVER")},
    "Dimensions": {"DIMENSION VERIFIED NETHER": 1, "DIMENSION VERIFIED END": 1},
    "Air": {"AIR PASSED " + case: 1 for case in (
        "REDIRECT", "MANUAL", "SEARCH", "CHAT", "INVENTORY", "CARRYING", "QUEUED", "DROP", "ROTATION")},
    "Recovery": {"PREFLIGHT BOUNDS VERIFIED": 1, "PREFLIGHT ACTIVE_EFFECT VERIFIED": 1,
                 "PREFLIGHT COUNTDOWN VERIFIED": 1, "PREFLIGHT JUMP_BOOST VERIFIED": 1,
                 "PREFLIGHT SLOW_FALLING VERIFIED 80": 1, "PREFLIGHT SLOW_FALLING VERIFIED 1200": 1,
                 "PREFLIGHT GLIDE VERIFIED": 1,
                 "NEARBY VERIFIED distance=": 3},
    "Relief": {"RELIEF Ridge[": 3, "VERTICAL VERIFIED SHORT": 1,
               "VERTICAL VERIFIED MINE": 1, "VERTICAL VERIFIED NETHER": 1},
}


def verify(output, suite, legacy, trials):
    markers = {"Legacy navigation checks passed": 1} if legacy else SUITES[suite]
    for marker, count in markers.items():
        if output.count(marker) != count:
            raise ValueError(f"Expected {count} occurrences of {marker}")
    if not legacy and suite == "Ui" and len(set(re.findall(r"WALK PASSED key=(\d+)", output))) != 4:
        raise ValueError("Expected four distinct movement keys")
    if legacy:
        # Use the directory printed by this run, never the most recent old batch.
        names = re.findall(r"Elytraverse batch directory (20261229-1-[0-9a-f-]+)", output)
        if len(names) != 1:
            raise ValueError("Missing or ambiguous batch directory")
        root = trials / names[0]
        cases, done = batch.read_manifest(root)
        case, = cases
        if not done or case["seed"] != 20261229 or case["trial"]["id"] != 1:
            raise ValueError("Unexpected or incomplete batch")
        result = batch.analyze(root, case)
        if result["flags"] or result["outcome"] not in {"SUCCESS", "ARRIVED"}:
            raise ValueError("No verified arrival in the legacy flight")
    return sum(markers.values()) + int(legacy)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mc", default="26.2")
    parser.add_argument("--offline", action="store_true")
    parser.add_argument("suite", choices=SUITES)
    args = parser.parse_args()
    mc, suite = args.mc, args.suite
    if not re.fullmatch(r"\d+\.\d+(?:\.\d+)?", mc):
        parser.error("Expected a Minecraft version")
    legacy = mc.startswith("1.")
    if legacy and suite != "Ui":
        parser.error("Only Ui is available on 1.21.x")
    wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
    command = [str(wrapper), "--console=plain", f"-Pmc={mc}", "-PflightTest",
               f"-Pflight{suite}", f":fabric-{mc}:runClient"]
    if args.offline:
        command.append("--offline")
    if legacy:
        command.extend(["-PflightBatch=20261229", "-PflightFirst=1", "-PflightCount=1"])
    build = ROOT / "platforms/fabric" / f"mc-{mc}" / "build"
    build.mkdir(parents=True, exist_ok=True)
    log = build / f"client-{suite}.log"
    with log.open("wb") as stream:
        process = subprocess.run(command, cwd=ROOT, stdout=stream, stderr=subprocess.STDOUT)
    if process.returncode:
        raise SystemExit(f"{mc} {suite} exited {process.returncode}, see {log.relative_to(ROOT)}")
    checks = verify(log.read_text(encoding="utf-8", errors="replace"), suite, legacy, build / "trials")
    print(f"- {mc} {suite} passed ({checks} checks)")


if __name__ == "__main__":
    main()
