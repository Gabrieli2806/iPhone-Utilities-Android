# SPDX-License-Identifier: GPL-3.0-or-later


class PhoneError(Exception):
    """A failure with a code the app has words for."""

    def __init__(self, code, message):
        super().__init__(message)
        self.code = code
