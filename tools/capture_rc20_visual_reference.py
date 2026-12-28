#!/usr/bin/env python3
"""Capture approved, read-only browser fixtures on GitHub Actions."""

import argparse
import hashlib
import json
from pathlib import Path

from playwright.sync_api import sync_playwright


NTRIP_HASH = "ced49dab6dbaf4312eb4055cc5d985fcf699d7a6703471a3624a95e1588dab5c"
HOME_HASH = "1be34543c87cc55b4e8fda79733e21cef097b980fcef098e24f1c035bba47f2b"


def verify(path, expected):
    observed = hashlib.sha256(path.read_bytes()).hexdigest()
    if observed != expected:
        raise SystemExit(f"Reference hash mismatch: {path.name}: {observed}")
    return observed


def settled(page):
    page.evaluate("document.fonts.ready.then(() => new Promise(ok => requestAnimationFrame(() => requestAnimationFrame(ok))))")


def measure(screen):
    return screen.evaluate("""screen => {
      const bounds = node => { const r=node.getBoundingClientRect(); return {x:r.x,y:r.y,w:r.width,h:r.height}; };
      return {
        screen: bounds(screen),
        header: bounds(screen.querySelector('.top')),
        active: bounds(screen.querySelector('.status')),
        activeLabel: bounds(screen.querySelector('.status b')),
        rows: [...screen.querySelectorAll('.dense-item')].map(row => ({
          label:row.querySelector('strong').innerText,
          bounds:bounds(row), text:bounds(row.querySelector('.inspect')),
          save:bounds(row.querySelector('.save-cell')),
          fill:getComputedStyle(row).backgroundColor
        }))
      };
    }""")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("out", type=Path)
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    folder = Path("docs/superpowers/specs/references").resolve()
    ntrip = folder / "rc20-ntrip-switching.html"
    home = folder / "rc20-home-status.html"
    hashes = {"switching": verify(ntrip, NTRIP_HASH), "home": verify(home, HOME_HASH)}
    manifest = {
        "sha256": hashes,
        "viewports": {},
        "native_only_scenarios": ["previous", "disconnected", "restore-failed"],
    }
    with sync_playwright() as tool:
        browser = tool.chromium.launch()
        for width, height in ((378, 832), (430, 932)):
            for mode in ("light", "dark"):
                page = browser.new_page(viewport={"width": width, "height": height}, device_scale_factor=1)
                page.route("https://**/*", lambda route: route.abort())
                page.route("http://**/*", lambda route: route.abort())
                page.goto(ntrip.as_uri(), wait_until="load")
                page.evaluate("(mode) => document.documentElement.classList.toggle('dark', mode === 'dark')", mode)
                settled(page)
                screen = page.locator("#screen0")
                prefix = f"{width}x{height}-{mode}"
                measured = measure(screen)
                assert len(measured["rows"]) == 7, measured
                assert measured["rows"][0]["label"] == "TUBO00CZE0", measured
                assert measured["rows"][5]["label"] == "CPAR00CZE0", measured
                manifest["viewports"][prefix] = measured
                screen.screenshot(path=args.out / f"reference-switching-{prefix}.png")
                screen.get_by_text("SLAP01CZE0", exact=True).click()
                settled(page)
                screen.screenshot(path=args.out / f"reference-details-{prefix}.png")
                page.keyboard.press("Escape")
                screen.get_by_role("button", name="Save SLAP01CZE0", exact=True).click()
                settled(page)
                screen.screenshot(path=args.out / f"reference-saved-{prefix}.png")
                for scenario in ("idle", "nofix", "refresh", "rollback"):
                    page.locator("#scene").select_option(scenario)
                    settled(page)
                    screen.screenshot(path=args.out / f"reference-{scenario}-{prefix}.png", animations="disabled")
                    if scenario == "nofix":
                        screen.get_by_role("checkbox", name="Allow using device position as fallback").check()
                        settled(page)
                        screen.screenshot(path=args.out / f"reference-phone-{prefix}.png")
                    if scenario == "rollback":
                        screen.get_by_text("Restoring… · EUREF", exact=True).wait_for(timeout=5000)
                        settled(page)
                        screen.screenshot(path=args.out / f"reference-restoring-{prefix}.png")
                        screen.get_by_text("TUBO00CZE0: no valid RTCM. Restored CPAR00CZE0. Recording continued.",
                                           exact=True).wait_for(timeout=5000)
                        settled(page)
                        screen.screenshot(path=args.out / f"reference-switch-rejected-and-restored-{prefix}.png")
                page.goto(home.as_uri(), wait_until="load")
                page.evaluate("(mode) => document.documentElement.classList.toggle('dark', mode === 'dark')", mode)
                settled(page)
                page.screenshot(path=args.out / f"reference-home-{prefix}.png", animations="disabled")
                page.close()
        browser.close()
    (args.out / "reference-metrics.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
