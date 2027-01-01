"""Reconcile the opt-in Trauma observer against a validated field lifecycle and its PNG index."""
from collections import Counter, defaultdict
import math
from uuid import UUID

from verify import require


LIMITS = "Limits[enabled=true, intensity=8, lifetime=12, perTick=24, perSecond=96, maxActive=96]"


def fields(tokens):
    row = dict(token.split("=", 1) for token in tokens)
    require(len(tokens) == len(row), "duplicate trace field")
    return row


def key(row):
    return int(row["tick"]), UUID(row["shot"]), row["victim"]


def portion(row):
    amount = float(row["amount"])
    require(math.isfinite(amount) and amount >= 0 and row["type"] in ("tacz:bullet", "tacz:bullet_ignore_armor"),
            "unexpected damage")
    return key(row), row["shooter"], row["type"], amount


def reconcile(lines, events, frames, case):
    require(case in ("on", "off") and events["START"]["trauma"] == "true", "wrong companion profile")
    enabled = "true" if case == "on" else "false"
    match = events["START"]["match"]
    lane, death = events["LANE"], events["DEATH"]
    ids = {lane["id"]: lane["victim"], lane["allyId"]: lane["ally"]}
    originals = {r["file"]: i for i, r in enumerate(frames)}
    outer, lifecycle, bursts = defaultdict(list), Counter(), defaultdict(list)
    posts, first_post = [], {}
    scenes = {}
    previous = -1
    for line in lines:
        if not line.startswith("BA_CLIENT TRAUMA "):
            continue
        _, _, name, *tokens = line.split()
        if name != "TRACE":
            row = fields(tokens)
            require(name in ("LANE", "OBSERVED", "LETHAL", "OBSERVER_PASS") and row["match"] == match,
                    "unexpected observer event")
            outer[name].append(row)
            continue
        require(tokens[3] == "BA_TRAUMA", "missing companion record")
        ref = fields(tokens[:3])
        i = originals.get(ref["file"], -1)
        require(0 <= i and previous <= i and ref == {k: frames[i][k] for k in ("file", "render", "ns")},
                "unmatched trauma frame")
        previous = i
        tag = tokens[4]
        # Only the Limits record contains spaces inside a field.
        payload = " ".join(tokens[5:])
        if tag == "OPEN":
            require("limits=" + LIMITS + " " in payload, "unexpected effect limits")
            payload = payload.replace(LIMITS, "defaults")
        row = fields(payload.split())
        require(row["match"] == match and (tag == "POST" or case == "on"), "wrong effect match or disabled output")
        if tag == "POST":
            require(row["opposing"] == "true" and row["enabled"] == enabled, "unmatched eligibility")
            posts.append(portion(row))
            event, _, _, amount = posts[-1]
            if amount > 0:
                first_post.setdefault(event, ref["file"])
        elif tag in ("OPEN", "CLEAR", "RELEASE", "RETIRE"):
            lifecycle[tag] += 1
            # Server CLEAR and client RELEASE can arrive in either order.
            opened = lifecycle["OPEN"]
            require(0 <= opened - lifecycle["CLEAR"] <= 1 and lifecycle["RELEASE"] <= opened,
                    "invalid scene order")
            if tag == "RETIRE":
                require(opened > lifecycle["RELEASE"], "retirement outside scene")
            if tag == "CLEAR":
                require(row["queued"] == "0", "queue retained")
            if tag == "RELEASE":
                require(row["active"] == "0" and 0 <= int(row["peak"]) <= 96, "effects retained")
            if tag == "RETIRE":
                require(0 <= int(row["active"]) <= 96, "bad active count")
        else:
            require(tag in ("HIT", "START", "DRAW", "EXPIRE"), "unknown or dropped trace")
            if tag in ("START", "HIT"):
                require(lifecycle["OPEN"] > max(lifecycle["CLEAR"], lifecycle["RELEASE"]),
                        "effect outside scene")
                require(scenes.setdefault(key(row), lifecycle["OPEN"]) == lifecycle["OPEN"], "crossed scene")
            else:
                require(scenes.get(key(row), 0) > lifecycle["RELEASE"], "draw or expiry outside scene")
            if tag == "DRAW":
                require(i > 0 and int(frames[i-1]["ns"]) < int(row["nanos"]) <= int(ref["ns"]),
                        "draw outside frame")
            bursts[key(row)].append((tag, i, row))
    require(len(outer["LANE"]) == len(outer["LETHAL"]) == len(outer["OBSERVER_PASS"]) == 1,
            "incomplete observer")
    require(outer["LANE"][0] == dict(match=match, enabled=enabled, subject=lane["id"], ally=lane["allyId"]),
            "wrong trauma lane")
    observed = outer["OBSERVED"]
    require(0 < len(observed) <= 128 and [portion(r) for r in observed] == posts, "unpaired damage portion")
    direct, positive = {}, Counter()
    for row in observed:
        event, shooter, _, amount = portion(row)
        require(ids.get(row["victim"]) == row["uuid"] and {shooter, row["victim"]} == set(ids)
                and direct.setdefault(event[1], row["direct"]) == row["direct"], "unpaired shot identity")
        if amount > 0:
            positive[event] += 1
    lethal = outer["LETHAL"][0]
    require(key(lethal) in positive and lethal["uuid"] == death["victim"] and lethal["tick"] == death["tick"]
            and lethal["victim"] == lane["id"] and lethal["direct"] == death["id"] == direct[key(lethal)[1]],
            "unmatched lethal shot")
    targets = [shot for _, shot, victim in positive if victim == lane["id"]]
    require(len(targets) == len(set(targets)) >= 2, "missing repeated target hits")
    require(set(bursts) == (set(positive) if case == "on" else set()), "unmatched bursts")
    require(case == "off" or 0 < lifecycle["OPEN"] == lifecycle["CLEAR"] == lifecycle["RELEASE"],
            "unbalanced effect lifecycle")
    evidence = []
    for event, records in bursts.items():
        hits = [r for tag, _, r in records if tag == "HIT"]
        require(len(hits) == positive[event] and Counter(r["decision"] for r in hits)
                == Counter(EMIT=1, DUPLICATE=len(hits)-1), "unpaired split hits")
        for row in hits:
            require((row["count"], row["queued"]) == (("8", "true") if row["decision"] == "EMIT" else ("0", "false")),
                    "effect count mismatch")
        # A queued burst can be consumed before the server logs HIT.
        sequence = [(tag, i, r) for tag, i, r in records if tag != "HIT"]
        tags = [tag for tag, _, _ in sequence]
        drawn = "DRAW" in tags
        require(tags in (["START", "DRAW", "EXPIRE"], ["START", "EXPIRE"])
                and (event[2] != lane["id"] or drawn), "effect sequence or missing target draw")
        _, begin, start = sequence[0]
        _, end, expire = sequence[-1]
        require(2 <= begin < end <= len(frames)-3 and start["count"] == "8"
                and 0 <= int(start["delay"]) < 12 and 0 <= int(start["active"]) <= int(start["peak"]) <= 96
                and expire["reason"] == "expiry" and expire["drawn"] == str(drawn).lower(), "invalid lifetime")
        evidence.append(dict(shot=str(event[1]), victim=event[2], tick=event[0], portions=positive[event],
                             start=frames[begin]["file"], draw=frames[sequence[1][1]]["file"] if drawn else None,
                             expiry=frames[end]["file"]))
    summary = dict(match=match, enabled=enabled, portions=str(len(posts)), pairs=str(len(positive)),
                   targetHits=str(len(targets)), splits=str(sum(n > 1 for n in positive.values())),
                   bursts=str(len(bursts)), frames=str(len(frames)), visual="review")
    require(outer["OBSERVER_PASS"][0] == summary, "wrong observer summary")
    # POST marks the first drain after damage. It does not establish a visible draw.
    references = [dict(shot=str(shot), victim=victim, tick=tick, file=file)
                  for (tick, shot, victim), file in first_post.items()]
    return dict(summary=summary, positivePosts=references, effects=evidence, visualReview="pending")
