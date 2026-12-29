"""Measure pre-contact gliding motion by phase from Elytraverse events.jsonl files."""
import argparse
import csv
import json
import math
import sys
from collections import deque, namedtuple
from pathlib import Path

from batch import direction, reversed_move


Frame = namedtuple("Frame", "tick mode x y z yaw pitch power")
PHASES = ("all", "launch", "cruise", "approach", "near", "over")
COUNTS = ("ticks boost unknown_power up60 boost_up60 over60 jump45 jump60 boost_jump45 "
          "boost_jump60 back45 travel boost_travel look90 look150 look_back90 boost_look150 "
          "move150 boost_move150 vertical vertical_drop drop").split()
C150 = math.cos(math.radians(150))
C30 = math.cos(math.radians(30))
DOWN = math.tan(math.radians(75))


def sight(frame):
    return direction(dict(yaw=frame.yaw, pitch=frame.pitch))


def dot(a, b):
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


def velocity_flip(before, actual):
    # A rocket changes velocity after displacement. Use the two measured
    # velocities from the same tick, never a difference of positions.
    if not before.get("v") or not actual.get("v"):
        return None
    v = tuple(before["v"][k] for k in "xyz")
    w = tuple(actual["v"][k] for k in "xyz")
    return min(math.hypot(*v), math.hypot(*w)) > .15 and dot(v, w) <= 0


def repeated_yaw(yaw):
    """Three round trips, with each 90-degree turn used at most once."""
    def angle(i, j):
        return abs(math.remainder(yaw[i] - yaw[j], 360))

    # Accept the earliest finish. The final heading can start the next
    # round trip, but the turn into that heading cannot be reused.
    start = count = 0
    for end in range(2, len(yaw)):
        if angle(end, end - 1) < 90:
            continue
        for turn in range(max(start + 1, end - 3), end):
            if angle(turn, turn - 1) >= 90 and angle(end, turn - 1) <= 35:
                count += 1
                start = end
                break
    return count >= 3


def oscillations(ticks):
    """Count overlapping ten-tick windows and report their inclusive flight ticks."""
    stats = dict(strict_windows=0, strict_first="", strict_last="", strict_evaluated=0,
                 velocity_flips90=0)
    window = deque(maxlen=10)
    for tick, b, a, flip in ticks:
        if a.mode == "LANDING" or a.mode == "GROUND" and b.mode != "GROUND":
            break
        if b.mode != "GLIDE" or a.mode != "GLIDE" or a.tick != b.tick + 1 or flip is None:
            window.clear()
            continue
        if window:
            last, _, prev, _ = window[-1]
            if tick != last + 1 or prev[:5] != b[:5]:
                window.clear()
        stats["velocity_flips90"] += flip
        window.append((tick, b, a, flip))
        if len(window) < window.maxlen:
            continue
        stats["strict_evaluated"] += 1
        # Compare the pre-move positions of the first and tenth tick.
        first, origin, _, _ = window[0]
        if math.dist(origin[2:5], b[2:5]) > 2 or sum(row[3] for row in window) < 2:
            continue
        if repeated_yaw([row[2].yaw for row in window]):
            if not stats["strict_windows"]:
                stats["strict_first"] = first
            stats["strict_last"] = tick
            stats["strict_windows"] += 1
    return stats


def measure(pairs):
    """Classify by distance at tick entry. Overhead is a subset of near.
    Ground starts enter cruise on the first observed coast after boost.
    """
    table = {k: dict.fromkeys(COUNTS, 0) for k in PHASES}
    stats = dict(contact="", folds=0, redeploys=0, gaps=0, first_h1="", first_h12="",
                 max_up=0., max_jump=0., cruise_up=0., cruise_jump=0., over_run=0)
    prev = move = None
    history = deque(maxlen=3)
    seen_burn = departed = flew = False
    streak = 0
    for b, a in pairs:
        if prev is None:
            departed = b.mode == "GLIDE"
            start = b.tick
        if a.mode == "LANDING" or a.mode == "GROUND" and b.mode != "GROUND":
            stats["contact"] = a.tick - start
            break
        gap = a.tick != b.tick + 1 or prev is not None and prev[:5] != b[:5]
        stats["gaps"] += gap
        prev = a
        if gap or a.mode != "GLIDE" or b.mode != "GLIDE":
            history.clear()
            move = None
            streak = 0
        if a.tick != b.tick + 1:
            continue
        if a.power == 1:
            seen_burn = True
        if seen_burn and a.power == 0:
            departed = True
        if b.mode == "GLIDE":
            flew = True
            stats["folds"] += a.mode == "AIR"
        elif a.mode == "GLIDE":
            stats["redeploys"] += flew
            flew = True
        if a.mode != "GLIDE" or b.mode != "GLIDE":
            continue

        d = math.hypot(b.x, b.z)
        phase = ("near" if d <= 12 else "approach" if d <= 45 else
                 "cruise" if departed else "launch")
        over = d < 1 and b.y > 5
        if d <= 12 and stats["first_h12"] == "":
            stats["first_h12"] = b.y
        if d < 1 and stats["first_h1"] == "":
            stats["first_h1"] = b.y
        before, after = sight(b), sight(a)
        turn = dot(before, after)
        jump = abs(a.pitch - b.pitch)
        # Return within 10 degrees of a recent pitch or 30 degrees of a recent sight line.
        back = jump >= 45 and any(abs(a.pitch - p) <= 10 and abs(b.pitch - p) >= 45
                                  for p, _ in history)
        retrace = turn < -1e-12 and any(dot(after, v) >= C30 and dot(before, v) < -1e-12
                                       for _, v in history)
        history.append((b.pitch, before))
        delta = a.x - b.x, a.y - b.y, a.z - b.z
        vertical = delta[1] < 0 and -delta[1] >= DOWN * math.hypot(delta[0], delta[2])
        reversal = move is not None and reversed_move(move, delta)
        move = delta
        boost = a.power == 1
        stats["max_up"] = max(stats["max_up"], -a.pitch)
        stats["max_jump"] = max(stats["max_jump"], jump)
        if phase == "cruise":
            stats["cruise_up"] = max(stats["cruise_up"], -a.pitch)
            stats["cruise_jump"] = max(stats["cruise_jump"], jump)
        for name in ("all", phase, "over") if over else ("all", phase):
            t = table[name]
            t["ticks"] += 1
            t["boost"] += boost
            t["unknown_power"] += a.power is None
            t["up60"] += a.pitch <= -60
            t["boost_up60"] += boost and a.pitch <= -60
            t["over60"] += a.pitch < -60
            t["jump45"] += jump >= 45
            t["jump60"] += jump >= 60
            t["boost_jump45"] += boost and jump >= 45
            t["boost_jump60"] += boost and jump >= 60
            t["back45"] += back
            t["travel"] += jump
            t["boost_travel"] += jump if boost else 0
            t["look90"] += turn < -1e-12
            t["look150"] += turn < C150
            t["boost_look150"] += boost and turn < C150
            t["look_back90"] += retrace
            t["move150"] += reversal
            # The previous tick's impulse affects this tick's displacement.
            t["boost_move150"] += reversal and b.power == 1
            t["vertical"] += vertical
            t["vertical_drop"] += -delta[1] if vertical else 0
            t["drop"] -= delta[1]
        streak = streak + 1 if over else 0
        stats["over_run"] = max(stats["over_run"], streak)
    for name, totals in table.items():
        stats.update({name + "_" + key: value for key, value in totals.items()})
    return {k: round(v, 4) if isinstance(v, float) else v for k, v in stats.items()}


def events(path):
    def sample(data, power):
        mode = "GROUND" if data["grounded"] else "GLIDE" if data["gliding"] else "AIR"
        return Frame(data["playerTick"], mode, *(data["p"][k] - goal[k] for k in "xyz"),
                     data["look"]["yaw"], data["look"]["pitch"], power)

    goal = last = None
    ticks = []
    status = "INCOMPLETE"
    with path.open(encoding="utf-8") as f:
        for line in f:
            try:
                e = json.loads(line)
            except json.JSONDecodeError:
                status = "TRUNCATED"
                break
            if e["event"] == "target":
                goal = e["goal"]["center"]
            elif e["event"] == "tick" and goal:
                power = {"BOOST": 1, "COAST": 0}.get((e.get("physics") or {}).get("inferred"))
                b, a = e["before"], e["actual"]
                ticks.append((e.get("tick", len(ticks) + 1), sample(b, last), sample(a, power),
                              velocity_flip(b, a)))
                last = power
            elif e["event"] == "end":
                status = e["reason"]
    if goal is None:
        return None
    pairs = ((b, a) for _, b, a, _ in ticks)
    return dict(status=status, **measure(pairs), **oscillations(ticks))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("logs", type=Path, nargs="+", help="files or directories of flight logs")
    writer = None
    for source in parser.parse_args().logs:
        for path in sorted(source.rglob("events.jsonl")) if source.is_dir() else [source]:
            record = events(path)
            if record is None:
                continue
            result = dict(run=path.parent.name, **record)
            if not writer:
                writer = csv.DictWriter(sys.stdout, fieldnames=list(result), lineterminator="\n")
                writer.writeheader()
            writer.writerow(result)


if __name__ == "__main__":
    main()
