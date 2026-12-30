#!/usr/bin/env python3
"""Render the Luna Drive welcome-animation preview from the same
assets/timings/geometry as WelcomeAnim.java + HeroArt.java.

Critical (Johal, 30 Dec 2026): the dashboard layer must NOT contain
the standing car. In the app Gauge.hideCar(true) hides it while the
animation runs, so the animation car is the only car on screen until
it lands. Preview5 composited the standing dashboard (car included)
under the animation, showing a ghost second car on the left. Here
the standing car + reflection are painted out of the dashboard base
before compositing; the left panel shows only panel/date/stats
fading in, exactly like the app.
"""
import base64, io, os, subprocess, sys
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.expanduser("~/workspace/your_files/luna-drive")
W, H, APP_H = 1280, 800, 660          # app area above factory NaviBar
FPS, DUR = 30, 5650                   # WelcomeAnim DUR 5200 + landed hold

# WelcomeAnim phase boundaries (ms) — keep in sync with WelcomeAnim.java
LOGO_IN_END, SHINE_START, SHINE_END = 400, 300, 1200
LOGO_OUT_START, LOGO_OUT_END = 1250, 1700
CAR_IN_START, CAR_IN_END = 1400, 2350
GLIDE_START, GLIDE_END = 2650, 4450
REFL_START, REFL_END = 4500, 5150


def load_asset(name):
    p = os.path.join(ROOT, "res/drawable-nodpi", name)
    if os.path.exists(p):
        return Image.open(p).convert("RGBA")
    raw = base64.b64decode(open(os.path.join(ROOT, "assets-b64", name + ".b64")).read())
    return Image.open(io.BytesIO(raw)).convert("RGBA")


def dashboard_no_car():
    """Standing dashboard with standing car + reflection removed."""
    im = Image.open(os.path.join(OUT, "v1.2.0-standing.png")).convert("RGBA")
    a = np.array(im)
    # Left panel gradient is horizontal: row y=60 is above the car,
    # so tile it down over the car/reflection region (date/stats
    # below y=408 stay untouched).
    a[64:408, 20:452] = a[60:61, 20:452]
    return Image.fromarray(a)


def clamp(v): return max(0.0, min(1.0, v))
def seg(t, a, b): return clamp((t - a) / (b - a))
def ease(v):
    v = clamp(v)
    return 4 * v ** 3 if v < .5 else 1 - (-2 * v + 2) ** 3 / 2
def lerp(a, b, k): return a + (b - a) * k


def fit(cx, cy, max_w, max_h, aspect):
    w = min(max_w, max_h * aspect); h = w / aspect
    return (cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)


def with_alpha(im, alpha):
    if alpha >= 0.999: return im
    out = im.copy()
    out.putalpha(out.getchannel("A").point(lambda v: int(v * alpha)))
    return out


def reflection_layer(car, box):
    """HeroArt reflection: shadow pool + squashed mirror, full length."""
    w = int(box[2] - box[0]); h = int(box[3] - box[1])
    comp_h = int(h * 1.14)
    layer = Image.new("RGBA", (w, comp_h), (0, 0, 0, 0))
    floor_y = h * 0.985
    shadow = Image.new("RGBA", (w, comp_h), (0, 0, 0, 0))
    d = ImageDraw.Draw(shadow)
    rx, ry = w * 0.49, h * 0.075
    d.ellipse([w / 2 - rx, floor_y - ry, w / 2 + rx, floor_y + ry], fill=(0, 0, 0, 150))
    layer.alpha_composite(shadow.filter(ImageFilter.GaussianBlur(w * 0.03)))
    refl_h = max(2, int(h * 0.14))
    mirror = car.resize((w, h)).transpose(Image.FLIP_TOP_BOTTOM)
    mirror = mirror.crop((0, h - int(h * 0.38), w, h)).resize((w, refl_h))
    fade = np.linspace(0.9, 0.0, refl_h)[:, None]
    ma = np.array(mirror).astype(np.float32)
    ma[:, :, 3] *= fade * (84 / 255)
    layer.alpha_composite(Image.fromarray(ma.astype(np.uint8)), (0, int(floor_y)))
    return layer


def main():
    car = load_asset("hero_cutout.webp")
    logo = load_asset("suzuki_s.webp")
    dash = dashboard_no_car()
    aspect = car.width / car.height
    centre = fit(W / 2, APP_H / 2 - APP_H * 0.03, W * 0.62, APP_H * 0.80, aspect)
    home = fit(236, 235, 416, 276, aspect)   # Gauge standing box
    logo_box = fit(W / 2, APP_H / 2, APP_H * 0.46, APP_H * 0.46,
                   logo.width / logo.height)
    logo_img = logo.resize((int(logo_box[2] - logo_box[0]),
                            int(logo_box[3] - logo_box[1])), Image.LANCZOS)
    ground = Image.new("RGBA", (W, APP_H), (13, 16, 27, 255))

    frames = []
    for i in range(int(DUR / 1000 * FPS) + 1):
        t = i * 1000 / FPS
        glide = ease(seg(t, GLIDE_START, GLIDE_END))
        frame = dash.copy()
        if glide < 1:
            frame.alpha_composite(with_alpha(ground, 1 - glide), (0, 0))
        logo_a = min(ease(seg(t, 0, LOGO_IN_END)),
                     1 - ease(seg(t, LOGO_OUT_START, LOGO_OUT_END)))
        if logo_a > 0.01:
            img = with_alpha(logo_img, logo_a)
            sweep = seg(t, SHINE_START, SHINE_END)
            if 0 < sweep < 1:
                band = Image.new("RGBA", img.size, (0, 0, 0, 0))
                bd = ImageDraw.Draw(band)
                bx = lerp(-img.width * 0.25, img.width * 1.25, sweep)
                bw = img.width * 0.30
                for x in range(img.width):
                    a = max(0.0, 1 - abs(x - bx) / bw)
                    if a > 0:
                        bd.line([(x, 0), (x, img.height)],
                                fill=(255, 255, 255, int(200 * a * logo_a)))
                # mask shine by logo alpha
                ba = np.array(band).astype(np.float32)
                ba[:, :, 3] *= np.array(img)[:, :, 3] / 255.0
                img.alpha_composite(Image.fromarray(ba.astype(np.uint8)))
            frame.alpha_composite(img, (int(logo_box[0]), int(logo_box[1])))
        car_a = ease(seg(t, CAR_IN_START, CAR_IN_END))
        if car_a > 0.01:
            box = tuple(lerp(centre[j], home[j], glide) for j in range(4)) \
                if glide > 0 else centre
            bw, bh = int(box[2] - box[0]), int(box[3] - box[1])
            refl_a = ease(seg(t, REFL_START, REFL_END))
            if refl_a > 0.01:
                frame.alpha_composite(
                    with_alpha(reflection_layer(car, box), car_a * refl_a),
                    (int(box[0]), int(box[1])))
            frame.alpha_composite(
                with_alpha(car.resize((bw, bh), Image.LANCZOS), car_a),
                (int(box[0]), int(box[1])))
        frames.append(frame.convert("RGB"))

    tmp = "/tmp/luna-preview7"
    os.makedirs(tmp, exist_ok=True)
    for i, f in enumerate(frames):
        f.save(f"{tmp}/f{i:04d}.png")
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-framerate", str(FPS),
                    "-i", f"{tmp}/f%04d.png", "-c:v", "libx264",
                    "-pix_fmt", "yuv420p", "-crf", "18",
                    os.path.join(OUT, "v1.2.2-anim-preview7.mp4")], check=True)
    for name, ms in [("v1.2.2-anim7-1-logo.png", 800),
                     ("v1.2.2-anim7-2-centre.png", 2400),
                     ("v1.2.2-anim7-3-glide.png", 3500),
                     ("v1.2.2-anim7-4-landed.png", 5400)]:
        frames[min(len(frames) - 1, round(ms / 1000 * FPS))].save(
            os.path.join(OUT, name))
    print(f"{len(frames)} frames -> v1.2.2-anim-preview7.mp4 + 4 stills")


if __name__ == "__main__":
    main()
