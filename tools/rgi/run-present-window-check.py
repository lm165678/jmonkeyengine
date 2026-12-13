"""Matched native GL window checks against a frozen compiled pre-change baseline.

Usage: py -3 tools/rgi/run-present-window-check.py config.json
Config: java_bin, classpath, baseline_classpath, vm_arguments, output, runs.
Each run: label, baseline (bool), arguments (example arguments), properties (map).
Retains each command/log/capture; retries only exact Windows process startup
access violations once. Runs serialize GPU work. No SDK build/start occurs.
"""
from pathlib import Path
import hashlib
import json
import subprocess
import sys

config = json.loads(Path(sys.argv[1]).read_text())
out = Path(config['output']).resolve()
out.mkdir(exist_ok=False)
report = {'scope': 'Native window diagnostics; separate image, lifecycle and frame-time evidence.',
          'examples_source_sha256': hashlib.sha256(Path('jme3-examples/src/main/java/jme3test/renderer/TestRGIPresent.java').read_bytes()).hexdigest(),
          'runs': {}, 'complete': False}
for entry in config['runs']:
    folder = out / entry['label']
    folder.mkdir()
    cp = config['baseline_classpath'] if entry.get('baseline') else config['classpath']
    fixture_class = next((Path(part) / 'jme3test/renderer/TestRGIPresent.class'
                          for part in cp.split(';')
                          if (Path(part) / 'jme3test/renderer/TestRGIPresent.class').is_file()), None)
    arguments = list(entry.get('arguments', []))
    if entry.get('baseline'):
        arguments.insert(0, '--baseline')
    command = [str(Path(config['java_bin']) / 'java.exe')] + config.get('vm_arguments', [])
    command += ['-Drgi.present.output=' + folder.as_posix()]
    command += ['-D' + key + '=' + str(value) for key, value in entry.get('properties', {}).items()]
    command += ['-cp', cp, 'jme3test.renderer.TestRGIPresent'] + arguments
    (folder / 'command.json').write_text(json.dumps(command, indent=2))
    arguments_file = folder / 'command.args'
    arguments_file.write_text('\n'.join('"' + value.replace('\\', '\\\\').replace('"', '\\"') + '"'
                                        for value in command[1:]), encoding='utf-8')
    attempts = []
    for attempt in range(2):
        with (folder / ('stdout-' + str(attempt) + '.log')).open('wb') as stdout, (folder / ('stderr-' + str(attempt) + '.log')).open('wb') as stderr:
            process = subprocess.Popen([command[0], '@' + arguments_file.as_posix()], stdout=stdout, stderr=stderr,
                                       creationflags=subprocess.CREATE_NO_WINDOW)
            capture = None
            if entry.get('properties', {}).get('rgi.present.captureNativeClient') == 'true':
                capture = subprocess.Popen([sys.executable, 'tools/rgi/capture-present-client.py',
                                            str(process.pid), str(folder)],
                                           creationflags=subprocess.CREATE_NO_WINDOW)
            try:
                code = process.wait(timeout=entry.get('timeout_seconds', 180))
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()
                code = 'timeout'
            if capture is not None:
                try:
                    capture.wait(timeout=65)
                except subprocess.TimeoutExpired:
                    capture.kill()
                    capture.wait()
        attempts.append(code)
        if code not in (-1073741819, 3221225477) \
                or (folder / ('stdout-' + str(attempt) + '.log')).stat().st_size \
                or (folder / ('stderr-' + str(attempt) + '.log')).stat().st_size:
            break
    log = (folder / ('stdout-' + str(attempt) + '.log')).read_text(errors='replace')
    row = {'exit': code, 'attempts': attempts,
           'fixture_class_sha256': hashlib.sha256(fixture_class.read_bytes()).hexdigest() if fixture_class else None,
           'window_marker': 'RGI_PRESENT_WINDOW_PASS' in log,
           'frame_loop': [line for line in log.splitlines() if line.startswith('PRESENT_FRAME_LOOP')],
           'native_vulkan_present': [line for line in log.splitlines() if line.startswith('PRESENT_VULKAN_WSI')],
           'captures': {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in folder.glob('frame-*.rgba')},
           'capture_bytes': {p.name: p.stat().st_size for p in folder.glob('frame-*.rgba')},
           'native_front_capture': (folder / 'window-front.rgba').exists()}
    if (folder / 'client-capture.json').exists():
        row['native_client'] = json.loads((folder / 'client-capture.json').read_text())
    report['runs'][entry['label']] = row
    (out / 'summary.json').write_text(json.dumps(report, indent=2))
    print(entry['label'], row, flush=True)
report['complete'] = True
(out / 'summary.json').write_text(json.dumps(report, indent=2))
