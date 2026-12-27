"""Exercise the bundled renderers with Chromium. Optional, requires Python Playwright."""
import base64
import struct
import tempfile
from pathlib import Path
from zipfile import ZipFile

from playwright.sync_api import sync_playwright


def check(page, kind, text, valid=True):
    encoded = base64.b64encode(text.encode()).decode()
    page.evaluate("typeset('" + kind + "',new TextDecoder().decode(Uint8Array.from(atob('"
                  + encoded + "'),c=>c.charCodeAt(0))))")
    for _ in range(250):
        result = page.evaluate("window.answer")
        if result is not None:
            break
        page.wait_for_timeout(40)
    assert result is not None, "Render timed out"
    if not valid:
        assert result is False, text
        return
    data = base64.b64decode(result["data"], validate=True)
    assert data.startswith(b"\x89PNG\r\n\x1a\n")
    width, height = struct.unpack(">II", data[16:24])
    assert width > 8 and height > 8 and width * height < 1600000
    assert result["em"] > 0
    if kind == "inline":
        assert 0 < result["baseline"] < height
    print(kind, width, height)


def main():
    apk = Path(__file__).resolve().parents[1] / "out/Sessions.apk"
    with tempfile.TemporaryDirectory() as directory, ZipFile(apk) as archive, sync_playwright() as p:
        for asset in ("typeset.html", "typeset.js", "mermaid.js", "mathjax.js"):
            archive.extract("assets/" + asset, directory)
        browser = p.chromium.launch()
        page = browser.new_page()
        page.context.set_offline(True)
        external = []
        page.on("request", lambda r: external.append(r.url) if r.url.startswith(("http:", "https:")) else None)
        page.goto((Path(directory) / "assets/typeset.html").as_uri())
        check(page, "inline", r"\alpha_i^2+\sqrt{x}")
        check(page, "math", r"\sum_{i=1}^{n}\frac{x_i}{\sqrt{2\pi}}")
        check(page, "math", r"\begin{aligned}a&=b+c\\d&=x^2\end{aligned}")
        check(page, "math", r"\frac{", False)
        check(page, "mermaid", "flowchart LR\nA[Input] --> B[Decode] --> C[Output]")
        check(page, "mermaid", "sequenceDiagram\nA->>B: message\nB-->>A: reply")
        check(page, "mermaid", "invalid diagram", False)
        check(page, "mermaid", "%%{init: {}}%%\ngraph LR\nA-->B", False)
        check(page, "mermaid", "graph TD\nA-->B\nA-->C")
        assert not external, external
        browser.close()


if __name__ == "__main__":
    main()
