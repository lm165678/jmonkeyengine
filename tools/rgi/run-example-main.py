"""Run explicit finite example mains with backend-specific arguments.

Usage: py -3 tools/rgi/run-example-main.py config.json
Config: java_bin/classpath/vm_arguments/output, example, backend_arguments,
required_markers. Original mains own their output/cleanup; per-backend commands
and logs are preserved. This is not the 180-frame lifecycle capture adapter.
"""
from pathlib import Path
import json
import subprocess
import sys

root = Path.cwd()
config = json.loads(Path(sys.argv[1]).read_text())
out = Path(config['output']).resolve()
out.mkdir(exist_ok=False)
classes = out / 'classes'
classes.mkdir()
name = config['example']
source = root / 'jme3-examples/src/main/java' / (name.replace('.', '/') + '.java')
java = Path(config['java_bin'])
args = out / 'compile.args'
args.write_text('--release\n17\n-encoding\nUTF-8\n-cp\n"' + config['classpath']
                + '"\n-d\n"' + classes.as_posix() + '"\n"' + source.as_posix() + '"')
r = subprocess.run([str(java / 'javac.exe'), '@' + str(args)], capture_output=True)
(out / 'compile.log').write_bytes(r.stdout + r.stderr)
if r.returncode:
    raise SystemExit(r.returncode)
report = {'example': name, 'scope': 'Original finite main with explicit backend arguments; no FPS acceptance.', 'backends': {}}
for backend, arguments in config['backend_arguments'].items():
    command = [str(java / 'java.exe')] + config.get('vm_arguments', []) + [
        '-cp', classes.as_posix() + ';' + config['classpath'], name] + arguments
    (out / (backend + '-command.json')).write_text(json.dumps(command, indent=2))
    with (out / (backend + '-stdout.log')).open('wb') as stdout, (out / (backend + '-stderr.log')).open('wb') as stderr:
        process = subprocess.Popen(command, cwd=out, stdout=stdout, stderr=stderr,
                                   creationflags=subprocess.CREATE_NO_WINDOW)
        try:
            code = process.wait(timeout=config.get('timeout_seconds', 120))
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()
            code = 'timeout'
    log = (out / (backend + '-stdout.log')).read_text(errors='replace')
    markers = config['required_markers'][backend]
    report['backends'][backend] = {'exit': code, 'markers_found': {marker: marker in log for marker in markers},
                                  'pass': code == 0 and all(marker in log for marker in markers)}
    print(backend, report['backends'][backend], flush=True)
    (out / 'summary.json').write_text(json.dumps(report, indent=2))
