"""Behemoth logo: a horned beast whose snout is a play button. Draws every size the app needs."""
import os, sys
from PIL import Image, ImageDraw, ImageFont, ImageFilter, ImageChops
OUT = os.path.dirname(os.path.abspath(__file__)); RES = os.path.join(OUT, "..", "app", "src", "main")
S = 4  # supersampling
def bez(p0, p1, p2, p3, n=60):
    return [tuple((1-t)**3*a+3*(1-t)**2*t*b+3*(1-t)*t*t*c+t**3*d for a, b, c, d in zip(p0, p1, p2, p3)) for t in (i/n for i in range(n+1))]
def grad(size, top, bot):
    w, h = size; g = Image.new("RGB", (1, h))
    for y in range(h): g.putpixel((0, y), tuple(int(a+(b-a)*y/max(1, h-1)) for a, b in zip(top, bot)))
    return g.resize(size)
def mir(p): return [(512-x, y) for x, y in p]
HORN = bez((196,232),(120,236),(34,196),(58,52)) + bez((58,52),(88,134),(140,158),(214,164))
EAR = [(150,232),(92,262),(120,296),(160,276)]
HEAD = [(186,176),(256,150),(256,462),(214,438),(186,372),(152,304),(146,246)]
BROW = [(160,244),(256,286),(256,318),(214,300),(166,276)]
EYE = [(172,268),(224,292),(216,308),(184,296)]
CHEEK = [(152,304),(186,372),(214,438),(224,360),(190,312)]
PLAY = [(230,352),(230,424),(294,388)]
def emblem(px):
    n = px*S; k = n/512
    im = Image.new("RGBA", (n, n), (0,0,0,0))
    def fill(pts, top, bot):
        ys = [y for _, y in pts]
        m = Image.new("L", (n, n), 0); ImageDraw.Draw(m).polygon([(x*k, y*k) for x, y in pts], fill=255)
        y0, y1 = int(min(ys)*k), max(int(max(ys)*k), int(min(ys)*k)+1)
        g = Image.new("RGB", (n, n)); g.paste(grad((n, y1-y0+1), top, bot), (0, y0))
        im.paste(g, (0, 0), m)
    ivory, ivory2 = ((255,246,232),(232,178,128)), ((246,222,196),(204,140,92))
    fill(HORN, *ivory); fill(mir(HORN), *ivory2)
    fill(EAR, (214,78,22), (150,44,10)); fill(mir(EAR), (176,56,12), (120,32,8))
    fill(HEAD, (255,150,64), (224,78,20)); fill(mir(HEAD), (236,108,34), (176,48,10))
    fill(CHEEK, (206,70,18), (160,44,10)); fill(mir(CHEEK), (160,46,12), (116,28,8))
    fill(BROW, (120,30,8), (92,20,6)); fill(mir(BROW), (96,22,6), (72,14,4))
    fill(EYE, (255,240,170), (255,196,60)); fill(mir(EYE), (255,240,170), (255,196,60))
    d = ImageDraw.Draw(im)
    d.ellipse([c*k for c in (200,332,312,444)], fill=(38,12,6,255))
    d.polygon([((x+2)*k, y*k) for x, y in PLAY], fill=(255,255,255,255))
    # trim the empty border so the beast fills the space it is given
    return im.crop((int(44*k), int(44*k), int(468*k), int(468*k))).resize((px, px), Image.LANCZOS)
def back(w, h, cx, cy, r):
    im = Image.new("RGB", (w, h), (13,6,5))
    g = Image.new("L", (w//2+1, h//2+1), 0); d = ImageDraw.Draw(g)
    for i in range(40, 0, -1):
        q = r*i/40/2; d.ellipse([cx/2-q, cy/2-q, cx/2+q, cy/2+q], fill=int(150*(1-i/40)**1.4))
    g = g.filter(ImageFilter.GaussianBlur(r/30)).resize((w, h))
    im.paste(Image.new("RGB", (w, h), (196,70,22)), (0, 0), g)
    return im
def square(px, pad=.09):
    im = back(px, px, px/2, px*.52, px*.72); e = emblem(int(px*(1-2*pad)))
    im.paste(e, ((px-e.width)//2, (px-e.height)//2), e); return im
def banner(w, h):
    im = back(w*2, h*2, w*.47, h, w*1.1); W, H = w*2, h*2
    e = emblem(int(H*.70)); im.paste(e, (int(W*.04), int(H*.15)), e)
    d = ImageDraw.Draw(im); x0 = int(W*.04)+e.width+int(W*.025); room = int(W*.96)-x0
    size = 10
    while ImageFont.truetype("C:/Windows/Fonts/bahnschrift.ttf", size+1).getlength("BEHEMOTH") < room*.97: size += 1
    f = ImageFont.truetype("C:/Windows/Fonts/bahnschrift.ttf", size)
    try: f.set_variation_by_name("Bold")
    except Exception: pass
    while f.getlength("BEHEMOTH") > room:
        size -= 1; f = ImageFont.truetype("C:/Windows/Fonts/bahnschrift.ttf", size); f.set_variation_by_name("Bold")
    d.text((x0, H*.50), "BEHEMOTH", font=f, fill=(255,255,255), anchor="lm")
    y = int(H*.50+size*.62); d.rounded_rectangle([x0+2, y, x0+room*.34, y+max(4, H//60)], radius=4, fill=(255,122,48))
    return im.resize((w, h), Image.LANCZOS)
square(1024).save(os.path.join(OUT, "behemoth-icon.png")); banner(1280, 720).save(os.path.join(OUT, "behemoth-banner.png"))
t = emblem(1024); t.save(os.path.join(OUT, "behemoth-emblem-transparent.png"))
pv = Image.new("RGB", (1280+740, 780), (90,90,90)); pv.paste(banner(1280,720),(20,20)); pv.paste(square(512),(1320,20))
x=1320
for s in (192,96,48): pv.paste(square(s),(x,560)); x+=s+20
pv.paste(banner(320,180),(1680,560)); pv.save(os.path.join(OUT, "preview.png"))
if "--install" in sys.argv:
    banner(320,180).save(os.path.join(RES,"res/drawable-xhdpi/banner.png")); square(192).save(os.path.join(RES,"assets/ipad_icon.png"))
    for root, _, fs in os.walk(os.path.join(RES, "res")):
        for f in fs:
            if f == "ic_launcher.png":
                p = os.path.join(root, f); s = Image.open(p).width; square(s).save(p); print(p, s)
