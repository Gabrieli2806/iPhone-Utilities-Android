# SPDX-License-Identifier: GPL-3.0-or-later
"""The iPhone's screen as live video: the stream Xcode's device window uses, received here and handed over whole frame by
whole frame. Written against pymobiledevice3 11.84.0, whose web viewer (screen_stream.py) is where the timings come from.

While it runs an app on the iPhone that uses the camera gets black video, and it does not start while one is using it.
"""
import asyncio
import contextlib
import sys
import time
from collections import deque

PLI_GAP = 0.7  # the encoder stalls when key frames are asked for more often
MOVING_BYTES = 200_000  # of a second of frames that are not key frames
SILENCE = 6.0  # the iPhone reports once a second even when the screen is still


class LiveVideo:
    """One stream. ``on_frame(data, key, microseconds)`` gets Annex B HEVC; ``on_lost(reason)`` is called once at most."""

    def __init__(self, rsd, on_frame, on_lost):
        self.rsd, self.on_frame, self.on_lost = rsd, on_frame, on_lost
        self.service = self.transport = self.destination = None
        self.tasks = []
        self.ours = self.theirs = self.highest = self.packets = 0
        self.last_packet = self.last_pli = 0.0
        self.recent = deque()
        self.stopped = False

    async def start(self):
        from pymobiledevice3.remote.core_device.device_info import DeviceInfoService, select_display
        from pymobiledevice3.remote.core_device.display_service import DisplayService
        from pymobiledevice3.remote.core_device.screen_stream import open_media_receiver

        async with DeviceInfoService(self.rsd) as info:
            display = int(select_display(await info.get_display_info())["displayId"])
        self.service = DisplayService(self.rsd)
        try:
            await self.service.connect()
            self.transport, address = open_media_receiver(self.service, (8 << 20, 4 << 20, 1 << 20))
            sender = self.rsd.service.address[0]
            answer = await asyncio.wait_for(
                self.service.start_video_stream(
                    receiver_ip=address, receiver_port=self.transport.port, sender_ip=sender, display_id=display), 15)
            config = answer["connection"].get("streamConfig", {})
            # Named from the iPhone's side: its remote is this PC.
            self.ours, self.theirs = int(config.get("RemoteSSRC", 0)), int(config.get("LocalSSRC", 0))
            port = int(config.get("SourcePort", 0))
            self.destination = (sender, port) if port and self.ours and self.theirs else None
        except BaseException:
            await self.stop()
            raise
        self.last_packet = time.monotonic()
        self.tasks = [asyncio.ensure_future(t) for t in (self._receive(), self._report(), self._refresh(), self._stay_awake())]

    async def stop(self):
        """Without the stop message the iPhone would keep its camera and microphone blocked."""
        if self.stopped:
            return
        self.stopped = True
        tasks = [t for t in self.tasks if t is not asyncio.current_task()]
        for task in tasks:
            task.cancel()
        if tasks:
            await asyncio.wait(tasks, timeout=2)
        if self.service is not None:
            with contextlib.suppress(Exception):
                await asyncio.wait_for(self.service.stop_media_stream(stop_all=True), 4)
            with contextlib.suppress(Exception):
                await asyncio.wait_for(self.service.close(), 2)
        if self.transport is not None:
            with contextlib.suppress(Exception):
                self.transport.close()

    def _lost(self, reason):
        if not self.stopped:
            self.on_lost(reason)

    async def _receive(self):
        from pymobiledevice3.remote.core_device.rtp import extend_sequence, rtp_payload
        from pymobiledevice3.remote.core_device.screen_stream import depacketize_hevc, is_key_nal

        fragment, nals, frame = bytearray(), [], []
        last, broken, key, waiting = None, False, False, True
        first_time = None
        try:
            while True:
                packet = await self.transport.recv(65535)
                self.last_packet = time.monotonic()
                payload = rtp_payload(packet)
                if payload is None:
                    continue
                number = int.from_bytes(packet[2:4], "big")
                self.packets += 1
                self.highest = extend_sequence(self.highest, number)
                if last is not None and number != (last + 1) & 0xFFFF:
                    fragment.clear()
                    broken = True
                if last is None or (number - last) & 0xFFFF < 0x8000:
                    last = number
                nals.clear()
                depacketize_hevc(payload, fragment, nals)
                for nal in nals:
                    if nal:
                        key = key or is_key_nal((nal[0] >> 1) & 0x3F)
                        frame.append(nal)
                if not packet[1] & 0x80:
                    continue
                # The last packet of a frame. One with a hole is not shown, nor what is built on it: a short freeze
                # until the next key frame is better than blocks out of place.
                if broken:
                    waiting = True
                    await self._ask_key()
                elif frame and (key or not waiting):
                    waiting = False
                    data = b"".join(b"\x00\x00\x00\x01" + nal for nal in frame)
                    now = time.monotonic()
                    first_time = first_time or now
                    if not key:
                        self.recent.append((now, len(data)))
                    self.on_frame(data, key, int((now - first_time) * 1_000_000))
                elif waiting:
                    await self._ask_key()
                frame, broken, key = [], False, False
        except asyncio.CancelledError:
            raise
        except Exception as e:  # noqa: BLE001
            self._lost(f"{type(e).__name__}: {e}")

    async def _send(self, data):
        if self.destination is not None:
            with contextlib.suppress(OSError):
                await self.transport.sendto(data, *self.destination)

    async def _ask_key(self):
        from pymobiledevice3.remote.core_device.rtp import rtcp_pli

        now = time.monotonic()
        if now - self.last_pli >= PLI_GAP:
            self.last_pli = now
            await self._send(rtcp_pli(self.ours, self.theirs))

    async def _report(self):
        """A receiver report a second: without them the encoder stops after some 25 seconds."""
        from pymobiledevice3.remote.core_device.rtp import rtcp_receiver_report, rtcp_sdes

        while True:
            await asyncio.sleep(1)
            if time.monotonic() - self.last_packet > SILENCE:
                self._lost("The iPhone stopped sending video.")
                return
            if self.packets:
                await self._send(rtcp_receiver_report(self.ours, self.theirs, self.highest) + rtcp_sdes(self.ours))

    async def _refresh(self):
        """Under fast movement the encoder lowers its resolution; a key frame brings it back: one a second while the
        screen moves, and one when it settles."""
        moving_since, settled = None, True
        while True:
            await asyncio.sleep(0.1)
            now = time.monotonic()
            while self.recent and self.recent[0][0] < now - 1:
                self.recent.popleft()
            if sum(size for _, size in self.recent) >= MOVING_BYTES:
                moving_since, settled = moving_since or now, False
                quiet_since = now
                if now - moving_since >= 1 and now - self.last_pli >= 1:
                    await self._ask_key()
            else:
                moving_since = None
                if not settled and now - quiet_since >= 1.5:
                    settled = True
                    await self._ask_key()

    async def _stay_awake(self):
        """Keeps the iPhone from locking itself while it is being looked at."""
        from pymobiledevice3.services.power_assertion import PowerAssertionService

        while True:
            try:
                async with PowerAssertionService(self.rsd).create_power_assertion(
                    "PreventUserIdleSystemSleep", "iPhone Utilities", 300, "The screen is being shown on a PC"):
                    pass
            except asyncio.CancelledError:
                raise
            except Exception as e:  # noqa: BLE001 - it only means that the iPhone may lock itself
                print(f"keeping the iPhone awake: {e}", file=sys.stderr)
            await asyncio.sleep(120)
