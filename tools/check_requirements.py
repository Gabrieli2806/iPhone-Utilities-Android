"""Says whether app/requirements.txt has every library the bridge reaches, without building or running the app.

    %APPDATA%\\uv\\tools\\pymobiledevice3\\Scripts\\python.exe tools\\check_requirements.py

Imports, with the pymobiledevice3 of the PC, every module of it that the bridge names, and refuses any package that is
neither in requirements.txt nor stood in for by absent.py.
"""
import ast
import glob
import importlib
import importlib.metadata as metadata
import os
import re
import sys

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app")
PYTHON = os.path.join(ROOT, "src", "main", "python")
sys.path.insert(0, PYTHON)
import absent  # noqa: E402


def normal(name):
    return re.sub(r"[-_.]+", "-", name).lower()


with open(os.path.join(ROOT, "requirements.txt"), encoding="utf-8") as f:
    wanted = {normal(re.split(r"[=<>\s]", line)[0]) for line in f if line.strip()}
# What only the PC needs.
wanted.add("pywin32")
owners = metadata.packages_distributions()
missing = {}


class Guard:
    def find_spec(self, name, path=None, target=None):
        top = name.split(".")[0]
        if top in owners and not any(normal(o) in wanted for o in owners[top]):
            missing.setdefault(top, owners[top][0])
            raise ModuleNotFoundError(f"No module named {name!r}", name=name)


absent.install()
sys.meta_path.insert(0, Guard())
sys.meta_path.insert(0, sys.meta_path.pop(1))  # absent.py answers first

modules = set()
for path in glob.glob(os.path.join(PYTHON, "*.py")):
    with open(path, encoding="utf-8") as f:
        for node in ast.walk(ast.parse(f.read())):
            if isinstance(node, ast.ImportFrom) and (node.module or "").startswith("pymobiledevice3"):
                modules.add(node.module)
failed = 0
for module in sorted(modules):
    try:
        importlib.import_module(module)
    except Exception as e:  # noqa: BLE001
        failed += 1
        print(f"{module}: {type(e).__name__}: {e}")
print("Not in requirements.txt:", ", ".join(f"{k} ({v})" for k, v in missing.items()) or "nothing")
print(f"{len(modules)} modules, {failed} failed")
sys.exit(1 if failed else 0)
