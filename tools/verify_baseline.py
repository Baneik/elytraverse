"""Check the historical planning workload and full command/replay outputs."""
import argparse
import csv
import hashlib
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
DATA = ROOT / "testing/scenarios"
BASELINE = ROOT / "research/experiments/migration/baseline.csv"
FIELDS = ("file", "exit", "status", "steps", "output_sha256")
PLANNER_REPORT = re.compile(
    r"(VERIFIED|REJECTED|EXHAUSTED|STEP_LIMIT|TIMEOUT|VERIFICATION_FAILED)"
    r"(?: reason=[A-Z_]+)? [0-9]+\.[0-9]{3}ms Work\[([^\[\]]*)\]")


def planner_result(stderr, name):
    # JVM startup messages can echo environment options. Never include raw stderr in diagnostics.
    reports = [match.groups() for line in stderr.splitlines() if (match := PLANNER_REPORT.fullmatch(line))]
    if len(reports) != 1:
        raise RuntimeError(f"{name}: expected one Planner report, found {len(reports)}")
    status, work = reports[0]
    steps = re.findall(r"(?:^|,)\s*steps=([^,]*)", work)
    if len(steps) != 1 or not re.fullmatch(r"[0-9]+", steps[0]):
        raise RuntimeError(f"{name}: expected one integer steps counter")
    return status, steps[0]


def run(jar, package):
    for folder, entry in (("tasks", "Planner"), ("examples", "Replay")):
        for path in sorted((DATA / folder).iterdir()):
            if path.suffix not in (".task", ".flight"):
                continue
            process = subprocess.run(
                ["java", "-Xmx640m", "-cp", str(jar), package + "." + entry, str(path)],
                capture_output=True, timeout=45, check=False)
            output = process.stdout.replace(b"\r\n", b"\n")
            if entry == "Planner":
                status, work = planner_result(process.stderr.decode("utf-8", "replace"), path.name)
            else:
                status = output.decode().splitlines()[-1].split(",")[-1]
                work = ""
            yield (path.name, str(process.returncode), status, work,
                   hashlib.sha256(output).hexdigest())


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    parser.add_argument("--package", default="elytraverse.core")
    parser.add_argument("--csv", action="store_true", help="print measurements instead of comparing")
    args = parser.parse_args()
    actual = list(run(args.jar, args.package))
    if args.csv:
        writer = csv.writer(sys.stdout, lineterminator="\n")
        writer.writerow(FIELDS)
        writer.writerows(actual)
    else:
        with BASELINE.open(encoding="utf-8", newline="") as data:
            expected = [tuple(row) for row in csv.reader(data)][1:]
        if expected != actual:
            for row in expected:
                if row not in actual:
                    print("expected", *row)
            for row in actual:
                if row not in expected:
                    print("observed", *row)
            sys.exit(1)
        print(f"{len(expected)} cases match")
