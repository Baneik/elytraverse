"""Summarize local Elytraverse runs without exposing player or world identifiers."""
import argparse
import csv
import json
import math
import sys
from pathlib import Path


def horizontal(a, b):
    return math.hypot(a["x"] - b["x"], a["z"] - b["z"])


def inputs(root):
    if root.is_file():
        return [root]
    # A completed trace and its report describe the same segment.
    files = {p.parent: p for p in root.rglob("summary.json")}
    files.update({p.parent: p for p in root.rglob("events.jsonl")})
    return sorted(files.values())


def records(data, compact):
    try:
        if not compact:
            for line in data:
                yield json.loads(line)
            return
        report = json.load(data)
        yield {"event": "begin", "initial": {"p": report.get("origin")}, "mode": report.get("mode", "")}
        # Only include events retained verbatim. Do not estimate missing per-tick statistics.
        for key in ("target", "plan", "resume", "continue", "redirect", "nearby", "diversion",
                    "equip", "restoreChest", "velocityDrift"):
            if key in report:
                yield report[key]
        yield dict(report, event="summary")
    except (json.JSONDecodeError, UnicodeError):
        yield {"event": "end", "reason": "TRUNCATED"}


def summarize(path):
    row = dict(run=path.parent.name, mode="", phase="", reason="INCOMPLETE", plan="", work="", plan_ms="",
               scan_ms="", peak_slice_ms="", distance="", height_delta="", radius="",
               level="", rockets="", started=False, ticks=0, first_fault="", final_distance="",
               max_position_error="", ignitions="", inferred_boost_ticks="", contact="", stable=0,
               live=False, initially_known="", first_visible_tick="", first_visible_distance="",
               estimate="", requests=0, decision_steps=0, decision_p95_ms="", decision_max_ms="",
               early_coast_ticks="", cause="", predicted_tick="", attempts="", pause_requested="",
               ignition_deferrals=0, allow_diversion="", diversion="", diversion_trigger="",
               diversion_ms="", diversion_work="", diversion_candidates="", diversion_tried="",
               diversion_open_sides="", diversion_distance="", inferred_thrust_delays="",
               selection="", delay_ticks="", auto_limit="", switched_slot="", restored_slot="",
               airborne="", prior_requests="", previous="", next="", redirect_status="",
               velocity_error="", pushable_count="", pushable_types="",
               nearby=False, equipped_wings="", restored_chest="",
               wing_swaps=0, wing_swap_ticks="", coast_wait_ticks=0, source="events", trace_error="")
    compact = path.name == "summary.json"
    if compact:
        row.update(source="summary", stable="", decision_steps="", ignition_deferrals="",
                   wing_swaps="", coast_wait_ticks="")
    starts, runs, costs, delays = [], [], [], []
    previous = origin = goal = alternate = None
    with path.open(encoding="utf-8") as data:
        for event in records(data, compact):
            kind = event["event"]
            evidence = event.get("evidence")
            if evidence and kind != "redirect":
                row.update(cause=evidence["cause"], predicted_tick=evidence["tick"], attempts=evidence["attempts"])
            if kind == "begin":
                row["mode"] = event["mode"]
                origin = event["initial"]["p"]
            elif kind == "resume":
                row["previous"] = event["previous"]
            elif kind == "continue":
                row["next"] = event["next"]
            elif kind == "redirect":
                row["redirect_status"] = event["status"]
            elif kind == "target":
                goal = event["goal"]["center"]
                row.update(level=event["level"], rockets=event["rockets"], radius=event["goal"]["radius"],
                           airborne=event.get("airborne", ""), prior_requests=event.get("priorRequests", ""),
                           live=event.get("live", False), selection=event.get("selection", ""),
                           delay_ticks=event.get("delayTicks", ""), auto_limit=event.get("autoLimit", ""))
                if origin:
                    row.update(distance=horizontal(origin, goal), height_delta=goal["y"] - origin["y"])
            elif kind == "nearby":
                goal, alternate = event["requested"], event["selected"]
                row.update(nearby=True, diversion="NEARBY", diversion_trigger=event["trigger"])
                if origin:
                    row.update(distance=horizontal(origin, goal), height_delta=goal["y"] - origin["y"])
            elif kind == "equip":
                row["equipped_wings"] = event["equipped"]
            elif kind == "restoreChest":
                row["restored_chest"] = event["restored"]
            elif kind == "hotbar":
                row["switched_slot"] = event["to"] + 1
            elif kind == "wingSwap" and event["equipped"]:
                row["wing_swaps"] += 1
                row["wing_swap_ticks"] = (row["wing_swap_ticks"] + "|" + str(event["tick"])).lstrip("|")
            elif kind == "coast" and event["status"] == "COAST_WAIT":
                row["coast_wait_ticks"] += 1
            elif kind == "restoreSlot":
                row["restored_slot"] = event["restored"]
            elif kind == "scan":
                row.update(scan_ms=event["nanos"]/1e6, peak_slice_ms=event["maxSliceNanos"]/1e6)
            elif kind == "plan":
                row.update(plan=event["status"], work=event["work"], plan_ms=event["nanos"]/1e6)
                row["initially_known"] = event.get("targetKnown", "")
                row["estimate"] = (event.get("estimate") or {}).get("rockets", "")
            elif kind == "decision":
                costs.append(event["nanos"] / 1e6)
                row["ignition_deferrals"] += int(event.get("ignitionDeferred", False))
                row["decision_steps"] += event["work"]
                if event["targetKnown"] and not row["first_visible_tick"] and alternate is None:
                    row.update(first_visible_tick=event["tick"], first_visible_distance=event["remaining"])
                if event["status"] != "PREFIX" and not row["first_fault"]:
                    row["first_fault"] = f"{event['tick']}/{event['status']}"
            elif kind == "velocityDrift":
                delta = event["delta"]
                row.update(velocity_error=math.hypot(delta["x"], delta["y"], delta["z"]),
                           pushable_count=len(event["pushable"]),
                           pushable_types="|".join(sorted(e["type"] for e in event["pushable"])))
            elif kind == "earlyCoast":
                row["early_coast_ticks"] = (row["early_coast_ticks"] + "|" + str(event["tick"])).lstrip("|")
            elif kind == "start":
                row["started"] = True
                row["allow_diversion"] = event.get("allowDiversion", "")
            elif kind == "diversion":
                row.update(diversion=event["status"], diversion_trigger=event["trigger"],
                           diversion_ms=event["nanos"]/1e6, diversion_work=event["work"],
                           diversion_candidates=event["candidates"], diversion_tried=event["tried"])
                if event["site"]:
                    row["diversion_open_sides"] = event["site"]["openSides"]
                    pad = event["site"]["support"]
                    alternate = {"x": pad["x"] + .5, "z": pad["z"] + .5}
            elif kind == "tick":
                tick = event["tick"]
                row.update(ticks=tick, stable=event["stable"])
                if event["fault"] and not row["first_fault"]:
                    row["first_fault"] = f"{tick}/{event['fault']}"
                if event["positionError"] is not None:
                    row["max_position_error"] = max(row["max_position_error"] or 0, event["positionError"])
                if "IGNITE" in (event["command"] or {}).get("actions", []):
                    starts.append(tick)
                    delays.append(None)
                if (event["physics"] or {}).get("inferred") == "BOOST":
                    if delays and delays[-1] is None:
                        delays[-1] = tick - starts[-1]
                    if previous != tick - 1:
                        runs.append(0)
                    previous = tick
                    runs[-1] += 1
                if not row["contact"] and event["actual"]["grounded"] and not event["before"]["grounded"]:
                    row["contact"] = tick
            elif kind == "final" and goal and row["started"]:
                row["final_distance"] = horizontal(event["actual"]["p"], goal)
                if alternate:
                    row["diversion_distance"] = horizontal(event["actual"]["p"], alternate)
            elif kind in ("end", "summary"):
                row["phase"] = event.get("phase", "")
                row["reason"] = event.get("reason", "INCOMPLETE")
                row["pause_requested"] = event.get("pauseRequested", "")
                if kind == "summary":
                    last = event.get("last", {})
                    row.update(started=event.get("started", bool(last)), ticks=event.get("ticks", 0),
                               requests=event.get("ignitions", 0), trace_error=event.get("traceError", ""),
                               max_position_error=event.get("maxPositionError", ""))
                    if last.get("fault"):
                        row["first_fault"] = f"{last['tick']}/{last['fault']}"
                    if last and goal:
                        row["final_distance"] = horizontal(last["position"], goal)
                        if alternate:
                            row["diversion_distance"] = horizontal(last["position"], alternate)
    if compact:
        return row
    fallback = path.with_name("summary.json")
    if fallback.is_file():
        # Replay export can hit the size limit even after the last event was written.
        saved = summarize(fallback)
        if saved["trace_error"] and row["reason"] in ("INCOMPLETE", "TRUNCATED"):
            return saved
        row["trace_error"] = saved["trace_error"]
    if costs:
        costs.sort()
        row.update(decision_p95_ms=costs[math.ceil(.95 * len(costs)) - 1], decision_max_ms=costs[-1])
    row.update(requests=len(starts), ignitions="|".join(map(str, starts)), inferred_boost_ticks="|".join(map(str, runs)),
               inferred_thrust_delays="|".join("?" if d is None else str(d) for d in delays))
    return row


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("path", type=Path, help="summary.json, events.jsonl or a directory of flight logs")
    root = parser.parse_args().path
    files = inputs(root)
    if not files:
        parser.error("No flight logs found")
    for i, path in enumerate(files):
        row = summarize(path)
        if i == 0:
            writer = csv.DictWriter(sys.stdout, fieldnames=list(row), lineterminator="\n")
            writer.writeheader()
        writer.writerow(row)


if __name__ == "__main__":
    main()
