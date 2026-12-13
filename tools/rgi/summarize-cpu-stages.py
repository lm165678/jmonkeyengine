"""Compare exclusive method timers from RgiCpuStageAgent; diagnostic, never FPS acceptance.

Usage: python tools/rgi/summarize-cpu-stages.py <opengl-output-prefix> <vulkan-output-prefix>
The engine places some equivalent work in different API methods. Group binding
preparation together and retain full per-method reports for further inspection.
"""
import collections
import csv
import pathlib
import statistics
import sys


def group(method):
    name = method.rsplit('.', 1)[-1]
    if method in ('TOTAL', 'UNATTRIBUTED'):
        return method
    if any(item in name for item in ('Profiling', 'TaskResult')) or 'Query' in name or 'Timestamp' in name:
        return 'GPU timer diagnostic'
    if name in ('vkQueueSubmit', 'vkWaitForFences', 'vkGetFenceStatus', 'submit', 'await',
                'RGISubmitResourceCommands', 'RGIWaitResourceCommands',
                'glFlush', 'glFinish', 'glClientWaitSync', 'glWaitSync'):
        return 'Queue submission / completion'
    if '.VK10.' in method or '.renderer.lwjgl.LwjglGL' in method:
        return 'Native graphics API'
    if name in ('importShaderBindings', 'RGILegacyShaderBindings', 'createShaderBindings', 'createImportedShaderBindings',
                'initializeShaderBindings', 'RGISetTexture',
                'RGISetShader', 'updateShaderUniforms'):
        return 'Parameters / resource binding preparation'
    if '.VulkanParameterStaging.' in method or '.VulkanParameterLayout.' in method or '.VulkanResourceRegistry.add' in method:
        return 'Parameters / resource binding preparation'
    if '.VulkanResourceRegistry.remove' in method:
        return 'Resource retirement'
    if name in ('RGIPostFrame', 'poll', 'retireImportedResources', 'collectCompletedResources',
                'RGIDestroyResource', 'freeBindings', 'freeHandle', 'releaseAfterCurrentCommands'):
        return 'Resource retirement'
    if name in ('RGILegacyBuffer', 'RGIUpdateBufferResource', 'RGISetFrameBuffer', 'RGIResourceBarrier'):
        return 'Buffers / render targets / barriers'
    return 'Pipeline / vertex / draw preparation'


def read(prefix):
    with open(str(prefix) + '-cpu-stages.csv', newline='', encoding='utf-8-sig') as source:
        methods = list(csv.DictReader(source))
    result = collections.defaultdict(lambda: [0.0, 0.0])
    for row in methods:
        key = group(row['method'])
        result[key][0] += float(row['cpu_exclusive_mean_ms'])
        result[key][1] += float(row['platform_exclusive_mean_ms'])
    for phase in range(2):
        summed = sum(value[phase] for key, value in result.items() if key != 'TOTAL')
        assert abs(summed - result['TOTAL'][phase]) < 0.00001, (prefix, phase, summed, result['TOTAL'])
    with open(str(prefix) + '-cpu-stage-frames.csv', newline='', encoding='utf-8-sig') as source:
        frames = list(csv.DictReader(source))
    first = int(frames[0]['frame'])
    period = int(frames[1]['frame']) - first
    with open(str(prefix) + '-cpu-submit.csv', newline='', encoding='utf-8-sig') as source:
        whole = list(csv.DictReader(source))
    # Current fixture uses warmup divisible by period and samples its first frame.
    timed = [float(row['milliseconds']) for row in whole if int(row['sample_ordinal']) % period == 0]
    untimed = [float(row['milliseconds']) for row in whole if int(row['sample_ordinal']) % period != 0]
    print(prefix.name, 'sampled_frames', len(frames), 'period', period,
          'timed_mean_ms', round(statistics.mean(timed), 6),
          'untimed_mean_ms', round(statistics.mean(untimed), 6) if untimed else None)
    print('Instrumentation is present in both groups; their difference is an overhead diagnostic, not a correction formula.')
    return result


gl, vk = [read(pathlib.Path(item)) for item in sys.argv[1:3]]
print('category,GL_cpu_ms,VK_cpu_ms,delta_cpu_ms,GL_platform_ms,VK_platform_ms')
for key in sorted(set(gl) | set(vk)):
    print(','.join([key] + [f'{value:.6f}' for value in (
        gl[key][0], vk[key][0], vk[key][0] - gl[key][0], gl[key][1], vk[key][1])]))
