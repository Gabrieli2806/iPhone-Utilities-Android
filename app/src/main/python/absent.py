# SPDX-License-Identifier: GPL-3.0-or-later
"""Stands in for native libraries that do not exist for Android and that this app does not reach. Any use says so."""
import abc
import sys
import types


class AbsentClass(abc.ABCMeta):
    """Made from ABCMeta, which the classes of the library that derive from these have too."""

    def __getattr__(cls, name):
        if name.startswith("_"):
            raise AttributeError(name)
        return make(name)


def make(name):
    return AbsentClass(name, (Missing,), {})


class Missing:
    """A plain class, so that the library can derive from it; making one fails."""

    def __new__(cls, *args, **kwargs):
        raise NotImplementedError("This native library is not available on Android.")


class AbsentModule(types.ModuleType):
    __path__ = []

    def __getattr__(self, name):
        if name.startswith("__"):
            raise AttributeError(name)
        return make(name)


class Finder:
    # The last one runs, but states no licence, and only another server's crash symbols need it.
    ROOTS = ("lzfse", "lzss", "qh3", "sslpsk_pmd3", "pytun_pmd3", "symbolicator_server")

    def find_spec(self, name, path=None, target=None):
        if name.split(".")[0] in self.ROOTS:
            from importlib.machinery import ModuleSpec
            return ModuleSpec(name, self, is_package=True)

    def create_module(self, spec):
        return AbsentModule(spec.name)

    def exec_module(self, module):
        pass


def install():
    sys.meta_path.insert(0, Finder())


def android():
    """Android does not let an app read /proc/version, which the library reads to know whether it is on WSL."""
    from pymobiledevice3.osu import os_utils
    os_utils.is_wsl = lambda: False
