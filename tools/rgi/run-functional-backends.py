"""Run intended-function assertions on original examples, separately per backend.

Usage: python tools/rgi/run-functional-backends.py config.json
The config supplies java_bin, classpath, vm_arguments, output and examples:
[{"name": "jme3test.app.TestBareBonesApp", "scope": "legacy"}].
Use scope "window" for jme3test.app.TestMonitorApp or jme3test.app.TestContextRestart.
Use scope "canvas" for jme3test.awt.TestCanvas on an interactive AWT desktop.
These original mains use a real SDL Display and change fullscreen state; run
them serially on an interactive desktop. Monitor preferences stay in the case
directory. A failed window assertion exits nonzero after all cases are saved.
Offscreen adaptation is explicit and never certifies native window/input support.
Each child has a bounded lifetime; raw errors and exit status are retained.
"""
from pathlib import Path
import hashlib
import json
import shutil
import subprocess
import sys


def java_arg(value):
    return '"' + str(value).replace('\\', '/').replace('"', '\\"') + '"'


root = Path.cwd()
config = json.loads(Path(sys.argv[1]).read_text(encoding='utf-8'))
out = Path(config['output']).resolve()
out.mkdir(exist_ok=False, parents=True)
classes = out / 'classes'
classes.mkdir()
java_bin = Path(config['java_bin'])
runner = root / 'tools/rgi/RgiFunctionalMain.java'
sources = [runner]
for entry in config['examples']:
    sources.append(root / 'jme3-examples/src/main/java' / (entry['name'].replace('.', '/') + '.java'))
compile_args = ['--release', '17', '-encoding', 'UTF-8', '-cp', config['classpath'], '-d', classes.as_posix()]
compile_args += [source.as_posix() for source in sources]
compile_file = out / 'compile.args'
compile_file.write_text('\n'.join(java_arg(arg) for arg in compile_args), encoding='utf-8')
with (out / 'compile.log').open('wb') as log:
    result = subprocess.run([str(java_bin / 'javac.exe'), '@' + str(compile_file)],
                            stdout=log, stderr=log, timeout=120,
                            creationflags=subprocess.CREATE_NO_WINDOW)
if result.returncode:
    raise SystemExit(result.returncode)
report = {'scope': 'Example-specific functional assertions, not image/input/FPS acceptance.',
          'sources': {str(s.relative_to(root)): hashlib.sha256(s.read_bytes()).hexdigest() for s in sources},
          'complete': False, 'runs': []}
backends = config.get('backends', ['opengl', 'vulkan'])
if not backends or any(backend not in ['opengl', 'vulkan'] for backend in backends):
    raise SystemExit('backends must contain opengl and/or vulkan')
for entry in config['examples']:
    for backend in backends:
        name = entry['name']
        case = out / (name + '-' + backend)
        case.mkdir()
        args = config.get('vm_arguments', []) + ['-cp', classes.as_posix() + ';' + config['classpath'],
                'jme3tools.rgi.RgiFunctionalMain', backend, entry['scope'], name]
        args += entry.get('arguments', [])
        arg_file = case / 'run.args'
        arg_file.write_text('\n'.join(java_arg(arg) for arg in args), encoding='utf-8')
        print('FUNCTIONAL_RUN', name, backend, entry['scope'], flush=True)
        attempts = []
        for attempt in range(config.get('empty_startup_retries', 2) + 1):
            stdout_file = case / ('stdout-' + str(attempt) + '.log')
            stderr_file = case / ('stderr-' + str(attempt) + '.log')
            with stdout_file.open('wb') as stdout, stderr_file.open('wb') as stderr:
                process = subprocess.Popen([str(java_bin / 'java.exe'), '@' + str(arg_file)], cwd=case,
                                           stdout=stdout, stderr=stderr, creationflags=subprocess.CREATE_NO_WINDOW)
                try:
                    code = process.wait(timeout=entry.get('timeout_seconds', 120))
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait()
                    code = 'timeout'
            attempts.append(code)
            log = stdout_file.read_text(errors='replace')
            errors = stderr_file.read_text(errors='replace')
            if code not in [-1073741819, 3221225477] or log or errors:
                break
            # Preserve native startup failures. Never retry errors after any
            # application output, functional assertion or capability evidence.
        shutil.copyfile(stdout_file, case / 'stdout.log')
        shutil.copyfile(stderr_file, case / 'stderr.log')
        markers = [line for line in log.splitlines() if '_FUNCTION_PASS' in line
                   or line.startswith(('FUNCTIONAL_', 'FEATURE_', 'COMMANDS ', 'PREPARED_DRAWS ', 'INDEXED_TEXTURES '))]
        row = {'name': name, 'backend': backend, 'scope': entry['scope'], 'exit': code, 'attempts': attempts,
               'markers': markers, 'error_reported': 'FUNCTIONAL_ERROR ' in errors,
               'assertion_failed': 'AssertionError' in errors}
        if entry['scope'] in ('window', 'canvas'):
            scope = entry['scope']
            expected = scope.upper() + '_FUNCTION_PASS ' + name + ' backend=' + backend.upper()
            row[scope + '_pass'] = (code == 0 and not row['error_reported'] and not row['assertion_failed']
                                    and 'FUNCTIONAL_MAIN_RETURNED ' + name in markers and expected in markers)
        report['runs'].append(row)
        (out / 'summary.json').write_text(json.dumps(report, indent=2), encoding='utf-8')
        print('RESULT', json.dumps(row), flush=True)
report['complete'] = True
(out / 'summary.json').write_text(json.dumps(report, indent=2), encoding='utf-8')
if any(row.get('window_pass') is False or row.get('canvas_pass') is False for row in report['runs']):
    raise SystemExit('One or more native window checks failed. See ' + str(out / 'summary.json'))
