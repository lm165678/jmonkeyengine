"""Inventory functional acceptance obligations without inferring passes from pixels.

Usage: py -3 tools/rgi/audit-example-functions.py
Reads the preserved paired outcomes and original sources. Categories are routing
hints for review, never assertions that an example's intended behavior passed.
"""
from pathlib import Path
import collections
import json
import re

root = Path.cwd()
progress = json.loads((root / 'docs/validation/2026-12-12-existing-example-progress.json').read_text())
inventory = json.loads((root / 'docs/validation/rgi-existing-examples-86c712f.json').read_text())
rows = {}


def errors(directory, name, backend):
    folder = root / directory / name / backend
    texts = [p.read_text(encoding='utf-8', errors='replace') for p in sorted(folder.glob('stderr*.log'))]
    result = []
    for text in texts:
        for kind, message in re.findall(r'(?:Caused by: )?([\w.$]+(?:Exception|Error))(?:: ([^\r\n]*))?', text):
            if kind in ('java.lang.IllegalStateException', 'java.util.concurrent.ExecutionException'):
                continue
            value = kind + ': ' + message
            if value not in result:
                result.append(value)
    return result


for entry in inventory['entries']:
    name = entry['candidateClass']
    source = root / 'jme3-examples/src/main/java' / (name.replace('.', '/') + '.java')
    text = source.read_text(encoding='utf-8')
    if '.network.' in name:
        purpose = 'network_protocol_or_remote_call'
    elif '.audio.' in name:
        purpose = 'audio_playback_or_device'
    elif '.awt.' in name or 'createCanvas(' in text:
        purpose = 'window_embedding_or_awt'
    elif '.gpuDrivenRendering.' in name:
        purpose = 'gpu_feature_and_workload'
    elif '.app.' in name:
        purpose = 'application_or_state_lifecycle'
    elif 'System.exit(0)' in text or 'System.exit(1)' in text or 'AssertionError(' in text:
        purpose = 'explicit_self_verifier_requires_original_main'
    elif 'extends SimpleApplication' in text or 'simpleInitApp(' in text:
        purpose = 'scene_feature_requires_individual_review'
    else:
        purpose = 'special_entry_requires_individual_review'
    row = {'purpose_routing_hint': purpose, 'functional_pass': None}
    prior = progress['latest'].get(name)
    if prior:
        result = prior['result']
        row['finite_constructor_opengl_completed'] = result['opengl']['smoke_pass']
        row['finite_constructor_vulkan_completed'] = result['vulkan']['smoke_pass']
        row['prior_capture_comparison'] = result.get('classification', 'retest_no_classification')
        row['evidence_directory'] = prior['directory']
        if not result['opengl']['smoke_pass'] or not result['vulkan']['smoke_pass']:
            row['opengl_errors'] = errors(prior['directory'], name, 'opengl')
            row['vulkan_errors'] = errors(prior['directory'], name, 'vulkan')
    if name in progress.get('original_window_main_attempts', {}):
        row['original_main_context_evidence'] = progress['original_window_main_attempts'][name]
    rows[name] = row

report = {'scope': 'Source routing and prior evidence, not completed functional acceptance.',
          'rule': 'No blanket screenshot gate; verify each example intended behavior.',
          'entries': rows,
          'routing_counts': dict(collections.Counter(r['purpose_routing_hint'] for r in rows.values()))}
out = root / 'docs/validation/2026-12-12-example-function-audit.json'
out.write_text(json.dumps(report, indent=2), encoding='utf-8')
for name, row in rows.items():
    if row.get('finite_constructor_opengl_completed') is False and row.get('finite_constructor_vulkan_completed') is False:
        print(name)
        print('  GL', ' / '.join(row.get('opengl_errors', []))[:230])
        print('  VK', ' / '.join(row.get('vulkan_errors', []))[:230])
print('Routing hints:', report['routing_counts'])
