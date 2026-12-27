#!/usr/bin/env python3
"""
Takes every screenshot in docs/screenshots from the browser demo.

The pictures in the README are the first thing anyone sees, so they should be reproducible rather
than whatever happened to be on screen the day someone cropped them. This drives headless Chrome
over the DevTools protocol — no extra packages beyond websocket-client — and writes each file at
the size the README expects.

    npm --prefix meridian-frontend run build
    npx --prefix meridian-frontend vite preview --port 4174 &
    python3 tools/screenshots.py --url http://127.0.0.1:4174/

Every screen is taken in both themes. The demo account is made up and seeded from the date, so the
numbers move with the calendar; that is the point of it, and why these are retaken rather than
touched up.
"""
from __future__ import annotations

import argparse
import base64
import json
import socket
import subprocess
import sys
import time
import urllib.request
from pathlib import Path

from websocket import create_connection

DESKTOP = dict(width=1440, height=900, deviceScaleFactor=2, mobile=False)
PHONE = dict(width=390, height=844, deviceScaleFactor=2, mobile=True)

# name -> what to do once the app is open. "region" clips to an element, "full" takes the page.
SHOTS = [
    # Desktop, one viewport each.
    dict(name="home", device=DESKTOP, tab="Home"),
    dict(name="stock", device=DESKTOP, tab="Home", open_stock="NVDA"),
    dict(name="stock-full", device=DESKTOP, tab="Home", open_stock="NVDA", full=True, max_height=1512),
    dict(name="portfolio", device=DESKTOP, tab="Portfolio"),
    # Panels inside Portfolio, clipped to the panel itself.
    dict(name="risk", device=DESKTOP, tab="Portfolio", region="Risk", width=752),
    dict(name="targets", device=DESKTOP, tab="Portfolio", region="Target allocation", width=752),
    dict(name="orders", device=DESKTOP, tab="Portfolio", region="Order history", width=752),
    dict(name="lab", device=DESKTOP, tab="Lab", full=True, max_height=1480),
    # Phone.
    dict(name="phone-home", device=PHONE, tab="Home"),
    dict(name="phone-stock", device=PHONE, tab="Home", open_stock="NVDA"),
    dict(name="phone-buy", device=PHONE, tab="Home", click="Buy"),
    dict(name="phone-portfolio", device=PHONE, tab="Portfolio"),
]


class Chrome:
    """Just enough of the DevTools protocol to open a page, poke it and photograph it."""

    def __init__(self, binary: str):
        port = _free_port()
        self.process = subprocess.Popen(
            [binary, "--headless=new", f"--remote-debugging-port={port}", "--no-sandbox",
             "--disable-gpu", "--hide-scrollbars", "--disable-dev-shm-usage",
             "--force-prefers-reduced-motion", "about:blank"],
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        page = _wait_for_page(port)
        self.ws = create_connection(page["webSocketDebuggerUrl"], timeout=60)
        self.next_id = 0
        self.send("Page.enable")

    def send(self, method: str, **params):
        self.next_id += 1
        self.ws.send(json.dumps({"id": self.next_id, "method": method, "params": params}))
        while True:
            message = json.loads(self.ws.recv())
            if message.get("id") == self.next_id:
                if "error" in message:
                    raise RuntimeError(f"{method}: {message['error']}")
                return message.get("result", {})

    def evaluate(self, expression: str, await_promise: bool = True):
        result = self.send("Runtime.evaluate", expression=expression, awaitPromise=await_promise,
                           returnByValue=True)
        if result.get("exceptionDetails"):
            raise RuntimeError(result["exceptionDetails"].get("text", "script failed"))
        return result["result"].get("value")

    def close(self):
        self.ws.close()
        self.process.terminate()


def _free_port() -> int:
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def _wait_for_page(port: int, seconds: int = 30):
    for _ in range(seconds * 2):
        try:
            tabs = json.load(urllib.request.urlopen(f"http://127.0.0.1:{port}/json"))
            pages = [tab for tab in tabs if tab["type"] == "page"]
            if pages:
                return pages[0]
        except Exception:
            pass
        time.sleep(0.5)
    raise SystemExit("Chrome did not start. Is it installed?")


# Clicking by the words on the control, because the tabs are state rather than routes.
CLICK = """
(() => {
  const want = %s.toLowerCase();
  const all = [...document.querySelectorAll('button, a, [role="button"], [role="tab"]')];
  const text = (el) => (el.getAttribute('aria-label') || el.textContent || '').trim().toLowerCase();
  const hit = all.find((el) => text(el) === want)
    || all.find((el) => text(el).startsWith(want))
    || all.find((el) => text(el).includes(want));
  if (!hit) return false;
  hit.click();
  return true;
})()
"""

# A panel is a section named by its own heading, so look the heading up and take the section round it.
FIND_REGION = """
(() => {
  const want = %s.trim().toLowerCase();
  const named = [...document.querySelectorAll('[aria-label]')]
    .find((e) => (e.getAttribute('aria-label') || '').trim().toLowerCase() === want);
  const heading = [...document.querySelectorAll('h1, h2, h3')]
    .find((h) => (h.textContent || '').trim().toLowerCase() === want);
  const el = named || (heading && (heading.closest('section, article') || heading.parentElement));
  if (!el) return null;
  %s
})()
"""

SETTLE = """
(async () => {
  // Let the charts draw and the numbers land before the shutter.
  await new Promise((r) => setTimeout(r, %d));
  document.activeElement && document.activeElement.blur();
  return document.title;
})()
"""


# The app reads both of these before it paints, so they are set before any page script runs.
SEED = """
try {
  sessionStorage.setItem('meridian_demo', '1');
  localStorage.setItem('meridian_theme', '%s');
} catch (storageIsBlockedOnAboutBlank) { /* nothing to do */ }
"""


def open_app(chrome: Chrome, url: str, theme: str, device: dict) -> None:
    chrome.send("Emulation.setDeviceMetricsOverride", **device)
    if getattr(chrome, "seed_id", None):
        chrome.send("Page.removeScriptToEvaluateOnNewDocument", identifier=chrome.seed_id)
    chrome.seed_id = chrome.send("Page.addScriptToEvaluateOnNewDocument",
                                 source=SEED % theme)["identifier"]
    chrome.send("Page.navigate", url=url)
    _wait_until_loaded(chrome)
    chrome.evaluate(SETTLE % 3500)


def _wait_until_loaded(chrome: Chrome, seconds: int = 20) -> None:
    for _ in range(seconds * 4):
        try:
            if chrome.evaluate("document.readyState", await_promise=False) == "complete":
                return
        except RuntimeError:
            pass                                      # the old document is going away
        time.sleep(0.25)
    raise RuntimeError("the page never finished loading")


def take(chrome: Chrome, shot: dict, url: str, theme: str, out: Path) -> Path:
    device = dict(shot["device"])
    open_app(chrome, url, theme, device)

    if shot.get("tab") and shot["tab"] != "Home":
        if not chrome.evaluate(CLICK % json.dumps(shot["tab"])):
            raise RuntimeError(f"could not find the {shot['tab']} tab")
        chrome.evaluate(SETTLE % 2500)

    if shot.get("open_stock"):
        if not chrome.evaluate(CLICK % json.dumps(shot["open_stock"])):
            raise RuntimeError(f"could not find {shot['open_stock']} to open")
        chrome.evaluate(SETTLE % 2500)

    if shot.get("click"):
        if not chrome.evaluate(CLICK % json.dumps(shot["click"])):
            raise RuntimeError(f"could not find the {shot['click']} control")
        chrome.evaluate(SETTLE % 1800)

    name = f"{shot['name']}-{theme}.png" if not shot.get("one_theme") else f"{shot['name']}.png"
    path = out / name

    if shot.get("region"):
        chrome.evaluate(FIND_REGION % (json.dumps(shot["region"]), "el.scrollIntoView({ block: 'start' }); return true;"))
        chrome.evaluate(SETTLE % 1200)
        # Page coordinates, not viewport ones. captureBeyondViewport reads the clip against the
        # whole page, so a rect taken after scrollIntoView -- where the element sits at viewport y
        # of about zero while its page y is hundreds down -- clips the top of the page instead of
        # the panel. That failure is quiet: it produces a real screenshot of the wrong thing.
        box = chrome.evaluate(FIND_REGION % (json.dumps(shot["region"]),
                                             "const r = el.getBoundingClientRect();"
                                             " return { x: r.x + window.scrollX, y: r.y + window.scrollY,"
                                             " width: r.width, height: r.height };"))
        if not box:
            raise RuntimeError(f"no region called {shot['region']}")
        pad = 16
        clip = dict(x=max(0, box["x"] - pad), y=max(0, box["y"] - pad),
                    width=box["width"] + pad * 2, height=box["height"] + pad * 2, scale=1)
        data = chrome.send("Page.captureScreenshot", clip=clip, captureBeyondViewport=True)
    elif shot.get("full"):
        metrics = chrome.send("Page.getLayoutMetrics")["cssContentSize"]
        height = min(metrics["height"], shot.get("max_height", metrics["height"]))
        data = chrome.send("Page.captureScreenshot", captureBeyondViewport=True,
                           clip=dict(x=0, y=0, width=device["width"], height=height, scale=1))
    else:
        data = chrome.send("Page.captureScreenshot")

    path.write_bytes(base64.b64decode(data["data"]))
    return path


def hero(out: Path) -> Path:
    """
    The one picture at the top of the README: the desktop in both themes with a phone in front.

    Composed from the shots just taken rather than drawn by hand, so it cannot drift away from what
    the app actually looks like.
    """
    from PIL import Image                               # only the hero needs Pillow

    width, height = 2400, 1260
    canvas = Image.new("RGB", (width, height), (244, 244, 244))

    def rounded(image: Image.Image, radius: int) -> Image.Image:
        from PIL import ImageDraw
        mask = Image.new("L", image.size, 0)
        ImageDraw.Draw(mask).rounded_rectangle([0, 0, *image.size], radius=radius, fill=255)
        image.putalpha(mask)
        return image

    dark = Image.open(out / "home-dark.png").convert("RGBA")
    light = Image.open(out / "home-light.png").convert("RGBA")
    phone = Image.open(out / "phone-stock-dark.png").convert("RGBA")

    # Light behind on the right, dark in front on the left, phone in front of both.
    light = rounded(light.resize((1500, 938)), 22)
    dark = rounded(dark.resize((1620, 1013)), 24)
    phone = rounded(phone.resize((380, 822)), 34)

    canvas.paste(light, (860, 60), light)
    canvas.paste(dark, (60, 180), dark)
    canvas.paste(phone, (1870, 330), phone)

    path = out / "hero.png"
    canvas.save(path, optimize=True)
    return path


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--url", default="http://127.0.0.1:4174/", help="where the built app is served")
    parser.add_argument("--out", default="docs/screenshots", help="where the pictures go")
    parser.add_argument("--chrome", default="google-chrome", help="the browser to drive")
    parser.add_argument("--only", help="take just the shots whose name contains this")
    parser.add_argument("--hero-only", action="store_true", help="only rebuild hero.png from what is there")
    args = parser.parse_args()

    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    if args.hero_only:
        print("  ", hero(out).name)
        return 0

    chrome = Chrome(args.chrome)
    taken, failed = [], []
    try:
        for shot in SHOTS:
            if args.only and args.only not in shot["name"]:
                continue
            for theme in ("dark", "light"):
                try:
                    taken.append(take(chrome, shot, args.url, theme, out))
                    print("  ", taken[-1].name)
                except Exception as problem:            # one bad shot should not lose the rest
                    failed.append(f"{shot['name']}-{theme}: {problem}")
                    print("  !", failed[-1], file=sys.stderr)
    finally:
        chrome.close()

    if not failed and not args.only:
        print("  ", hero(out).name)
    print(f"\n{len(taken)} taken, {len(failed)} failed")
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
