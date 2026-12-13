"""Build the optional diagnostic agent using an already installed Byte Buddy jar.

Usage: python tools/rgi/build-cpu-stage-agent.py --byte-buddy <byte-buddy.jar>
       --jdk <jdk-directory> [--output build/rgi-cpu-stage-agent]
No downloads, SDK builds, or edits to engine binaries are performed.
"""
import argparse
import pathlib
import subprocess
import zipfile

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--byte-buddy', required=True, type=pathlib.Path)
parser.add_argument('--jdk', required=True, type=pathlib.Path)
parser.add_argument('--output', type=pathlib.Path, default=pathlib.Path('build/rgi-cpu-stage-agent'))
args = parser.parse_args()
classes = args.output / 'classes'
classes.mkdir(parents=True, exist_ok=True)
command = [str(args.jdk / 'bin/javac.exe'), '--release', '11', '-encoding', 'UTF-8',
           '-cp', str(args.byte_buddy), '-d', str(classes), 'tools/rgi/RgiCpuStageAgent.java']
subprocess.run(command, check=True, creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
manifest = ('Manifest-Version: 1.0\nPremain-Class: jme3tools.rgi.RgiCpuStageAgent\n'
            'Can-Redefine-Classes: true\nCan-Retransform-Classes: true\n'
            'Class-Path: ' + args.byte_buddy.resolve().as_uri() + '\n\n')
# JAR manifest physical lines must not exceed72 bytes, including UTF-8 bytes.
manifest_lines = []
for line in manifest.split('\n'):
    encoded = line.encode('utf-8')
    while len(encoded) > 70:
        manifest_lines.append(encoded[:70])
        encoded = b' ' + encoded[70:]
    manifest_lines.append(encoded)
jar = args.output / 'cpu-stage-agent.jar'
with zipfile.ZipFile(jar, 'w', compression=zipfile.ZIP_DEFLATED) as archive:
    archive.writestr('META-INF/MANIFEST.MF', b'\r\n'.join(manifest_lines))
    for path in classes.rglob('*.class'):
        archive.write(path, path.relative_to(classes).as_posix())
print(jar.resolve())
