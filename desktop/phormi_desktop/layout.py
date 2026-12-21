"""Where the chrome bar and the page window sit.

The platform-neutral layout describes the legacy separate windows. On Windows the backend
maps the same toolbar and panel heights into a single native shell; the browser itself stays
independent of WinForms.

"""

from __future__ import annotations

from dataclasses import dataclass

#: The bar's height in device-independent pixels: tall enough for a 44px touch target and the
#: address field, short enough that the page keeps the screen.
CHROME_HEIGHT = 56

#: Nothing is placed off-screen, and a window smaller than this is unusable.
MINIMUM_CONTENT_HEIGHT = 120
MINIMUM_WIDTH = 320

#: The environments screen drops down from the bar instead of opening a third window: it is
#: attached to the bar it was opened from, and closing it is a matter of height.
PANEL_HEIGHT = 420


@dataclass(frozen=True)
class Rect:
    x: int
    y: int
    width: int
    height: int

    def as_tuple(self) -> tuple[int, int, int, int]:
        return (self.x, self.y, self.width, self.height)


def control_rect(screen_width: int, screen_height: int, work_top: int = 0,
                 panel: bool = False) -> Rect:
    """The bar: full width, at the top of the usable screen, taller while its panel is open."""
    width = max(screen_width, MINIMUM_WIDTH)
    height = CHROME_HEIGHT + PANEL_HEIGHT if panel else CHROME_HEIGHT
    return Rect(0, max(work_top, 0), width, height)


def content_rect(screen_width: int, screen_height: int, work_top: int = 0) -> Rect:
    """The page: everything below the bar, and never shorter than a usable minimum.

    Deliberately unaffected by the panel: a panel that is open covers the top of the page rather
    than squeezing it, which is what a drop-down does and what keeps the page's own layout from
    jumping while the user reads a list of environments.
    """
    width = max(screen_width, MINIMUM_WIDTH)
    top = control_rect(screen_width, screen_height, work_top).y + CHROME_HEIGHT
    available = max(screen_height - top, 0)
    height = max(available, MINIMUM_CONTENT_HEIGHT)
    return Rect(0, top, width, height)


def fits(screen_width: int, screen_height: int) -> bool:
    """Whether a screen is tall enough to show the bar and a usable page at all."""
    return screen_height >= CHROME_HEIGHT + MINIMUM_CONTENT_HEIGHT
