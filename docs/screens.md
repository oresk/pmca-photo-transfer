# Screens

Every state of the page (fifteen of them now that the share button is gone), captured
against the simulator's synthetic card (`cards/dev`) so the same set can be
regenerated on any machine.

The card is synthetic on purpose, and not only so it can be regenerated: a camera
card is somebody's photographs, and a repository is not the place for them. If these
are ever replaced with real ones, they have to be pictures whose owner is happy to
publish them — the generated ones are the safe default, and `make-fake-card.py`
draws every pixel of them.

```bash
tools/dev.sh &                 # or: tools/run-host.sh --card cards/dev
node tools/screens.mjs         # → docs/screens/*.png + contact-sheet.png
node tools/screens.mjs viewer  # only the screens whose name matches
```

The script drives headless Chrome over CDP with no dependencies (Node 22+ has
`WebSocket`), waits for each state instead of sleeping and hoping, and fails
loudly when the page is not in the state the shot is named after. ImageMagick
(`convert`, `montage`) is used when present to write the 2x captures at 1x with a
palette — 27 MB of screenshots become 1.8 MB — and is skipped when absent.

![all screens](screens/contact-sheet.png)

## The grid

| | |
|---|---|
| ![dark](screens/01-grid-dark.png) | ![light](screens/02-grid-light.png) |
| **01 · grid, dark** — the default, following the OS theme | **02 · grid, light** |
| ![stuck label](screens/03-grid-stuck-label.png) | ![flat](screens/04-grid-flat.png) |
| **03 · day label stuck** under the filter bar while scrolling | **04 · grouping off** — one flat list, newest first |
| ![new](screens/05-filter-new.png) | ![small phone](screens/06-grid-small-phone.png) |
| **05 · the "New" filter** — only offered when something is newer than last visit | **06 · a 320×568 phone**, two columns, nothing clipped |

## The viewer

| | |
|---|---|
| ![dark](screens/07-viewer-dark.png) | ![light](screens/08-viewer-light.png) |
| **07 · viewer, dark** — thumbnail as a blurred backdrop, then 1616×1080 | **08 · viewer, light** |
| ![bare](screens/09-viewer-photo-only.png) | ![toast](screens/13-toast.png) |
| **09 · photo on its own**, chrome hidden | **13 · a toast** over the grid |

## Waiting, and things that go wrong

| | |
|---|---|
| ![loading](screens/10-loading.png) | ![empty](screens/11-notice-empty-card.png) |
| **10 · the skeleton** while the card is being read | **11 · an empty card** |
| ![failed](screens/12-notice-card-failed.png) | ![toast](screens/13-toast.png) |
| **12 · the camera did not answer** — with the reason, not just a spinner | **13 · a toast** over the grid |

## On a laptop

| | |
|---|---|
| ![desktop grid](screens/15-desktop-grid.png) | ![desktop viewer](screens/16-desktop-viewer.png) |
| **15 · the same page at 1280×900** — the grid widens, it does not stretch | **16 · and its viewer** |

## On the camera's LCD

The panel is drawn by the app, not by Android's UI toolkit, and it is captured the
same way: `GET /api/shot` returns it as a PNG at 640×480, exactly as the camera
draws it into its framebuffer — which is 4:3, while the glass is 16:9. The copies
here are stretched to 853×480 by `tools/lcd-glass.sh`, because at 640×480 the
screenshots show text and codes the wrong shape. See
[camera.md](camera.md#the-panel-is-169-showing-a-43-framebuffer).

| | |
|---|---|
| ![hotspot](screens/lcd-hotspot-glass.png) | ![network](screens/lcd-network-glass.png) |
| **hotspot mode** — the network to join, its password, and code 1 of 2 | **network mode** — the address, and the page's code |
| ![debug](screens/lcd-debug-glass.png) | |
| **the debug panel**, opened with `AEL` | |
