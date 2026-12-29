import json
import tempfile
import unittest
from pathlib import Path

from motion import Frame, events, measure, oscillations, repeated_yaw, velocity_flip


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

    def test_yaw_round_trips_do_not_reuse_turns(self):
        self.assertFalse(repeated_yaw([0, 180, 0, 180, 0, 180]))
        self.assertFalse(repeated_yaw([-179, 179] * 5))
        self.assertTrue(repeated_yaw([0, 90, 90, 90, 0, 90, 0, 90, 0]))
        self.assertFalse(repeated_yaw([0, 90, 90, 90, 90, 0, 90, 0, 90, 0]))
        self.assertTrue(repeated_yaw([0, 130, 35, 130, 35, 130, 35]))
        self.assertFalse(repeated_yaw([0, 130, 36, 130, 36, 130, 36]))

    def test_velocity_flip_uses_both_speeds_and_three_axes(self):
        def state(x, y=0):
            return dict(v=dict(x=x, y=y, z=0))

        self.assertTrue(velocity_flip(state(.16), state(0, .16)))
        self.assertFalse(velocity_flip(state(.15), state(-1)))
        self.assertFalse(velocity_flip(state(-1), state(.15)))
        self.assertFalse(velocity_flip(state(1, 2), state(-1, 2)))

    def test_strict_window_uses_pre_move_positions_and_resets_at_gaps(self):
        frames = [glide(i, 0, yaw=180 * (i % 2)) for i in range(11)]
        frames[-2] = frames[-2]._replace(y=12)
        frames[-1] = frames[-1]._replace(y=13)

        def count(flips=(1, 7), gap=0):
            ticks = [(i if i < 5 else i + gap, b, a, i in flips)
                     for i, (b, a) in enumerate(zip(frames, frames[1:]))]
            return oscillations(ticks)["strict_windows"]

        self.assertEqual(count(), 1)
        self.assertEqual(count(flips=(1,)), 0)
        self.assertEqual(count(gap=1), 0)
        frames[-2] = frames[-2]._replace(y=12.01)
        self.assertEqual(count(), 0)
        frames[-2] = frames[-2]._replace(y=12)
        frames[-1] = frames[-1]._replace(mode="GROUND")
        self.assertEqual(count(), 0)

    def test_live_windows_use_flight_ticks_and_real_velocity(self):
        # The glider stays in place, so displacement alone cannot detect the turns.
        def sample(i):
            return dict(playerTick=100 + i, grounded=False, gliding=True,
                        p=dict(x=10, y=80, z=100), look=dict(yaw=180 * (i % 2), pitch=0),
                        v=dict(x=(-1) ** i, y=0, z=0))

        records = [dict(event="target", goal=dict(center=dict(x=10, y=64, z=100)))]
        records += [dict(event="tick", tick=i, before=sample(i), actual=sample(i + 1))
                    for i in range(12, 24)]
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory) / "events.jsonl"
            log.write_text("\n".join(map(json.dumps, records)), encoding="utf-8")
            row = events(log)
            self.assertEqual((row["strict_windows"], row["strict_first"], row["strict_last"]),
                             (3, 12, 23))
            self.assertEqual((row["velocity_flips90"], row["all_move150"]), (12, 0))
            del records[5]["actual"]["v"]
            log.write_text("\n".join(map(json.dumps, records)), encoding="utf-8")
            row = events(log)
            self.assertEqual((row["strict_evaluated"], row["strict_windows"]), (0, 0))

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
