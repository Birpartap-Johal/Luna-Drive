#!/usr/bin/env python3
"""Render the Luna Drive welcome-animation preview from the same
assets/timings/geometry as WelcomeAnim.java + HeroArt.java.
v1.2.3: studio-floor grounding (mockup B) in all three Light modes
(navy/dark/white), floor fades in only after landing.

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


# HeroArt grounding (v1.2.3 mockup B): tyre contacts as fractions
FRONT = (0.637, 0.982)
REAR = (0.936, 0.678)
SQUASH = 0.38
# mode -> (floor colour, sheen scale, shadow scale, shadow rgb, refl alpha)
def blend(a, b, k):
    return tuple(round(a[i] * (1 - k) + b[i] * k) for i in range(3))
MODES = {
    "navy":  (blend((0x16, 0x45, 0x4A), (0x2F, 0xE6, 0xD8), 0.38), 1.0, 1.0, (0, 0, 0), 40),
    "dark":  (blend((0xD6, 0xBC, 0x80), (0, 0, 0), 0.35), 0.62, 1.28, (0, 0, 0), 34),
    "white": (blend((0x55, 0x56, 0x2A), (0, 0, 0), 0.35), 0.52, 0.58, (0x43, 0x48, 0x3F), 22),
}


def pool(layer, cx, cy, rx, ry, rgb, alpha):
    """Radial-gradient ellipse pool, same stops as HeroArt.pool."""
    w, h = layer.size
    yy, xx = np.mgrid[0:h, 0:w]
    r = np.sqrt(((xx - cx) / rx) ** 2 + ((yy - cy) / ry) ** 2)
    prof = np.where(r < 0.62, 1 - 0.45 * (r / 0.62),
                    np.maximum(0, 0.55 * (1 - (r - 0.62) / 0.38)))
    a = np.array(layer).astype(np.float32)
    src_a = (prof * alpha / 255.0)[..., None]
    a[..., :3] = np.array(rgb, np.float32) * src_a + a[..., :3] * (1 - src_a)
    a[..., 3] = np.maximum(a[..., 3], prof * alpha)
    return Image.fromarray(np.clip(a, 0, 255).astype(np.uint8), "RGBA")


def ground_layer(car, box, mode="navy"):
    """HeroArt floor: horizon glow, sheen, perspective shadow,
    sheared reflection, tyre contact patches. Back to front."""
    colour, sheen_k, shadow_k, shadow_rgb, refl_a = MODES[mode]
    w = int(box[2] - box[0]); h = int(box[3] - box[1])
    comp_h = int(h * 1.14)
    layer = Image.new("RGBA", (w, comp_h), (0, 0, 0, 0))
    fx, fy = FRONT[0] * w, FRONT[1] * h
    rx2, ry2 = REAR[0] * w, REAR[1] * h
    layer = pool(layer, w * 0.56, h * 0.88, w * 0.58, h * 0.14, colour, 42 * sheen_k)
    layer = pool(layer, w * 0.48, h * 0.97, w * 0.54, h * 0.17, colour, 66 * sheen_k)
    layer = pool(layer, w * 0.52, h * 0.995, w * 0.36, h * 0.10, colour, 58 * sheen_k)
    # perspective shadow along tyre line (rotated pool approximated
    # by two pools) + main pool
    layer = pool(layer, (fx + rx2) / 2 - w * 0.10, (fy + ry2) / 2 + h * 0.015,
                 w * 0.46, h * 0.10, shadow_rgb, min(240, 118 * shadow_k))
    layer = pool(layer, w * 0.46, h * 0.975, w * 0.50, h * 0.082,
                 shadow_rgb, min(240, 132 * shadow_k))
    # sheared reflection
    shear = (REAR[1] - FRONT[1]) * (1 + SQUASH) / (REAR[0] - FRONT[0]) / (w / h)
    car_r = car.resize((w, h), Image.LANCZOS)
    refl = car_r.transform((w, comp_h), Image.AFFINE,
                           (1, 0, 0, shear / SQUASH, -1 / SQUASH,
                            (fy + SQUASH * fy - shear * fx) / SQUASH),
                           resample=Image.BILINEAR)
    ra = np.array(refl).astype(np.float32)
    fade = np.clip(1 - (np.arange(comp_h) - h * 0.74) / (comp_h - h * 0.74), 0, 1)
    ra[..., 3] *= fade[:, None] * (refl_a / 255.0)
    ra[:int(h * 0.60), :, 3] = 0
    layer.alpha_composite(Image.fromarray(ra.astype(np.uint8), "RGBA"))
    # contact patches
    layer = pool(layer, fx, fy + h * 0.006, w * 0.088, h * 0.030,
                 shadow_rgb, min(240, 205 * shadow_k))
    layer = pool(layer, rx2, ry2 + h * 0.006, w * 0.058, h * 0.024,
                 shadow_rgb, min(240, 195 * shadow_k))
    return layer


def mode_dashboard(mode):
    """Dashboard base per Light mode. Navy is the real render; dark
    and white are graded from it (grounding layer is exact, panel
    colours approximate) with the factory NaviBar kept as-is."""
    dash = dashboard_no_car()
    if mode == "navy":
        return dash
    arr = np.array(dash.convert("RGB")).astype(np.float32)
    if mode == "dark":
        grey = arr.mean(axis=2, keepdims=True)
        arr = (arr * 0.35 + grey * 0.25) * 0.55
        arr[..., 0] *= 1.12; arr[..., 2] *= 0.82
    else:  # white
        arr = 255 - arr
        arr = arr * 0.82 + np.array([230, 232, 226]) * 0.18
        grey = arr.mean(axis=2, keepdims=True)
        arr = arr * 0.72 + grey * 0.28
    out = Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8)).convert("RGBA")
    out.alpha_composite(dash.crop((0, APP_H, W, H)), (0, APP_H))  # factory bar
    return out


def main():
    car = load_asset("hero_cutout.webp")
    logo = load_asset("suzuki_s.webp")
    dash = dashboard_no_car()
    aspect = car.width / car.height
    centre = fit(W / 2, APP_H / 2 - APP_H * 0.03, W * 0.62, APP_H * 0.80, aspect)
    home = fit(236, 239, 416, 276, aspect)   # Gauge standing box, car lowered 4px onto floor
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
                    with_alpha(ground_layer(car, box), car_a * refl_a),
                    (int(box[0]), int(box[1])))
            frame.alpha_composite(
                with_alpha(car.resize((bw, bh), Image.LANCZOS), car_a),
                (int(box[0]), int(box[1])))
        frames.append(frame.convert("RGB"))

    tmp = "/tmp/luna-preview8"
    os.makedirs(tmp, exist_ok=True)
    for i, f in enumerate(frames):
        f.save(f"{tmp}/f{i:04d}.png")
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-framerate", str(FPS),
                    "-i", f"{tmp}/f%04d.png", "-c:v", "libx264",
                    "-pix_fmt", "yuv420p", "-crf", "18",
                    os.path.join(OUT, "v1.2.3-anim-preview8.mp4")], check=True)
    for name, ms in [("v1.2.3-anim8-1-logo.png", 800),
                     ("v1.2.3-anim8-2-centre.png", 2400),
                     ("v1.2.3-anim8-3-glide.png", 3500),
                     ("v1.2.3-anim8-4-landed.png", 5400)]:
        frames[min(len(frames) - 1, round(ms / 1000 * FPS))].save(
            os.path.join(OUT, name))
    print(f"{len(frames)} frames -> v1.2.3-anim-preview8.mp4 + 4 stills")
    # Landed still per Light mode + side-by-side vs mockup B + tyre zooms
    for mode in ("navy", "dark", "white"):
        still = mode_dashboard(mode)
        still.alpha_composite(ground_layer(car, home, mode),
                              (int(home[0]), int(home[1])))
        bw, bh = int(home[2] - home[0]), int(home[3] - home[1])
        still.alpha_composite(car.resize((bw, bh), Image.LANCZOS),
                              (int(home[0]), int(home[1])))
        still.convert("RGB").save(os.path.join(OUT, f"ground-{mode}.png"))
        still.crop((180, 240, 460, 420)).resize((840, 540), Image.LANCZOS).save(
            os.path.join(OUT, f"ground-{mode}-tyre-zoom.png"))
    mock = Image.open(os.path.join(OUT, "ground-b-floor.png")).convert("RGB")
    landed = Image.open(os.path.join(OUT, "ground-navy.png")).convert("RGB")
    side = Image.new("RGB", (W, H * 2 + 8), (255, 255, 255))
    side.paste(mock, (0, 0)); side.paste(landed, (0, H + 8))
    side.save(os.path.join(OUT, "v1.2.3-landed-vs-mockup-b.png"))
    print("ground-navy/dark/white + tyre zooms + side-by-side")


if __name__ == "__main__":
    main()
