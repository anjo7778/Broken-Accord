"""Geometry checks for Main's unzoomed 24/32 comparison, independent of timing and visual review."""

import math

from performance.ci.hd_timing import HOLDS

ENTER_SQ, LEAVE_SQ = 24**2, 32**2
SIDES = ("NATO", "EDC")


def choose(distance_sq, previous=None):
    """Pass None for a new actor, generation or world. The first sighting is never a crossing."""
    if (type(distance_sq) not in (float, int) or not 0 <= distance_sq < math.inf
            or previous not in (None, "near", "far")):
        raise ValueError("Invalid squared distance or previous detail")
    if distance_sq <= ENTER_SQ:
        return "near"
    if distance_sq >= LEAVE_SQ:
        return "far"
    return previous or "far"


def point(value):
    if (not isinstance(value, (list, tuple)) or len(value) != 3
            or any(type(x) not in (int, float) or not -math.inf < x < math.inf for x in value)):
        raise ValueError("Expected a finite XYZ position")
    return tuple(value)


def hold_geometry(control, hd1):
    """Compare fixed poses after the caller binds live identities to sides in both 1v1 arms.

    Each arm supplies ordered (name, camera XYZ, side-to-actor-origin XYZ) triples.
    Return measured squared distances. Settled poses cannot prove a crossing in motion.
    """
    def read(arm):
        if not isinstance(arm, (list, tuple)) or len(arm) != len(HOLDS):
            raise ValueError("Expected five fixed poses")
        poses = {}
        for expected, (name, camera, actors) in zip(HOLDS, arm, strict=True):
            if name != expected or not isinstance(actors, dict) or set(actors) != set(SIDES):
                raise ValueError("Missing or reordered pose or actor side")
            poses[name] = point(camera), {side: point(actors[side]) for side in SIDES}
        return poses

    poses = read(control)
    if poses != read(hd1):
        raise ValueError("Different geometry across arms")
    if poses["GAP_APPROACH"] != poses["GAP_RETREAT"] or poses["FAR"] != poses["FAR_RETURN"]:
        raise ValueError("Different return pose")
    distances = {}
    for name, (camera, actors) in poses.items():
        if actors["NATO"] == actors["EDC"]:
            raise ValueError("Overlapping actor origins")
        distances[name] = {}
        for side, origin in actors.items():
            d2 = sum((a - b) * (a - b) for a, b in zip(camera, origin, strict=True))
            # In the gap the outcome must depend on the incoming detail in both directions.
            choices = choose(d2, "far"), choose(d2, "near")
            expected = (("far", "near") if name.startswith("GAP_") else
                        ("near", "near") if name == "NEAR" else ("far", "far"))
            if choices != expected:
                raise ValueError(f"{name} {side} outside intended distance band")
            distances[name][side] = d2
    return distances
