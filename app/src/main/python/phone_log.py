# SPDX-License-Identifier: GPL-3.0-or-later
"""Which lines of the log are wanted. Chosen here: the iPhone writes hundreds a second, and most would travel for nothing."""


def matches(line, process=None, text=None, errors=False):
    return (
        (not process or process.lower() in line["process"].lower())
        and (not text or text.lower() in line["message"].lower())
        and (not errors or line["level"] in ("ERROR", "FAULT"))
    )
