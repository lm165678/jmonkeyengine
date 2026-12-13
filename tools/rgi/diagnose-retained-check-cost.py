"""Isolated retained-cache validation cost experiment; never changes engine sources.

Run from the engine root with the already validated build available:
  python tools/rgi/diagnose-retained-check-cost.py prepare
  python tools/rgi/diagnose-retained-check-cost.py run
  python tools/rgi/diagnose-retained-check-cost.py summarize

第一步：复制当前缓存实现到 build 目录，编译独立诊断 overlay。
第二步：用同一 overlay 交错运行 GL、保留检查的 VK、跳过检查的 VK。
第三步：比较预热后的吞吐和计时结束后的连续相机捕获，保存失败结果。

The unsafe bypass starts after 4000 completed frames; 8000 frames warm up before
10000 measured frames. It skips retained material/parameter/layout comparisons,
vertex snapshots and cached texture identity/sampler validation. It preserves
record selection keys, live shadow/GI binding updates, automatic uniforms,
parameter packing/uploads, GPU readiness/lifetime/barriers and actual draws.
It is not a production feature or permission to remove validity tracking.
The earlier 17.3% inclusive replay samples were not 17.3% validation time.
"""

import argparse
import csv
import difflib
import hashlib
import json
import os
from pathlib import Path
import runpy
import statistics
import subprocess


ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / 'build/rgi-retained-check-bypass'
REFERENCE = ROOT / 'build/rgi-viewport-restored'
JAVA = Path.home() / '.gradle/jdks/eclipse_adoptium-25-amd64-windows.2/bin'
PACKAGE = 'jme3-vulkan/src/main/java/com/jme3/renderer/vulkan/'
SOURCES = [PACKAGE + name + '.java' for name in (
    'VulkanLegacyAdapter', 'VulkanRetainedMaterial',
    'VulkanSampledState', 'VulkanVertexSnapshot')]
SOURCES.append('tools/rgi/RgiSceneBenchmark.java')


def replace_once(text, before, after):
    if text.count(before) != 1:
        raise RuntimeError('Source anchor is ambiguous or missing: ' + before[:100])
    return text.replace(before, after, 1)


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def prepare():
    (OUT / 'sources').mkdir(parents=True, exist_ok=True)
    (OUT / 'classes').mkdir(exist_ok=True)
    original = {name: (ROOT / name).read_text(encoding='utf-8-sig') for name in SOURCES}
    changed = dict(original)
    name = PACKAGE + 'VulkanLegacyAdapter.java'
    text = changed[name]
    start = text.index('        // All records must validate before the first draw:')
    end = text.index('        if (sequence.bindGiSpecular)', start)
    block = text[start:end]
    text = text[:start] + ('        if (!VulkanCacheCheckExperiment.skip()) {\n'
                           + ''.join('    ' + line + '\n' for line in block.splitlines())
                           + '        }\n') + text[end:]
    before = '''                Image image = draw.sampledSources[i] == null ? null : draw.sampledSources[i].getImage();
                ImportedTexture imported = textures.get(image);
                if ((image != null && (imported == null || imported.handle != handle))
                        || !device.isSampledTextureReady(handle, true)) {
                    return false;
                }'''
    after = '''                if (!VulkanCacheCheckExperiment.skip()) {
                    Image image = draw.sampledSources[i] == null ? null : draw.sampledSources[i].getImage();
                    ImportedTexture imported = textures.get(image);
                    if (image != null && (imported == null || imported.handle != handle)) {
                        return false;
                    }
                }
                if (!device.isSampledTextureReady(handle, true)) {
                    return false;
                }'''
    text = replace_once(text, before, after)
    text = replace_once(text, '    private boolean currentRetainedTextures(PreparedDraw draw) {',
                        '''    private boolean currentRetainedTextures(PreparedDraw draw) {
        if (VulkanCacheCheckExperiment.skip()) {
            return true;
        }''')
    text = replace_once(text, '        preparedFrame++;',
                        '        preparedFrame++;\n        VulkanCacheCheckExperiment.completedFrame();')
    changed[name] = text

    name = PACKAGE + 'VulkanRetainedMaterial.java'
    before = '    private boolean matches(Geometry geometry, RenderManager manager, boolean reboundInputs) {'
    changed[name] = replace_once(changed[name], before, before + '''
        if (VulkanCacheCheckExperiment.skip()) {
            // Keep selection keys so a cached shadow/material variant is not confused.
            return geometry.getMaterial() == material
                    && material.getActiveTechnique() == technique
                    && manager.getForcedRenderState() == forced;
        }''')
    name = PACKAGE + 'VulkanSampledState.java'
    changed[name] = replace_once(changed[name], '    boolean matches() {', '''    boolean matches() {
        if (VulkanCacheCheckExperiment.skip()) {
            return true;
        }''')
    name = PACKAGE + 'VulkanVertexSnapshot.java'
    before = '''    boolean matches(VertexBuffer[] attributes, VertexBuffer[] instances,
            VertexBuffer interleaved, VertexBuffer indices) {'''
    changed[name] = replace_once(changed[name], before, before + '''
        if (VulkanCacheCheckExperiment.skip()) {
            return !closed;
        }''')

    name = 'tools/rgi/RgiSceneBenchmark.java'
    before = '        if (frame != WARMUP + SAMPLES + 33) {'
    changed[name] = replace_once(changed[name], before, '''        // Diagnostic captures run after the timed interval, on eight moving frames.
        if (frame > WARMUP + SAMPLES && frame <= WARMUP + SAMPLES + 29
                && (frame - WARMUP - SAMPLES - 1) % 4 == 0) {
            try {
                var checkPixels = BufferUtils.createByteBuffer(cam.getWidth() * cam.getHeight() * 4);
                renderer.readFrameBufferWithFormat(null, checkPixels, Image.Format.RGBA8);
                byte[] checkBytes = new byte[checkPixels.capacity()];
                checkPixels.clear();
                checkPixels.get(checkBytes);
                Files.write(Path.of(output + "-check-" + (frame - WARMUP - SAMPLES) + ".rgba"), checkBytes);
            } catch (java.io.IOException failure) {
                throw new IllegalStateException("Diagnostic capture failed", failure);
            }
        }
''' + before)

    compiled = []
    patches = []
    for name in SOURCES:
        dest = OUT / 'sources' / Path(name).name
        dest.write_text(changed[name], encoding='utf-8')
        compiled.append(dest)
        patches.extend(difflib.unified_diff(original[name].splitlines(True),
                       changed[name].splitlines(True), fromfile=name, tofile=str(dest)))
    (OUT / 'diagnostic.patch').write_text(''.join(patches), encoding='utf-8')
    helper = OUT / 'sources/VulkanCacheCheckExperiment.java'
    helper.write_text('''package com.jme3.renderer.vulkan;

/** Unsafe owner-thread diagnostic, compiled only into the isolated build overlay. */
final class VulkanCacheCheckExperiment {
    private static final boolean ENABLED = Boolean.getBoolean("rgi.skipRetainedChecks");
    private static boolean active;
    private static int completed;

    static boolean skip() {
        return ENABLED && active;
    }

    static void completedFrame() {
        if (ENABLED && !active && ++completed == 4000) {
            active = true;
            System.out.println("UNSAFE_CACHE_CHECK_BYPASS activeAfterFrames=" + completed);
        }
    }
}
''', encoding='utf-8')
    compiled.append(helper)
    main = (REFERENCE / 'vulkan-main.args').read_text().splitlines()
    cp = main[main.index('-cp') + 1].strip('"')
    args = ['--release', '17', '-encoding', 'UTF-8', '-cp', '"' + cp + '"',
            '-d', '"' + (OUT / 'classes').as_posix() + '"']
    args += ['"' + p.as_posix() + '"' for p in compiled]
    (OUT / 'compile.args').write_text('\n'.join(args) + '\n')
    result = subprocess.run([str(JAVA / 'javac.exe'), '@' + str(OUT / 'compile.args')],
                            capture_output=True)
    (OUT / 'compile.stdout').write_bytes(result.stdout)
    (OUT / 'compile.stderr').write_bytes(result.stderr)
    if result.returncode:
        raise RuntimeError('Diagnostic compile failed: see ' + str(OUT / 'compile.stderr'))
    for backend in ('opengl', 'vulkan'):
        lines = (REFERENCE / (backend + '-main.args')).read_text().splitlines()
        at = lines.index('-cp') + 1
        lines[at] = '"' + (OUT / 'classes').as_posix() + ';' + lines[at].lstrip('"')
        (OUT / (backend + '-main.args')).write_text('\n'.join(lines) + '\n')
    (OUT / 'source-hashes.json').write_text(json.dumps({p: digest(ROOT / p) for p in SOURCES}, indent=2))
    print('Isolated compile passed; engine sources unchanged.', flush=True)


def check_sources():
    for name, expected in json.loads((OUT / 'source-hashes.json').read_text()).items():
        if digest(ROOT / name) != expected:
            raise RuntimeError('Production source changed during experiment: ' + name)


def run(suffix=''):
    check_sources()
    native = runpy.run_path(str(ROOT / 'build/native_in_process.py'))['run_native']
    os.environ['RGI_NATIVE_TIMEOUT_SECONDS'] = '180'
    schedule = [('opengl', 'reference', 'a'), ('vulkan', 'baseline', 'a'),
                ('vulkan', 'skip', 'a'), ('vulkan', 'skip', 'b'),
                ('vulkan', 'baseline', 'b'), ('opengl', 'reference', 'b')]
    completed = []
    for backend, variant, repeat in schedule:
        label = backend + '-' + variant + '-' + repeat + suffix
        source = ROOT / 'build/rgi-parameter-slot-affinity-ab' / (
            backend + '-' + ('reference-a' if backend == 'opengl' else 'baseline-a') + '.args')
        args = [x for x in source.read_text().splitlines()
                if not x.startswith(('-Doutput=', '-DmeasurementId='))]
        args += ['-Drgi.skipRetainedChecks=' + str(variant == 'skip').lower(),
                 '-Doutput=' + (OUT / label).as_posix(), '-DmeasurementId=' + label]
        argfile = OUT / (label + '.args')
        argfile.write_text('\n'.join(args) + '\n')
        result = native([str(OUT / (backend + '-main.args')), str(OUT / label), str(argfile)])
        entry = dict(label=label, backend=backend, variant=variant, repeat=repeat, code=result.returncode)
        completed.append(entry)
        (OUT / ('completed' + suffix + '.json')).write_text(json.dumps(completed, indent=2))
        if result.returncode:
            raise RuntimeError('Run failed; logs retained: ' + label)
        log = (OUT / (label + '.out.log')).read_text(errors='replace')
        if ('UNSAFE_CACHE_CHECK_BYPASS activeAfterFrames=4000' in log) != (variant == 'skip'):
            raise RuntimeError('Diagnostic activation mismatch: ' + label)
        if variant == 'skip':
            reference = 'vulkan-baseline-a' + suffix
            for image_suffix in ['.rgba'] + ['-check-' + str(i) + '.rgba' for i in range(1, 30, 4)]:
                if (OUT / (label + image_suffix)).read_bytes() != (OUT / (reference + image_suffix)).read_bytes():
                    entry['imageMismatch'] = image_suffix
                    (OUT / ('completed' + suffix + '.json')).write_text(json.dumps(completed, indent=2))
                    raise RuntimeError('Bypass altered pixels; not a valid speedup: ' + label + image_suffix)
            print('EXACT bypass vs ordinary Vulkan: 9 moving-camera captures', flush=True)
    check_sources()


def image_diff(left, right):
    a, b = left.read_bytes(), right.read_bytes()
    if len(a) != len(b):
        raise RuntimeError('Image sizes differ')
    delta = [abs(x - y) for x, y in zip(a, b)]
    return dict(differingPixels=sum(any(delta[i:i+4]) for i in range(0, len(delta), 4)),
                maxChannelError=max(delta), differingBytes=sum(d != 0 for d in delta))


def summarize(suffix=''):
    runs = json.loads((OUT / ('completed' + suffix + '.json')).read_text())
    if len(runs) != 6 or any(r['code'] != 0 or 'imageMismatch' in r for r in runs):
        raise RuntimeError('Incomplete or failed comparison; do not report accepted throughput')
    grouped = {}
    for run in runs:
        run['metrics'] = {}
        log_lines = (OUT / (run['label'] + '.out.log')).read_text(errors='replace').splitlines()
        run['workload'] = [line for line in log_lines
                           if line.startswith(('WORKLOAD ', 'SHADOW_BATCH ', 'GPU_SCENE '))]
        for stage in ('frame', 'cpu-submit', 'platform-gap'):
            with (OUT / (run['label'] + '-' + stage + '.csv')).open() as stream:
                values = sorted(float(row[-1]) for row in list(csv.reader(stream))[1:])
            run['metrics'][stage] = dict(mean_ms=statistics.mean(values),
                median_ms=statistics.median(values), p95_ms=values[int(.95 * (len(values)-1))],
                p99_ms=values[int(.99 * (len(values)-1))])
        grouped.setdefault(run['variant'], []).append(run['metrics']['frame']['mean_ms'])
    summary = {k: dict(fps=1000/statistics.mean(v), frame_ms=statistics.mean(v)) for k, v in grouped.items()}
    for key, times in grouped.items():
        summary[key]['individual_fps'] = [1000 / value for value in times]
    comparisons = dict(
        skipped_vs_normal_ms=summary['baseline']['frame_ms']-summary['skip']['frame_ms'],
        skipped_vs_normal_fps=summary['skip']['fps']-summary['baseline']['fps'],
        skipped_vs_gl_fps=summary['skip']['fps']-summary['reference']['fps'],
        gl_control_spread_fps=max(summary['reference']['individual_fps'])-min(summary['reference']['individual_fps']))
    captures = {}
    for image_suffix in ['.rgba'] + ['-check-' + str(i) + '.rgba' for i in range(1, 30, 4)]:
        def image_path(label):
            return OUT / (label + suffix + image_suffix)
        captures[image_suffix] = {
            'vkSkipVsBaseline': image_diff(image_path('vulkan-skip-a'), image_path('vulkan-baseline-a')),
            'vkSkipRepeatVsBaseline': image_diff(image_path('vulkan-skip-b'), image_path('vulkan-baseline-a')),
            'vkBaselineRepeat': image_diff(image_path('vulkan-baseline-b'), image_path('vulkan-baseline-a')),
            'glReferenceRepeat': image_diff(image_path('opengl-reference-b'), image_path('opengl-reference-a')),
            'vkBaselineVsGL': image_diff(image_path('vulkan-baseline-a'), image_path('opengl-reference-a'))}
    unchanged = all(comparisons[name]['differingBytes'] == 0 for comparisons in captures.values()
                    for name in ('vkSkipVsBaseline', 'vkSkipRepeatVsBaseline', 'vkBaselineRepeat', 'glReferenceRepeat'))
    report = dict(summary=summary, comparison=comparisons, runs=runs, captures=captures, unchangedCaptures=unchanged,
        sourceHashes=json.loads((OUT / 'source-hashes.json').read_text()),
        diagnosticPatchSha256=digest(OUT / 'diagnostic.patch'), notes=[
        'Scene6 Forward moving amplitude0.125;640x360 offscreen;8000warmup/10000sample;gpuTiming=false.',
        'Both backends RGIBypass=true. VK uses2workers;parallelPasses/reusePassCommands/reusePassDispatch/submitOnWorker=true.',
        'Combined bypass includes material parameter validation. Activated after4000completed frames, before measured interval.',
        'Only isolated build copies changed. Real camera/GI/shadow updates, packing/uploads, draw counts and GPU lifecycle kept.',
        'This bypass assumes stable cache dependencies; not safe for general material/resource edits and not a production feature.',
        '9images per process captured after timing. Known GL/VK differences remain; require zero new difference against ordinary VK.',
        'FPS derived from total measured frame time, not reciprocal median. No GPU-duration or window-presentation claim.'
    ])
    (OUT / ('results' + suffix + '.json')).write_text(json.dumps(report, indent=2))
    (ROOT / ('docs/validation/2026-12-07-retained-check-bypass' + suffix + '.json')).write_text(json.dumps(report, indent=2) + '\n')
    check_sources()
    print(json.dumps(summary, indent=2))
    print(json.dumps(comparisons, indent=2))
    if not unchanged:
        raise RuntimeError('Capture differences were recorded; throughput alone does not establish a valid speedup')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=('prepare', 'run', 'summarize'))
    parser.add_argument('--round', type=int, default=1, help='Separate repeated run artifacts; reuse compiled overlay')
    args = parser.parse_args()
    if args.round < 1:
        parser.error('--round must be positive')
    os.chdir(ROOT)
    if args.action == 'prepare':
        prepare()
    else:
        suffix = '' if args.round == 1 else '-r' + str(args.round)
        {'run': run, 'summarize': summarize}[args.action](suffix)
