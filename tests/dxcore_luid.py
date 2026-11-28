# SPDX-License-Identifier: AGPL-3.0-only
"""Resolve WDDM counter LUIDs via DXCore, including MCDM compute adapters."""
import ctypes as c
import json
from pathlib import Path
import re
import struct
import sys
from uuid import UUID

P = c.c_void_p
HRESULT = c.c_long
U32 = c.c_uint32

def guid(value):
    return (c.c_ubyte * 16).from_buffer_copy(UUID(value).bytes_le)

def call(obj, slot, result, paramtypes, *args):
    table = c.cast(obj, c.POINTER(c.POINTER(P)))[0]
    fn = c.WINFUNCTYPE(result, P, *paramtypes)(table[slot])
    return fn(obj, *args)

def checked(status):
    if status < 0:
        raise OSError(f"DXCore HRESULT 0x{status & 0xffffffff:08x}")

def release(obj):
    call(obj, 2, U32, [])

def prop(adapter, code):
    size = c.c_size_t()
    checked(call(adapter, 7, HRESULT, [U32, P], code, c.byref(size)))
    data = c.create_string_buffer(size.value)
    checked(call(adapter, 6, HRESULT, [U32, c.c_size_t, P], code, size, data))
    return data.raw

def main():
    adapter_iid = guid("f0db4c7f-fe5a-42a2-bd62-f2a6cf6fc83e")
    factory_iid = guid("78ee5945-c36e-4b13-a669-005dd11c0f06")
    factory = P()
    new_factory = c.WinDLL("dxcore").DXCoreCreateAdapterFactory
    new_factory.argtypes = [P, P]
    new_factory.restype = HRESULT
    checked(new_factory(factory_iid, c.byref(factory)))
    resolved = {}
    try:
        for name in sys.argv[1:]:
            match = re.fullmatch(r"luid_0x([0-9a-fA-F]{8})_0x([0-9a-fA-F]{8})_phys_\d+", name)
            if not match:
                raise ValueError(name)
            high, low = (int(x, 16) for x in match.groups())
            luid = c.create_string_buffer(struct.pack("<II", low, high))
            adapter = P()
            try:
                checked(call(factory, 4, HRESULT, [P, P, P], luid, adapter_iid, c.byref(adapter)))
                ident = struct.unpack("<IIII", prop(adapter, 3))
                is_npu = call(adapter, 4, c.c_bool, [P], guid("d46140c4-add7-451b-9e56-06fe8c3b58ed"))
                resolved[name] = {"driver": prop(adapter, 2).rstrip(b"\0").decode("utf-8", "replace"),
                                  "vendor": f"{ident[0]:04X}", "device": f"{ident[1]:04X}",
                                  "subsystem": f"{ident[2]:08X}", "revision": ident[3],
                                  "dxcore_npu_attribute": is_npu}
            except OSError as exc:
                resolved[name] = {"error": str(exc)}
            finally:
                if adapter:
                    release(adapter)
    finally:
        release(factory)
    text = json.dumps(resolved, indent=2, ensure_ascii=False)
    Path("logs/device-luid.json").write_text(text, encoding="utf-8")
    print(text)

if __name__ == "__main__":
    main()

