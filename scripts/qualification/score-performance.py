#!/usr/bin/env python3
"""Assess complete matched Q6 observations. All times are monotonic nanoseconds."""
import argparse
import csv
import json
import math
import re
from pathlib import Path
import statistics
import sys

parser = argparse.ArgumentParser()
parser.add_argument("observations", type=Path)
args = parser.parse_args()
with args.observations.open() as data:
    rows = list(csv.DictReader(data))
if any(int(row["depth"]) not in {4096, 32768} for row in rows):
    sys.exit("Unexpected depth in primary observations")
results = {}
for depth in [4096, 32768]:
    observations = [r for r in rows if int(r["depth"]) == depth]
    if len(observations) < 12 or len(observations) % 2:
        sys.exit(f"{depth}: need at least six complete interleaved pairs")
    ratios, pairs, latencies, seen = [], [], [], set()
    baseline = observations[0]
    for offset in range(0, len(observations), 2):
        a, b = observations[offset:offset+2]
        if a["pair"] in seen or a["pair"] != b["pair"] or {a["path"], b["path"]} != {"served", "direct"}:
            sys.exit(f"{depth}: incomplete or repeated pair at row {offset}")
        seen.add(a["pair"])
        for key in ["model_sha256", "engine_sha256", "input_sha256", "output_token_sha256", "text_sha256", "settings_sha256", "tokens"]:
            if key.endswith("_sha256") and not re.fullmatch("[0-9a-f]{64}", a[key]):
                sys.exit(f"{depth}: invalid digest for {key}")
            if not a[key] or a[key] != b[key] or a[key] != baseline[key]:
                sys.exit(f"{depth}: unmatched {key} for pair {a['pair']}")
        rates = {}
        for row in [a, b]:
            if int(row["tokens"]) != 128 or row["profiled"] != "false" or row["incremental"] != "true":
                sys.exit(f"{depth}: expected an unprofiled incremental 128-token observation")
            span = int(row["last_token_ns"]) - int(row["first_token_ns"])
            if span <= 0:
                sys.exit(f"{depth}: invalid first-to-last interval")
            rates[row["path"]] = 127 * 1e9 / span
            if row["path"] == "served":
                latencies.append(int(row["end_to_end_ns"]))
        ratio = rates["served"] / rates["direct"]
        ratios.append(ratio)
        pairs.append(dict(pair=a["pair"], rates=rates, ratio=ratio))
    median = statistics.median(ratios)
    results[depth] = dict(pairs=pairs, median_paired_ratio=median, proposed_target=0.98,
                          meets_proposal=median >= 0.98, below_target_pairs=sum(r < 0.98 for r in ratios),
                          served_p95_ns=sorted(latencies)[math.ceil(.95*len(latencies))-1])
print(json.dumps(results, indent=2))
if not all(cell["meets_proposal"] for cell in results.values()):
    sys.exit(1)
