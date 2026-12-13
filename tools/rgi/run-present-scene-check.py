"""Run matched existing-scene window diagnostics, serializing all GPU work.

Config shares java_bin/classpath/baseline_classpath/vm_arguments with the native
Present fixture and adds benchmark_classes, properties and runs. Each run selects
baseline, backend and property overrides. Use uninstrumented ABBA for FPS and a
separate equally instrumented P0 run for CPU submission/GPU/window phases. Vulkan
platform_gap is NOT an isolated Present timer. Existing assets are read only.
A normal window close may exit with status 0 before the warmup or samples
finish. Such runs are saved with measurement_complete=false and fail the run.
"""
from pathlib import Path
import hashlib
import json
import math
import subprocess
import sys

def measurement_complete(code, lines, properties):
    """Reject early window closes even when the JVM reports success."""
    if code != 0:
        return False
    rows = [line for line in lines if line.startswith('THROUGHPUT ')]
    warmup = [line for line in lines if line.startswith('WARMUP_WALL_DONE ')]
    if len(rows) != 1:
        return False
    try:
        result = dict(item.split('=', 1) for item in rows[0].split()[1:])
        count = int(result['frames'])
        if count <= 0 or count != int(properties.get('samples', count)):
            return False
        for field in ('elapsed_ms', 'fps'):
            value = float(result[field])
            if not math.isfinite(value) or value <= 0:
                return False
        minimum = float(properties.get('minimumWarmupSeconds', 0))
        if minimum > 0:
            if len(warmup) != 1:
                return False
            values = dict(item.split('=', 1) for item in warmup[0].split()[1:])
            seconds = float(values['seconds'])
            if not math.isfinite(seconds) or seconds < minimum:
                return False
    except (KeyError, ValueError):
        return False
    return True


config = json.loads(Path(sys.argv[1]).read_text())
out = Path(config['output']).resolve()
out.mkdir(exist_ok=False)
report = {'complete': False, 'runs': {}, 'scope': 'Matched scene diagnostics; no blanket backend acceptance.'}
for entry in config['runs']:
    folder = out / entry['label']
    folder.mkdir()
    props = dict(config.get('properties', {}))
    props.update(entry.get('properties', {}))
    props['backend'] = entry.get('backend', 'opengl')
    props['output'] = (folder / 'render').as_posix()
    props['measurementId'] = entry['label']
    cp = config['baseline_classpath'] if entry.get('baseline') else config['classpath']
    command = [str(Path(config['java_bin']) / 'java.exe')] + config.get('vm_arguments', [])
    command += ['-D' + key + '=' + str(value) for key, value in props.items()]
    command += ['-cp', config['benchmark_classes'] + ';' + cp, 'jme3tools.rgi.RgiSceneBenchmark']
    (folder / 'command.json').write_text(json.dumps(command, indent=2))
    arguments_file = folder / 'command.args'
    arguments_file.write_text('\n'.join('"' + value.replace('\\', '\\\\').replace('"', '\\"') + '"'
                                        for value in command[1:]), encoding='utf-8')
    attempts = []
    for attempt in range(2):
        with (folder / ('stdout-' + str(attempt) + '.log')).open('wb') as stdout, (folder / ('stderr-' + str(attempt) + '.log')).open('wb') as stderr:
            process = subprocess.Popen([command[0], '@' + arguments_file.as_posix()], stdout=stdout, stderr=stderr,
                                       creationflags=subprocess.CREATE_NO_WINDOW)
            try:
                code = process.wait(timeout=entry.get('timeout_seconds', 600))
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()
                code = 'timeout'
        attempts.append(code)
        if code not in (-1073741819, 3221225477):
            break
    log = (folder / ('stdout-' + str(attempt) + '.log')).read_text(errors='replace')
    result = {'exit': code, 'attempts': attempts, 'properties': props,
              'timings': [line for line in log.splitlines() if line.startswith(('RESULT ', 'THROUGHPUT ', 'WINDOW_', 'WARMUP_WALL_DONE'))],
              'images': {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in folder.glob('*.png')}}
    result['measurement_complete'] = measurement_complete(code, result['timings'], props)
    report['runs'][entry['label']] = result
    (out / 'summary.json').write_text(json.dumps(report, indent=2))
    print(entry['label'], result, flush=True)
report['complete'] = bool(report['runs']) and all(
    result['measurement_complete'] for result in report['runs'].values())
(out / 'summary.json').write_text(json.dumps(report, indent=2))
if not report['complete']:
    raise SystemExit('Missing or incomplete measurements. See summary.json for per-run evidence.')
