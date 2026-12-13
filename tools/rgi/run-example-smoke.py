"""Run selected existing SimpleApplication examples on GL and Vulkan.

The explicit JSON configuration supplies the preserved runtime classpath and
example list. This runner does not build or launch the SDK. Each example needs
separate main-method/interaction/performance acceptance; see RgiExampleSmoke.java.
Usage: py -3 tools/rgi/run-example-smoke.py build/example-smoke/config.json
"""
from pathlib import Path
import hashlib
import json
import subprocess
import sys

config = json.loads(Path(sys.argv[1]).read_text(encoding='utf-8'))
out = Path(config['output']).resolve()
out.mkdir(exist_ok=False)
classes = out / 'classes'
classes.mkdir()
java = Path(config['java_bin'])
sources = [Path('tools/rgi/RgiExampleSmoke.java')]
for example in config['examples']:
    sources.append(Path('jme3-examples/src/main/java') / (example.replace('.', '/') + '.java'))
args = out / 'compile.args'
args.write_text('--release\n17\n-encoding\nUTF-8\n-cp\n"' + config['classpath']
                + '"\n-d\n"' + classes.as_posix() + '"\n'
                + '\n'.join('"' + p.as_posix() + '"' for p in sources) + '\n', encoding='utf-8')
compiled = subprocess.run([str(java / 'javac.exe'), '@' + str(args)], capture_output=True)
(out / 'compile.log').write_bytes(compiled.stdout + compiled.stderr)
if compiled.returncode:
    raise SystemExit('Compilation failed; see ' + str(out / 'compile.log'))
report = {'scope': 'Existing example constructors/lifecycles, explicit offscreen output; not interactive, default window, main-method or FPS acceptance.',
          'source_hashes': {p.as_posix(): hashlib.sha256(p.read_bytes()).hexdigest() for p in sources},
          'examples': {}, 'complete': False}
for example in config['examples']:
    rows = report['examples'][example] = {}
    for backend in ['opengl', 'vulkan']:
        target = out / example / backend
        target.mkdir(parents=True)
        command = [str(java / 'java.exe')] + config.get('vm_arguments', []) + [
            '-cp', str(classes) + ';' + config['classpath'], 'jme3tools.rgi.RgiExampleSmoke', backend,
            example, str(target)]
        (target / 'command.json').write_text(json.dumps(command, indent=2))
        print('EXAMPLE ' + example + ' ' + backend, flush=True)
        with (target / 'stdout.log').open('wb') as stdout, (target / 'stderr.log').open('wb') as stderr:
            process = subprocess.Popen(command, stdout=stdout, stderr=stderr,
                                       creationflags=subprocess.CREATE_NO_WINDOW)
            try:
                code = process.wait(timeout=config.get('process_timeout_seconds', 90))
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()
                code = 'timeout'
        log = (target / 'stdout.log').read_text(encoding='utf-8', errors='replace')
        rows[backend] = {'exit': code, 'smoke_pass': code == 0 and 'EXAMPLE_SMOKE_OK' in log}
        print('RESULT ' + json.dumps(rows[backend]), flush=True)
    if all(rows[b]['smoke_pass'] for b in ['opengl', 'vulkan']):
        rows['captures'] = []
        for frame in [60, 120, 180]:
            gl = (out / example / 'opengl' / ('frame-' + str(frame) + '.rgba')).read_bytes()
            vk = (out / example / 'vulkan' / ('frame-' + str(frame) + '.rgba')).read_bytes()
            if len(gl) != len(vk) or len(gl) != 320 * 240 * 4:
                raise AssertionError('Unexpected readback size')
            delta = [abs(a - b) for a, b in zip(gl, vk)]
            rows['captures'].append({'frame': frame, 'exact': gl == vk,
                                     'nonuniform_gl': any(gl[i:i + 3] != gl[:3] for i in range(4, len(gl), 4)),
                                     'nonuniform_vk': any(vk[i:i + 3] != vk[:3] for i in range(4, len(vk), 4)),
                                     'changed_channels': sum(d != 0 for d in delta),
                                     'max_difference': max(delta), 'mean_difference': sum(delta) / len(delta)})
        rows['pixel_pass'] = all(c['exact'] and c['nonuniform_gl'] and c['nonuniform_vk'] for c in rows['captures'])
    else:
        rows['pixel_pass'] = False
    (out / 'summary.json').write_text(json.dumps(report, indent=2), encoding='utf-8')
report['complete'] = True
(out / 'summary.json').write_text(json.dumps(report, indent=2), encoding='utf-8')
