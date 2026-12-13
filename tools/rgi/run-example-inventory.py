"""Run an explicit example inventory serially, preserving every failed attempt.

Usage: py -3 tools/rgi/run-example-inventory.py config.json
Uses the same finite constructor/lifecycle adapter as run-example-smoke.py.
Unsupported application types and compilation failures are not OpenGL failures.
This does not certify original main methods, interactive behavior or FPS.
"""
from pathlib import Path
import hashlib
import json
import subprocess
import sys
import time

config = json.loads(Path(sys.argv[1]).read_text(encoding='utf-8'))
out = Path(config['output']).resolve()
resume = config.get('resume', False)
out.mkdir(exist_ok=resume)
java = Path(config['java_bin'])
shared = out / 'runner'
shared.mkdir(exist_ok=resume)


def compile_sources(sources, target, folder):
    args = folder / 'compile.args'
    args.write_text('--release\n17\n-encoding\nUTF-8\n-cp\n"'
                    + config['classpath'] + '"\n-d\n"' + target.as_posix()
                    + '"\n' + '\n'.join('"' + p.as_posix() + '"' for p in sources), encoding='utf-8')
    result = subprocess.run([str(java / 'javac.exe'), '@' + str(args)], capture_output=True, timeout=120)
    (folder / 'compile.log').write_bytes(result.stdout + result.stderr)
    return result.returncode


runner_class = shared / 'jme3tools/rgi/RgiExampleSmoke.class'
if not (resume and runner_class.exists()) and compile_sources([Path('tools/rgi/RgiExampleSmoke.java')], shared, out):
    raise SystemExit('Runner compilation failed')
report = {'scope': 'Finite explicit-target GL/Vulkan constructor/lifecycle checks; not main, input, window or FPS acceptance.',
          'runner_sha256': hashlib.sha256(Path('tools/rgi/RgiExampleSmoke.java').read_bytes()).hexdigest(),
          'policy': 'Both GL failure/blank outcomes may be baseline-equivalent; unsupported harness and compile failures are not GL failures.',
          'examples': {}, 'complete': False}
if resume:
    report = json.loads((out / 'summary.json').read_text())
report['runner_class_sha256'] = hashlib.sha256(runner_class.read_bytes()).hexdigest()


def save():
    (out / 'summary.json').write_text(json.dumps(report, indent=2), encoding='utf-8')


for name in config['examples']:
    if name in report['examples'] and 'classification' in report['examples'][name]:
        continue
    print('START ' + name, flush=True)
    case = out / name
    case.mkdir(exist_ok=resume)
    classes = case / 'classes'
    classes.mkdir(exist_ok=resume)
    source = Path('jme3-examples/src/main/java') / (name.replace('.', '/') + '.java')
    row = report['examples'].setdefault(name, {'source_sha256': hashlib.sha256(source.read_bytes()).hexdigest()})
    row['compile_exit'] = compile_sources([source], classes, case)
    if row['compile_exit']:
        row['classification'] = 'compile_failed_not_runtime_tested'
        save()
        print('COMPILE_FAILED ' + name, flush=True)
        continue
    for backend in ['opengl', 'vulkan']:
        if backend in row:
            saved = case / backend / 'command-0.json'
            command = json.loads(saved.read_text())
            if not command[command.index('-cp') + 1].endswith(';' + config['classpath']):
                raise ValueError('Resume must retain the recorded runtime classpath')
            continue
        target = case / backend
        target.mkdir(exist_ok=resume)
        attempts = []
        for attempt in range(2):
            command = [str(java / 'java.exe')] + config.get('vm_arguments', []) + [
                '-cp', shared.as_posix() + ';' + classes.as_posix() + ';' + config['classpath'],
                'jme3tools.rgi.RgiExampleSmoke', backend, name, target.as_posix()]
            (target / ('command-' + str(attempt) + '.json')).write_text(json.dumps(command, indent=2))
            stdout_path = target / ('stdout-' + str(attempt) + '.log')
            stderr_path = target / ('stderr-' + str(attempt) + '.log')
            started = time.monotonic()
            with stdout_path.open('wb') as stdout, stderr_path.open('wb') as stderr:
                try:
                    process = subprocess.Popen(command, stdout=stdout, stderr=stderr,
                                               creationflags=subprocess.CREATE_NO_WINDOW)
                    try:
                        code = process.wait(timeout=90)
                    except subprocess.TimeoutExpired:
                        process.kill()
                        process.wait()
                        code = 'timeout'
                except OSError as failure:
                    code = 'launch_failed'
                    stderr.write(str(failure).encode('utf-8'))
            log = stdout_path.read_text(encoding='utf-8', errors='replace')
            attempts.append({'exit': code, 'smoke_pass': code == 0 and 'EXAMPLE_SMOKE_OK' in log,
                             'elapsed_seconds': time.monotonic() - started})
            # Windows occasionally fails process startup. Preserve that attempt;
            # only this exact infrastructure failure is retried automatically.
            if code not in (-1073741819, 3221225477, 'launch_failed'):
                break
        row[backend] = dict(attempts[-1], attempts=attempts)
        row[backend]['timer_diagnostic'] = [line for line in log.splitlines() if line.startswith('EXAMPLE_SMOKE_TIMER')]
        print('RESULT ' + name + ' ' + backend + ' ' + str(row[backend]['exit']), flush=True)
        save()
    gl_ok = row['opengl']['smoke_pass']
    vk_ok = row['vulkan']['smoke_pass']
    if gl_ok and vk_ok:
        row['captures'] = []
        for frame in [60, 120, 180]:
            a = (case / 'opengl' / ('frame-' + str(frame) + '.rgba')).read_bytes()
            b = (case / 'vulkan' / ('frame-' + str(frame) + '.rgba')).read_bytes()
            if len(a) != 320 * 240 * 4 or len(b) != len(a):
                raise AssertionError('Invalid capture extent')
            rgb_delta = [abs(a[i] - b[i]) for i in range(len(a)) if i % 4 != 3]
            alpha_delta = [abs(x - y) for x, y in zip(a[3::4], b[3::4])]
            row['captures'].append({'frame': frame, 'exact': a == b,
                'nonuniform_gl': any(a[i:i + 3] != a[:3] for i in range(4, len(a), 4)),
                'nonuniform_vk': any(b[i:i + 3] != b[:3] for i in range(4, len(b), 4)),
                'max_rgb_difference': max(rgb_delta), 'mean_rgb_difference': sum(rgb_delta) / len(rgb_delta),
                'max_alpha_difference': max(alpha_delta)})
        row['pixel_pass'] = all(c['exact'] and c['nonuniform_gl'] and c['nonuniform_vk'] for c in row['captures'])
        if all(c['exact'] and not c['nonuniform_gl'] for c in row['captures']):
            row['classification'] = 'matching_uniform_baseline_not_visual_feature_acceptance'
        else:
            row['classification'] = 'exact' if row['pixel_pass'] else 'pixel_difference_unclassified'
    elif gl_ok:
        row['classification'] = 'vulkan_failure_requires_investigation'
    elif vk_ok:
        row['classification'] = 'opengl_failure_requires_classification'
    else:
        row['classification'] = 'both_failed_requires_baseline_or_harness_classification'
    save()
report['complete'] = True
save()
print('INVENTORY_COMPLETE cases=' + str(len(report['examples'])), flush=True)
