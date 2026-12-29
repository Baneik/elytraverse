"""Join scheduled natural trials to their local telemetry, including failed or missing attempts."""
import argparse
import csv
import json
import math
import subprocess
import sys
from collections import Counter
from pathlib import Path

from landing import on_target, pad_center
from summarize import horizontal, summarize


def direction(look):
    yaw, pitch = map(math.radians, (look["yaw"], look["pitch"]))
    return math.cos(pitch) * math.sin(yaw), math.sin(pitch), math.cos(pitch) * math.cos(yaw)


def reversed_move(first, second):
    length = math.hypot(*first) * math.hypot(*second)
    return length > 0 and sum(x * y for x, y in zip(first, second)) < math.cos(math.radians(150)) * length


def evidence(events, row, sites, previous=None):
    """Check actual samples independently of the solver's end status and stable counter."""
    start, goal = sites["start"], sites["goal"]
    center = dict(x=goal["x"] + .5, y=goal["y"], z=goal["z"] + .5)
    landing, radius = center, .6
    flags = set()
    touching = walking = contact = False
    settled = turns = overhead = switches = 0
    near, initial, final, target = None, None, None, None
    ticks = actions = 0
    last_move = last_sample = None
    motion = dict(boost_turns_150=0, coast_turns_150=0,
                  boost_reversals_150=0, coast_reversals_150=0, approach_boost_reversals_150=0,
                  dive_switches=0, cruise_pitch_travel=0.)
    for e in events:
        if e["event"] == "begin":
            initial = e["initial"]
            row["version"] = e["mod"]
        elif e["event"] == "target":
            target = e["goal"]
        elif e["event"] == "final":
            final = e["actual"]
        elif e["event"] == "contact":
            # Survey.freeze uses these impact limits for both normal and alternate landings.
            impact = e.get("estimate")
            if not impact or not all(k in impact for k in "xyz"):
                flags.add("MISSING_SAMPLE")
            elif not (math.hypot(impact["x"], impact["z"]) <= .35
                      and math.isfinite(impact["y"]) and -impact["y"] <= .2):
                flags.add("HARD_LANDING")
            contact = True
        elif e["event"] == "nearby":
            if e["requested"] != center:
                flags.add("WRONG_INPUT")
            landing, radius = e["selected"], .16
            row["nearby"] = True
            if previous and (not target or target["center"] != landing or target["radius"] != radius):
                flags.add("WRONG_INPUT")
        elif e["event"] == "diversion" and e["status"] == "VERIFIED":
            landing = pad_center(e["site"]["support"])
            radius = .16
            row["prefix_actions"] = actions
        elif e.get("evidence"):
            ev = e["evidence"]
            row["rejected_at"] = e.get("tick", 0)
            if "remaining" in e:
                row["remaining"] = e["remaining"]
            if ev.get("cell"):
                row.update({f"cell_d{k}": ev["cell"][k] - goal[k] for k in "xyz"})
        elif e["event"] == "tick":
            ticks += 1
            actions += e["command"] is not None
            b, a = e["before"], e["actual"]
            if (e["tick"] != ticks or a["playerTick"] != b["playerTick"] + 1
                    or last_sample and b["playerTick"] != last_sample["playerTick"]):
                flags.add("TICK_GAP")
                settled = 0
            last_sample = a
            if a["health"] < b["health"]:
                flags.add("DAMAGE")
            if a["horizontalCollision"]:
                flags.add("COLLISION")
            d = horizontal(b["p"], center)
            if d < 1 and near is None:
                near = ticks
            if b["gliding"] and a["gliding"] and not a["grounded"]:
                phase = (e.get("physics") or {}).get("inferred")
                phase = phase.lower() if phase in ("BOOST", "COAST") else None
                if math.dist(direction(b["look"]), direction(a["look"])) > 2 * math.sin(math.radians(75)):
                    turns += 1
                    overhead += d < 1 and b["p"]["y"] - center["y"] > 5
                    if phase:
                        motion[phase + "_turns_150"] += 1
                switches += d > 45 and {a["look"]["pitch"], b["look"]["pitch"]} == {-9, 0}
                motion["dive_switches"] += {a["look"]["pitch"], b["look"]["pitch"]} == {0, 45}
                if d > 45 and phase == "coast":
                    motion["cruise_pitch_travel"] += abs(a["look"]["pitch"] - b["look"]["pitch"])
                # Thrust changes velocity after motion. Attribute a reversal to the
                # impulse between the two observed displacements, even at burnout.
                move = tuple(a["p"][k] - b["p"][k] for k in "xyz")
                if last_move:
                    prior_move, end, prior, distance = last_move
                    if (prior and end["playerTick"] == b["playerTick"] and end["p"] == b["p"]
                            and reversed_move(prior_move, move)):
                        motion[prior + "_reversals_150"] += 1
                        motion["approach_boost_reversals_150"] += prior == "boost" and distance <= 12
                last_move = move, a, phase, d
            else:
                last_move = None
            touching |= a["grounded"] and not b["grounded"]
            if touching:
                if not on_target(a["p"], landing, radius):
                    flags.add("OFF_TARGET")
                stable = a["grounded"] and not a["gliding"] and math.hypot(a["v"]["x"], a["v"]["z"]) < .1
                settled = settled + 1 if stable else 0
                walking = (a.get("forward", False) != a.get("back", False)
                           or a.get("left", False) != a.get("right", False))
    if not initial or not target or not final:
        flags.add("MISSING_SAMPLE")
    else:
        if previous:
            if (previous["last"] != initial or row["prior_requests"] != previous["requests"]
                    or row["rockets"] + previous["requests"] != 32 or row["level"] != row["tier"]
                    or not row["live"]):
                flags.add("WRONG_RESUME")
        elif (target["center"] != center or target["radius"] != .6 or row["level"] != row["tier"]
                or row["rockets"] != 32 or not row["live"]
                or math.dist([initial["p"][k] for k in "xyz"],
                             [start["x"] + .5, start["y"], start["z"] + .5]) > .001):
            flags.add("WRONG_INPUT")
        if final["health"] < initial["health"]:
            flags.add("DAMAGE")
        if initial["count"] - final["count"] != row["requests"]:
            flags.add("INVENTORY")
        if row["reason"] in {"SUCCESS", "DIVERTED", "ARRIVED"}:
            if not contact or not last_sample:
                flags.add("MISSING_SAMPLE")
            if not on_target(final["p"], landing, radius):
                flags.add("OFF_TARGET")
            # Closing the session can change equipment and camera, but cannot advance physics.
            if last_sample and any(final.get(k) != last_sample[k]
                                   for k in ("playerTick", "p", "v", "grounded", "gliding")):
                flags.add("FINAL_MISMATCH")
        if row["reason"] == "REDIRECTED":
            row["last"] = final
        elif not final["grounded"] and not row["paused"]:
            flags.add("NO_PAUSE")
    if row["reason"] in {"SUCCESS", "DIVERTED"} and settled < 20:
        flags.add("UNCONFIRMED")
    if row["reason"] == "DIVERTED":
        if "prefix_actions" not in row and not row.get("nearby"):
            flags.add("NO_ALTERNATE")
        if not row["paused"]:
            flags.add("NO_PAUSE")
    if row["reason"] == "ARRIVED" and (settled < 1 or not walking):
        flags.add("UNCONFIRMED")
    row.update(turns_150=turns, turns_overhead=overhead, pitch_switches=switches,
               near_tick=near or "", actual_stable=settled, actions=actions, **motion)
    return flags


def rejection_cell(folder, row, goal):
    """Date the last change to a rejected cell in the sparse execution trace."""
    if not row.get("rejected_at") or "cell_dx" not in row:
        return
    path = folder / "observed.txt"
    if not path.is_file():
        return
    coords = [str(goal[k] + row[f"cell_d{k}"]) for k in "xyz"]
    with path.open(encoding="utf-8") as data:
        for line in data:
            parts = line.split()
            if parts[3:] == coords and parts[0] == "fill":
                since = int(parts[1])
                if since <= row["rejected_at"]:
                    row.update(cell_observation=parts[2], cell_since=since,
                               cell_lead=row["rejected_at"] - since)


def audit(folder, row, jar):
    def check(file, expected, code=0):
        result = subprocess.run(["java", "-Xmx512m", "-cp", str(jar), "elytraverse.core.CruiseAudit",
                                 str(folder / file), str(row["tier"])], capture_output=True, text=True)
        words = expected.split()
        return result.returncode == code and result.stdout.split()[:len(words)] == words

    if row["plan"] and not check("departure.view", row["plan"]):
        return "DEPARTURE_MISMATCH"
    if row["reason"] == "SUCCESS":
        if not check("selected.flight", f'SUCCESS ticks={row["actions"]} rockets={row["requests"]}'):
            return "DECISION_MISMATCH"
    elif row["reason"] == "ARRIVED":
        # The model can finish its settlement before the real client clears the glide pose.
        counts = f'ticks={row["actions"]} rockets={row["requests"]}'
        if not (check("arrival.flight", f"RUNNING {counts}", 1)
                or check("arrival.flight", f"SUCCESS {counts}")):
            return "ARRIVAL_MISMATCH"
    elif "prefix_actions" in row:
        prefix = row["prefix_actions"]
        if not check("partial.flight", f'RUNNING ticks={prefix} rockets={row["requests"]}', 1):
            return "PREFIX_MISMATCH"
        tail = row["actions"] - prefix
        counts = f"ticks={tail} rockets=0"
        if not (check("diversion.flight", f"SUCCESS {counts}")
                or row["reason"] != "DIVERTED" and check("diversion.flight", f"RUNNING {counts}", 1)):
            return "DIVERSION_MISMATCH"
    elif row["reason"] == "DIVERTED" and row.get("nearby"):
        if not check("diversion.flight", f'SUCCESS ticks={row["actions"]} rockets={row["requests"]}'):
            return "DIVERSION_MISMATCH"
    elif row["actions"]:
        # CruiseAudit returns 1 for a consistent prefix that has not reached the goal.
        if not check("partial.flight", f'RUNNING ticks={row["actions"]} rockets={row["requests"]}', 1):
            return "PREFIX_MISMATCH"
    return "OK"


def read_manifest(root):
    cases = {}
    done = None
    for line in (root / "batch.jsonl").read_text(encoding="utf-8").splitlines():
        e = json.loads(line)
        if "trial" in e:
            i = e["trial"]["id"]
            if i in cases:
                raise ValueError(f"Duplicate registration {root} #{i}")
            cases[i] = e
        elif "done" in e:
            done = e["done"]
        else:
            case = cases[e["id"]]
            if "result" in case or ("sites" in case and "sites" in e):
                raise ValueError(f"Duplicate result {root} #{e['id']}")
            case.update(e)
    if not cases or done is not None and (done != len(cases) or any("result" not in c for c in cases.values())):
        raise ValueError(f"Invalid manifest {root}")
    return cases.values(), done is not None


def analyze(root, case, jar=None):
    row = dict(seed=case["seed"], **case["trial"], unbreaking=case.get("unbreaking", 0),
               batch=root.name, outcome="UNTRIED", flags="")
    row["nominal_distance"] = row.pop("distance")
    sites = case.get("sites", {})
    for key, site in sites.items():
        row.update({key + "_" + field: value for field, value in site.items()})
    if "result" not in case:
        return row
    name, reason = case["run"], case["result"]
    row.update(paused=case["paused"], reason=reason)
    if not name:
        if reason not in {"NO_START", "NO_GOAL", "SETUP_FAILED"}:
            raise ValueError("Unexpected empty recording")
        row["outcome"] = reason
        return row
    if Path(name).name != name or name in {".", ".."}:
        raise ValueError("Invalid recording path")
    path = root / "logs/elytraverse" / name / "events.jsonl"
    if not path.exists():
        row["outcome"] = "MISSING"
        return row
    summary = summarize(path)
    row.update(summary)
    if row["reason"] != reason or row["reason"] in {"INCOMPLETE", "TRUNCATED"}:
        row["outcome"] = "INVALID_LOG"
        return row
    previous = None
    flags = set()
    if row["nearby"] and row["previous"]:
        # A natural trial has one requested goal. Check its original leg
        # separately so the alternate cannot silently renew the trial budget.
        prior = row["previous"]
        if Path(prior).name != prior or prior in {".", ".."}:
            raise ValueError("Invalid prior recording path")
        prefix = path.parent.parent / prior / "events.jsonl"
        if not prefix.is_file():
            row["outcome"] = "MISSING"
            return row
        previous = dict(summarize(prefix), tier=row["tier"], paused=False)
        if previous["reason"] != "REDIRECTED" or previous["next"] != name:
            row["outcome"] = "INVALID_LOG"
            return row
        with prefix.open(encoding="utf-8") as data:
            flags |= evidence(map(json.loads, data), previous, sites)
        if "last" not in previous:
            row["outcome"] = "INVALID_LOG"
            return row
        if jar and audit(prefix.parent, previous, jar) != "OK":
            flags.add("PREVIOUS_MISMATCH")
    with path.open(encoding="utf-8") as data:
        flags |= evidence(map(json.loads, data), row, sites, previous)
    rejection_cell(path.parent, row, sites["goal"])
    if jar:
        row["audit"] = audit(path.parent, row, jar)
        if row["audit"] != "OK":
            flags.add(row["audit"])
    row["flags"] = "|".join(sorted(flags))
    if reason in {"SUCCESS", "ARRIVED", "DIVERTED"}:
        row["outcome"] = "CHECK_FAILED" if flags else reason
    elif reason in {"CANCELLED", "TAKEOVER", "MOUSE_TAKEOVER", "ROTATION_CHANGED"}:
        row["outcome"] = reason
    else:
        row["outcome"] = "INTERRUPTED" if row["started"] else "REJECTED"
    return row


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("roots", nargs="+", type=Path, help="batch directories, each containing batch.jsonl")
    parser.add_argument("--jar", type=Path, help="matching release JAR for decision and preflight verification")
    parser.add_argument("--repair", type=Path, action="append", default=[],
                        help="separate batch for identical inputs that failed setup before submission")
    args = parser.parse_args()
    samples = {}
    incomplete = False
    for root in args.roots:
        cases, done = read_manifest(root)
        incomplete |= not done
        for case in cases:
            key = case["seed"], case["trial"]["id"]
            if key in samples:
                parser.error(f"Duplicate sample {key}. Analyze repeats separately.")
            samples[key] = (root, case)
    repaired = {}
    for root in args.repair:
        cases, done = read_manifest(root)
        incomplete |= not done
        for case in cases:
            key = case["seed"], case["trial"]["id"]
            if key not in samples or key in repaired:
                parser.error(f"Unexpected repair {key}")
            old_root, old = samples[key]
            if (old.get("result") != "SETUP_FAILED" or old["run"] or old["trial"] != case["trial"]
                    or old.get("unbreaking", 0) != case.get("unbreaking", 0)
                    or old.get("wings", [432]) != case.get("wings", [432])):
                parser.error(f"Cannot replace a flight or change inputs for {key}")
            for site in ("start", "goal"):
                if any(old["sites"][site][k] != case["sites"][site][k] for k in "xyz"):
                    parser.error(f"Site changed for {key}")
            samples[key] = (root, case)
            repaired[key] = old_root.name
    rows = [dict(analyze(root, case, args.jar), repaired_from=repaired.get(key, ""))
            for key, (root, case) in samples.items()]
    fields = dict.fromkeys(k for row in rows for k in row)
    writer = csv.DictWriter(sys.stdout, fieldnames=fields)
    writer.writeheader()
    writer.writerows(rows)
    attempts = [r for r in rows if "started" in r and r["outcome"] != "INVALID_LOG"]
    print(f"scheduled={len(rows)} attempts={len(attempts)} started={sum(r['started'] for r in attempts)}",
          Counter(r["outcome"] for r in rows), file=sys.stderr)
    print(Counter(r["reason"] for r in attempts), file=sys.stderr)
    if incomplete or any(r["flags"] or r["outcome"] in {"SETUP_FAILED", "UNTRIED", "MISSING", "INVALID_LOG"}
                         for r in rows):
        sys.exit(1)


if __name__ == "__main__":
    main()
