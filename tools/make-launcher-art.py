"""The launcher's pictures (Kailil, 2027-01-01: "fully rebuild the launcher menu to look like BAR's main menu"), made from
BAR's lobby's own: its background, logo, window frame, buttons and check box as Android resources (nine-patches where they
stretch), its font Poppins, and the controls guide's pictures from docs/guide/img, smaller.
    python tools/make-launcher-art.py          (needs Pillow; reads BAR's public server, byar-chobby:test)
Writes app/src/main/res/drawable*/launcher_*, guide_* and res/font/poppins_*. BAR's art and the font: NOTICE.md.
"""
import gzip
import hashlib
import io
import os
import urllib.request

from PIL import Image, ImageDraw, ImageFont

APP = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(APP, "app", "src", "main", "res")
REPO = "https://repos-cdn.beyondallreason.dev/byar-chobby"
SKIN = "luamenu/widgets/chili/skins/armada blues/"
BAR = "luamenu/configs/gameconfig/byar/skinning/"


def get(url):
    with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "rapid-pull"}), timeout=30) as r:
        return r.read()


def lobby_files():
    """{name: md5} of BAR's newest lobby."""
    line = next(l for l in gzip.decompress(get(REPO + "/versions.gz")).decode().splitlines() if l.startswith("byar-chobby:test,"))
    print(line.split(",", 3)[3])
    data, out, i = gzip.decompress(get(REPO + "/packages/" + line.split(",")[1] + ".sdp")), {}, 0
    while i < len(data):
        n = data[i]
        out[data[i + 1:i + 1 + n].decode().lower()] = data[i + 1 + n:i + 17 + n].hex()
        i += 1 + n + 24
    return out


FILES = lobby_files()


def raw(name):
    md5 = FILES[name]
    b = gzip.decompress(get(REPO + "/pool/" + md5[:2] + "/" + md5[2:] + ".gz"))
    if hashlib.md5(b).hexdigest() != md5:
        raise ValueError(name + ": not the file its md5 names")
    return b


def picture(name):
    return Image.open(io.BytesIO(raw(name)))


def out(folder, name):
    os.makedirs(os.path.join(RES, folder), exist_ok=True)
    return os.path.join(RES, folder, name)


def nine(im, name, xs, ys, pad, folder="drawable-xhdpi"):
    """A nine-patch: xs, ys the ranges that stretch, pad (left, top, right, bottom) the margins round the content."""
    im = im.convert("RGBA")
    w, h = im.size
    # (a source with no alpha at its edge must not read as marks)
    n = Image.new("RGBA", (w + 2, h + 2), (0, 0, 0, 0))
    n.paste(im, (1, 1))
    black = (0, 0, 0, 255)
    for a, b in xs:
        for x in range(a, b):
            n.putpixel((x + 1, 0), black)
    for a, b in ys:
        for y in range(a, b):
            n.putpixel((0, y + 1), black)
    for x in range(pad[0], w - pad[2]):
        n.putpixel((x + 1, h + 1), black)
    for y in range(pad[1], h - pad[3]):
        n.putpixel((w + 1, y + 1), black)
    n.save(out(folder, name + ".9.png"), optimize=True)


def tint(im, r, g, b):
    im = im.convert("RGBA")
    ch = list(im.split())
    for i, k in enumerate((r, g, b)):
        ch[i] = ch[i].point(lambda v, k=k: min(255, int(v * k)))
    return Image.merge("RGBA", ch)


def main():
    # The menu's background: as BAR's sideways; upright the tank in its middle
    bg = picture(BAR + "background.jpg").convert("RGB")
    bg.resize((1920, round(1920 * bg.height / bg.width)), Image.LANCZOS).save(out("drawable-nodpi", "launcher_bg.jpg"), quality=82, optimize=True)
    w = round(bg.height * 0.5)
    left = 1380
    bg.crop((left, 0, left + w, bg.height)).resize((1080, 2160), Image.LANCZOS).save(out("drawable-port-nodpi", "launcher_bg.jpg"), quality=82, optimize=True)
    logo = picture(BAR + "headinglarge.png").convert("RGBA")
    logo = logo.crop(logo.getbbox())
    logo.resize((840, round(840 * logo.height / logo.width)), Image.LANCZOS).save(out("drawable-nodpi", "launcher_logo.webp"), quality=88, method=6)

    # The window with its metal corners; the rows and columns that stretch are plain ones (found below)
    frame = picture(SKIN + "tech_mainwindow_cool_small.png").convert("RGBA")
    nine(frame, "launcher_frame", [(160, 240)], [(100, 102)], (18, 14, 18, 14))

    # The menu's buttons: dark with a blue edge; the page shown, or a pressed one, in blue
    b = picture(SKIN + "tech_button_small2_bk.png")
    grey, blue = tint(b, .62, .62, .62), tint(b, .18, .62, 1.0)
    for im, name in ((grey, "launcher_button"), (blue, "launcher_button_on"), (tint(b, 1.25, .28, .25), "launcher_button_stop")):
        nine(im, name, [(20, 44)], [(20, 44)], (8, 4, 8, 4))
    # The long ones with cut corners (the lobby's links), and the blue one: Play
    wide = picture(SKIN + "tech_button_bright_small_bk.png").convert("RGBA")
    nine(tint(wide, .8, .8, .8), "launcher_wide", [(200, 312)], [(36, 44)], (40, 6, 40, 6))
    nine(tint(wide, .35, .95, 1.5), "launcher_wide_on", [(200, 312)], [(36, 44)], (40, 6, 40, 6))
    play = picture(SKIN + "extra/tech_button_action_fg.png").convert("RGBA")
    nine(tint(play, 1, .82, .82), "launcher_play", [(200, 312)], [(14, 20), (45, 51)], (24, 6, 24, 6))
    nine(tint(play, 1, 1.15, 1.1), "launcher_play_on", [(200, 312)], [(14, 20), (45, 51)], (24, 6, 24, 6))
    for src, name in (("tech_checkbox_checked", "launcher_check_on"), ("tech_checkbox_unchecked", "launcher_check_off")):
        picture(SKIN + src + ".png").convert("RGBA").resize((112, 112), Image.LANCZOS).save(out("drawable-xxxhdpi", name + ".png"), optimize=True)

    font = {}
    for style in ("regular", "medium"):
        font[style] = raw("fonts/poppins-%s.otf" % style)
        with open(out("font", "poppins_%s.otf" % style), "wb") as f:
            f.write(font[style])

    # The controls guide (LauncherGuide.java)
    img = os.path.join(APP, "docs", "guide", "img")
    for src, name in (("upright-overview", "overview"), ("dock-upright-commander", "dock"), ("place-spot", "place"),
                      ("camera-knob-rails", "camera"), ("dock-upright-army", "army"), ("sideways-overview", "sideways"),
                      ("pad-orders", "pad_orders"), ("pad-filters", "pad_filters"), ("pad-dgun", "pad_dgun")):
        im = Image.open(os.path.join(img, src + ".jpg")).convert("RGB")
        if src == "upright-overview":   # (a tall phone's whole screen: two screens of scrolling; the game and the dock)
            im = im.crop((0, round(im.height * .22), im.width, im.height))
        im.thumbnail((640, 1200), Image.LANCZOS)
        im.save(out("drawable-nodpi", "guide_" + name + ".webp"), quality=78, method=6)

    def f(size, style="medium"):
        return ImageFont.truetype(io.BytesIO(font[style]), size)

    dark, edge, blue_, white, dim = (24, 27, 31), (62, 74, 86), (0, 150, 255), (255, 255, 255), (168, 180, 190)

    def card(w, h):
        im = Image.new("RGB", (w * 2, h * 2), dark)   # (drawn at twice the size: smooth edges)
        return im, ImageDraw.Draw(im)

    def done(im, name):
        im.resize((im.width // 2, im.height // 2), Image.LANCZOS).save(out("drawable-nodpi", "guide_" + name + ".webp"), quality=88, method=6)

    # The mouse: what each button does, drawn
    im, d = card(640, 300)
    x, y, w, h = 470, 60, 260, 480
    d.rounded_rectangle((x, y, x + w, y + h), 130, fill=(38, 43, 49), outline=edge, width=6)
    d.rounded_rectangle((x, y, x + w, y + h), 130, outline=edge, width=6)
    d.pieslice((x + 8, y + 8, x + w - 8, y + 260), 180, 270, fill=(0, 92, 160))
    d.pieslice((x + 8, y + 8, x + w - 8, y + 260), 270, 360, fill=(150, 104, 0))
    d.rectangle((x + 8, y + 134, x + w // 2, y + 210), fill=(0, 92, 160))
    d.rectangle((x + w // 2, y + 134, x + w - 8, y + 210), fill=(150, 104, 0))
    d.line((x + w // 2, y + 6, x + w // 2, y + 210), fill=dark, width=8)
    d.line((x + 6, y + 214, x + w - 6, y + 214), fill=dark, width=8)
    d.rounded_rectangle((x + w // 2 - 22, y + 56, x + w // 2 + 22, y + 156), 22, fill=(210, 218, 226), outline=dark, width=6)

    def note(tx, ty, head, lines, anchor, to):
        d.text((tx, ty), head, font=f(38), fill=white, anchor=anchor + "a")
        for i, l in enumerate(lines):
            d.text((tx, ty + 52 + i * 40), l, font=f(30, "regular"), fill=dim, anchor=anchor + "a")
        d.line(to, fill=edge, width=4)
    note(400, 70, "Left", ["select; drag: a box"], "r", (412, 96, 486, 130))
    note(800, 70, "Right", ["move, attack, guard;", "drag: a line of units"], "l", (714, 130, 788, 96))
    note(800, 330, "Wheel", ["turn: zoom", "hold and drag: pan"], "l", (624, 160, 788, 356))
    done(im, "mouse")

    # BAR's default keys (the Grid preset, common/configs/keybind_defaults.json)
    im, d = card(640, 300)
    keys = {"Q": "", "W": "", "E": "Reclaim", "R": "Repair", "T": "", "Y": "Wait", "A": "Attack", "S": "", "D": "D-gun",
            "F": "Fight", "G": "Stop", "H": "Patrol", "Z": "", "X": "", "C": "", "V": "", "B": "", "N": ""}
    for r, row in enumerate(("QWERTY", "ASDFGH", "ZXCVBN")):
        for c, k in enumerate(row):
            kx, ky = 60 + r * 34 + c * 186, 50 + r * 172
            built = c < 4
            d.rounded_rectangle((kx, ky, kx + 172, ky + 156), 18, fill=(0, 62, 110) if built else (38, 43, 49),
                                outline=blue_ if built else edge, width=5)
            d.text((kx + 20, ky + 12), k, font=f(50), fill=white)
            if keys[k]:
                d.text((kx + 20, ky + 98), keys[k], font=f(32, "regular"), fill=dim)
    done(im, "keys")
    total = 0
    for folder, _, names in os.walk(RES):
        for n in names:
            if n.startswith(("launcher_", "guide_", "poppins_")) and not n.endswith(".xml"):
                size = os.path.getsize(os.path.join(folder, n))
                total += size
                print("%8d %s/%s" % (size, os.path.basename(folder), n))
    print("%8d in all" % total)


if __name__ == "__main__":
    main()
