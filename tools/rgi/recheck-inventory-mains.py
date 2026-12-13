"""Recheck selected self-verifying examples on both backends, preserving main().

Run from the engine root with a JSON file containing java_bin, classpath and
vm_arguments as in run-example-smoke.py, followed by a fresh output directory.
Optionally append exact example short names from CHECKS to select a subset.
For TestManagedShadowFiltering append :plane, :software or :hardware.
The supplied absolute classpath must contain built example classes and assets.
Each JVM runs in an isolated directory. No SDK build, editor or GUI is launched.
The RGI resource example has its own --vulkan device selector.
"""
import hashlib
import json
from pathlib import Path
import subprocess
import sys


CHECKS = {
    'asset.TestGeneratedTextureMapping': 'GENERATED_TEXTURE_MAPPING_PASS',
    'renderer.TestAlphaToCoverage': 'ALPHA_TO_COVERAGE_PASS',
    'renderer.TestRGIResources': 'RGI_RESOURCE_CONTRACT_OK',
    'renderpath.TestPbrDeferredParity': 'PBR_DEFERRED_PARITY_PASS',
    'post.TestFsr2Backend': 'FSR2_BACKEND_GPU_PASS',
    'post.TestUpscaling': 'UPSCALING_GPU_PASS',
    'post.TestSrgbPresentation': 'SRGB_PRESENTATION_GPU_PASS',
    'light.TestAutomaticSceneServices': 'AUTOMATIC_SCENE_SERVICES_PASS',
    'light.TestDirectionalProbeLightmap': 'DIRECTIONAL_PROBE_LIGHTMAP_PASS ',
    'light.TestGiAdaptiveProbes': 'GI_ADAPTIVE_PASS',
    'light.TestGiBrickStreaming': 'GI_BRICK_STREAMING_PASS',
    'light.TestGiEnvironmentSpecular': 'GI_ENVIRONMENT_SPECULAR_PASS',
    'light.TestGiPagedStreaming': 'GI_PAGED_STREAMING_PASS',
    'light.TestGiProbeCellContinuity': 'GI_CELL_CONTINUITY_PASS',
    'light.TestGiProbeShadows': 'GI SHADOW SMOKE PASS',
    'light.TestGiProbeRegions': 'GI REGIONS ',
    'light.TestGiVisibilityFiltering': 'GI_VISIBILITY_PASS',
    'light.TestGiMultipleBounces': 'GI_MULTIPLE_BOUNCES_PASS',
    'light.TestSkinTransmission': 'SKIN_TRANSMISSION_PASS',
    'light.TestTiledDeferred': 'TILED_SMOKE_PASS',
    'light.TestGiProbeInterpolation': 'GI_INTERPOLATION_PASS',
    'light.TestManagedShadows': 'MANAGED SHADOW SMOKE PASS',
    'light.TestManagedShadowFiltering': 'SHARED SHADOW FILTER PASS',
    'light.TestManagedShadowFiltering:plane': 'SHARED SHADOW FILTER PASS legacy=false hardware=false plane=true',
    'light.TestManagedShadowFiltering:software': 'SHARED SHADOW FILTER PASS legacy=true hardware=false plane=false',
    'light.TestManagedShadowFiltering:hardware': 'SHARED SHADOW FILTER PASS legacy=true hardware=true plane=false',
    'light.TestSkyLight': 'SKY_LIGHT_PASS',
    'light.TestSkyVolumeComposition': 'SKY_VOLUME_COMPOSITION_PASS',
    'light.TestBakedDirectLightmap': 'BAKED_DIRECT_LIGHTMAP_PASS',
    'terrain.TestTerrainMaterialParity': 'TERRAIN_MATERIAL_PARITY_PASS',
    'terrain.TestTerrainSurfaceFeatures': 'TERRAIN_SURFACE_FEATURES_PASS',
    'terrain.TestTerrainIndirectLighting': 'TERRAIN_INDIRECT_LIGHTING_PASS',
}


def run(command, folder, timeout):
    attempts = []
    for index in range(3):
        std = folder / f'stdout-{index}.log'
        err = folder / f'stderr-{index}.log'
        with std.open('wb') as stdout, err.open('wb') as stderr:
            try:
                rc = subprocess.run(command, cwd=folder, stdout=stdout, stderr=stderr,
                                    timeout=timeout, creationflags=subprocess.CREATE_NO_WINDOW).returncode
            except subprocess.TimeoutExpired:
                rc = 'timeout'
        attempts.append(rc)
        # A machine-level AV occasionally prevents the JVM from starting.
        # Do not retry after the JVM logged anything, even on a native crash.
        if rc not in (-1073741819, 3221225477) or std.stat().st_size or err.stat().st_size:
            break
    return attempts, std.read_text(errors='replace'), err.read_text(errors='replace')


def verify(config, out, names):
    if any(name not in CHECKS for name in names):
        raise SystemExit('Unknown self-verifying example')
    out.mkdir(parents=True, exist_ok=False)
    java = Path(config['java_bin'])
    sources = [Path('tools/rgi/RgiOriginalMain.java')]
    sources.extend(Path('jme3-examples/src/main/java/jme3test') / (name.replace('.', '/') + '.java')
                   for name in dict.fromkeys(n.partition(':')[0] for n in names))
    classes = out / 'classes'
    classes.mkdir()
    cp = config['classpath']
    compile_args = [str(java / 'javac.exe'), '--release', '17', '-encoding', 'UTF-8', '-cp', cp,
                    '-d', str(classes)] + [str(source.resolve()) for source in sources]
    compile_log = out / 'compile'
    compile_log.mkdir()
    attempts, _, _ = run(compile_args, compile_log, 120)
    if attempts[-1] != 0:
        raise SystemExit('Compilation failed. See ' + str(compile_log))
    report = {
        'scope': 'Paired application assertions on selected original offscreen mains only.',
        'source_sha256': {src.as_posix(): hashlib.sha256(src.read_bytes()).hexdigest() for src in sources},
        'examples': {},
        'complete': False
    }
    for name in names:
        case, _, variant = name.partition(':')
        full = 'jme3test.' + case
        pair = report['examples']['jme3test.' + name] = {}
        for api in ('opengl', 'vulkan'):
            folder = out / ('jme3test.' + name.replace(':', '-')) / api
            folder.mkdir(parents=True)
            command = [str(java / 'java.exe')] + config.get('vm_arguments', []) + [
                '-cp', str(classes) + ';' + cp, 'jme3tools.rgi.RgiOriginalMain', api, full]
            if name in ('post.TestSrgbPresentation', 'light.TestSkinTransmission', 'post.TestUpscaling',
                        'asset.TestGeneratedTextureMapping', 'renderer.TestAlphaToCoverage'):
                command.append('--verify')
            if name == 'light.TestTiledDeferred':
                command.append('--smoke')
            if variant:
                command.append('--' + variant)
            own_device = name == 'renderer.TestRGIResources' and api == 'vulkan'
            if own_device or api == 'vulkan' and name in ('post.TestFsr2Backend', 'post.TestUpscaling',
                                                         'renderer.TestAlphaToCoverage'):
                command.append('--vulkan')
            # Original mains can run hundreds of frames across distinct shader
            # permutations. The time limit used for a constructor smoke is too short.
            # The specular gain suite has a ten-minute watchdog of its own.
            minimum = 630 if name == 'light.TestGiEnvironmentSpecular' else 360
            attempts, stdout, stderr = run(command, folder, max(minimum, config.get('process_timeout_seconds', 0)))
            markers = [line for line in stdout.splitlines() if line.startswith('ORIGINAL_MAIN_CONTEXT')
                       or line.startswith(('FSR2_PROVIDER ', 'FSR2_STABILITY_PASS '))
                       or CHECKS[name] in line or 'RGI_LEGACY_MATERIAL_RESTORE_OK' in line]
            expected = 'VulkanOffscreenContext' if api == 'vulkan' else 'LwjglOffscreenBuffer'
            context_ok = own_device or any(expected in line for line in markers)
            target = CHECKS[name]
            if name == 'renderer.TestRGIResources':
                target += ' ' + api
                context_ok &= own_device or 'RGI_LEGACY_MATERIAL_RESTORE_OK' in stdout
            if name == 'light.TestGiProbeRegions':
                context_ok &= sum(line.startswith(target) and ' PASS ' in line for line in markers) == 16
            if name == 'light.TestDirectionalProbeLightmap':
                context_ok &= sum(line.startswith(target) for line in markers) == 4
            if name == 'post.TestFsr2Backend':
                provider = 'Fsr2VulkanBackend' if api == 'vulkan' else 'Fsr2OpenGLBackend'
                context_ok &= any(line.startswith('FSR2_PROVIDER ') and line.endswith(provider) for line in markers)
            ok = (attempts[-1] == 0 and target in stdout and context_ok
                  and 'ORIGINAL_MAIN_ERROR' not in stderr)
            pair[api] = {'passed': ok, 'exit': attempts[-1], 'attempts': attempts, 'markers': markers}
            (out / 'summary.json').write_text(json.dumps(report, indent=2))
            print(name, api, attempts, 'passed' if ok else 'unverified or failed', flush=True)
    report['complete'] = True
    (out / 'summary.json').write_text(json.dumps(report, indent=2))
    return all(r['passed'] for pair in report['examples'].values() for r in pair.values())


if __name__ == '__main__':
    settings = json.loads(Path(sys.argv[1]).read_text(encoding='utf-8-sig'))
    if not verify(settings, Path(sys.argv[2]).resolve(), sys.argv[3:] or list(CHECKS)):
        raise SystemExit(1)
