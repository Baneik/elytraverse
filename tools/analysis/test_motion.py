import json
import tempfile
import unittest
from pathlib import Path

from motion import Frame, events, measure


def glide(tick, z, pitch=0, yaw=0, h=10, boost=0, mode="GLIDE"):
    return Frame(tick, mode, 0, h, z, yaw, pitch, boost)


def review(*frames):
    return measure(zip(frames, frames[1:]))


class MotionTest(unittest.TestCase):
    def test_pitch_and_pitch_changes_are_independent(self):
        row = review(glide(10, 60, mode="AIR"), glide(11, 59, -60, boost=1),
                     glide(12, 58, -60, boost=1), glide(13, 57, 45),
                     glide(14, 56, -60), glide(15, 55, -70), glide(16, 54, -70))
        self.assertEqual((row["launch_ticks"], row["cruise_ticks"]), (1, 4))
        self.assertEqual((row["all_up60"], row["all_over60"], row["all_boost_up60"]), (4, 2, 1))
        self.assertEqual((row["cruise_up"], row["cruise_jump"]), (70, 105))
        self.assertEqual((row["cruise_jump60"], row["cruise_back45"]), (2, 1))

    def test_look_retrace_vs_actual_reversal(self):
        a = glide(1, 55)
        b = glide(2, 54, yaw=180)
        c = glide(3, 53, boost=1)
        d = glide(4, 54)
        row = review(a, b, c, d)
        self.assertEqual((row["all_look150"], row["all_look_back90"]), (2, 1))
        self.assertEqual((row["all_move150"], row["all_boost_move150"]), (1, 1))
        gap = measure([(a, b), (c, d)])
        self.assertEqual((gap["gaps"], gap["all_move150"]), (1, 0))
        wrapped = review(glide(1, 54, yaw=-179), glide(2, 53, yaw=179))
        self.assertEqual(wrapped["all_look90"], 0)

    def test_overhead_drop_and_contact_exclude_walk_and_camera_restore(self):
        row = review(glide(31, 45), glide(32, 12), glide(33, .9), glide(34, .9, h=8),
                     glide(35, .8, h=5), glide(36, .7, h=1), glide(37, .5, h=0, mode="GROUND"),
                     glide(38, .5, pitch=-90, yaw=180, mode="GROUND"))
        self.assertEqual((row["first_h12"], row["first_h1"], row["contact"]), (10, 10, 6))
        self.assertEqual((row["over_ticks"], row["over_run"], row["over_vertical_drop"]), (2, 2, 5))
        self.assertEqual((row["approach_ticks"], row["near_ticks"], row["all_ticks"]), (1, 4, 5))
        self.assertEqual((row["all_jump45"], row["folds"], row["redeploys"]), (0, 0, 0))

    def test_only_midair_interruptions_count_as_folds(self):
        row = review(glide(1, 4, mode="AIR"), glide(2, 3), glide(3, 2, mode="AIR"), glide(4, 1),
                     glide(5, .1, mode="LANDING"))
        self.assertEqual((row["folds"], row["redeploys"], row["contact"]), (1, 1, 4))

    def test_legacy_log_without_power_labels(self):
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory) / "events.jsonl"
            log.write_text(json.dumps(dict(event="begin")), encoding="utf-8")
            self.assertIsNone(events(log))
            before = dict(playerTick=21, grounded=False, gliding=True,
                          p=dict(x=10, y=80, z=100), look=dict(yaw=0, pitch=0))
            records = [dict(event="target", goal=dict(center=dict(x=10, y=64, z=100))),
                       dict(event="tick", before=before, actual=dict(before, playerTick=22)),
                       dict(event="end", reason="CANCELLED")]
            log.write_text("\n".join(map(json.dumps, records)), encoding="utf-8")
            row = events(log)
            self.assertEqual((row["status"], row["first_h1"]), ("CANCELLED", 16))
            self.assertEqual((row["all_unknown_power"], row["all_boost"]), (1, 0))


if __name__ == "__main__":
    unittest.main()
