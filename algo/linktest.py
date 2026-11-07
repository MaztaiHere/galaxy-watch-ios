"""Mac-side test client for OpenFit Link v1 (see LinkServer.kt for the protocol).

Finds the watch by its service UUID, subscribes, lists files, downloads test.bin in full, verifies every byte
and the CRC, then tests resume by requesting only the second half. Prints throughput.
"""
import asyncio, struct, sys, time, zlib
from bleak import BleakClient, BleakScanner

SERVICE = "0b1f5c3a-7d2e-4a96-8c41-5e3a9d0f1a00"
CONTROL = "0b1f5c3a-7d2e-4a96-8c41-5e3a9d0f1a01"
DATA = "0b1f5c3a-7d2e-4a96-8c41-5e3a9d0f1a02"
TEST_SIZE = 2 * 1024 * 1024


def expected(i): return (i * 31 + 7) & 0xFF


class Receiver:
    def __init__(self): self.reset()
    def reset(self):
        self.buf, self.listing, self.end, self.error, self.seq_gaps, self.last_seq = bytearray(), b"", None, None, 0, -1
        self.done = asyncio.Event()
    def on_frame(self, _, data: bytearray):
        t, seq = data[0], struct.unpack_from("<H", data, 1)[0]
        body = bytes(data[3:])
        if t == 0x10:
            if self.last_seq >= 0 and seq != (self.last_seq + 1) & 0xFFFF: self.seq_gaps += 1
            self.last_seq = seq; self.buf += body
        elif t == 0x11: self.end = struct.unpack("<II", body); self.done.set()
        elif t == 0x12: self.listing = body; self.done.set()
        elif t == 0x1F: self.error = body.decode(errors="replace"); self.done.set()


def get_cmd(name, offset, length):
    n = name.encode()
    return bytes([0x02, len(n)]) + n + struct.pack("<II", offset, length)


async def main():
    print("scanning for the watch (service", SERVICE[:8], "…)")
    dev = await BleakScanner.find_device_by_filter(lambda d, ad: SERVICE in [u.lower() for u in ad.service_uuids], timeout=25)
    if not dev: print("NOT FOUND: is OpenFit Link open on the watch, and is Mac Bluetooth allowed for this app?"); sys.exit(1)
    print("found:", dev.name, dev.address)
    rx = Receiver()
    async with BleakClient(dev, timeout=30) as c:
        print("connected; mtu payload ~", c.mtu_size)
        await c.start_notify(DATA, rx.on_frame)
        await c.write_gatt_char(CONTROL, bytes([0x01]), response=True)
        await asyncio.wait_for(rx.done.wait(), 10); print("list:", rx.listing.decode().strip())

        for label, offset, length in [("full", 0, 0), ("resume (second half)", TEST_SIZE // 2, 0)]:
            rx.reset(); t0 = time.time()
            await c.write_gatt_char(CONTROL, get_cmd("test.bin", offset, length), response=True)
            await asyncio.wait_for(rx.done.wait(), 180)
            dt = time.time() - t0
            if rx.error: print(label, "ERROR:", rx.error); continue
            total, crc = rx.end
            bad = sum(1 for i, b in enumerate(rx.buf) if b != expected(offset + i))
            ok = len(rx.buf) == total and (zlib.crc32(bytes(rx.buf)) & 0xFFFFFFFF) == crc and bad == 0
            print(f"{label}: {len(rx.buf)} bytes in {dt:.1f}s = {len(rx.buf)/1024/dt:.1f} KB/s | crc ok={zlib.crc32(bytes(rx.buf)) & 0xFFFFFFFF == crc} | wrong bytes={bad} | seq gaps={rx.seq_gaps} | {'PASS' if ok else 'FAIL'}")

asyncio.run(main())
