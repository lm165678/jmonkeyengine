"""Smoke-test the manual FSR3 provider in its own CPU-only process on a target host."""
import argparse
import ctypes as c
from pathlib import Path

class Versions(c.Structure):
    _fields_ = [
        ('type', c.c_uint64), ('next', c.c_void_p), ('createType', c.c_uint64),
        ('device', c.c_void_p), ('count', c.POINTER(c.c_uint64)),
        ('ids', c.POINTER(c.c_uint64)), ('names', c.POINTER(c.c_char_p)),
    ]


def check(label, result, expected):
    if result != expected:
        raise RuntimeError(f'{label}: expected {expected!r}, got {result!r}')


def smoke_test(path):
    library = c.CDLL(str(path.resolve()))
    for entry in ('ffxCreateContext', 'ffxDestroyContext', 'ffxDispatch', 'ffxConfigure'):
        getattr(library, entry)

    library.ffxQuery.argtypes = [c.c_void_p, c.POINTER(Versions)]
    library.ffxQuery.restype = c.c_uint32
    count = c.c_uint64(1)
    ids = c.c_uint64(0)
    name = c.c_char_p()
    query = Versions(4, None, 0x20001, None, c.pointer(count), c.pointer(ids), c.pointer(name))
    check('ffxQuery', library.ffxQuery(None, c.byref(query)), 0)
    check('provider count', count.value, 1)
    check('Frame Interpolation provider', name.value, b'1.1.3')
    check('version', ids.value, 0xF600000000401003)
    query.createType = 0x10001
    check('unsupported ffxQuery', library.ffxQuery(None, c.byref(query)), 0)
    check('upscaler count', count.value, 0)

    # Never call Vulkan in this process. Probe the write-once dispatch table with
    # stable addresses in place of function pointers, then exit without reuse.
    initialize = library.jmeFsr3SetVulkan
    initialize.argtypes = [c.POINTER(c.c_void_p)]
    initialize.restype = c.c_int
    table = (c.c_void_p * 8)()
    check('null table', initialize(None), 1)
    check('empty table', initialize(table), 1)
    for i in range(8):
        table[i] = c.addressof(table) + i * c.sizeof(c.c_void_p)
    check('first initialization', initialize(table), 0)
    check('same table', initialize(table), 0)
    table[6] = table[7]
    check('different table', initialize(table), 2)
    table[6] = c.addressof(table) + 6 * c.sizeof(c.c_void_p)
    check('original table retained', initialize(table), 0)
    print(f'{path.name}: FSR3 Frame Interpolation 1.1.3 provider and loader table passed')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('library', type=Path)
    smoke_test(parser.parse_args().library)
