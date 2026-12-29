"""Landing checks shared by the natural batch and dedicated server verifiers."""
import math


def pad_center(support):
    return dict(x=support["x"] + .5, y=support["y"] + 1, z=support["z"] + .5)


def on_target(position, center, radius):
    # Vanilla can omit a collision-clipped displacement of squared length <= 1e-7.
    gap = position["y"] - center["y"]
    return (math.hypot(position["x"] - center["x"], position["z"] - center["z"]) <= radius
            and gap >= -1e-6 and gap * gap <= 1e-7)
