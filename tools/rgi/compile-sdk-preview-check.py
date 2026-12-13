"""Targeted javac check of preview integration; never builds or launches the SDK.

Usage: python tools/rgi/compile-sdk-preview-check.py runtime.json output-directory
runtime.json supplies java_bin and an engine classpath (current module outputs,
resources and runtime dependencies). The user must already have built the sibling
SDK once to supply its unchanged classes/NetBeans dependencies. Output stays in
the supplied diagnostic directory and does not replace installed SDK modules.
"""
from pathlib import Path
import json
import subprocess
import sys

root = Path.cwd()
sdk = root.parent / 'jmesdk'
runtime = json.loads(Path(sys.argv[1]).read_text(encoding='utf-8'))
out = Path(sys.argv[2]).resolve()
out.mkdir(exist_ok=False, parents=True)
classes = out / 'classes'
classes.mkdir()
sdk_classes = sdk / 'jme3-core/build/classes'
if not sdk_classes.is_dir():
    raise SystemExit('Build the SDK separately before this targeted check; no SDK build is performed here.')
dependencies = [sdk_classes]
for folder in ['netbeans/platform/lib', 'netbeans/platform/core', 'netbeans/platform/modules',
               'netbeans/platform/modules/ext', 'netbeans/ide/modules', 'netbeans/java/modules', 'build/cluster/modules']:
    dependencies.extend(sorted((sdk / folder).glob('*.jar')))
# Engine outputs must precede SDK JARs whose manifests reference an older export.
cp = ';'.join([classes.as_posix(), runtime['classpath']] + [path.as_posix() for path in dependencies])
sources = [root / 'jme3-desktop/src/main/java/com/jme3/system/awt/AwtPanelsContext.java']
sources.extend(sdk / 'jme3-core/src/com/jme3/gde/core/scene' / (name + '.java')
               for name in ['PreviewRgi', 'PreviewPanelsContext', 'SceneApplication'])
sources.append(sdk / 'jme3-core/src/com/jme3/gde/core/sceneviewer/SceneViewerTopComponent.java')
args = ['-proc:none', '-encoding', 'UTF-8', '-cp', cp, '-d', classes.as_posix()]
args.extend(path.as_posix() for path in sources)
arg_file = out / 'compile.args'
arg_file.write_text('\n'.join('"' + arg.replace('\\', '/').replace('"', '\\"') + '"' for arg in args), encoding='utf-8')
with (out / 'compile.log').open('wb') as log:
    result = subprocess.run([str(Path(runtime['java_bin']) / 'javac.exe'), '@' + str(arg_file)],
                            stdout=log, stderr=log, timeout=120,
                            creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
(out / 'runtime.json').write_text(json.dumps({'java_bin': runtime['java_bin'], 'classpath': cp,
        'vm_arguments': runtime.get('vm_arguments', [])}, indent=2), encoding='utf-8')
print('SDK_TARGET_COMPILE', result.returncode)
raise SystemExit(result.returncode)
