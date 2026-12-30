#!/usr/bin/env python3
"""Capture deterministic states from the approved RC22 warning simulator."""

import argparse
import json
from pathlib import Path

from playwright.sync_api import sync_playwright

from capture_rc20_visual_reference import settled, verify


REFERENCE_SHA = "15a14d8fbd0bec5464043a378418397bf0a28b38495e9ccaf3b502cbb7a2da54"
SCREENS = (
    ("compact", False, "compact-portrait"),
    ("p30", False, "p30-portrait"),
    ("p30", True, "p30-landscape"),
    ("tablet", False, "tablet-portrait"),
)


def metrics(page):
    return page.evaluate("""() => {
      const origin = phone.getBoundingClientRect();
      const bounds = node => {
        const r = node.getBoundingClientRect();
        return { x: (r.x-origin.x)/zoom, y: (r.y-origin.y)/zoom, w: r.width/zoom, h: r.height/zoom };
      };
      const top = board.getBoundingClientRect().top;
      const cards = [...board.querySelectorAll('.card')];
      const index = cards.findIndex(card => card.getBoundingClientRect().bottom > top);
      return {
        screen: bounds(phone),
        dashboard: bounds(board),
        footer: bounds(by('stop').closest('footer')),
        stop: bounds(by('stop')),
        overlay: bounds(by('dock')),
        warningPanel: bounds(panel),
        boardOffset: board.scrollTop,
        cardIndex: index,
        cardOffset: index < 0 ? null : (cards[index].getBoundingClientRect().top - top)/zoom,
        rows: [...panel.querySelectorAll('.message')].map(node => ({
          key: node.dataset.key, bounds: bounds(node),
          ack: node.querySelector('[data-action="ack"]') ? bounds(node.querySelector('[data-action="ack"]')) : null,
          hide: bounds(node.querySelector('[data-action="close"]'))
        })),
        hasBackdropBlur: getComputedStyle(panel).backdropFilter.includes('blur')
      };
    }""")


def capture(page, out, preset, landscape, name):
    page.evaluate("""([preset, landscape]) => {
      selectScreen(preset, landscape);
      preferences(false);
      board.scrollTop = 160;
    }""", [preset, landscape])
    settled(page)
    before = metrics(page)
    page.evaluate("""() => {
      for (const key of ['disconnect', 'fixlost', 'solver', 'data', 'up']) {
        signal(key, true);
        faults.get(key).since = nowSim - conditions[key].delay;
      }
      evaluate();
    }""")
    settled(page)
    burst = metrics(page)
    if len(burst["rows"]) != 5:
        raise ValueError(f"{name}: expected five live warning rows")
    if (before["boardOffset"] != burst["boardOffset"] or before["cardIndex"] != burst["cardIndex"] or
            abs(before["cardOffset"] - burst["cardOffset"]) > 1 or before["stop"] != burst["stop"]):
        raise ValueError(f"{name}: warning burst changed fixed controls or the dashboard scroll anchor")
    if not burst["hasBackdropBlur"] or burst["overlay"]["h"] <= 0:
        raise ValueError(f"{name}: missing the approved visible frosted overlay")
    max_height = max(52, round(burst["screen"]["h"] * 0.20))
    if burst["overlay"]["h"] > max_height + 2:
        raise ValueError(f"{name}: warning panel exceeded its height budget")
    page.locator("#phone").screenshot(path=out / f"alarm-reference-burst-{name}.png", animations="disabled")
    page.evaluate("() => { acknowledge('disconnect'); hide('solver'); restore(); }")
    settled(page)
    recalled = metrics(page)
    if len(recalled["rows"]) != 5 or any(
        (row["ack"] is None) != (row["key"] == "disconnect") for row in recalled["rows"]
    ):
        raise ValueError(f"{name}: restore or episode-specific acknowledgement changed the wrong row")
    for row in recalled["rows"]:
        if row["ack"] is not None and row["hide"]["x"] < row["ack"]["x"] + row["ack"]["w"] - 1:
            raise ValueError(f"{name}: acknowledgement and Hide overlap")
    page.locator("#phone").screenshot(path=out / f"alarm-reference-recalled-{name}.png", animations="disabled")
    return {"before": before, "burst": burst, "recalled": recalled}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("out", type=Path)
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    reference = Path("docs/superpowers/specs/references/post-rc21-alarms.html").resolve()
    manifest = {"sha256": verify(reference, REFERENCE_SHA), "viewports": {}}
    with sync_playwright() as tool:
        browser = tool.chromium.launch()
        for preset, landscape, name in SCREENS:
            page = browser.new_page(viewport={"width": 1440, "height": 1700}, device_scale_factor=1)
            page.route("https://**/*", lambda route: route.abort())
            page.route("http://**/*", lambda route: route.abort())
            # Use explicit simulator transitions rather than waiting on variable real-time intervals.
            page.add_init_script("window.setInterval = () => 0")
            page.goto(reference.as_uri(), wait_until="load")
            manifest["viewports"][name] = capture(page, args.out, preset, landscape, name)
            page.close()
        browser.close()
    (args.out / "alarm-reference-metrics.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
