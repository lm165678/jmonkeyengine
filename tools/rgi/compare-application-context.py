#!/usr/bin/env python3
"""Fail on missing frames or any byte difference from TestVulkanApplicationContext.

Run the Java fixture separately with --opengl and --vulkan, then:
    python tools/rgi/compare-application-context.py build/rgi-application-context
This verifies saved correctness output, not performance or window presentation.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re


def compare(root, expected_frames):
    reference = {p.name: p for p in (root / "opengl").glob("frame-*.rgba")}
    actual = {p.name: p for p in (root / "vulkan").glob("frame-*.rgba")}
    if reference.keys() != actual.keys() or len(reference) != expected_frames:
        raise ValueError(f"Incomplete frame matrix: GL={sorted(reference)}, Vulkan={sorted(actual)}")
    results = []
    frame_ids = set()
    for name in sorted(reference):
        match = re.fullmatch(r"frame-(\d+)-(\d+)x(\d+)\.rgba", name)
        if match is None:
            raise ValueError(f"Invalid capture name: {name}")
        frame, width, height = map(int, match.groups())
        frame_ids.add(frame)
        left, right = reference[name].read_bytes(), actual[name].read_bytes()
        if len(left) != width * height * 4 or len(left) != len(right):
            raise ValueError(f"Wrong pixel extent: {name}")
        error = [abs(a - b) for a, b in zip(left, right)]
        results.append({
            "frame": frame, "width": width, "height": height,
            "differentPixels": sum(any(error[i:i + 4]) for i in range(0, len(error), 4)),
            "maximumChannelError": max(error, default=0),
            "openglSha256": hashlib.sha256(left).hexdigest(),
            "vulkanSha256": hashlib.sha256(right).hexdigest(),
        })
    if frame_ids != set(range(expected_frames)):
        raise ValueError(f"Missing or duplicate frame indices: {frame_ids}")
    return sorted(results, key=lambda row: row["frame"])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path)
    parser.add_argument("--expected-frames", type=int, default=12)
    args = parser.parse_args()
    if args.expected_frames < 1:
        parser.error("expected-frames must be positive")
    results = compare(args.root, args.expected_frames)
    report = {"exact": all(row["differentPixels"] == 0 for row in results), "frames": results}
    (args.root / "parity.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({"exact": report["exact"], "frames": len(results),
                      "differentPixels": sum(row["differentPixels"] for row in results)}))
    return 0 if report["exact"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
