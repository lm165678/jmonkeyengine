"""Checkpoint existing finite example results without turning attempts into passes.

Run from the engine root. All raw per-attempt logs and captures remain in build.
This reports the explicit baseline inventory, not window/input/FPS acceptance.
"""
from pathlib import Path
import hashlib
import json

path = Path('docs/validation/2026-12-12-existing-example-progress.json')
previous = json.loads(path.read_text())
latest = dict(previous['latest'])
inventory = json.loads(Path('docs/validation/rgi-existing-examples-86c712f.json').read_text())
queue_path = Path('build/rgi-existing-example-remaining/summary.json')
queue = json.loads(queue_path.read_text())
for name, result in queue['examples'].items():
    if 'opengl' in result and 'vulkan' in result:
        latest[name] = {'directory': str(queue_path.parent), 'result': result}
retests = ['rgi-example-rgb-target-regression', 'rgi-example-pbr-ready-probes',
           'rgi-example-simple-deferred-ready', 'rgi-example-software-skinning-fixed',
           'rgi-example-byte-indices-fixed', 'rgi-example-byte-indices-remaining',
           'rgi-example-effects-environment-retest', 'rgi-example-readback-feedback-targets',
           'rgi-example-joystick-targets-retest', 'rgi-example-refenv-ready',
           'rgi-example-gi-depth-retest', 'rgi-example-sdsm-probe-r2',
           'rgi-example-sdsm-state-restored', 'rgi-example-post-animation-retests',
           'rgi-example-surface-capability-retest', 'rgi-example-water-luminance-retest', 'rgi-example-packed-complete-retest']
for folder in retests:
    summary = Path('build') / folder / 'summary.json'
    if not summary.exists():
        continue
    report = json.loads(summary.read_text())
    for name, result in report['examples'].items():
        if 'opengl' in result and 'vulkan' in result:
            latest[name] = {'directory': str(summary.parent), 'result': result,
                            'probe_readiness_required': 'ready' in folder}
console = {}
for folder in ['rgi-console-examples', 'rgi-console-examples-extra', 'rgi-nonrenderer-main-check', 'rgi-last-cpu-mains']:
    console_path = Path('build') / folder / 'summary.json'
    if console_path.exists():
        console.update(json.loads(console_path.read_text())['examples'])
main_completed = {name: result for name, result in console.items() if 'exit' in result}
cpu_completed = {name: result for name, result in main_completed.items() if result.get('entry_scope', 'cpu') == 'cpu'}
other_completed = {name: result for name, result in main_completed.items() if name not in cpu_completed}
names = {entry['candidateClass'] for entry in inventory['entries']}
window_mains = {}
for window_folder in ['rgi-original-window-mains', 'rgi-original-window-desktop-gl', 'rgi-original-special-mains']:
    window_path = Path('build') / window_folder / 'summary.json'
    if window_path.exists():
        window_mains.update(json.loads(window_path.read_text())['examples'])
window_completed = {name: result for name, result in window_mains.items()
                    if 'opengl' in result and 'vulkan' in result}
completed = set(latest) | set(main_completed) | set(window_completed)
manifest_root = Path('build/rgi-input-invalidation-v67')
manifest = json.loads((manifest_root / 'compiled-manifest.json').read_text())
mismatches = [name for name, digest in manifest.items()
              if hashlib.sha256((manifest_root / name).read_bytes()).hexdigest() != digest]
assert not mismatches, mismatches
previous.update({
    'latest': latest, 'cpu_examples': cpu_completed, 'additional_main_attempts': other_completed,
    'original_window_main_attempts': window_completed,
    'original_window_main_scope': 'Context/startup checks, not image, input or FPS acceptance.',
    'baseline_candidates': len(names), 'tested_this_batch': len(completed),
    'renderer_pairs_completed': len(latest), 'cpu_mains_completed': len(cpu_completed),
    'additional_main_entries_attempted': len(other_completed),
    'startup_only_main_entries': [name for name, result in other_completed.items() if result.get('startup_only')],
    'not_covered_this_batch': sorted(names - completed),
    'both_backends_running': sum(v['result']['opengl']['smoke_pass'] and v['result']['vulkan']['smoke_pass']
                                 for v in latest.values()),
    'exact_nonuniform_capture_cases': sum(v['result'].get('pixel_pass', False) for v in latest.values()),
    'queue_complete': queue['complete'], 'queue_attempted': len(queue['examples']),
    'queue_compilation_failures': [n for n, v in queue['examples'].items() if v.get('compile_exit') != 0],
    'v67_manifest_entries_verified': len(manifest), 'v67_mismatches': mismatches,
    'all_examples_accepted': False,
    'policy': 'Matching OpenGL failures/blank outputs require no Vulkan repair; harness/compile failures are not OpenGL failures.',
    'fps_testing': 'Paused by user; no performance acceptance from these diagnostics'})
main_summary = Path('build/rgi-resource-main-check/summary.json')
if main_summary.exists():
    previous['original_main_retests'] = json.loads(main_summary.read_text())
path.write_text(json.dumps(previous, indent=2))
print({k: previous[k] for k in ['baseline_candidates', 'tested_this_batch', 'renderer_pairs_completed',
    'cpu_mains_completed', 'both_backends_running', 'exact_nonuniform_capture_cases', 'queue_complete', 'queue_attempted']})
print('not_covered', len(previous['not_covered_this_batch']))
