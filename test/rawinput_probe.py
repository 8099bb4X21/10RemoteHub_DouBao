"""Raw Input probe (read-only): log mouse / keyboard / consumer / system-control reports.

Why: decide how UR02's "air mouse" mode switch shows up on Windows.
It prints every WM_INPUT for those usage pages, with the device path, so we can
tell (a) whether the mode switch key emits anything, (b) whether the remote's
air-mouse motion and left click arrive as mouse reports on the same device.

Usage (PowerShell or cmd):
    "C:\\Program Files\\Python313\\python.exe" rawinput_probe.py 40 > rawinput.txt 2>&1

Then perform: OK (normal) -> mode switch -> move the remote -> OK (mouse) ->
Menu -> mode switch back -> OK. Press Ctrl+C or wait for the seconds to elapse.
No app changes, no input injection; it only observes.
"""

import ctypes
import ctypes.wintypes as wt
import sys
import time

user32 = ctypes.WinDLL("user32", use_last_error=True)

RIDEV_INPUTSINK = 0x00000100
RID_INPUT = 0x10000003
RIDI_DEVICENAME = 0x20000007
RIM_TYPEMOUSE = 0
RIM_TYPEKEYBOARD = 1
RIM_TYPEHID = 2
WM_INPUT = 0x00FF
HWND_MESSAGE = wt.HWND(-3)


class RAWINPUTDEVICE(ctypes.Structure):
    _fields_ = [
        ("usUsagePage", wt.USHORT),
        ("usUsage", wt.USHORT),
        ("dwFlags", wt.DWORD),
        ("hwndTarget", wt.HWND),
    ]


class RAWINPUTHEADER(ctypes.Structure):
    _fields_ = [
        ("dwType", wt.DWORD),
        ("dwSize", wt.DWORD),
        ("hDevice", wt.HANDLE),
        ("wParam", wt.WPARAM),
    ]


class RAWMOUSE(ctypes.Structure):
    _fields_ = [
        ("usFlags", wt.USHORT),
        ("ulButtons", wt.ULONG),
        ("ulRawButtons", wt.ULONG),
        ("lLastX", wt.LONG),
        ("lLastY", wt.LONG),
        ("ulExtraInformation", wt.ULONG),
    ]


class RAWKEYBOARD(ctypes.Structure):
    _fields_ = [
        ("MakeCode", wt.USHORT),
        ("Flags", wt.USHORT),
        ("Reserved", wt.USHORT),
        ("VKey", wt.USHORT),
        ("Message", wt.UINT),
        ("ExtraInformation", wt.ULONG),
    ]


class RAWHID(ctypes.Structure):
    _fields_ = [
        ("dwSizeHid", wt.DWORD),
        ("dwCount", wt.DWORD),
        ("bRawData", wt.BYTE * 1),
    ]


class RAWINPUTUNION(ctypes.Union):
    _fields_ = [("mouse", RAWMOUSE), ("keyboard", RAWKEYBOARD), ("hid", RAWHID)]


class RAWINPUT(ctypes.Structure):
    _fields_ = [("header", RAWINPUTHEADER), ("data", RAWINPUTUNION)]


WNDPROC = ctypes.WINFUNCTYPE(ctypes.c_ssize_t, wt.HWND, wt.UINT, wt.WPARAM, wt.LPARAM)
LRESULT = ctypes.c_ssize_t

class WNDCLASSW(ctypes.Structure):
    _fields_ = [
        ("style", wt.UINT),
        ("lpfnWndProc", WNDPROC),
        ("cbClsExtra", ctypes.c_int),
        ("cbWndExtra", ctypes.c_int),
        ("hInstance", wt.HINSTANCE),
        ("hIcon", wt.HICON),
        ("hCursor", wt.HANDLE),
        ("hbrBackground", wt.HBRUSH),
        ("lpszMenuName", wt.LPCWSTR),
        ("lpszClassName", wt.LPCWSTR),
    ]


user32.DefWindowProcW.argtypes = [wt.HWND, wt.UINT, wt.WPARAM, wt.LPARAM]
user32.DefWindowProcW.restype = LRESULT
user32.GetRawInputData.argtypes = [
    ctypes.c_void_p,
    wt.UINT,
    ctypes.c_void_p,
    ctypes.POINTER(wt.UINT),
    wt.UINT,
]
user32.GetRawInputData.restype = wt.UINT
user32.GetRawInputDeviceInfoW.argtypes = [
    wt.HANDLE,
    wt.UINT,
    ctypes.c_void_p,
    ctypes.POINTER(wt.UINT),
]
user32.GetRawInputDeviceInfoW.restype = wt.UINT
user32.RegisterRawInputDevices.argtypes = [
    ctypes.POINTER(RAWINPUTDEVICE),
    wt.UINT,
    wt.UINT,
]
user32.RegisterRawInputDevices.restype = wt.BOOL
user32.CreateWindowExW.argtypes = [
    wt.DWORD,
    wt.LPCWSTR,
    wt.LPCWSTR,
    wt.DWORD,
    ctypes.c_int,
    ctypes.c_int,
    ctypes.c_int,
    ctypes.c_int,
    wt.HWND,
    wt.HMENU,
    wt.HINSTANCE,
    ctypes.c_void_p,
]
user32.CreateWindowExW.restype = wt.HWND
user32.RegisterClassW.argtypes = [ctypes.POINTER(WNDCLASSW)]
user32.RegisterClassW.restype = wt.ATOM
user32.PeekMessageW.argtypes = [ctypes.POINTER(wt.MSG), wt.HWND, wt.UINT, wt.UINT, wt.UINT]
user32.PeekMessageW.restype = wt.BOOL
user32.TranslateMessage.argtypes = [ctypes.POINTER(wt.MSG)]
user32.TranslateMessage.restype = wt.BOOL
user32.DispatchMessageW.argtypes = [ctypes.POINTER(wt.MSG)]
user32.DispatchMessageW.restype = LRESULT
user32.DestroyWindow.argtypes = [wt.HWND]
user32.DestroyWindow.restype = wt.BOOL


def device_name(handle):
    size = wt.UINT(0)
    user32.GetRawInputDeviceInfoW(handle, RIDI_DEVICENAME, None, ctypes.byref(size))
    if size.value == 0:
        return "?"
    buf = ctypes.create_unicode_buffer(size.value)
    user32.GetRawInputDeviceInfoW(handle, RIDI_DEVICENAME, buf, ctypes.byref(size))
    path = buf.value
    # Keep VID/PID + collection suffix, drop the long prefix.
    marker = path.upper().find("VID_")
    return path[marker:] if marker >= 0 else path


def hex_bytes(data, length):
    return " ".join(f"{b:02x}" for b in data[:length])


def main():
    seconds = float(sys.argv[1]) if len(sys.argv) > 1 else 30.0
    instance = ctypes.windll.kernel32.GetModuleHandleW(None)

    received = []

    def wndproc(hwnd, msg, wparam, lparam):
        if msg == WM_INPUT:
            size = wt.UINT(0)
            hdr = ctypes.sizeof(RAWINPUTHEADER)
            raw_input = ctypes.c_void_p(lparam)
            user32.GetRawInputData(raw_input, RID_INPUT, None, ctypes.byref(size), hdr)
            if size.value >= hdr:
                buf = ctypes.create_string_buffer(size.value)
                got = user32.GetRawInputData(
                    raw_input, RID_INPUT, buf, ctypes.byref(size), hdr
                )
                if got == size.value:
                    received.append(ctypes.cast(buf, ctypes.POINTER(RAWINPUT)).contents)
        return user32.DefWindowProcW(hwnd, msg, wparam, lparam)

    proc = WNDPROC(wndproc)
    cls = WNDCLASSW()
    cls.lpfnWndProc = proc
    cls.hInstance = instance
    cls.lpszClassName = "RemoteHubRawProbe"
    if not user32.RegisterClassW(ctypes.byref(cls)):
        print("RegisterClassW failed", ctypes.get_last_error(), flush=True)
        return 1

    hwnd = user32.CreateWindowExW(
        0, cls.lpszClassName, "probe", 0, 0, 0, 0, 0, HWND_MESSAGE, None, instance, None
    )
    if not hwnd:
        print("CreateWindowExW failed", ctypes.get_last_error(), flush=True)
        return 1

    pages = [(0x01, 0x02), (0x01, 0x06), (0x0C, 0x01), (0x01, 0x80)]
    devices = (RAWINPUTDEVICE * len(pages))()
    for i, (page, usage) in enumerate(pages):
        devices[i].usUsagePage = page
        devices[i].usUsage = usage
        devices[i].dwFlags = RIDEV_INPUTSINK
        devices[i].hwndTarget = hwnd
    if not user32.RegisterRawInputDevices(
        devices, len(pages), ctypes.sizeof(RAWINPUTDEVICE)
    ):
        print("RegisterRawInputDevices failed", ctypes.get_last_error(), flush=True)
        return 1

    print(
        f"probe start {seconds:.0f}s; pages mouse/keyboard/consumer/sysctl",
        flush=True,
    )
    start = time.monotonic()
    msg = wt.MSG()
    while time.monotonic() - start < seconds:
        while user32.PeekMessageW(ctypes.byref(msg), hwnd, 0, 0, 1):
            user32.TranslateMessage(ctypes.byref(msg))
            user32.DispatchMessageW(ctypes.byref(msg))
        while received:
            raw = received.pop(0)
            t = time.monotonic() - start
            hdr = raw.header
            name = device_name(hdr.hDevice)
            if hdr.dwType == RIM_TYPEMOUSE:
                m = raw.data.mouse
                print(
                    f"{t:7.3f} MOUSE flags=0x{m.usFlags:04x} buttons=0x{m.ulButtons:08x} "
                    f"dx={m.lLastX} dy={m.lLastY} dev={name}",
                    flush=True,
                )
            elif hdr.dwType == RIM_TYPEKEYBOARD:
                k = raw.data.keyboard
                print(
                    f"{t:7.3f} KEY   vk=0x{k.VKey:02x} scan=0x{k.MakeCode:02x} "
                    f"flags=0x{k.Flags:04x} dev={name}",
                    flush=True,
                )
            else:
                h = raw.data.hid
                print(
                    f"{t:7.3f} HID   size={h.dwSizeHid} count={h.dwCount} "
                    f"data={hex_bytes(h.bRawData, h.dwSizeHid * h.dwCount)} dev={name}",
                    flush=True,
                )
        time.sleep(0.01)

    user32.DestroyWindow(hwnd)
    print("probe done", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
