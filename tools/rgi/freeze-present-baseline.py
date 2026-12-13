"""Freeze compiled pre-presentation classes without changing the working tree.

Run once, before presentation integration:
py -3 tools/rgi/freeze-present-baseline.py outputDirectory
Existing destinations reject to preserve baseline identity. No SDK is built.
"""
from pathlib import Path
import hashlib
import json
import shutil
import sys

root = Path.cwd()
destination = (root / sys.argv[1]).resolve()
destination.relative_to(root.resolve())
destination.mkdir(exist_ok=False)
modules = ['jme3-core', 'jme3-desktop', 'jme3-lwjgl3', 'jme3-awt-dialogs', 'jme3-vulkan']
manifest = {}
for module in modules:
    source = root / module / 'build/classes/java/main'
    if not source.is_dir():
        raise FileNotFoundError(source)
    target = destination / module
    shutil.copytree(source, target)
    for file in target.rglob('*'):
        if file.is_file():
            manifest[file.relative_to(destination).as_posix()] = hashlib.sha256(file.read_bytes()).hexdigest()
(destination / 'compiled-manifest.json').write_text(json.dumps(manifest, indent=2))
print('PRESENT_BASELINE_FROZEN', len(manifest), str(destination))
