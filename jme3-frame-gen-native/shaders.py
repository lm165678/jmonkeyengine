"""Compile the official SDK 1.1.4 Vulkan shader permutations on Windows."""
import argparse
import hashlib
import subprocess
from pathlib import Path

TOOLS = {
    "FidelityFX_SC.exe": "75480f2245e7b2cac300b013fad1453d4b966e5bd52c69205a40537de05f02a9",
    "glslangValidator.exe": "8106440be591596425d7ef401e62b8e21ce778be7a4aa8d240d319b614691a8c",
}

# Matches sdk/include/FidelityFX/gpu/{frameinterpolation,opticalflow}/CMakeCompile*Shaders.txt.
OPTIONS = {
    "frameinterpolation": [
        "-DFFX_FRAMEINTERPOLATION_OPTION_UPSAMPLE_SAMPLERS_USE_DATA_HALF=0",
        "-DFFX_FRAMEINTERPOLATION_OPTION_ACCUMULATE_SAMPLERS_USE_DATA_HALF=0",
        "-DFFX_FRAMEINTERPOLATION_OPTION_REPROJECT_SAMPLERS_USE_DATA_HALF=1",
        "-DFFX_FRAMEINTERPOLATION_OPTION_POSTPROCESSLOCKSTATUS_SAMPLERS_USE_DATA_HALF=0",
        "-DFFX_FRAMEINTERPOLATION_OPTION_UPSAMPLE_USE_LANCZOS_TYPE=2",
        "-DFFX_FRAMEINTERPOLATION_OPTION_LOW_RES_MOTION_VECTORS={0,1}",
        "-DFFX_FRAMEINTERPOLATION_OPTION_JITTER_MOTION_VECTORS={0,1}",
        "-DFFX_FRAMEINTERPOLATION_OPTION_INVERTED_DEPTH={0,1}",
    ],
    "opticalflow": ["-DFFX_OPTICALFLOW_OPTION_HDR_COLOR_INPUT={0,1}"],
}


def compile_shaders(sdk, out):
    tools = sdk / 'tools/binary_store'
    for tool, digest in TOOLS.items():
        if hashlib.sha256((tools / tool).read_bytes()).hexdigest() != digest:
            raise RuntimeError(f'Unexpected SDK 1.1.4 tool: {tool}')
    compiler = tools / 'FidelityFX_SC.exe'
    gpu = sdk / 'include/FidelityFX/gpu'
    out.mkdir(parents=True, exist_ok=True)
    for effect, options in OPTIONS.items():
        src = sdk / 'src/backends/vk/shaders' / effect
        for shader in sorted(src.glob('*.glsl')):
            for suffix, half in [('', 0), ('_wave64', 0), ('_16bit', 1), ('_wave64_16bit', 1)]:
                name = shader.stem + suffix
                cmd = [compiler, '-reflection', '-deps=gcc', '-DFFX_GPU=1',
                       '-compiler=glslang', '-e', 'CS', '--target-env', 'vulkan1.2',
                       '-S', 'comp', '-Os', '-DFFX_GLSL=1', *options,
                       f'-name={name}', f'-DFFX_HALF={half}',
                       f'-I{gpu}', f'-I{gpu / effect}', f'-output={out}', shader]
                subprocess.run(cmd, check=True, cwd=out)
                if not (out / (name + '_permutations.h')).is_file():
                    raise RuntimeError(f'Shader compiler did not produce {name}')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('source', type=Path)
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    compile_shaders(args.source.resolve() / 'sdk', args.output.resolve())
