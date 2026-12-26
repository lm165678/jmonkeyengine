"""Cross-compile AMD FSR3 manual frame generation from FidelityFX SDK 1.1.4."""
import argparse
import concurrent.futures
from pathlib import Path
import shutil
import subprocess

HERE = Path(__file__).resolve().parent
SOURCES = [
    'ffx-api/src/ffx_api.cpp',
    'ffx-api/src/ffx_provider_framegeneration.cpp',
    'ffx-api/src/backends.cpp',
    'sdk/src/backends/vk/ffx_vk.cpp',
    'sdk/src/backends/shared/ffx_shader_blobs.cpp',
    'sdk/src/backends/shared/blob_accessors/ffx_frameinterpolation_shaderblobs.cpp',
    'sdk/src/backends/shared/blob_accessors/ffx_opticalflow_shaderblobs.cpp',
    'sdk/src/shared/ffx_assert.cpp',
    'sdk/src/shared/ffx_message.cpp',
    'sdk/src/shared/ffx_object_management.cpp',
    'sdk/src/shared/ffx_breadcrumbs_list.cpp',
    'sdk/src/components/frameinterpolation/ffx_frameinterpolation.cpp',
    'sdk/src/components/opticalflow/ffx_opticalflow.cpp',
]
INCLUDES = [
    'ffx-api/src', 'ffx-api/include', 'sdk/include', 'sdk/src/components',
    'sdk/src/shared', 'sdk/src/backends/shared', 'include',
]
DEFINES = ['FFX_BACKEND_VK', 'FFX_OF', 'FFX_FI', 'NDEBUG']


def prepare(sdk, includes, root):
    for name in ['vulkan', 'vk_video']:
        shutil.copytree(includes / name, root / 'include' / name, dirs_exist_ok=True)
    for name in ['ffx-api/src', 'ffx-api/include', 'sdk/include', 'sdk/src']:
        shutil.copytree(sdk / name, root / name, dirs_exist_ok=True,
                        ignore=shutil.ignore_patterns('shaders', 'dx12', 'FrameInterpolationSwapchain'))

    def replace(name, before, after):
        path = root / name
        source = path.read_text(encoding='utf-8')
        if source.count(before) != 1:
            raise RuntimeError(f'Unexpected FidelityFX 1.1.4 source: {name}')
        path.write_text(source.replace(before, after), encoding='utf-8')

    # wchar_t is 4 bytes on Linux and macOS, double the opaque SDK storage
    # to accommodate wide debug labels. Upstream static_assert checks bounds.
    replace('sdk/include/FidelityFX/host/ffx_types.h',
            'FFX_SDK_DEFAULT_CONTEXT_SIZE (1024 * 128)',
            'FFX_SDK_DEFAULT_CONTEXT_SIZE (1024 * 256)')
    replace('ffx-api/src/ffx_provider_framegeneration.cpp', '0000ui64', '0000ull')
    replace('sdk/src/shared/ffx_message.cpp', '#include <FidelityFX/host/ffx_message.h>',
            '#include <FidelityFX/host/ffx_message.h>\n#include <FidelityFX/host/ffx_util.h>')
    replace('ffx-api/include/ffx_api/ffx_api.h', '__declspec(dllexport)',
            '__attribute__((visibility("default")))')
    for header in ['ffx_provider.h', 'backends.h']:
        replace('ffx-api/src/' + header, 'FidelityFx/', 'FidelityFX/')


def build(args):
    compiler = shutil.which(args.zig)
    if not compiler:
        raise FileNotFoundError(f'Zig compiler not found: {args.zig}')
    compiler = Path(compiler).resolve()
    out = args.work.resolve()
    root = out / 'src'
    if args.source.resolve() == root or args.source.resolve() in root.parents:
        raise ValueError('Place the build directory outside the FidelityFX source tree.')
    prepare(args.source.resolve(), args.headers.resolve(), root)
    common = [compiler, 'c++', '-target', args.target, '-std=c++17', '-O2', '-fPIC',
              '-fvisibility=hidden', '-fvisibility-inlines-hidden', '-fno-rtti',
              '-Wno-switch', '-Wno-unused-value',
              '-include', HERE / 'portable.h', *['-D' + f for f in DEFINES],
              *['-I' + str(root / x) for x in INCLUDES], '-I' + str(args.shaders.resolve())]

    def compile_object(src):
        obj = out / (src.stem + '.o')
        cmd = common + ['-c', src, '-o', obj]
        run = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, cwd=out)
        (out / (src.stem + '.log')).write_bytes(run.stdout)
        if run.returncode:
            print(f'Failed: {src.stem}\n' + run.stdout.decode('utf-8', 'replace'), flush=True)
            return None
        return obj

    sources = [root / s for s in SOURCES] + [HERE / 'manual.cpp']
    with concurrent.futures.ThreadPoolExecutor(args.jobs) as pool:
        objects = list(pool.map(compile_object, sources))
    if None in objects:
        raise SystemExit(1)
    if '-linux-' in args.target:
        lib = out / 'libjme_fsr3_vk.so'
        options = ['-shared', '-Wl,-z,defs', '-Wl,--version-script=' + str(HERE / 'exports.map'),
                   '-Wl,-soname,' + lib.name]
    elif '-macos' in args.target:
        lib = out / 'libjme_fsr3_vk.dylib'
        options = ['-dynamiclib', '-Wl,-install_name,@rpath/' + lib.name]
    else:
        raise ValueError('Only Linux and macOS are supported.')
    subprocess.run([compiler, 'c++', '-target', args.target, '-O2', '-s', *options,
                    *objects, '-o', lib], check=True, cwd=out)
    print(lib)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('source', type=Path)
    parser.add_argument('headers', type=Path)
    parser.add_argument('shaders', type=Path)
    parser.add_argument('work', type=Path)
    parser.add_argument('--zig', default='zig')
    parser.add_argument('--target', default='x86_64-linux-gnu.2.28')
    parser.add_argument('--jobs', type=int, default=4)
    build(parser.parse_args())
