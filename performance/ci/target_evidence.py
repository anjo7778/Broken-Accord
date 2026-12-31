"""Reconcile owner-thread proposal outcomes, independent of queued batch counts."""

REJECTIONS = ("invalidSeeker", "invalidTarget", "outsideRange", "predicateVeto")
OUTCOMES = (*REJECTIONS, "alternateApplied")


def valid_outcomes(row, active):
    if any(type(row.get(key)) is not int or row[key] < 0
           for key in (*OUTCOMES, "invalidated", "applied", "candidates")):
        return False
    invalid = row["invalidated"]
    if sum(row[key] for key in REJECTIONS) != invalid:
        return False
    if not active:
        return invalid == row["applied"] == row["alternateApplied"] == row["candidates"] == 0
    # Each successful alternate needs at least one previous failed candidate.
    return (1 <= row["candidates"] <= 3
            and row["alternateApplied"] <= min(invalid, row["applied"])
            and (row["candidates"] > 1 or row["alternateApplied"] == 0))
