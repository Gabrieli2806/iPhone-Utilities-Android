# SPDX-License-Identifier: GPL-3.0-or-later
"""The process that talks to the iPhone for the app: one JSON object per line, over stdin and stdout.

    {"id": 1, "cmd": "tap", "args": {"x": 0.5, "y": 0.5}}      a request
    {"cancel": 1}                                              gives request 1 up
    {"id": 1, "ok": true, "result": {...}, "ms": 63}           its answer
    {"id": 1, "ok": false, "code": "NO_PHONE", "error": "..."} or why not
    {"event": "recording", "state": "saved", ...}              something that happened by itself

It stays open, with the tunnel to the iPhone open, so an action does not pay for starting Python (about four seconds)
and for a tunnel. There is no network port: only the program that started this one can send it anything.

What it will not do, whoever asks: there is no command for a hardware button (the side button confirms purchases), and
a recording never outlives this process: it is ended at the time limit, when asked, and when stdin closes. If the
process is killed, the next one ends the recording left behind (its id is kept in the --state file).

This file needs only the standard library. real_phone.py uses pymobiledevice3 (GPL-3.0), which the person installs.
"""
import argparse
import asyncio
import base64
import contextvars
import json
import os
import sys
import threading
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from phone_errors import PhoneError  # noqa: E402
from phone_log import matches  # noqa: E402

PROTOCOL = 1
MAX_RECORDING_SECONDS = 3600
LOG_EVERY = 0.25
LOG_BATCH = 500  # lines sent at once at most: the log can be faster than anybody reads

# The request being answered, for the progress it reports.
current = contextvars.ContextVar("current", default=None)


class Bridge:
    def __init__(self, phone, out, state_file=None):
        self.phone = phone
        self.out = out
        self.state_file = state_file
        self.running = {}
        self.input_lock = asyncio.Lock()
        self.key_lock = asyncio.Lock()
        self.record_lock = asyncio.Lock()
        self.recording = None
        self.finger = None
        self.following = None
        self.commands = {
            "hello": self.hello,
            "devices": self.devices,
            "status": self.status,
            "pair": self.pair,
            "reveal_developer_mode": self.reveal,
            "mount": self.mount,
            "wifi": self.wifi,
            "open": self.open,
            "close": self.close,
            "screenshot": self.screenshot,
            "tap": self.tap,
            "swipe": self.swipe,
            "type": self.type,
            "apps": self.apps,
            "launch": self.launch,
            "facts": self.facts,
            "install": self.install,
            "uninstall": self.uninstall,
            "files_list": self.files_list,
            "files_pull": self.files_pull,
            "files_push": self.files_push,
            "files_delete": self.files_delete,
            "files_make": self.files_make,
            "clipboard_get": self.clipboard_get,
            "clipboard_set": self.clipboard_set,
            "log_start": self.log_start,
            "log_filter": self.log_filter,
            "log_stop": self.log_stop,
            "log_wait": self.log_wait,
            "record_start": self.record_start,
            "record_stop": self.record_stop,
            "record_state": self.record_state,
            "log": self.log,
            "crashes": self.crashes,
            "crash_save": self.crash_save,
            "live_start": self.live_start,
            "live_stop": self.live_stop,
            "live_touch": self.live_touch,
            "live_stroke": self.live_stroke,
            "live_paste": self.live_paste,
        }

    # ------------------------------------------------------------ protocol

    def send(self, message):
        try:
            self.out.write(json.dumps(message, ensure_ascii=True, separators=(",", ":")) + "\n")
            self.out.flush()
        except (OSError, ValueError):
            pass  # The app has gone; what is under way is finished all the same.

    def receive(self, line):
        """One line of stdin, on the loop's thread."""
        try:
            message = json.loads(line)
        except ValueError:
            return
        if not isinstance(message, dict):
            return
        if "cancel" in message:
            task = self.running.get(message["cancel"])
            if task is not None:
                task.cancel()
            return
        key = message.get("id")
        task = asyncio.ensure_future(self.answer(key, message.get("cmd"), message.get("args") or {}))
        self.running[key] = task
        task.add_done_callback(lambda _: self.running.pop(key, None))

    async def answer(self, key, name, args):
        started = time.perf_counter()
        current.set(key)
        try:
            command = self.commands.get(name)
            if command is None:
                raise PhoneError("UNKNOWN_COMMAND", f"There is no command '{name}'.")
            result = await command(**args)
            reply = {"id": key, "ok": True, "result": result}
        except asyncio.CancelledError:
            reply = {"id": key, "ok": False, "code": "CANCELLED", "error": "The request was given up."}
        except PhoneError as e:
            reply = {"id": key, "ok": False, "code": e.code, "error": str(e)}
        except TypeError as e:
            reply = {"id": key, "ok": False, "code": "BAD_ARGUMENTS", "error": str(e)}
        except Exception as e:  # noqa: BLE001 - whatever the library throws must reach the app as an answer
            reply = {"id": key, "ok": False, "code": "FAILED", "error": f"{type(e).__name__}: {e}"}
        reply["ms"] = round((time.perf_counter() - started) * 1000)
        self.send(reply)

    async def shutdown(self):
        """stdin closed: the app ended or let go. Nothing is left running on the iPhone."""
        others = [t for t in self.running.values() if t is not asyncio.current_task()]
        for task in others:
            task.cancel()
        if others:
            await asyncio.wait(others, timeout=3)
        await self.log_stop()
        try:
            await self.live_stop()
        except Exception as e:  # noqa: BLE001
            print(f"ending the live video: {e}", file=sys.stderr)
        try:
            await self._finish("closed")
        except Exception as e:  # noqa: BLE001
            print(f"ending the recording: {e}", file=sys.stderr)
        try:
            await asyncio.wait_for(self.phone.close(), 5)
        except Exception as e:  # noqa: BLE001
            print(f"closing the tunnel: {e}", file=sys.stderr)

    # ------------------------------------------------------------ the phone

    async def hello(self):
        return {"protocol": PROTOCOL, "python": sys.version.split()[0], **self.phone.library()}

    async def devices(self):
        return {"devices": await self.phone.devices()}

    async def status(self, udid):
        info = await self.phone.status(udid)
        # It may have opened the tunnel: the first thing the app asks for, and so the first chance to do this.
        if info["services"]["record"]:
            await self._cancel_left_behind(udid)
        return info

    async def pair(self, udid):
        return await self.phone.pair(udid)

    async def reveal(self, udid):
        return await self.phone.reveal(udid)

    async def mount(self, udid):
        self._not_while_recording()
        await self.live_stop()
        return await self.phone.mount(udid)

    async def wifi(self, udid, on):
        return await self.phone.set_wifi(udid, bool(on))

    async def open(self, udid):
        if self.recording and self.recording["udid"] != udid:
            raise PhoneError("BUSY", "Another iPhone is being recorded. Stop that recording first.")
        fresh = await self.phone.open(udid)
        await self._cancel_left_behind(udid)
        return {"opened": fresh}

    async def close(self):
        await self.live_stop()
        await self._finish("closed")
        await self.phone.close()
        return {}

    async def screenshot(self, udid):
        await self.open(udid)
        return await self.phone.screenshot()

    async def tap(self, udid, x, y, hold_ms=50):
        self._on_screen(x, y)
        await self.open(udid)
        async with self.input_lock:
            self._not_while_touching()
            await self.phone.tap(x, y, min(max(hold_ms, 30), 10_000) / 1000)
        return {}

    async def swipe(self, udid, x1, y1, x2, y2, duration_ms=300, edge="none"):
        self._on_screen(x1, y1)
        self._on_screen(x2, y2)
        await self.open(udid)
        async with self.input_lock:
            self._not_while_touching()
            await self.phone.swipe(x1, y1, x2, y2, min(max(duration_ms, 50), 5000) / 1000, edge)
        return {}

    async def type(self, udid, text):
        await self.open(udid)
        async with self.key_lock:
            await self.phone.type(text)
        return {"typed": len(text)}

    async def apps(self, udid, kind="User", sizes=False):
        return {"apps": await self.phone.apps(udid, kind, sizes)}

    async def facts(self, udid):
        return await self.phone.facts(udid)

    def _progress(self):
        """Tells how far the request is, not more often than anybody can see."""
        key, told = current.get(), [0.0]

        def progress(done):
            now = time.monotonic()
            if now - told[0] >= 0.1 or done >= 1:
                told[0] = now
                self.send({"event": "progress", "id": key, "done": round(done, 4)})

        return progress

    async def install(self, udid, path):
        await self.phone.install(udid, path, self._progress())
        return {}

    async def uninstall(self, udid, bundle_id):
        await self.phone.uninstall(udid, bundle_id)
        return {}

    async def files_list(self, udid, path="/", app=None):
        async with self.phone.files(udid, app) as files:
            return await files.list(path)

    async def files_pull(self, udid, path, folder, app=None):
        async with self.phone.files(udid, app) as files:
            return {"path": await files.pull(path, folder, self._progress())}

    async def files_push(self, udid, local, folder, app=None):
        async with self.phone.files(udid, app) as files:
            return {"path": await files.push(local, folder, self._progress())}

    async def files_delete(self, udid, path, app=None):
        async with self.phone.files(udid, app) as files:
            await files.delete(path)
        return {}

    async def files_make(self, udid, path, app=None):
        async with self.phone.files(udid, app) as files:
            await files.make(path)
        return {}

    async def clipboard_get(self, udid):
        await self.open(udid)
        return {"text": await self.phone.clipboard_get()}

    async def clipboard_set(self, udid, text):
        await self.open(udid)
        await self.phone.clipboard_set(text)
        return {}

    async def launch(self, udid, bundle_id, restart=False):
        await self.open(udid)
        return await self.phone.launch(bundle_id, restart)

    async def log(self, udid, seconds=5, process=None, text=None, errors=False, max_lines=300):
        return await self.phone.log(udid, min(max(seconds, 1), 60), process, text, errors, min(max(max_lines, 1), 2000))

    async def log_start(self, udid, process=None, text=None, errors=False):
        """The log as it is written, in "log" events, until log_stop. One at a time."""
        await self.log_stop()
        follow = {"process": process, "text": text, "errors": errors, "lines": [], "seen": 0, "left_out": 0}

        def on_line(line):
            follow["seen"] += 1
            if matches(line, follow["process"], follow["text"], follow["errors"]):
                follow["lines"].append(line)

        async def tell():
            while True:
                await asyncio.sleep(LOG_EVERY)
                lines, follow["lines"] = follow["lines"], []
                if lines:
                    self.send({"event": "log", "lines": lines[-LOG_BATCH:], "left_out": max(0, len(lines) - LOG_BATCH)})

        async def run():
            teller = asyncio.ensure_future(tell())
            try:
                await self.phone.log_follow(udid, on_line)
                reason = "it ended"
            except asyncio.CancelledError:
                raise
            except Exception as e:  # noqa: BLE001 - said in the event
                reason = str(e) or type(e).__name__
            finally:
                teller.cancel()
            self.send({"event": "log", "state": "lost", "reason": reason})

        follow["task"] = asyncio.ensure_future(run())
        self.following = follow
        return {}

    async def log_filter(self, process=None, text=None, errors=False):
        if self.following is not None:
            self.following.update(process=process, text=text, errors=errors)
        return {}

    async def log_stop(self):
        follow, self.following = self.following, None
        if follow is not None:
            follow["task"].cancel()
            await asyncio.wait([follow["task"]], timeout=3)
        return {}

    async def log_wait(self, udid, seconds=20, process=None, text=None, errors=False):
        """The first line that matches, or none in that time."""
        found = asyncio.get_running_loop().create_future()

        def on_line(line):
            if not found.done() and matches(line, process, text, errors):
                found.set_result(line)

        reader = asyncio.ensure_future(self.phone.log_follow(udid, on_line))
        try:
            await asyncio.wait([reader, found], timeout=min(max(seconds, 1), 120), return_when=asyncio.FIRST_COMPLETED)
            if not found.done() and reader.done():
                reader.result()
                raise PhoneError("LOST", "The log ended.")
            return {"line": found.result() if found.done() else None}
        finally:
            reader.cancel()
            await asyncio.wait([reader], timeout=3)

    async def crashes(self, udid):
        return {"reports": await self.phone.crashes(udid)}

    async def crash_save(self, udid, name, folder):
        return {"path": await self.phone.crash_save(udid, name, folder)}

    # ------------------------------------------------------------ live video

    async def live_start(self, udid):
        """The screen as video, in "video" events. The person's finger and keyboard go with it."""
        await self.open(udid)
        await self.phone.live_start(self._frame, self._live_lost)
        return {}

    def _frame(self, data, key, microseconds):
        self.send({"event": "video", "key": key, "us": microseconds, "data": base64.b64encode(data).decode("ascii")})

    def _live_lost(self, reason):
        self.send({"event": "live", "state": "lost", "reason": reason})

    async def live_stop(self):
        async with self.input_lock:
            await self._lift()
        await self.phone.live_stop()
        return {}

    async def live_touch(self, kind, x, y, edge="none"):
        """The person's finger: down, move and up, in the order they arrive."""
        self._on_screen(x, y)
        async with self.input_lock:
            if kind == "down":
                await self._lift()
                self.finger = (x, y, edge)
                await self.phone.touch("down", x, y, edge)
            elif self.finger is not None:
                edge = self.finger[2]
                self.finger = (x, y, edge) if kind == "move" else None
                await self.phone.touch("move" if kind == "move" else "up", x, y, edge)
        return {}

    async def _lift(self):
        if self.finger is not None:
            (x, y, edge), self.finger = self.finger, None
            await self.phone.touch("up", x, y, edge)

    async def live_stroke(self, usages):
        """One stroke of the keyboard: HID usages pressed together and let go."""
        async with self.key_lock:
            await self.phone.stroke([int(u) for u in usages])
        return {}

    async def live_paste(self, text):
        """Puts text on the iPhone's clipboard and pastes it, which takes any character."""
        async with self.key_lock:
            await self.phone.paste(text)
        return {}

    def _not_while_touching(self):
        if self.finger is not None:
            raise PhoneError("TOUCHING", "The person is touching the screen from the PC right now.")

    @staticmethod
    def _on_screen(x, y):
        if not (0 <= x <= 1 and 0 <= y <= 1):
            raise PhoneError("OFF_SCREEN", "The point is outside the screen.")

    # ------------------------------------------------------------ recording

    async def record_start(self, udid, path, max_seconds=600):
        await self.open(udid)
        limit = min(max(max_seconds, 1), MAX_RECORDING_SECONDS)
        # Shielded, lock included: giving the request up half way must not leave a recording nobody knows about, and
        # the shutdown waits for the lock.
        await asyncio.shield(self._begin(udid, path, limit))
        return self._state()

    async def _begin(self, udid, path, limit):
        async with self.record_lock:
            self._not_while_recording()
            # Written once before starting: where it cannot be remembered, it does not start.
            self._remember({"udid": udid, "id": None})
            try:
                recording_id = await self.phone.record_start()
            except BaseException:
                self._remember(None)
                raise
            started = {"udid": udid, "id": recording_id, "path": path, "limit": limit, "started": time.monotonic()}
            try:
                self._remember(started)
            except OSError:
                await self.phone.record_cancel(recording_id)
                raise
            self.recording = started
            started["timer"] = asyncio.ensure_future(self._limit(limit))

    async def _limit(self, seconds):
        await asyncio.sleep(seconds)
        try:
            await self._finish("time limit", from_timer=True)
        except Exception as e:  # noqa: BLE001
            self.send({"event": "recording", "state": "failed", "reason": "time limit", "error": str(e)})

    async def record_stop(self, udid):
        done = await asyncio.shield(self._finish("asked"))
        if done is None:
            raise PhoneError("NOT_RECORDING", "The screen is not being recorded.")
        return done

    async def record_state(self):
        return self._state()

    async def _finish(self, reason, from_timer=False):
        """Ends the recording and saves the video; discards it when it cannot be saved. None: there was none."""
        async with self.record_lock:
            current = self.recording
            if current is None:
                return None
            if not from_timer:
                current["timer"].cancel()
            self.recording = None
            partial = current["path"] + ".part"
            try:
                folder = os.path.dirname(current["path"])
                if folder:
                    os.makedirs(folder, exist_ok=True)
                # The iPhone goes on recording when the connection is lost: the video is fetched over a new one.
                await self.phone.open(current["udid"])
                info = await self.phone.record_stop(current["id"], partial)
                os.replace(partial, current["path"])
            except BaseException:
                if os.path.exists(partial):
                    os.remove(partial)
                try:
                    await self.phone.record_cancel(current["id"])
                    self._remember(None)
                except Exception as e:  # noqa: BLE001 - it stays in the state file, to be ended next time
                    print(f"cancelling the recording: {e}", file=sys.stderr)
                raise
            self._remember(None)
            done = {"path": current["path"], "reason": reason, "size": os.path.getsize(current["path"]), **info}
            if reason != "asked":
                self.send({"event": "recording", "state": "saved", **done})
            return done

    def _state(self):
        if self.recording is None:
            return {"recording": False}
        return {
            "recording": True,
            "path": self.recording["path"],
            "seconds": round(time.monotonic() - self.recording["started"], 1),
            "max_seconds": self.recording["limit"],
        }

    def _not_while_recording(self):
        if self.recording is not None:
            raise PhoneError("BUSY", "The screen is being recorded. Stop the recording first.")

    def _remember(self, recording):
        """Keeps which recording is under way, for the next process if this one is killed."""
        if not self.state_file:
            return
        if recording is None:
            if os.path.exists(self.state_file):
                os.remove(self.state_file)
            return
        key = recording["id"]
        with open(self.state_file, "w", encoding="utf-8") as f:
            json.dump({"udid": recording["udid"], "id": None if key is None else str(key)}, f)

    async def _cancel_left_behind(self, udid):
        if not self.state_file or self.recording is not None or not os.path.exists(self.state_file):
            return
        try:
            with open(self.state_file, encoding="utf-8") as f:
                left = json.load(f)
        except (OSError, ValueError):
            self._remember(None)
            return
        if left.get("udid") != udid:
            return
        if left.get("id"):
            try:
                await self.phone.record_cancel(left["id"])
            except Exception as e:  # noqa: BLE001
                # It may have ended by itself, or no longer answer to its id. Its recorder is started anew to be sure:
                # the recording was this app's, and one left running lasts two hours.
                print(f"the recording left behind: {e}", file=sys.stderr)
                try:
                    await self.phone.record_reset()
                except Exception as e2:  # noqa: BLE001 - kept in the file, for the next time
                    print(f"restarting the recorder: {e2}", file=sys.stderr)
                    return
            self.send({"event": "recording", "state": "discarded", "reason": "left behind"})
        self._remember(None)


async def serve(phone, out, state_file):
    loop = asyncio.get_running_loop()
    ended = asyncio.Event()
    bridge = Bridge(phone, out, state_file)

    # The selector loop (which the library needs on Windows) cannot read a pipe, so a thread does.
    def read():
        for line in sys.stdin:
            loop.call_soon_threadsafe(bridge.receive, line)
        loop.call_soon_threadsafe(ended.set)

    threading.Thread(target=read, daemon=True).start()
    bridge.send({"event": "ready", "protocol": PROTOCOL})
    await ended.wait()
    await bridge.shutdown()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--state", help="file that remembers a recording under way")
    parser.add_argument("--fake", action="store_true", help="a simulated iPhone, to test without one")
    options = parser.parse_args()

    # Only answers go to stdout: whatever a library prints goes to stderr.
    out = sys.stdout
    sys.stdout = sys.stderr
    out.reconfigure(encoding="utf-8", newline="\n")
    sys.stdin.reconfigure(encoding="utf-8")

    if options.fake:
        from fake_phone import FakePhone

        phone = FakePhone()
    else:
        from real_phone import RealPhone

        phone = RealPhone()

    if sys.platform == "win32":
        asyncio.set_event_loop(None)
        with asyncio.Runner(loop_factory=asyncio.SelectorEventLoop) as runner:
            runner.run(serve(phone, out, options.state))
    else:
        asyncio.run(serve(phone, out, options.state))


if __name__ == "__main__":
    main()
