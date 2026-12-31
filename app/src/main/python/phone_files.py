# SPDX-License-Identifier: GPL-3.0-or-later
"""The files of the iPhone that a PC may reach: its media folder and the documents of the apps that share them.

The media folder (photos, downloads) is only read. The photo library has an index of its own, which a file added or
deleted from outside does not reach, so that is refused here and not only hidden in the app.
"""
import asyncio
import contextlib
import os
import posixpath
import uuid

from phone_errors import PhoneError

PIECE = 1024 * 1024
FORBIDDEN = '<>:"/\\|?*'


def clean(path):
    """A path of the iPhone made absolute, without going above its root."""
    return posixpath.normpath("/" + str(path or "").replace("\\", "/")).replace("//", "/")


def pc_name(name):
    """A name of the iPhone as Windows takes it. It comes from the iPhone: it must not lead to another folder."""
    name = "".join("_" if c in FORBIDDEN or ord(c) < 32 else c for c in name).rstrip(". ")
    if name.split(".")[0].upper() in {"CON", "PRN", "AUX", "NUL", *(f"{d}{n}" for d in ("COM", "LPT") for n in range(1, 10))}:
        name = "_" + name
    return name or "_"


def free_path(folder, name):
    """A path in the folder of the PC that nothing has yet."""
    stem, extension = os.path.splitext(name)
    path, n = os.path.join(folder, name), 2
    while os.path.exists(path):
        path, n = os.path.join(folder, f"{stem} ({n}){extension}"), n + 1
    return path


def writable(app, path):
    """Whether the PC may change this path: inside the documents of an app, and not their root."""
    return bool(app) and clean(path).startswith("/Documents/")


class Files:
    """One open file service of the iPhone (AFC): the media folder, or the documents of an app."""

    def __init__(self, afc, app=None):
        self.afc = afc
        self.app = app

    async def _stat(self, path):
        from pymobiledevice3.exceptions import AfcException

        try:
            return await self.afc.stat(path)
        except AfcException:
            return None

    async def list(self, path):
        from pymobiledevice3.exceptions import AfcException

        path = clean(path)
        try:
            names = await self.afc.listdir(path)
        except AfcException as e:
            raise PhoneError("NO_FOLDER", f"{path} cannot be opened: it does not exist, or the iPhone does not allow it.") from e
        gate = asyncio.Semaphore(24)

        async def entry(name):
            async with gate:
                s = await self._stat(posixpath.join(path, name))
            if s is None:
                return None
            folder = s.get("st_ifmt") == "S_IFDIR"
            return {"name": name, "folder": folder, "size": 0 if folder else s["st_size"], "modified": s["st_mtime"].timestamp()}

        found = [e for e in await asyncio.gather(*(entry(n) for n in names)) if e]
        found.sort(key=lambda e: (not e["folder"], e["name"].lower()))
        return {"path": path, "entries": found, "writable": bool(self.app)}

    async def _walk(self, path):
        """Every file under a path, with its size and its path from there; folders as (path, None)."""
        s = await self._stat(path)
        if s is None:
            raise PhoneError("NO_FILE", f"{path} is not on the iPhone.")
        if s.get("st_ifmt") != "S_IFDIR":
            return [((), s["st_size"])]
        out, waiting = [((), None)], [()]
        while waiting:
            at = waiting.pop()
            for name in await self.afc.listdir(posixpath.join(path, *at)):
                s = await self._stat(posixpath.join(path, *at, name))
                if s is None:
                    continue
                if s.get("st_ifmt") == "S_IFDIR":
                    waiting.append((*at, name))
                    out.append(((*at, name), None))
                elif s.get("st_ifmt") == "S_IFREG":
                    out.append(((*at, name), s["st_size"]))
        return out

    async def pull(self, path, folder, progress):
        """Copies a file or a folder to a folder of the PC; the path it got there."""
        path = clean(path)
        os.makedirs(folder, exist_ok=True)
        found = await self._walk(path)
        total, done = sum(size or 0 for _, size in found) or 1, 0
        target = free_path(folder, pc_name(posixpath.basename(path) or "iPhone"))
        for parts, size in found:
            local = os.path.join(target, *(pc_name(p) for p in parts))
            if size is None:
                os.makedirs(local, exist_ok=True)
                continue
            partial = f"{local}.{uuid.uuid4().hex[:8]}.part"
            handle = await self.afc.fopen(posixpath.join(path, *parts), "r")
            try:
                with open(partial, "wb") as f:
                    left = size
                    while left > 0:
                        piece = await self.afc.fread(handle, min(PIECE, left))
                        if not piece:
                            raise PhoneError("LOST", "The copy stopped half way.")
                        f.write(piece)
                        left -= len(piece)
                        done += len(piece)
                        progress(done / total)
                os.replace(partial, local)
            except BaseException:
                with contextlib.suppress(OSError):
                    os.remove(partial)
                raise
            finally:
                with contextlib.suppress(Exception):
                    await self.afc.fclose(handle)
        return target

    def _must_be_writable(self, path):
        if not writable(self.app, path):
            raise PhoneError("READ_ONLY_FILES", "Only the documents of an app can be changed from the PC.")

    async def push(self, local, folder, progress):
        """Copies a file or a folder of the PC to a folder of the app's documents; the path it got."""
        name = os.path.basename(os.path.normpath(local))
        target = posixpath.join(clean(folder), name)
        self._must_be_writable(target)
        if not os.path.exists(local):
            raise PhoneError("NO_FILE", f"{local} is not on this PC.")
        stem, extension = posixpath.splitext(name)
        n = 2
        while await self._stat(target) is not None:
            target, n = posixpath.join(clean(folder), f"{stem} ({n}){extension}"), n + 1
        if os.path.isdir(local):
            files = [(os.path.join(at, f), os.path.relpath(os.path.join(at, f), local)) for at, _, names in os.walk(local) for f in names]
            await self.afc.makedirs(target)
        else:
            files = [(local, None)]
        total, done = sum(os.path.getsize(f) for f, _ in files) or 1, 0
        for source, inside in files:
            remote = target if inside is None else posixpath.join(target, *inside.split(os.sep))
            if inside is not None:
                await self.afc.makedirs(posixpath.dirname(remote))
            partial = remote + ".part"
            handle = await self.afc.fopen(partial, "w")
            try:
                try:
                    with open(source, "rb") as f:
                        while piece := f.read(PIECE):
                            await self.afc.fwrite(handle, piece)
                            done += len(piece)
                            progress(min(1, done / total))
                finally:
                    await self.afc.fclose(handle)
                await self.afc.rename(partial, remote)
            except BaseException:
                with contextlib.suppress(Exception):
                    await asyncio.wait_for(asyncio.shield(self.afc.rm_single(partial, force=True)), 3)
                raise
        return target

    async def delete(self, path):
        from pymobiledevice3.exceptions import AfcException

        path = clean(path)
        self._must_be_writable(path)
        try:
            await self.afc.rm(path)
        except AfcException as e:
            raise PhoneError("REFUSED", f"{path} could not be deleted: {e}") from e

    async def make(self, path):
        path = clean(path)
        self._must_be_writable(path)
        await self.afc.makedirs(path)
