import contextlib
import io
import json
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import batch
from summarize import inputs, summarize


class BatchTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.trial = {"seed": 40, "trial": {"id": 0, "tier": 1, "distance": 64}}
        self.ground = dict(x=0, y=64, z=0)
        self.goal = dict(x=0, y=64, z=64)
        self.sites = {"id": 0, "sites": {"start": self.ground, "goal": self.goal}}
        self.end = {"id": 0, "run": "", "result": "SETUP_FAILED", "paused": False}

    def manifest(self, *events):
        text = "\n".join(json.dumps(e) for e in events)
        (self.root / "batch.jsonl").write_text(text, encoding="utf-8")
        return batch.read_manifest(self.root)

    def test_compact_flight(self):
        path = self.root / "summary.json"
        data = dict(schema=1, mode="plan", phase="landing", reason="ARRIVED", ticks=42, ignitions=1,
                    origin=self.ground, last=dict(position=self.goal, tick=42),
                    target=dict(event="target", goal=dict(center=self.goal, radius=.6), level=1, rockets=4))
        path.write_text(json.dumps(data), encoding="utf-8")
        self.assertEqual(inputs(self.root), [path])
        row = summarize(path)
        self.assertEqual((row["source"], row["requests"], row["ticks"]), ("summary", 1, 42))
        self.assertEqual((row["distance"], row["final_distance"], row["stable"]), (64, 0, ""))
        trace = self.root / "events.jsonl"
        trace.write_text('{"event":"end","reason":"SUCCESS"}\n', encoding="utf-8")
        self.assertEqual(inputs(self.root), [trace])
        self.assertEqual(summarize(trace)["reason"], "SUCCESS")
        trace.write_text('{"event":', encoding="utf-8")
        self.assertEqual(summarize(trace)["reason"], "TRUNCATED")
        path.write_text(json.dumps(dict(data, traceError="TRACE_LIMIT")), encoding="utf-8")
        self.assertEqual(summarize(trace)["reason"], "ARRIVED")
        self.assertEqual(summarize(trace)["trace_error"], "TRACE_LIMIT")
        trace.write_text('{"event":"end","reason":"ARRIVED"}', encoding="utf-8")
        self.assertEqual(summarize(trace)["source"], "events")
        self.assertEqual(summarize(trace)["trace_error"], "TRACE_LIMIT")

    def test_incomplete(self):
        cases, done = self.manifest(self.trial, self.sites)
        self.assertFalse(done)
        self.assertEqual(batch.analyze(self.root, next(iter(cases)))["outcome"], "UNTRIED")
        with self.assertRaises(ValueError):
            self.manifest(self.trial, self.sites, {"done": 1})

    def test_duplicate(self):
        with self.assertRaises(ValueError):
            self.manifest(self.trial, self.trial)
        with self.assertRaises(ValueError):
            self.manifest(self.trial, self.sites, self.end, self.end)

    def test_cell_lead_uses_observed_change(self):
        row = dict(rejected_at=32, cell_dx=-2, cell_dy=4, cell_dz=0)
        (self.root / "observed.txt").write_text(
            "fill 0 UNKNOWN -2 68 64\nfill 25 SOLID -2 68 64\n"
            "fill 26 DANGER -2 68 65\nfill 33 AIR -2 68 64\n", encoding="utf-8")
        batch.rejection_cell(self.root, row, self.goal)
        self.assertEqual((row["cell_observation"], row["cell_since"], row["cell_lead"]),
                         ("SOLID", 25, 7))

    def test_repair_cannot_upgrade_wings(self):
        self.manifest(self.trial, self.sites, self.end, {"done": 1})
        retry = self.root / "retry"
        retry.mkdir()
        changed = dict(self.trial, unbreaking=3)
        (retry / "batch.jsonl").write_text("\n".join(map(json.dumps, [
            changed, self.sites, self.end, {"done": 1}])), encoding="utf-8")
        with (patch.object(sys, "argv", ["batch", str(self.root), "--repair", str(retry)]),
              contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as exit_code):
            batch.main()
        self.assertEqual(exit_code.exception.code, 2)

    def test_repair_cannot_replace_an_attempt(self):
        self.manifest(self.trial, self.sites, dict(self.end, run="record", result="PLAN_UNKNOWN"), {"done": 1})
        with (patch.object(sys, "argv", ["batch", str(self.root), "--repair", str(self.root)]),
              contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as exit_code):
            batch.main()
        self.assertEqual(exit_code.exception.code, 2)

    def landing(self, reason, ticks):
        row = dict(reason=reason, level=1, tier=1, live=True, rockets=32, requests=1, paused=False)
        initial = dict(p=dict(x=.5, y=64, z=.5), health=20, count=32)
        final = dict(p=dict(x=.5, y=64, z=64.5), grounded=True, gliding=False,
                     count=31, health=20, horizontalCollision=False, v=dict(x=0, z=0))
        records = [dict(event="begin", initial=initial, mod="test"),
                   dict(event="target", goal=dict(center=final["p"], radius=.6)),
                   dict(event="final", actual=final)]
        for i in range(ticks):
            records.append(dict(event="tick", tick=i + 1, command={},
                                before=dict(final, playerTick=i, grounded=i > 0),
                                actual=dict(final, playerTick=i + 1)))
        return row, records

    def test_arrival_requires_ground_and_a_held_direction(self):
        row, records = self.landing("ARRIVED", 1)
        actual = records[-1]["actual"]
        for forward, back, glide, valid in [(False, False, False, False), (True, True, False, False),
                                             (True, False, True, False), (True, False, False, True)]:
            actual.update(forward=forward, back=back, gliding=glide)
            self.assertEqual(batch.evidence(records, row, self.sites["sites"]),
                             set() if valid else {"UNCONFIRMED"})
        row["reason"] = "SUCCESS"
        self.assertEqual(batch.evidence(records, row, self.sites["sites"]), {"UNCONFIRMED"})

    def test_clipped_landing_height(self):
        for gap, valid in [(.00017803394175, True), (.000316, True), (.000317, False), (-.00017, False)]:
            row, records = self.landing("SUCCESS", 20)
            for tick in records[3:]:
                tick["actual"]["p"] = dict(x=.5, y=64 + gap, z=64.5)
            self.assertEqual(batch.evidence(records, row, self.sites["sites"]),
                             set() if valid else {"OFF_TARGET"})

    def test_false_success(self):
        row, records = self.landing("SUCCESS", 20)
        self.assertEqual(batch.evidence(records, row, self.sites["sites"]), set())
        records[-1]["actual"]["health"] = 18
        records[-1]["actual"]["p"] = dict(x=.5, y=65, z=64.5)
        records[-1]["actual"]["grounded"] = False
        self.assertEqual(batch.evidence(records, row, self.sites["sites"]),
                         {"UNCONFIRMED", "DAMAGE", "OFF_TARGET"})

    def test_diversion_requires_its_own_support_and_pause(self):
        row, records = self.landing("DIVERTED", 20)
        row["paused"] = True
        self.assertEqual(batch.evidence(records, row, self.sites["sites"]), {"NO_ALTERNATE"})
        records.insert(2, dict(event="diversion", status="VERIFIED",
                               site=dict(support=dict(x=4, y=70, z=9))))
        self.assertEqual(batch.evidence(records, row, self.sites["sites"]), {"OFF_TARGET"})
        for tick in records[4:]:
            tick["actual"]["p"] = dict(x=4.65, y=71, z=9.5)
        self.assertEqual(batch.evidence(records, row, self.sites["sites"]), set())
        self.assertEqual(row["prefix_actions"], 0)
        row["paused"] = False
        records[-1]["actual"]["p"]["x"] = 4.67
        self.assertEqual(batch.evidence(records, row, self.sites["sites"]), {"OFF_TARGET", "NO_PAUSE"})

    def test_nearby_leg_keeps_the_original_goal_and_budget(self):
        row, events = self.landing("DIVERTED", 20)
        row.update(paused=True, rockets=30, prior_requests=2)
        goal = events[1]["goal"]["center"]
        selected = dict(goal, z=62.5)
        events[1]["goal"] = dict(center=selected, radius=.16)
        events.insert(2, dict(event="nearby", requested=goal, selected=selected))
        for tick in events[4:]:
            tick["actual"]["p"] = selected
        previous = dict(last=events[0]["initial"], requests=2)
        self.assertEqual(batch.evidence(events, row, self.sites["sites"], previous), set())
        row["rockets"] = 32
        self.assertEqual(batch.evidence(events, row, self.sites["sites"], previous), {"WRONG_RESUME"})
        row["rockets"] = 30
        events[-1]["actual"]["p"] = goal
        self.assertEqual(batch.evidence(events, row, self.sites["sites"], previous), {"OFF_TARGET"})

    def test_batch_links_a_nearby_diversion_to_its_departure(self):
        def write(name, records):
            path = self.root / "logs/elytraverse" / name / "events.jsonl"
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("\n".join(map(json.dumps, records)), encoding="utf-8")

        case = {**self.trial, **self.sites, "result": "DIVERTED", "paused": True, "run": "second"}
        _, events = self.landing("DIVERTED", 20)
        start = dict(events[0], mode="plan")
        target = dict(events[1], level=1, live=True, rockets=32)
        handoff = dict(start["initial"], p=dict(x=.5, y=70, z=35.5), grounded=False, count=32)
        first = [start, target, dict(event="final", actual=handoff),
                 dict(event="continue", next="second"), dict(event="end", reason="REDIRECTED")]
        goal = target["goal"]["center"]
        selected = dict(goal, z=62.5)
        second = [dict(start, initial=handoff), dict(event="resume", previous="first"),
                  dict(target, priorRequests=0, goal=dict(center=selected, radius=.16)),
                  dict(event="nearby", requested=goal, selected=selected, trigger="TARGET_SUPPORT")]
        for tick in events[3:]:
            tick.update(stable=tick["tick"], fault=None, positionError=0, physics=None)
            tick["actual"]["p"] = selected
            second.append(tick)
        second[4]["command"] = dict(actions=["IGNITE"])
        second.extend([dict(event="final", actual=second[-1]["actual"]), dict(event="end", reason="DIVERTED")])
        write("second", second)
        self.assertEqual(batch.analyze(self.root, case)["outcome"], "MISSING")
        write("first", first)
        self.assertEqual(batch.analyze(self.root, case)["outcome"], "DIVERTED")
        second[0]["initial"] = dict(handoff, p=goal)
        write("second", second)
        self.assertIn("WRONG_RESUME", batch.analyze(self.root, case)["flags"])

    def test_nearby_summary_distinguishes_the_two_distances(self):
        selected = dict(self.goal, z=62)
        report = dict(mode="plan", origin=self.ground, reason="DIVERTED", last=dict(position=selected),
                      target=dict(event="target", goal=dict(center=selected, radius=.16), level=1, rockets=30),
                      nearby=dict(event="nearby", trigger="TARGET_SUPPORT", requested=self.goal, selected=selected),
                      equip=dict(event="equip", equipped=True), restoreChest=dict(event="restoreChest", restored=True))
        path = self.root / "summary.json"
        path.write_text(json.dumps(report), encoding="utf-8")
        row = summarize(path)
        self.assertTrue(row["nearby"] and row["equipped_wings"] and row["restored_chest"])
        self.assertEqual((row["distance"], row["final_distance"], row["diversion_distance"]), (64, 2, 0))

    def test_motion_reversals_follow_displacement_and_impulse_timing(self):
        row, records = self.landing("INTERRUPTED", 6)
        # The first flip changes look only. Thrust on the next tick changes
        # displacement on the following coast tick. Ignore missing phase evidence.
        z = [55, 56, 57, 56, 57, 56, 56]
        yaw = [0, 180, 0, 0, 0, 0, 0]
        for i, phase in enumerate(["COAST", "BOOST", "COAST", None, "BOOST", "COAST"]):
            event = records[3 + i]
            if phase:
                event["physics"] = dict(inferred=phase)
            for offset, key in enumerate(("before", "actual")):
                event[key].update(gliding=True, grounded=False, p=dict(x=.5, y=70, z=z[i+offset]),
                                  look=dict(yaw=yaw[i+offset], pitch=0))
        self.assertEqual(batch.evidence(records, row, self.sites["sites"]), set())
        self.assertEqual((row["turns_150"], row["boost_turns_150"], row["coast_turns_150"]), (2, 1, 1))
        self.assertEqual((row["boost_reversals_150"], row["coast_reversals_150"],
                          row["approach_boost_reversals_150"]), (1, 1, 1))
        records[5]["before"]["p"]["z"] = 58
        batch.evidence(records, row, self.sites["sites"])
        self.assertEqual(row["boost_reversals_150"], 0)

    def test_cruise_pitch_travel_handles_intermediate_pitch(self):
        row, records = self.landing("INTERRUPTED", 4)
        pitches = (-9, 0, 45, 30, 0)
        for i, event in enumerate(records[3:]):
            event["physics"] = dict(inferred="COAST")
            for offset, key in enumerate(("before", "actual")):
                event[key].update(gliding=True, grounded=False, p=dict(x=.5, y=70, z=i+offset),
                                  look=dict(yaw=0, pitch=pitches[i+offset]))
        self.assertEqual(batch.evidence(records, row, self.sites["sites"]), set())
        self.assertEqual((row["pitch_switches"], row["dive_switches"], row["cruise_pitch_travel"]),
                         (1, 1, 99))

    def test_drift_contact_evidence(self):
        path = self.root / "events.jsonl"
        end = dict(event="end", reason="VELOCITY_DRIFT")
        path.write_text(json.dumps(end), encoding="utf-8")
        self.assertEqual(summarize(path)["pushable_count"], "")
        for contacts in ([], [dict(type="entity.minecraft.pig")]):
            drift = dict(event="velocityDrift", delta=dict(x=.03, y=0, z=-.04), pushable=contacts)
            path.write_text("\n".join(map(json.dumps, [drift, end])), encoding="utf-8")
            row = summarize(path)
            self.assertEqual(row["reason"], "VELOCITY_DRIFT")
            self.assertAlmostEqual(row["velocity_error"], .05)
            self.assertEqual(row["pushable_count"], len(contacts))
            self.assertEqual(row["pushable_types"], "entity.minecraft.pig" if contacts else "")

    def test_redirect_legs(self):
        path = self.root / "events.jsonl"
        events = [dict(event="redirect", status="TARGET_SUPPORT",
                       evidence=dict(cause="BLOCKED", tick=2, attempts=1)),
                  dict(event="continue", next="second"), dict(event="end", reason="REDIRECTED")]
        path.write_text("\n".join(map(json.dumps, events)), encoding="utf-8")
        first = summarize(path)
        self.assertEqual(first["next"], "second")
        self.assertEqual(first["redirect_status"], "TARGET_SUPPORT")
        self.assertEqual(first["cause"], "")
        events = [dict(event="resume", previous="first"),
                  dict(event="target", airborne=True, priorRequests=2, rockets=0, level=0,
                       goal=dict(center=self.goal, radius=.6))]
        path.write_text("\n".join(map(json.dumps, events)), encoding="utf-8")
        last = summarize(path)
        self.assertEqual(last["previous"], "first")
        self.assertTrue(last["airborne"])
        self.assertEqual((last["requests"], last["prior_requests"]), (0, 2))


if __name__ == "__main__":
    unittest.main()
