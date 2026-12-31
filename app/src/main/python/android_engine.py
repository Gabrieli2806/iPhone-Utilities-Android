# SPDX-License-Identifier: GPL-3.0-or-later
"""The bridge of the Windows app, inside this one: the same requests and answers, with a call instead of a pipe.

``start(home, out)`` runs it on a thread of its own; ``out`` gets every answer (``line``) and frame (``frame``). Android
does not let this look for the iPhone on the network by itself, so the app does, and says where it is (``hosts``).
"""
import asyncio
import os
import sys
import threading

import absent

absent.install()
absent.android()

from iphone_bridge import Bridge  # noqa: E402
from phone_errors import PhoneError  # noqa: E402
from real_phone import RealPhone, one_at_a_time  # noqa: E402

RECORDS = ".pymobiledevice3"


class AndroidPhone(RealPhone):
    """An iPhone reached only over the network, with the trust given to a computer before."""

    def __init__(self):
        super().__init__()
        self.hosts = []

    @staticmethod
    def trusted():
        folder = os.path.join(os.environ["HOME"], RECORDS)
        return [n[:-6] for n in os.listdir(folder) if n.endswith(".plist")] if os.path.isdir(folder) else []

    async def _mux(self):
        return []

    async def _connect(self, udid):
        async with self.shared_lock:
            client = self.shared.get(udid)
            if client is not None:
                try:
                    async with asyncio.timeout(4):
                        await client.query_type()
                    return client, False
                except Exception:  # noqa: BLE001 - it is made again
                    await self._forget(udid)
            self.shared[udid] = client = one_at_a_time(await self._find(udid))
            return client, False

    async def _find(self, udid):
        from pymobiledevice3.lockdown import create_using_mobdev2

        if udid not in self.trusted():
            raise PhoneError("NOT_PAIRED", "This phone has no pairing file of that iPhone.")
        known = self.addresses.pop(udid, None)
        for host in dict.fromkeys(h for h in (known, *self.hosts) if h):
            try:
                async with asyncio.timeout(5):
                    client = await create_using_mobdev2(host, udid=udid)
            except Exception as e:  # noqa: BLE001 - another iPhone, or an address that no longer answers
                print(f"{type(e).__name__} at an address: {e}", file=sys.stderr)
                continue
            self.addresses[udid] = host
            return client
        raise PhoneError("NO_PHONE", "That iPhone does not answer on this network.")

    async def devices(self):
        async def one(udid):
            try:
                async with self._lockdown(udid) as client:
                    return self._entry(udid, "wifi", client)
            except PhoneError:
                return None

        return [d for d in await asyncio.gather(*(one(u) for u in self.trusted())) if d]


class AndroidBridge(Bridge):
    def __init__(self, phone, out, state_file):
        super().__init__(phone, None, state_file)
        self.java = out
        self.commands.update(hosts=self.hosts, screen=self.screen, screenshot_save=self.screenshot_save, live_lift=self.live_lift)

    def send(self, message):
        import json

        self.java.line(json.dumps(message, ensure_ascii=True, separators=(",", ":")))

    def _frame(self, data, key, microseconds):
        self.java.frame(data, key, microseconds)

    async def hosts(self, hosts):
        self.phone.hosts = list(hosts)
        return {}

    async def screen(self, udid):
        """The size of the screen, upright."""
        from pymobiledevice3.remote.core_device.device_info import DeviceInfoService, select_display

        await self.open(udid)
        async with DeviceInfoService(self.phone.tunnel.rsd) as info:
            width, height = select_display(await info.get_display_info())["nativeSize"]
        return {"width": int(width), "height": int(height)}

    async def screenshot_save(self, udid, path):
        import base64

        shot = await self.screenshot(udid)
        with open(path, "wb") as f:
            f.write(base64.b64decode(shot["png"]))
        return {}

    async def live_lift(self):
        async with self.input_lock:
            await self._lift()
        return {}


class Engine:
    def __init__(self, home, out):
        os.environ["HOME"] = home
        os.makedirs(os.path.join(home, RECORDS), exist_ok=True)
        self.loop = asyncio.new_event_loop()
        self.bridge = None
        ready = threading.Event()

        def run():
            asyncio.set_event_loop(self.loop)

            async def make():
                self.bridge = AndroidBridge(AndroidPhone(), out, os.path.join(home, "recording.json"))
                ready.set()

            self.loop.create_task(make())
            self.loop.run_forever()

        threading.Thread(target=run, name="bridge", daemon=True).start()
        ready.wait()

    def receive(self, line):
        self.loop.call_soon_threadsafe(self.bridge.receive, line)


def start(home, out):
    return Engine(home, out)
