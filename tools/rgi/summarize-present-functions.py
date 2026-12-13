"""Preserve scoped functional evidence from the December12 presentation runs.

Run after run-functional-backends.py with the preserved named configurations.
This report never converts an offscreen/function check into window/pixel/FPS
acceptance, or a bindless fallback into native support.
"""
from pathlib import Path
import json

root = Path.cwd()
directories = ['rgi-present-functional-r2', 'rgi-present-gpu-functional-r2',
               'rgi-present-gpu-functional-fixed-r1', 'rgi-present-functional-fixed-r2']
latest = {}
for directory in directories:
    path = root / 'build' / directory / 'summary.json'
    report = json.loads(path.read_text(encoding='utf-8'))
    if not report['complete']:
        raise SystemExit('Incomplete run: ' + directory)
    for run in report['runs']:
        key = run['name'] + ':' + run['backend']
        latest[key] = dict(run, evidence='build/' + directory)
result = {
    'scope': 'Purpose-specific checks only. No all-example, cross-backend pixel or FPS acceptance.',
    'vulkan_base': 'Exact v67 recorder plus later compatibility/Present fixes; not v71 snapshot pooling.',
    'workload': 'GPU examples request100000model roots/266665geometries, despite historical FEATURE_300K_PASS marker.',
    'native_vulkan_bindless_supported': False,
    'shared_remote_call_failure': 'Both APIs: Serializer registry locked registering RemoteObjectDefMessage. Excluded, not passed.',
    'latest': latest}
path = root / 'docs/validation/2026-12-12-present-functions.json'
path.write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
print(path)
for key, run in latest.items():
    print(key, 'exit=' + str(run['exit']), 'scope=' + run['scope'])
