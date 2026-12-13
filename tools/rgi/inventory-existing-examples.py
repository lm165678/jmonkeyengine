"""Freeze baseline Java main candidates; discovery alone is not test acceptance.

Run from the engine root:
  python tools/rgi/inventory-existing-examples.py --revision <commit> --output <json>
The immutable input manifest is separate from runtime results. Nested-class and
interactive entry points still require manual triage before automated launch.
Only the selected Git revision is read; uncommitted examples are not substituted.
"""

import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import subprocess
import tarfile


def inventory(revision):
    commit = subprocess.check_output(
        ["git", "rev-parse", "--verify", revision + "^{commit}"], text=True
    ).strip()
    archive = subprocess.check_output(
        ["git", "archive", "--format=tar", commit, "jme3-examples/src/main/java"]
    )
    entries = []
    with tarfile.open(fileobj=io.BytesIO(archive)) as source:
        for item in source:
            if not item.isfile() or not item.name.endswith(".java"):
                continue
            data = source.extractfile(item).read()
            text = data.decode("utf-8-sig")
            # Include candidates conservatively. This is not a Java parser and
            # intentionally leaves entry-point eligibility to the launch inventory.
            if not re.search(r"\bstatic\b[^;{}]*\bvoid\s+main\s*\(", text):
                continue
            package = re.search(r"^\s*package\s+([\w.]+)\s*;", text, re.MULTILINE)
            parent = re.search(r"\bclass\s+\w+\s+extends\s+([\w.]+)", text)
            entries.append({
                "source": item.name,
                "candidateClass": (package.group(1) + "." if package else "") + Path(item.name).stem,
                "baseClassHint": parent.group(1) if parent else None,
                "sourceSha256": hashlib.sha256(data).hexdigest(),
            })
    return {
        "schema": 1,
        "baselineCommit": commit,
        "discovery": "Java static-main source candidates; nested/interactive cases require triage",
        "acceptance": "No functionality, image parity or FPS verdict is implied by inclusion",
        "count": len(entries),
        "entries": sorted(entries, key=lambda entry: entry["source"]),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--revision", required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    result = inventory(args.revision)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"Baseline {result['baselineCommit']}: {result['count']} source candidates; no acceptance implied")


if __name__ == "__main__":
    main()
