"""Run original main lifecycles with explicit backend/context-type selection.

Unlike the capture fixture this preserves Display/Canvas requests and reports
unsupported native context types. Settings dialogs/audio are disabled for these
isolated checks. A startup-only timeout is not interaction, image or FPS acceptance.
Usage: py -3 tools/rgi/run-original-main-backends.py config.json
"""
from pathlib import Path
import hashlib
import json
import subprocess
import sys

root = Path.cwd()
config = json.loads(Path(sys.argv[1]).read_text())
out = Path(config['output']).resolve()
out.mkdir(exist_ok=False)
java = Path(config['java_bin'])
report = {'scope': 'Original main/backend context startup or finite lifecycle; no image/input/FPS acceptance.',
          'policy': 'Requested context types are preserved. An offscreen context is not accepted as a Display/Canvas.',
          'examples': {}, 'complete': False}
for entry in config['examples']:
    name = entry['name']
    case = out / name
    case.mkdir()
    classes = case / 'classes'
    classes.mkdir()
    source = root / 'jme3-examples/src/main/java' / (name.replace('.', '/') + '.java')
    runner = root / 'tools/rgi/RgiOriginalMain.java'
    args = case / 'compile.args'
    args.write_text('--release\n17\n-encoding\nUTF-8\n-cp\n"' + config['classpath']
                    + '"\n-d\n"' + classes.as_posix() + '"\n"' + runner.as_posix() + '"\n"' + source.as_posix() + '"')
    compiled = subprocess.run([str(java / 'javac.exe'), '@' + str(args)], capture_output=True, timeout=120)
    (case / 'compile.log').write_bytes(compiled.stdout + compiled.stderr)
    row = report['examples'][name] = {'compile_exit': compiled.returncode,
            'source_sha256': hashlib.sha256(source.read_bytes()).hexdigest(),
            'runner_sha256': hashlib.sha256(runner.read_bytes()).hexdigest(), 'startup_only': entry.get('startup_only', True)}
    if compiled.returncode == 0:
        for backend in ['opengl', 'vulkan']:
            command = [str(java / 'java.exe')] + config.get('vm_arguments', []) + [
                '-cp', classes.as_posix() + ';' + config['classpath'], 'jme3tools.rgi.RgiOriginalMain', backend, name]
            command += entry.get('arguments', [])
            (case / (backend + '-command.json')).write_text(json.dumps(command, indent=2))
            print('ORIGINAL_MAIN ' + name + ' ' + backend, flush=True)
            with (case / (backend + '-stdout.log')).open('wb') as stdout, (case / (backend + '-stderr.log')).open('wb') as stderr:
                process = subprocess.Popen(command, cwd=case, stdout=stdout, stderr=stderr,
                                           creationflags=subprocess.CREATE_NO_WINDOW)
                try:
                    code = process.wait(timeout=entry.get('timeout_seconds', 20))
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait()
                    code = 'timeout'
            log = (case / (backend + '-stdout.log')).read_text(errors='replace')
            error = (case / (backend + '-stderr.log')).read_text(errors='replace')
            row[backend] = {'exit': code, 'main_returned': 'ORIGINAL_MAIN_RETURNED ' in log,
                    'context_events': [line for line in log.splitlines() if line.startswith('ORIGINAL_MAIN_CONTEXT')],
                    'unsupported_context_type': 'Vulkan context type unavailable' in error,
                    'error_reported': 'ORIGINAL_MAIN_ERROR ' in error}
            (out / 'summary.json').write_text(json.dumps(report, indent=2))
            print('RESULT ' + str(row[backend]), flush=True)
    (out / 'summary.json').write_text(json.dumps(report, indent=2))
report['complete'] = True
(out / 'summary.json').write_text(json.dumps(report, indent=2))
