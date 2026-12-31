# SPDX-License-Identifier: GPL-3.0-or-later
import asyncio
import time


async def sleep_until(moment):
    """Waits for a time.perf_counter() moment. On Windows the loop's clock ticks every 15.6 ms and a shorter
    asyncio.sleep returns at once, which turned a swipe of 100 ms into one of 3."""
    while (left := moment - time.perf_counter()) > 0:
        await asyncio.sleep(left - 0.016 if left > 0.032 else 0)
