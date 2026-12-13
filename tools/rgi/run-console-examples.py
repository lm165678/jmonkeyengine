"""Run explicit non-rendering main entries once; these do not select GL or Vulkan.

Usage: py -3 tools/rgi/run-console-examples.py config.json
Config uses java_bin/classpath/output and examples [{name, stdin?, arguments?}].
Each process runs in its own result directory; logs, commands and failures remain.
Never substitute these results for renderer or image acceptance.
"""
from pathlib import Path
import hashlib
import json
import subprocess
import sys

root = Path.cwd()
config = json.loads(Path(sys.argv[1]).read_text(encoding='utf-8'))
out = Path(config['output']).resolve()
out.mkdir(exist_ok=config.get('resume_prepared_directories', False))
java = Path(config['java_bin'])
report = {'scope': 'Explicit non-rendering mains; per-entry scope and startup-only limits apply. Not renderer acceptance.', 'examples': {}, 'complete': False}
for entry in config['examples']:
    name = entry['name']
    folder = out / name
    folder.mkdir(exist_ok=config.get('resume_prepared_directories', False))
    classes = folder / 'classes'
    classes.mkdir()
    source = root / 'jme3-examples/src/main/java' / (name.replace('.', '/') + '.java')
    args = folder / 'compile.args'
    args.write_text('--release\n17\n-encoding\nUTF-8\n-cp\n"' + config['classpath']
                    + '"\n-d\n"' + classes.as_posix() + '"\n"' + source.as_posix() + '"')
    compiled = subprocess.run([str(java / 'javac.exe'), '@' + str(args)], capture_output=True, timeout=120)
    (folder / 'compile.log').write_bytes(compiled.stdout + compiled.stderr)
    row = report['examples'][name] = {'compile_exit': compiled.returncode,
            'source_sha256': hashlib.sha256(source.read_bytes()).hexdigest(), 'backend': 'not_applicable', 'entry_scope': entry.get('scope', 'cpu'),
            'startup_only': entry.get('startup_only', False)}
    if compiled.returncode == 0:
        command = [str(java / 'java.exe'), '-ea'] + config.get('vm_arguments', []) + ['-cp', classes.as_posix() + ';' + config['classpath'],
                   name] + entry.get('arguments', [])
        (folder / 'command.json').write_text(json.dumps(command, indent=2))
        with (folder / 'stdout.log').open('wb') as stdout, (folder / 'stderr.log').open('wb') as stderr:
            process = subprocess.Popen(command, cwd=folder, stdin=subprocess.PIPE, stdout=stdout,
                                       stderr=stderr, creationflags=subprocess.CREATE_NO_WINDOW)
            try:
                process.communicate(entry.get('stdin', '').encode('utf-8'), timeout=entry.get('timeout_seconds', 90))
                row['exit'] = process.returncode
            except subprocess.TimeoutExpired:
                process.kill()
                process.communicate()
                row['exit'] = 'timeout'
    print(name + ' ' + str(row), flush=True)
    (out / 'summary.json').write_text(json.dumps(report, indent=2))
report['complete'] = True
(out / 'summary.json').write_text(json.dumps(report, indent=2))
