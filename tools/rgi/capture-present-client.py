"""Windows-only diagnostic: capture this test process's own window client DC.

No desktop bounding-box capture, SDK launch or engine JNI dependency. The fixture
pauses at a stable already-presented frame. Raw output has bottom-origin RGBA8,
matching GL front readback; GDI's undefined alpha is normalized to255. Failure or
uniform output is recorded, never treated as a visible-render pass.
"""
from pathlib import Path
import ctypes as c
from ctypes import wintypes as w
import hashlib
import json
import sys
import time

pid = int(sys.argv[1])
output = Path(sys.argv[2])
result = {'pid': pid, 'complete': False, 'scope': 'Own visible window client DC, RGB comparison; alpha normalized.'}
try:
    deadline = time.monotonic() + 60
    while not (output / 'capture-ready').exists():
        if time.monotonic() > deadline:
            raise TimeoutError('Fixture did not reach capture boundary')
        time.sleep(0.02)
    user = c.WinDLL('user32', use_last_error=True)
    gdi = c.WinDLL('gdi32', use_last_error=True)
    user.SetProcessDpiAwarenessContext.argtypes = [c.c_void_p]
    user.SetProcessDpiAwarenessContext(c.c_void_p(-4))
    enum_type = c.WINFUNCTYPE(w.BOOL, w.HWND, w.LPARAM)
    user.EnumWindows.argtypes = [enum_type, w.LPARAM]
    user.GetWindowThreadProcessId.argtypes = [w.HWND, c.POINTER(w.DWORD)]
    user.IsWindowVisible.argtypes = [w.HWND]
    user.IsIconic.argtypes = [w.HWND]
    user.GetClientRect.argtypes = [w.HWND, c.POINTER(w.RECT)]
    user.GetDC.argtypes = [w.HWND]
    user.GetDC.restype = w.HDC
    user.ReleaseDC.argtypes = [w.HWND, w.HDC]
    windows = []

    @enum_type
    def visit(handle, unused):
        owner = w.DWORD()
        user.GetWindowThreadProcessId(handle, c.byref(owner))
        if owner.value == pid and user.IsWindowVisible(handle) and not user.IsIconic(handle):
            rectangle = w.RECT()
            user.GetClientRect(handle, c.byref(rectangle))
            if rectangle.right > 100 and rectangle.bottom > 100:
                windows.append((handle, rectangle.right, rectangle.bottom))
        return True

    user.EnumWindows(visit, 0)
    if len(windows) != 1:
        raise RuntimeError('Expected one visible test client window: ' + str(len(windows)))
    handle, width, height = windows[0]

    class Header(c.Structure):
        _fields_ = [('size', w.DWORD), ('width', w.LONG), ('height', w.LONG),
                    ('planes', w.WORD), ('bits', w.WORD), ('compression', w.DWORD),
                    ('imageSize', w.DWORD), ('xPels', w.LONG), ('yPels', w.LONG),
                    ('used', w.DWORD), ('important', w.DWORD)]

    class BitmapInfo(c.Structure):
        _fields_ = [('header', Header), ('colors', w.DWORD * 3)]

    gdi.CreateCompatibleDC.argtypes = [w.HDC]
    gdi.CreateCompatibleDC.restype = w.HDC
    gdi.CreateDIBSection.argtypes = [w.HDC, c.POINTER(BitmapInfo), w.UINT,
                                   c.POINTER(c.c_void_p), w.HANDLE, w.DWORD]
    gdi.CreateDIBSection.restype = w.HBITMAP
    gdi.SelectObject.argtypes = [w.HDC, w.HGDIOBJ]
    gdi.SelectObject.restype = w.HGDIOBJ
    gdi.BitBlt.argtypes = [w.HDC, c.c_int, c.c_int, c.c_int, c.c_int,
                          w.HDC, c.c_int, c.c_int, w.DWORD]
    gdi.DeleteObject.argtypes = [w.HGDIOBJ]
    gdi.DeleteDC.argtypes = [w.HDC]
    source = user.GetDC(handle)
    memory = None
    bitmap = None
    previous = None
    try:
        if not source:
            raise c.WinError(c.get_last_error())
        memory = gdi.CreateCompatibleDC(source)
        info = BitmapInfo()
        info.header = Header(c.sizeof(Header), width, height, 1, 32, 0, width * height * 4, 0, 0, 0, 0)
        pixels = c.c_void_p()
        bitmap = gdi.CreateDIBSection(source, c.byref(info), 0, c.byref(pixels), None, 0)
        if not memory or not bitmap or not pixels.value:
            raise c.WinError(c.get_last_error())
        previous = gdi.SelectObject(memory, bitmap)
        if not gdi.BitBlt(memory, 0, 0, width, height, source, 0, 0, 0x40CC0020):
            raise c.WinError(c.get_last_error())
        gdi.GdiFlush()
        bgra = c.string_at(pixels, width * height * 4)
        rgba = bytearray(len(bgra))
        rgba[0::4] = bgra[2::4]
        rgba[1::4] = bgra[1::4]
        rgba[2::4] = bgra[0::4]
        rgba[3::4] = b'\xff' * (width * height)
        if not any(rgba[i:i + 3] != rgba[0:3] for i in range(4, len(rgba), 4)):
            raise AssertionError('Client capture is uniform; native window visibility is unverified')
        (output / 'window-client.rgba').write_bytes(rgba)
        result.update({'complete': True, 'width': width, 'height': height,
                       'sha256': hashlib.sha256(rgba).hexdigest()})
    finally:
        if previous:
            gdi.SelectObject(memory, previous)
        if bitmap:
            gdi.DeleteObject(bitmap)
        if memory:
            gdi.DeleteDC(memory)
        if source:
            user.ReleaseDC(handle, source)
except Exception as failure:
    result['failure'] = repr(failure)
finally:
    (output / 'client-capture.json').write_text(json.dumps(result, indent=2))
    (output / 'capture-done').write_text('done')
