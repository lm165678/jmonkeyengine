"""Prepare a machine-local present check from an existing native runtime config.

Usage: py -3 tools/rgi/prepare-present-window-check.py runtime.json output.json
Compiles only the diagnostic fixture, not the SDK. Current engine classes must
already be compiled. Baseline classes come from freeze-present-baseline.py.
"""
from pathlib import Path
import json
import subprocess
import sys

root = Path.cwd()
runtime = json.loads(Path(sys.argv[1]).read_text())
out = root / 'build' / ('rgi-present-fixture-' + Path(sys.argv[2]).stem)
out.mkdir(exist_ok=False)
classes = out / 'classes'
classes.mkdir()
modules = ['jme3-core', 'jme3-desktop', 'jme3-lwjgl3', 'jme3-effects',
           'jme3-terrain', 'jme3-plugins', 'jme3-plugins-json', 'jme3-plugins-json-gson',
           'jme3-networking', 'jme3-niftygui', 'jme3-jogg', 'jme3-saferallocator',
           'jme3-vulkan', 'jme3-awt-dialogs', 'jme3-examples']
fresh = [root / name / 'build/classes/java/main' for name in modules]
cp = ';'.join(p.as_posix() for p in fresh if p.is_dir()) + ';' + runtime['classpath']
args = ['--release', '17', '-encoding', 'UTF-8', '-cp', '"' + cp + '"',
        '-d', '"' + classes.as_posix() + '"',
        '"' + (root / 'jme3-examples/src/main/java/jme3test/renderer/TestRGIPresent.java').as_posix() + '"']
(out / 'compile.args').write_text('\n'.join(args))
result = subprocess.run([str(Path(runtime['java_bin']) / 'javac.exe'), '@' + str(out / 'compile.args')], capture_output=True)
(out / 'compile.log').write_bytes(result.stdout + result.stderr)
if result.returncode:
    print((result.stdout + result.stderr).decode(errors='replace'))
    raise SystemExit(result.returncode)
cp = classes.as_posix() + ';' + cp
baseline = root / 'build/rgi-present-baseline-20261212'
old = [baseline / name for name in ['jme3-core', 'jme3-desktop', 'jme3-lwjgl3', 'jme3-awt-dialogs', 'jme3-vulkan']]
assert all(p.is_dir() for p in old)
config = {'java_bin': runtime['java_bin'], 'classpath': cp,
          'baseline_classpath': ';'.join(p.as_posix() for p in old) + ';' + cp,
          'vm_arguments': runtime['vm_arguments'], 'output': 'build/rgi-' + Path(sys.argv[2]).stem,
          'runs': [
              {'label': 'before', 'baseline': True, 'properties': {'rgi.present.captureWindow': 'true'}},
              {'label': 'after-default', 'arguments': ['--default-only'], 'properties': {'rgi.present.captureWindow': 'true'}},
              {'label': 'after-custom', 'properties': {'rgi.present.captureWindow': 'true'}}]}
Path(sys.argv[2]).write_text(json.dumps(config, indent=2))
print('PRESENT_WINDOW_CHECK_PREPARED', sys.argv[2])
