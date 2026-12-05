#!/usr/bin/env python3
"""Write app/unit-test-timings.tsv from the result XMLs of a full unit-test run.

`./gradlew :app:unitTests` balances its shards by this file (app/build.gradle.kts, UnitShardExclude): every class that
took MIN_SECONDS or more, heaviest first, goes to the lightest shard, and every other class to the shard its name
hashes to. Refresh it after a full run (`unitTests` or testDebugUnitTest) once a long class is added or a long one
got short; a class missing from the file still runs, only unbalanced.

Usage: python3 scripts/unit-timings.py [results-dir ...]
  Default: app/build/test-results/unitTestShard*/ and app/build/test-results/testDebugUnitTest/, whichever hold XMLs.
"""

import glob
import os
import re
import sys

MIN_SECONDS = 2.0
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "app", "unit-test-timings.tsv")
HEADER = """\
# Seconds each unit-test class took in a full run, for `./gradlew :app:unitTests`'s shard balance (app/build.gradle.kts).
# Only classes of MIN_SECONDS or more; the rest are spread by name. Written by scripts/unit-timings.py: do not edit.
"""


def main(argv: list[str]) -> int:
    dirs = argv or sorted(glob.glob(os.path.join(ROOT, "app/build/test-results/unitTestShard*"))) + [
        os.path.join(ROOT, "app/build/test-results/testDebugUnitTest")
    ]
    times: dict[str, float] = {}
    for d in dirs:
        for path in glob.glob(os.path.join(d, "TEST-*.xml")):
            with open(path, encoding="utf-8") as f:
                head = f.read(2000)
            m = re.search(r'<testsuite name="([^"]+)"[^>]*? time="([\d.]+)"', head)
            if m:
                times[m.group(1)] = max(times.get(m.group(1), 0.0), float(m.group(2)))
    if len(times) < 500:
        print(f"unit-timings: only {len(times)} classes in {dirs}: run the whole suite first", file=sys.stderr)
        return 1
    rows = sorted(((t, c) for c, t in times.items() if t >= MIN_SECONDS), key=lambda r: (-r[0], r[1]))
    with open(OUT, "w", encoding="utf-8") as f:
        f.write(HEADER.replace("MIN_SECONDS", f"{MIN_SECONDS:g} s"))
        f.writelines(f"{t:.1f}\t{c}\n" for t, c in rows)
    print(f"unit-timings: {len(rows)} of {len(times)} classes ({sum(times.values()):.0f} s in all) -> {OUT}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
