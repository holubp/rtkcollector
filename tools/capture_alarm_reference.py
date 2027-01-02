#!/usr/bin/env python3
"""Capture deterministic states from the approved RC22 warning simulator."""

import argparse
import json
from pathlib import Path
import subprocess

from playwright.sync_api import sync_playwright

from capture_rc20_visual_reference import settled, verify


REFERENCE_SHA = "15a14d8fbd0bec5464043a378418397bf0a28b38495e9ccaf3b502cbb7a2da54"
SCREENS = (
    ("compact", False, "compact-portrait"),
    ("p30", False, "p30-portrait"),
    ("p30", True, "p30-landscape"),
    ("tablet", False, "tablet-portrait"),
)

RC23_SCREENS = ((360, 640), (360, 780), (780, 360), (800, 1280), (320, 640))
RC23_STATES = ("empty", "shown", "mixed", "minimized", "pinned", "unread", "icon-gallery", "reset")
RC23_ORIGINAL_SHA = "08565af0080532d73dcdd554cbeb1ef397aa604b17d2d040dfbd3d966e72f435"
RC23_REFERENCE_SHA = "49c37a57e9ef89fa7ff87a0950ec6ca3ae1d4f1eaa6ce0ecdb9de728cd7b2428"


def capture_rc23(browser, out, source_sha):
    reference = Path("docs/superpowers/specs/references/rc23-warnings.html").resolve()
    reference_sha = verify(reference, RC23_REFERENCE_SHA)
    for width, height in RC23_SCREENS:
        for theme in ("light", "dark"):
            for scale in (1.0, 1.5):
                viewport = f"{width}x{height}-{theme}-{scale:.1f}"
                directory = out / "rc23" / viewport
                directory.mkdir(parents=True, exist_ok=True)
                for state in RC23_STATES:
                    page = browser.new_page(viewport={"width": 1440, "height": 1700}, device_scale_factor=1)
                    page.route("https://**/*", lambda route: route.abort())
                    page.route("http://**/*", lambda route: route.abort())
                    page.add_init_script("window.setInterval = () => 0")
                    page.goto(reference.as_uri(), wait_until="load")
                    page.evaluate("""([width, height, theme, scale, state]) => {
                      selectScreen(width === 800 ? 'tablet' : height === 360 ? 'p30' : 'compact', height === 360);
                      phone.style.width = width + 'px'; phone.style.height = height + 'px';
                      // Ignore the interactive simulator's fit-to-stage transform,
                      // including later ResizeObserver updates and subpixel centering.
                      Object.assign(phone.style, {position:'fixed', left:'0', top:'0',
                        transform:'none', outline:'none', boxShadow:'none', borderRadius:'0'});
                      phone.style.setProperty('--zoom', '1'); zoom = 1; layout();
                      board.style.setProperty('--clearance', Math.ceil(height * .2 + 8) + 'px');
                      reset(); setVariant(false); board.scrollTop = 160;
                      if (theme === 'dark') {
                        phone.style.setProperty('--paper', '#211f26');
                        phone.style.color = '#f1ecf3';
                        const style = document.createElement('style');
                        style.textContent = '#phone .card,#phone #tiles div{background:#393440;color:#eee} #phone .metric span,#phone .dataLine span,#phone .brand small{color:#d2cbd8} #phone #alerts{background:rgba(60,55,64,.85)} #phone .message{color:#fff;text-shadow:none} #phone .message small{color:#eee}';
                        document.head.append(style);
                      }
                      if (state === 'shown' || state === 'mixed' || state === 'minimized') {
                        example(state);
                      } else if (state === 'pinned') {
                        setCondition('pinned', true); hide('pinned');
                      } else if (state === 'unread') {
                        for (const key of ['data','battery','fixlost','quiet','disconnect','capacity']) setCondition(key,true);
                        panel.scrollTop = 0;
                        setCondition('debug', true);
                        unread.add('debug'); measure();
                      } else if (state === 'icon-gallery') {
                        phone.innerHTML = '<div id="reference-gallery" style="padding:16px;display:grid;grid-template-columns:repeat(3,1fr);gap:12px;align-content:start"></div>';
                        const gallery = by('reference-gallery');
                        for (const name of ['unplug','map-pin-off','radio-tower','battery-warning','moon','file-text','triangle-alert','bell-off','satellite-dish','sliders-horizontal','download','upload','storage']) {
                          const item = document.createElement('div'); item.dataset.icon = name;
                          item.innerHTML = svg(name === 'storage' ? 'warning-storage' : name) + '<div>' + name + '</div>';
                          gallery.append(item);
                        }
                      } else if (state === 'reset') {
                        phone.innerHTML = '<div style="padding:24px"><button id="reference-reset-control" aria-label="Reset to built-in" style="width:48px;height:48px">' + svg('reference-reset') + '</button></div>';
                      }
                      if (scale !== 1) {
                        const sizes = [phone, ...phone.querySelectorAll('*')].map(el => [el, parseFloat(getComputedStyle(el).fontSize)]);
                        for (const [el, size] of sizes) el.style.fontSize = (size * scale) + 'px';
                      }
                    }""", [width, height, theme, scale, state])
                    settled(page)
                    info = page.evaluate("""() => {
                      const origin = phone.getBoundingClientRect();
                      const box = el => { if (!el || el.closest('[hidden]') || el.hidden || getComputedStyle(el).visibility === 'hidden') return null;
                        const r = el.getBoundingClientRect(); return {x:r.x-origin.x,y:r.y-origin.y,w:r.width,h:r.height}; };
                      return {screen:box(phone), footer:box(phone.querySelector('footer')),
                        overlay:box(phone.querySelector('#dock')), panel:box(phone.querySelector('#alerts')),
                        hideAll:box(phone.querySelector('#hideAll')), restore:box(phone.querySelector('#hiddenCount')),
                        hideAllBell:box(phone.querySelector('#hideAll .ico use[href="#bell"]')?.closest('svg')),
                        hideAllChevron:box(phone.querySelector('#hideAll .ico use[href="#chevron-down"]')?.closest('svg')),
                        restoreBell:box(phone.querySelector('#hiddenCount .ico use[href="#bell"]')?.closest('svg')),
                        restoreChevron:box(phone.querySelector('#hiddenCount .ico use[href="#chevron-up"]')?.closest('svg')),
                        unread:box(phone.querySelector('#more')), reset:box(phone.querySelector('#reference-reset-control')),
                        resetGlyph:box(phone.querySelector('#reference-reset-control svg')),
                        openCount:phone.querySelector('#hideAll b')?.textContent || null,
                        minimizedCount:phone.querySelector('#hiddenCount b')?.textContent || null,
                        rows:[...phone.querySelectorAll('.message')].map(el => ({key:el.dataset.key,bounds:box(el),
                          ack:box(el.querySelector('.ack')), close:box(el.querySelector('.close')),
                          face:box(el.querySelector('.close')), glyph:box(el.querySelector('.close svg'))})),
                        icons:[...phone.querySelectorAll('[data-icon]')].map(el => ({key:el.dataset.icon,bounds:box(el.querySelector('svg'))}))};
                    }""")
                    info.update({"source_sha": source_sha, "original_reference_sha256": RC23_ORIGINAL_SHA,
                                 "reference_sha256": reference_sha, "viewport": viewport, "state": state,
                                 "theme": theme, "font_scale": scale, "width": width, "height": height})
                    if (info["screen"]["w"], info["screen"]["h"]) != (width, height):
                        raise ValueError(f"{viewport}/{state}: simulator capture rescaled or clipped")
                    page.locator('#phone').screenshot(path=directory / f"{state}.png", animations="disabled")
                    (directory / f"{state}.json").write_text(json.dumps(info, indent=2) + "\n", encoding="utf-8")
                    page.close()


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
    parser.add_argument("--source-sha", help="candidate Git SHA for pairing with native evidence")
    args = parser.parse_args()
    source_sha = args.source_sha or subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip()
    if len(source_sha) != 40 or any(c not in "0123456789abcdef" for c in source_sha):
        parser.error("--source-sha must be a full lowercase 40-character Git SHA")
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
        capture_rc23(browser, args.out, source_sha)
        browser.close()
    (args.out / "alarm-reference-metrics.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
