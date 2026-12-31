# SPDX-License-Identifier: GPL-3.0-or-later
"""The iPhone over USB or the local network, with pymobiledevice3 (GPL-3.0, installed by the person). Written against 11.84.0.

Touches go only through IndigoHIDService, which does not disturb an app that is using the camera. The video stream of the
mirroring blacks the camera out. Only two things open it: the live view the person asks for (live_video.py), and typing,
whose keyboard iOS ignores without one: for each text (touch_session), unless the live view is already on.
"""
import asyncio
import base64
import contextlib
import importlib.metadata
import os
import sys
import time
import uuid

from pacing import sleep_until
from phone_errors import PhoneError
from phone_log import matches

TESTED = "11.84.0"
MINIMUM = (11, 77)  # the oldest release seen to have everything this file imports (all but recording)
SCREEN_IOS = 27
STALLED_SECONDS = 20  # without a piece of the video for this long, it is not coming

SERVICES = {
    "screenshot": "com.apple.coredevice.screencaptureservice",
    "touch": "com.apple.coredevice.hid.indigo",
    "typing": "com.apple.coredevice.hid.universalhidservice",
}
EDGES = {"none": 0, "top": 1, "left": 2, "bottom": 3, "right": 4}
GONE = (ConnectionError, EOFError, asyncio.IncompleteReadError)


class RealPhone:
    def __init__(self):
        self.tunnel = None
        self.udid = None
        self.ios = ""
        self.open_services = {}
        self.locks = {}
        self.addresses = {}  # where each iPhone was last found on the network
        self.shared = {}  # its one client there, see _connect
        self.shared_lock = asyncio.Lock()
        self.live = None
        self.keyboard = None
        self.tunnel_lock = asyncio.Lock()
        try:
            self.version = importlib.metadata.version("pymobiledevice3")
        except importlib.metadata.PackageNotFoundError:
            self.version = None

    # ------------------------------------------------------------ the library

    def library(self):
        if self.version is None:
            return {"library": None, "supported": False, "can_record": False, "simulated": False}
        parts = tuple(int("".join(c for c in p if c.isdigit()) or 0) for p in self.version.split(".")[:2])
        supported = parts >= MINIMUM
        can_record = False
        if supported:
            from pymobiledevice3.remote.core_device.screen_capture_service import ScreenCaptureService

            can_record = hasattr(ScreenCaptureService, "start_screen_recording")
        return {"library": self.version, "supported": supported, "can_record": can_record, "tested": TESTED, "simulated": False}

    def _need_library(self):
        if self.version is None:
            raise PhoneError("NO_LIBRARY", "pymobiledevice3 is not installed for this Python.")
        if not self.library()["supported"]:
            raise PhoneError("NO_LIBRARY", f"pymobiledevice3 {self.version} is too old: {TESTED} is the version this was made for.")

    # ------------------------------------------------------------ the cable or the network (lockdown)

    async def _mux(self):
        self._need_library()
        from pymobiledevice3.exceptions import MuxException
        from pymobiledevice3.usbmux import list_devices

        try:
            found = await list_devices()
        except (MuxException, OSError) as e:
            raise PhoneError("NO_APPLE_SERVICE", "The Apple Mobile Device Service does not answer.") from e
        by_serial = {}
        for d in found:
            if d.serial not in by_serial or d.is_usb:
                by_serial[d.serial] = d
        return list(by_serial.values())

    async def _connect(self, udid):
        """A client of the iPhone and whether it is this caller's to close: over the cable when it is on it, else straight
        over the network.

        Apple's service on Windows did not list the iPhone once the cable was out (iTunes 12.13), though the iPhone
        answered on the network, so it is reached there without that service. There is one client for everything there:
        the iPhone takes one heartbeat per PC, and a second client's cut the first one, with its tunnel.
        """
        from pymobiledevice3.exceptions import DeviceNotFoundError, MuxException, NoDeviceConnectedError, NotPairedError
        from pymobiledevice3.lockdown import create_using_usbmux

        try:
            return await create_using_usbmux(serial=udid, autopair=False), True
        except NotPairedError as e:
            raise PhoneError("NOT_PAIRED", "The iPhone does not trust this PC yet.") from e
        except (NoDeviceConnectedError, DeviceNotFoundError, MuxException, OSError):
            pass
        async with self.shared_lock:
            client = self.shared.get(udid)
            if client is not None:
                with contextlib.suppress(Exception):
                    async with asyncio.timeout(4):
                        await client.query_type()
                    return client, False
                await self._forget(udid)
            self.shared[udid] = client = one_at_a_time(await self._find(udid))
            return client, False

    async def _forget(self, udid):
        client = self.shared.pop(udid, None)
        if client is not None:
            with contextlib.suppress(Exception):
                await asyncio.wait_for(client.close(), 2)

    async def _find(self, udid):
        from pymobiledevice3.exceptions import PyMobileDevice3Exception
        from pymobiledevice3.lockdown import create_using_mobdev2

        # The address of the last time first: looking for it takes a moment, and now and then misses it.
        host = self.addresses.pop(udid, None)
        if host is not None:
            with contextlib.suppress(PyMobileDevice3Exception, OSError, TimeoutError):
                async with asyncio.timeout(4):
                    client = await create_using_mobdev2(host, udid=udid)
                self.addresses[udid] = host
                return client
        with contextlib.suppress(PyMobileDevice3Exception, OSError, TimeoutError):
            async with asyncio.timeout(8):
                return await create_using_mobdev2(udid=udid)
        raise PhoneError("NO_PHONE", "That iPhone is not connected.")

    @contextlib.asynccontextmanager
    async def _lockdown(self, udid, must_be_paired=True):
        self._need_library()
        client, mine = await self._connect(udid)
        try:
            if must_be_paired and not client.paired:
                raise PhoneError("NOT_PAIRED", "The iPhone does not trust this PC yet.")
            yield client
        finally:
            if mine:
                await client.close()

    @staticmethod
    def _entry(udid, connection, client=None):
        values = (client.all_values if client else None) or {}
        return {
            "udid": udid, "name": values.get("DeviceName") or "iPhone", "model": values.get("ProductType") or "",
            "model_name": model_name(values.get("ProductType")),
            "ios": values.get("ProductVersion") or "", "build": values.get("BuildVersion") or "",
            "connection": connection, "paired": bool(client and client.paired),
        }

    async def _describe(self, mux):
        from pymobiledevice3.exceptions import PyMobileDevice3Exception
        from pymobiledevice3.lockdown import create_using_usbmux

        connection = "usb" if mux.is_usb else "wifi"
        try:
            async with asyncio.timeout(6), await create_using_usbmux(serial=mux.serial, autopair=False) as client:
                return self._entry(mux.serial, connection, client)
        except (PyMobileDevice3Exception, OSError, TimeoutError) as e:
            print(f"{type(e).__name__} describing a device: {e}", file=sys.stderr)
            return self._entry(mux.serial, connection)

    async def _on_network(self, seconds=5):
        """The paired iPhones that answer on the network: where they were last time, or else by looking for them, which
        takes the whole time given and now and then misses one that is there."""
        from pymobiledevice3.lockdown import get_mobdev2_lockdowns

        found = []
        for udid in list(self.addresses):
            with contextlib.suppress(PhoneError):
                async with self._lockdown(udid) as client:
                    found.append(self._entry(udid, "wifi", client))
        if found:
            return found
        with contextlib.suppress(Exception):
            async for address, client in get_mobdev2_lockdowns(only_paired=True, timeout=seconds):
                async with client:
                    self.addresses[client.udid] = address
                    found.append(self._entry(client.udid, "wifi", client))
        return found

    async def devices(self):
        found = list(await asyncio.gather(*(self._describe(d) for d in await self._mux())))
        # Looking on the network takes seconds: only when the cable gives nothing.
        return found or await self._on_network()

    async def status(self, udid):
        on_cable = any(d.serial == udid and d.is_usb for d in await self._mux())
        async with self._lockdown(udid, must_be_paired=False) as client:
            entry = self._entry(udid, "usb" if on_cable else "wifi", client)
        info = {
            **entry, "battery": None, "charging": None, "developer_mode": None, "image": "unknown",
            "services": {"screenshot": False, "touch": False, "typing": False, "record": False}, "problem": None, "wifi": None,
        }
        if not info["paired"]:
            return info
        from pymobiledevice3.services.mobile_image_mounter import MobileImageMounterService

        async with self._lockdown(udid) as client:
            with contextlib.suppress(Exception):
                battery = await client.get_value("com.apple.mobile.battery")
                info["battery"] = battery.get("BatteryCurrentCapacity")
                info["charging"] = battery.get("BatteryIsCharging")
            with contextlib.suppress(Exception):
                info["wifi"] = await client.get_enable_wifi_connections()
            with contextlib.suppress(Exception):
                async with MobileImageMounterService(client) as mounter:
                    info["developer_mode"] = await mounter.query_developer_mode_status()
        if info["developer_mode"] is not True or major(info["ios"]) < 17:
            return info
        # What counts is whether the iPhone offers the services, not what the mounter says.
        try:
            await self.open(udid)
            rsd = self.tunnel.rsd
            for key, name in SERVICES.items():
                info["services"][key] = has_service(rsd, name)
            info["services"]["record"] = info["services"]["screenshot"] and self._offers_recording(rsd)
            info["image"] = "mounted" if has_service(rsd, "com.apple.coredevice.appservice") else "missing"
        except PhoneError as e:
            info["problem"] = f"{e.code}: {e}"
        return info

    def _offers_recording(self, rsd):
        if not self.library()["can_record"]:
            return False
        from pymobiledevice3.remote.core_device.screen_capture_service import SCREEN_RECORDING_FEATURE

        try:
            return SCREEN_RECORDING_FEATURE in rsd.get_service_features(SERVICES["screenshot"])
        except Exception:  # noqa: BLE001
            return False

    async def pair(self, udid):
        """Shows "Trust This Computer?" on the iPhone and waits for the answer."""
        self._need_library()
        from pymobiledevice3.exceptions import PairingError, PyMobileDevice3Exception
        from pymobiledevice3.lockdown import create_using_usbmux

        try:
            async with await create_using_usbmux(serial=udid, autopair=True, pair_timeout=60) as client:
                return {"paired": client.paired}
        except PairingError as e:
            raise PhoneError("NOT_PAIRED", f"The iPhone was not paired: {type(e).__name__}. Unlock it and tap Trust.") from e
        except (PyMobileDevice3Exception, OSError) as e:
            raise PhoneError("NO_PHONE", f"The iPhone could not be paired: {type(e).__name__} {e}") from e

    async def set_wifi(self, udid, on):
        """Whether paired PCs may reach the iPhone without the cable. It stays so until it is changed."""
        async with self._lockdown(udid) as client:
            await client.set_enable_wifi_connections(on)
        return {"wifi": on}

    async def reveal(self, udid):
        from pymobiledevice3.services.amfi import AmfiService

        async with self._lockdown(udid) as client:
            await AmfiService(client).reveal_developer_mode_option_in_ui()
        return {}

    async def mount(self, udid):
        """Downloads (about 20 MB, once) and mounts Apple's developer image; it goes away when the iPhone restarts."""
        from pymobiledevice3.exceptions import AlreadyMountedError
        from pymobiledevice3.services.mobile_image_mounter import auto_mount

        await self.open(udid)
        already = False
        try:
            await auto_mount(self.tunnel.rsd)
        except AlreadyMountedError:
            already = True
        # The list of services is read when the tunnel opens.
        await self.close()
        return {"already": already}

    async def facts(self, udid):
        """How the iPhone is, without its developer services."""
        from pymobiledevice3.services.diagnostics import DiagnosticsService

        async with self._lockdown(udid) as client:
            values = client.all_values or {}
            facts = {"chip": str(values.get("HardwarePlatform") or ""), "abi": str(values.get("CPUArchitecture") or "")}
            with contextlib.suppress(Exception):
                battery = await client.get_value("com.apple.mobile.battery")
                facts["battery"], facts["charging"] = battery.get("BatteryCurrentCapacity"), battery.get("BatteryIsCharging")
            with contextlib.suppress(Exception):
                disk = await client.get_value("com.apple.disk_usage")
                # "TotalDataAvailable" was 100 GB over what its file system says is free.
                facts["storage_free"], facts["storage_total"] = disk.get("AmountDataAvailable"), disk.get("TotalDiskCapacity")
            with contextlib.suppress(Exception):
                async with asyncio.timeout(5), DiagnosticsService(client) as service:
                    more = await service.get_battery() or {}
                if more.get("Temperature"):
                    facts["celsius"] = more["Temperature"] / 100
                facts["cycles"] = more.get("CycleCount")
        return facts

    async def install(self, udid, path, progress):
        from pathlib import Path

        from pymobiledevice3.exceptions import AppInstallError
        from pymobiledevice3.services.installation_proxy import InstallationProxyService

        try:
            async with self._lockdown(udid) as client, InstallationProxyService(client) as proxy:
                await proxy.install_from_local(Path(path), handler=lambda percent, *_: progress(percent / 100))
        except AppInstallError as e:
            raise PhoneError("NOT_INSTALLED", str(e) or "The iPhone did not install it.") from e

    async def uninstall(self, udid, bundle_id):
        from pymobiledevice3.exceptions import AppInstallError
        from pymobiledevice3.services.installation_proxy import InstallationProxyService

        try:
            async with self._lockdown(udid) as client, InstallationProxyService(client) as proxy:
                # Asked first: iOS answers "done" for an app that is not there, and one of Apple's is left alone.
                found = await proxy.get_apps(application_type="User", bundle_identifiers=[bundle_id])
                if bundle_id not in found:
                    raise PhoneError("NO_APP", f"{bundle_id} is not an app the person installed.")
                await proxy.uninstall(bundle_id)
        except AppInstallError as e:
            raise PhoneError("REFUSED", f"{bundle_id} was not uninstalled: {e}") from e

    @contextlib.asynccontextmanager
    async def files(self, udid, app=None):
        """The media folder, or the documents of an app that shares them."""
        from pymobiledevice3.exceptions import AppNotInstalledError, PyMobileDevice3Exception
        from pymobiledevice3.services.afc import AfcService
        from pymobiledevice3.services.house_arrest import HouseArrestService

        from phone_files import Files

        async with self._lockdown(udid) as client:
            if not app:
                async with AfcService(client) as afc:
                    yield Files(afc)
                return
            try:
                afc = await HouseArrestService.create(client, app, documents_only=True)
            except AppNotInstalledError as e:
                raise PhoneError("NO_APP", f"{app} is not installed.") from e
            except PyMobileDevice3Exception as e:
                raise PhoneError("NO_DOCUMENTS", f"{app} does not share its documents.") from e
            try:
                yield Files(afc, app)
            finally:
                await afc.close()

    async def clipboard_get(self):
        from pymobiledevice3.remote.core_device.pasteboard_service import PasteboardService

        async with PasteboardService(self.tunnel.rsd) as board:
            return await board.get_text() or ""

    async def clipboard_set(self, text):
        from pymobiledevice3.remote.core_device.pasteboard_service import PasteboardService

        async with PasteboardService(self.tunnel.rsd) as board:
            await board.set_text(text)

    async def apps(self, udid, kind, sizes=False):
        from pymobiledevice3.services.installation_proxy import InstallationProxyService

        async with self._lockdown(udid) as client, InstallationProxyService(client) as proxy:
            found = await proxy.get_apps(application_type=kind, calculate_sizes=sizes)
        return [
            {
                "id": key, "name": a.get("CFBundleDisplayName") or a.get("CFBundleName") or key,
                "version": str(a.get("CFBundleShortVersionString") or ""), "system": a.get("ApplicationType") != "User",
                "documents": bool(a.get("UIFileSharingEnabled")), "size": a.get("StaticDiskUsage"), "data": a.get("DynamicDiskUsage"),
            }
            for key, a in found.items()
        ]

    async def log(self, udid, seconds, process, text, errors, max_lines):
        from collections import deque

        from pymobiledevice3.services.os_trace import OsTraceService

        kept, seen = deque(maxlen=max_lines), 0
        matched = 0

        async def read(service):
            nonlocal seen, matched
            async for e in service.syslog():
                seen += 1
                line = log_line(e)
                if matches(line, process, text, errors):
                    matched += 1
                    kept.append(line)

        async with self._lockdown(udid) as client, OsTraceService(client) as service:
            with contextlib.suppress(TimeoutError):
                async with asyncio.timeout(seconds):
                    await read(service)
        return {"lines": list(kept), "seen": seen, "dropped": matched - len(kept)}

    async def log_follow(self, udid, on_line):
        """Every line of the log as it is written, until it is given up."""
        from pymobiledevice3.services.os_trace import OsTraceService

        async with self._lockdown(udid) as client, OsTraceService(client) as service:
            async for e in service.syslog():
                on_line(log_line(e))

    async def crashes(self, udid):
        from pymobiledevice3.services.crash_reports import CrashReportsManager

        async with self._lockdown(udid) as client, CrashReportsManager(client) as reports:
            found = await reports.ls("/", depth=-1)
        return sorted((n.lstrip("/") for n in found if n.endswith((".ips", ".ips.synced"))), reverse=True)

    async def crash_save(self, udid, name, folder):
        from pymobiledevice3.services.crash_reports import CrashReportsManager

        if name not in await self.crashes(udid):
            raise PhoneError("NOT_FOUND", "That report is not on the iPhone.")
        os.makedirs(folder, exist_ok=True)
        async with self._lockdown(udid) as client, CrashReportsManager(client) as reports:
            await reports.pull(folder, "/" + name, progress_bar=False)
        return os.path.join(folder, os.path.basename(name))

    # ------------------------------------------------------------ over the tunnel

    async def open(self, udid):
        """The tunnel, kept open between requests; true when it had to be opened."""
        self._need_library()
        async with self.tunnel_lock:
            if self.tunnel is not None and self.udid == udid and self.tunnel.rsd is not None:
                return False
            await self._close()
            async with self._lockdown(udid) as client:
                version = client.product_version
            if major(version) < 17:
                raise PhoneError("OLD_IOS", f"iOS {version} cannot be controlled: iOS {SCREEN_IOS} or later is needed.")
            from pymobiledevice3.remote.tunnel_service import CoreDeviceTunnelProxy
            from pymobiledevice3.remote.userspace_tunnel import TunnelProvider, UserspaceRsdTunnel

            async def provider():
                client, mine = await self._connect(udid)
                try:
                    # The tunnel closes the client it is given; the shared one is not its to close.
                    return TunnelProvider(await CoreDeviceTunnelProxy.create(client), client if mine else None)
                except BaseException:
                    if mine:
                        await client.close()
                    raise

            tunnel = UserspaceRsdTunnel(provider_factory=provider)
            try:
                async with asyncio.timeout(25):
                    await tunnel.aopen()
            except TimeoutError as e:
                raise PhoneError("NO_TUNNEL", "The connection to the iPhone's developer services did not open in time.") from e
            except Exception as e:  # noqa: BLE001
                raise PhoneError("NO_TUNNEL", f"The connection to the iPhone's developer services failed: {type(e).__name__} {e}") from e
            self.tunnel, self.udid, self.ios = tunnel, udid, version
            return True

    async def close(self):
        async with self.tunnel_lock:
            await self._close()

    async def _close(self):
        await self.live_stop()
        services, self.open_services = self.open_services, {}
        for service in services.values():
            with contextlib.suppress(Exception):
                await asyncio.wait_for(service.close(), 2)
        tunnel, self.tunnel, self.udid = self.tunnel, None, None
        if tunnel is not None:
            with contextlib.suppress(Exception):
                await asyncio.wait_for(tunnel.aclose(), 5)
        for udid in list(self.shared):
            await self._forget(udid)

    @contextlib.asynccontextmanager
    async def _use(self, key, make):
        """A service of the iPhone, opened once and used by one request at a time.

        After any failure or cancellation it is closed: half an answer left in it would be read as the next one.
        """
        from pymobiledevice3.exceptions import (
            ConnectionTerminatedError,
            CoreDeviceError,
            DeveloperDiskImageServiceError,
            DeviceFeatureNotSupportedError,
            InvalidServiceError,
        )

        async with self.locks.setdefault(key, asyncio.Lock()):
            if self.tunnel is None or self.tunnel.rsd is None:
                raise PhoneError("LOST", "The connection to the iPhone was lost.")
            try:
                service = self.open_services.get(key)
                if service is None:
                    service = make(self.tunnel.rsd)
                    await service.connect()
                    self.open_services[key] = service
                yield service
            except CoreDeviceError as e:
                raise self._device_said(e) from e
            except DeviceFeatureNotSupportedError as e:
                await self._drop(key)
                raise PhoneError("OLD_IMAGE", "The developer image on the iPhone does not offer this.") from e
            except DeveloperDiskImageServiceError as e:
                await self._drop(key)
                raise PhoneError("NO_IMAGE", "The developer image is not mounted, or is too old for this.") from e
            except InvalidServiceError as e:
                await self._drop(key)
                raise PhoneError("NO_SERVICE", f"This iPhone does not offer that service: {e}") from e
            except (*GONE, ConnectionTerminatedError) as e:
                await self._drop(key)
                raise PhoneError("LOST", f"The connection to the iPhone was lost ({type(e).__name__}).") from e
            except BaseException:
                await self._drop(key)
                raise

    async def _drop(self, key):
        service = self.open_services.pop(key, None)
        if service is not None:
            with contextlib.suppress(Exception):
                await asyncio.wait_for(asyncio.shield(service.close()), 2)

    def _need_screen(self):
        if major(self.ios) < SCREEN_IOS:
            raise PhoneError("OLD_IOS", f"iOS {self.ios} does not let a PC see or touch the screen: iOS {SCREEN_IOS} or later is needed.")

    @staticmethod
    def _device_said(e):
        from pymobiledevice3.remote.core_device.display_service import is_media_in_use_error

        if is_media_in_use_error(e):
            return PhoneError("CAMERA_IN_USE", "An app on the iPhone is using the camera or the microphone.")
        return PhoneError("REFUSED", f"The iPhone refused: {e}")

    async def screenshot(self):
        from pymobiledevice3.remote.core_device.screen_capture_service import ScreenCaptureService

        self._need_screen()
        async with self._use("screenshot", ScreenCaptureService) as service:
            answer = await service.capture_screenshot()
        return {"png": base64.b64encode(answer["image"]).decode("ascii")}

    async def tap(self, x, y, hold):
        from pymobiledevice3.remote.core_device.hid_service import IndigoHIDService

        self._need_screen()
        async with self._use("touch", IndigoHIDService) as hid:
            await hid.send_digitizer(x, y, 0)
            try:
                await asyncio.sleep(hold)
            finally:
                await hid.send_digitizer(x, y, 2)

    async def swipe(self, x1, y1, x2, y2, duration, edge):
        from pymobiledevice3.remote.core_device.hid_service import IndigoHIDService

        self._need_screen()
        steps = max(8, round(duration * 60))
        async with self._use("touch", IndigoHIDService) as hid:
            x, y, started = x1, y1, time.perf_counter()
            await hid.send_digitizer(x, y, 0, edge=EDGES[edge])
            # The finger is lifted whatever happens, where it was.
            try:
                for i in range(1, steps + 1):
                    await sleep_until(started + duration * i / steps)
                    x, y = x1 + (x2 - x1) * i / steps, y1 + (y2 - y1) * i / steps
                    await hid.send_digitizer(x, y, 1, edge=EDGES[edge])
            finally:
                await hid.send_digitizer(x, y, 2, edge=EDGES[edge])

    async def type(self, text):
        from pymobiledevice3.exceptions import CoreDeviceError
        from pymobiledevice3.remote.core_device.hid_service import ASCII_TO_HID, KEY_LEFT_SHIFT, touch_session

        self._need_screen()
        bad = sorted({c for c in text if c not in ASCII_TO_HID})
        if bad:
            raise PhoneError("CANNOT_TYPE", "No key for: " + " ".join(bad))
        if self.live is not None:
            for c in text:
                usage, shift = ASCII_TO_HID[c]
                await self.stroke([KEY_LEFT_SHIFT, usage] if shift else [usage])
            return
        try:
            async with touch_session(self.tunnel.rsd) as session:
                keyboard = await session.create_keyboard_service()
                try:
                    for c in text:
                        usage, shift = ASCII_TO_HID[c]
                        if shift:
                            # iOS can miss Shift when it arrives together with the key.
                            await session.send_keyboard(keyboard, (KEY_LEFT_SHIFT,))
                            await asyncio.sleep(0.04)
                        await session.send_keyboard(keyboard, (KEY_LEFT_SHIFT, usage) if shift else (usage,))
                        await asyncio.sleep(0.04)
                        await session.send_keyboard(keyboard, ())
                        await asyncio.sleep(0.02)
                finally:
                    with contextlib.suppress(Exception):
                        await session.send_keyboard(keyboard, ())
        except CoreDeviceError as e:
            raise self._device_said(e) from e
        except GONE as e:
            raise PhoneError("LOST", f"The connection to the iPhone was lost ({type(e).__name__}).") from e

    # ------------------------------------------------------------ the live view

    async def live_start(self, on_frame, on_lost):
        from pymobiledevice3.exceptions import CoreDeviceError, PyMobileDevice3Exception

        from live_video import LiveVideo

        self._need_screen()
        await self.live_stop()
        live = LiveVideo(self.tunnel.rsd, on_frame, on_lost)
        try:
            await live.start()
        except CoreDeviceError as e:
            raise self._device_said(e) from e
        except TimeoutError as e:
            raise PhoneError("NO_VIDEO", "The iPhone did not start the video in time. Restarting it usually helps.") from e
        except (*GONE, PyMobileDevice3Exception) as e:
            raise PhoneError("NO_VIDEO", f"The iPhone did not start the video: {type(e).__name__} {e}") from e
        self.live = live

    async def live_stop(self):
        live, self.live = self.live, None
        keyboard, self.keyboard = self.keyboard, None
        if keyboard is not None:
            with contextlib.suppress(Exception):
                await asyncio.wait_for(keyboard[0].close(), 2)
        if live is not None:
            await live.stop()

    async def touch(self, kind, x, y, edge):
        from pymobiledevice3.remote.core_device.hid_service import IndigoHIDService

        async with self._use("touch", IndigoHIDService) as hid:
            await hid.send_digitizer(x, y, {"down": 0, "move": 1, "up": 2}[kind], edge=EDGES[edge])

    async def stroke(self, usages):
        from pymobiledevice3.remote.core_device.hid_service import UniversalHIDServiceService

        if self.live is None:
            raise PhoneError("NOT_LIVE", "The live view is not on.")
        if self.keyboard is None:
            # Made with the first key: iOS hides its own keyboard while there is one.
            service = UniversalHIDServiceService(self.tunnel.rsd)
            await service.connect()
            self.keyboard = (service, await service.create_keyboard_service())
        service, key = self.keyboard
        modifiers = [u for u in usages if u >= 0xE0]
        if modifiers:
            # iOS can miss a modifier that arrives together with its key.
            await service.send_keyboard(key, modifiers)
            await sleep_until(time.perf_counter() + 0.03)
        await service.send_keyboard(key, usages)
        await sleep_until(time.perf_counter() + 0.03)
        await service.send_keyboard(key, ())
        await sleep_until(time.perf_counter() + 0.015)

    async def paste(self, text):
        from pymobiledevice3.remote.core_device.pasteboard_service import PasteboardService

        async with PasteboardService(self.tunnel.rsd) as board:
            await board.set_text(text)
        await self.stroke([0xE3, 0x19])  # Command and V

    async def launch(self, bundle_id, restart):
        from pymobiledevice3.remote.core_device.app_service import AppServiceService

        async with self._use("apps", AppServiceService) as service:
            # Asked for explicitly: the library closes a running app unless told not to.
            answer = await service.launch_application(bundle_id, kill_existing=restart)
        token = answer.get("processToken", {}) if isinstance(answer, dict) else {}
        return {"pid": token.get("processIdentifier")}

    # ------------------------------------------------------------ recording, on a connection of its own

    @staticmethod
    def _recorder(rsd):
        from pymobiledevice3.remote.core_device.screen_capture_service import ScreenCaptureService

        return ScreenCaptureService(rsd)

    async def record_start(self):
        self._need_screen()
        if not self.library()["can_record"]:
            raise PhoneError("OLD_LIBRARY", f"pymobiledevice3 {self.version} cannot record; {TESTED} can.")
        async with self._use("record", self._recorder) as service:
            return await service.start_screen_recording(codec="h264")

    async def record_stop(self, recording_id, path):
        try:
            async with self._use("record", self._recorder) as service:
                video = await service.stop_screen_recording(as_uuid(recording_id))
                pieces = aiter(video.generator)
                with open(path, "wb") as f:
                    while True:
                        try:
                            f.write(await asyncio.wait_for(anext(pieces), STALLED_SECONDS))
                        except StopAsyncIteration:
                            break
                        except TimeoutError as e:
                            raise PhoneError("VIDEO_LOST", "The iPhone ended the recording but did not hand the video over.") from e
        finally:
            # One video per connection: the library waits for each on the first file channel, and a second one, which the
            # iPhone sends on another, never arrived.
            async with self.locks.setdefault("record", asyncio.Lock()):
                await self._drop("record")
        return {"codec": str(video.codec), "duration": round(float(video.duration), 1)}

    async def record_cancel(self, recording_id):
        async with self._use("record", self._recorder) as service:
            await service.cancel_screen_recording(as_uuid(recording_id))

    async def record_reset(self):
        """Ends the iPhone's recorder with whatever it was recording; iOS starts it again when it is needed."""
        from pymobiledevice3.remote.core_device.app_service import AppServiceService

        async with self._use("apps", AppServiceService) as service:
            for process in await service.list_processes():
                if str(process.get("executableURL", {}).get("relative", "")).endswith("/dtscreencaptured"):
                    await service.send_signal_to_process(process["processIdentifier"], 9)


def one_at_a_time(client):
    """Makes the requests of a client that several tasks share wait for each other: its answers carry no number."""
    request, lock, owner = client._request, asyncio.Lock(), [None]

    async def in_turn(*args, **kwargs):
        # Reconnecting inside a request makes requests of its own.
        if owner[0] is asyncio.current_task():
            return await request(*args, **kwargs)
        async with lock:
            owner[0] = asyncio.current_task()
            try:
                return await request(*args, **kwargs)
            finally:
                owner[0] = None

    client._request = in_turn
    return client


def log_line(e):
    return {
        "time": e.timestamp.strftime("%H:%M:%S.%f")[:-3], "process": os.path.basename(e.filename or e.image_name or ""),
        "pid": e.pid, "level": getattr(e.level, "name", str(e.level)), "message": e.message or "",
    }


def model_name(product):
    """The name it is sold under: iPhone15,2 is "iPhone 14 Pro"."""
    with contextlib.suppress(Exception):
        from pymobiledevice3.irecv_devices import IRECV_DEVICES

        return next((d.display_name for d in IRECV_DEVICES if d.product_type == product), None) or product or ""
    return product or ""


def as_uuid(value):
    return value if isinstance(value, uuid.UUID) else uuid.UUID(str(value))


def major(version):
    head = str(version or "0").split(".")[0]
    return int(head) if head.isdigit() else 0


def has_service(rsd, name):
    try:
        rsd.get_service_port(name)
        return True
    except Exception:  # noqa: BLE001
        return False
