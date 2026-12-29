"""Compare two runs of the same fixtures. Requires replay.ps1 with and without -Baseline."""
import csv
import re
from pathlib import Path

BUILD = Path(__file__).resolve().parents[2] / "build"
OUT = BUILD / "settlement-refactor"
SIZES = {
    "results": 175, "additional": 14, "verify": 6, "recheck": 100,
    "real": 5, "mixed": 18, "probe": 81, "clock": 10, "receipts": 6,
    "follow": 101, "permutations": 1200, "ordering": 480, "transitions": 14, "audit-clock": 13,
}


def read_cases(folder, suite):
    text = (folder / (suite + ".log")).read_text(encoding="utf-8", errors="replace")
    if re.search(r"ERROR|Exception|AssertionError", text):
        raise ValueError(f"Unexpected exception in {folder}/{suite}")
    cases = []
    for line in text.splitlines():
        if line.startswith("CASE|"):
            _, _, name, _, es, session, et, total, bz, stash, _ = line.split("|")
            cases.append((name, es, et, session, total, int(bz) + int(stash)))
        elif line.startswith("CHECK|"):
            _, name, expected, session, total, left, status = line.split("|")
            if status == "diff" and expected == session == total and left == "0":
                raise ValueError(f"Evidence invariant violated: {name}")
            cases.append((name, expected, expected, session, total, int(left)))
        elif suite == "audit-clock" and line.startswith("REAL "):
            m = re.fullmatch(r"REAL (.+) expected=(\d+)/(\d+) got=(\d+)/(\d+) BZremaining=(\d+) review=.*", line)
            name, es, et, session, total, left = m.groups()
            cases.append((name, es, et, session, total, int(left)))
        elif line == "RESET PASS":
            cases.append(("separate reset generations", "5", "15", "5", "15", 0))
        elif m := re.fullmatch(r"(?:QA (?:PASS|FAIL) \| |REAL )?(.+?)(?: \|)? expected=(\d+) session=(\d+) total=(\d+)", line, re.I):
            name, expected, session, total = m.groups()
            cases.append((name, expected, expected, session, total, None))
    if suite == "receipts":
        if len(cases) != 70 or "BALANCES 64 PASS" not in text:
            raise ValueError("Receipt checks incomplete")
        cases = cases[:6]  # 64 replays already counted under probe
    if len(cases) != SIZES[suite]:
        raise ValueError(f"{folder}/{suite}: got {len(cases)} rows, expected {SIZES[suite]}")
    # Java Map.of iterates corpse rewards in an unspecified order across JVMs.
    return sorted(cases, key=lambda row: row[:3])


def passed(row):
    return row[1:3] == row[3:5] and not row[5]


def main():
    output, summary = [], []
    for version in ("26.2", "26.3"):
        for suite in SIZES:
            old = read_cases(OUT / "old" / version, suite)
            new = read_cases(BUILD / "settlement-replay" / version, suite)
            for a, b in zip(old, new):
                if a[:3] != b[:3]:
                    raise ValueError(f"Fixture mismatch: {suite} {a} vs {b}")
                output.append((version, suite, *a, *b[3:], passed(a), passed(b)))
            regressions = sum(passed(a) and not passed(b) for a, b in zip(old, new))
            summary.append((version, suite, len(old), sum(map(passed, old)), sum(map(passed, new)), regressions))
        rows = [row[2:] for row in summary if row[0] == version]
        print(version, "checks, old pass, new pass, regressions:", *map(sum, zip(*rows)))
    for name, columns, data in (
        ("comparison", "version suite case expected_session expected_total old_session old_total old_balance new_session new_total new_balance old_ok new_ok", output),
        ("summary", "version suite checks old_pass new_pass regressions", summary),
    ):
        with (OUT / (name + ".csv")).open("w", encoding="utf-8-sig", newline="") as f:
            writer = csv.writer(f)
            writer.writerow(columns.split())
            writer.writerows(data)
    if any(row[2] != row[4] for row in summary):
        raise SystemExit("Unresolved new-engine failures")


if __name__ == "__main__":
    main()
