"""
Llavero v5: Seeed XIAO nRF52840 Sense + OLED 0,96" I2C (GND VCC SCL SDA) + LiPo 402025 150 mAh.

Pila de capas (de delante a atrás):
  cristal ahumado (enrasado) | máscara impresa | OLED (cristal 1,45 + placa 1,2) | hueco con el USB-C
  | XIAO (componentes hacia la pantalla) | cables de la batería | cinta de espuma | LiPo | tapa trasera

La XIAO va unida a la pantalla con 4 cables cortos y se coloca con el USB-C atravesando la pared izquierda,
así el cargador entra entero y la boca queda sellada contra la caja.

Ejes: X derecha, Y arriba (lado de los pines de la pantalla), Z hacia el que mira la pantalla.
Z = 0 cara trasera, Z = T cara frontal. Origen XY = centro de la placa de la pantalla.

Bordes con continuidad de curvatura (G2): esquinas en planta y perfil de los cantos son cuartos de superelipse
(|u|^n + |v|^n = 1, n = 4), cuya curvatura es 0 donde empalman con las caras planas.

Medidas de referencia:
  OLED  ER-OLEDM0.96-1: placa 27,30 x 27,80 x 1,2; cristal 26,70 x 19,26 x 1,45 a 4,27 del borde de los pines;
        zona visible 23,744 x 12,864 a 5,37; zona activa 21,744 x 10,864 a 6,37; taladros a 23,3 x 23,8.
  XIAO  21,0 x 17,8; dos filas de 7 pines a 2,54 separadas 15,24.
  LiPo  402025 con protección: ~20,5 x 28 x 4,0.
Lo marcado (MEDIR) conviene confirmarlo con calibre cuando lleguen las piezas.
"""

import math
from pathlib import Path

import cadquery as cq

# ---------------------------------------------------------------------------
# Piezas reales
# ---------------------------------------------------------------------------
OLED_W, OLED_H, OLED_PCB_T = 27.30, 27.80, 1.20
OLED_GLASS_W, OLED_GLASS_H, OLED_GLASS_T = 26.70, 19.26, 1.45
OLED_GLASS_TOP = 4.27            # borde de la placa (lado pines) -> borde del cristal
OLED_VA_W, OLED_VA_H, OLED_VA_TOP = 23.744, 12.864, 5.37
OLED_AA_W, OLED_AA_H, OLED_AA_TOP = 21.744, 10.864, 6.37
OLED_HOLES = (23.3, 23.8)
OLED_HOLE_D = 2.0
OLED_HEADER_FROM_TOP = 1.5       # (MEDIR)
OLED_BACK_COMP_T = 1.0           # componentes en la cara trasera de la pantalla (MEDIR)

XIAO_L, XIAO_W, XIAO_PCB_T = 21.0, 17.8, 1.2       # (MEDIR grosor)
XIAO_ROW_SPACING, XIAO_PITCH = 15.24, 2.54
USB_W, USB_H, USB_L = 8.94, 3.26, 7.35
USB_OVERHANG = 0.8               # lo que sobresale el USB-C del borde de la XIAO (MEDIR)
XIAO_COMP_T = 1.8                # resto de componentes de la cara superior (MEDIR)

BAT_W, BAT_L, BAT_T = 20.5, 28.0, 4.0              # (MEDIR largo con la placa de protección)
WIRE_GAP = 1.5                   # soldaduras/cables de la batería bajo la XIAO
FOAM_T = 1.0                     # cinta de espuma de doble cara
BAT_CLEAR = 0.2

PLUG_W, PLUG_T = 12.2, 6.5       # cabeza de un cable USB-C normal
FIT = 0.2

# ---------------------------------------------------------------------------
# Caja
# ---------------------------------------------------------------------------
WALL = 1.4
BACK_WALL = 1.0
GLASS_T = 1.0                    # metacrilato ahumado (0 = sin cristal)
MASK_T = 0.6
GLASS_RIM = 0.8                  # distancia del cristal al borde de la cara plana
GLASS_FIT = 0.15
WINDOW_MARGIN = 0.3

N_SUPER = 4.0                    # exponente de las superelipses (curvatura continua)
CORNER_R = 4.0                   # tamaño de las esquinas en planta
EDGE_E = 2.0                     # tamaño del redondeo de los cantos frontal y trasero
CORNER_SEG = 28
EDGE_SEC = 12

GAP_USB = USB_H + 0.2            # placa de la pantalla -> placa de la XIAO
PORT_CLEAR = 0.15
RECESS_CLEAR = 0.3
SEAM_LAP = 0.7                   # solape a 45º de la unión
SEAM_CLEAR = 0.1

LANYARD_D = 2.2
LANYARD_WALL = 1.0
BAT_X = -1.5                     # la batería va algo a la izquierda para dejar sitio al túnel de la anilla

# ---------------------------------------------------------------------------
# Derivadas
# ---------------------------------------------------------------------------
SQ2 = math.sqrt(2)
CAV_X, CAV_Y = OLED_W / 2 + FIT, OLED_H / 2 + FIT
BX, BY = CAV_X + WALL, CAV_Y + WALL

D_OLED = GLASS_T + MASK_T
D_OLED_PCB_BACK = D_OLED + OLED_GLASS_T + OLED_PCB_T
D_XIAO_TOP = D_OLED_PCB_BACK + GAP_USB
D_XIAO_BOT = D_XIAO_TOP + XIAO_PCB_T
D_BAT = D_XIAO_BOT + WIRE_GAP + FOAM_T
D_BAT_BACK = D_BAT + BAT_T + BAT_CLEAR
T = D_BAT_BACK + BACK_WALL
z_of = lambda d: T - d
Z_SEAM = EDGE_E

PIX_Y = OLED_H / 2 - (OLED_AA_TOP + OLED_AA_H / 2)
VA_Y = OLED_H / 2 - (OLED_VA_TOP + OLED_VA_H / 2)

USB_ZC = z_of(D_XIAO_TOP) + USB_H / 2
XIAO_X0 = -CAV_X + 0.05
USB_FACE_X = XIAO_X0 - USB_OVERHANG
XIAO_CX = XIAO_X0 + XIAO_L / 2
RECESS_DEPTH = BX - (-USB_FACE_X)        # distancia de la cara exterior a la boca del USB

FACE_A, FACE_B, FACE_R = BX - EDGE_E, BY - EDGE_E, CORNER_R - EDGE_E
GLASS_A, GLASS_B = FACE_A - GLASS_RIM, FACE_B - GLASS_RIM
GLASS_CR = max(FACE_R - GLASS_RIM, 0.6)

K_IN = (BAT_X + BAT_W / 2) + BAT_L / 2 + 0.4           # recta x+y que limita el refuerzo de la esquina
CORNER_DIAG = (BX + BY) - CORNER_R * (1 - 2 ** (-1 / N_SUPER)) * 2
K_TUN = (K_IN + CORNER_DIAG) / 2
D_GUSSET0 = D_XIAO_BOT + 0.3
Z_TUN = (z_of(D_GUSSET0) + Z_SEAM) / 2

assert RECESS_DEPTH > 0.2, "La boca del USB-C queda fuera de la pared"
assert (K_TUN - K_IN) / SQ2 - LANYARD_D / 2 >= 0.9, "Poca pared entre la anilla y la batería"
assert (CORNER_DIAG - K_TUN) / SQ2 - LANYARD_D / 2 >= 0.9, "Poca pared entre la anilla y el exterior"
assert z_of(D_GUSSET0) - Z_SEAM > LANYARD_D + 1.5


# ---------------------------------------------------------------------------
# Geometría con curvatura continua
# ---------------------------------------------------------------------------
def super_outline(a, b, r, n=N_SUPER, seg=CORNER_SEG, z=0.0):
    """Rectángulo de semilados a, b con esquinas de cuarto de superelipse de tamaño r (G2 con los lados)."""
    r = max(min(r, a, b), 1e-3)
    pts = []
    for sx, sy, a0 in ((1, 1, 0), (-1, 1, 90), (-1, -1, 180), (1, -1, 270)):
        cx, cy = sx * (a - r), sy * (b - r)
        for i in range(seg + 1):
            th = math.radians(a0 + 90 * i / seg)
            c, s = math.cos(th), math.sin(th)
            x = cx + r * math.copysign(abs(c) ** (2 / n), c)
            y = cy + r * math.copysign(abs(s) ** (2 / n), s)
            pts.append((x, y, z))
    clean = [pts[0]]
    for p in pts[1:]:
        if math.dist(p, clean[-1]) > 1e-4:
            clean.append(p)
    if math.dist(clean[0], clean[-1]) < 1e-4:
        clean.pop()
    return clean


def wire(pts):
    return cq.Wire.makePolygon([cq.Vector(*p) for p in pts], close=True)


def outline_solid(a, b, r, z0, z1):
    return cq.Workplane("XY").add(cq.Solid.extrudeLinear(cq.Face.makeFromWires(wire(super_outline(a, b, r, z=z0))),
                                                         cq.Vector(0, 0, z1 - z0)))


def edge_profile(k, sections=EDGE_SEC, n=N_SUPER, e=EDGE_E):
    """(inset, altura desde la cara) del canto: cuarto de superelipse de tamaño e."""
    out = []
    for i in range(sections + 1):
        th = math.radians(90 * i / sections)
        s = e - e * math.cos(th) ** (2 / n)          # 0 en la pared lateral, e en la cara
        t = e - e * math.sin(th) ** (2 / n)          # e en la pared lateral, 0 en la cara
        out.append((s, t))
    return out


def edge_loft(z_face, direction):
    """Sólido del canto: de la cara (z_face) hacia dentro `direction` (+1 hacia arriba, -1 hacia abajo)."""
    prof = sorted(edge_profile(0), key=lambda p: p[1])
    wires = []
    for s, t in prof:
        wires.append(wire(super_outline(BX - s, BY - s, CORNER_R - s, z=z_face + direction * t)))
    if direction < 0:
        wires = wires
    return cq.Workplane("XY").add(cq.Solid.makeLoft(wires, False))


def offset_rect(dx, z0, z1, r=0.4):
    return outline_solid(CAV_X + dx, CAV_Y + dx, r + max(dx, 0), z0, z1)


def box(x0, x1, y0, y1, z0, z1):
    return cq.Workplane("XY").box(x1 - x0, y1 - y0, z1 - z0, centered=False).translate((x0, y0, z0))


def rrect_yz(y0, y1, z0, z1, r, x0, x1):
    r = min(r, (y1 - y0) / 2, (z1 - z0) / 2)
    sk = cq.Sketch().rect(y1 - y0, z1 - z0).vertices().fillet(r)
    return (cq.Workplane("YZ").workplane(offset=x0).center((y0 + y1) / 2, (z0 + z1) / 2)
            .placeSketch(sk).extrude(x1 - x0))


def stadium_yz(yc, zc, w, h, x0, x1):
    return (cq.Workplane("YZ").workplane(offset=x0).center(yc, zc)
            .placeSketch(cq.Sketch().slot(w - h, h)).extrude(x1 - x0))


# ---------------------------------------------------------------------------
# Carcasa delantera
# ---------------------------------------------------------------------------
def make_front():
    front_edge = edge_loft(T, -1)                                  # z de T-e a T
    straight = outline_solid(BX, BY, CORNER_R, Z_SEAM, T - EDGE_E)
    body = front_edge.union(straight)

    # Hueco interior (abierto por detrás) hasta la máscara
    body = body.cut(offset_rect(0, Z_SEAM - 1, z_of(D_OLED)))
    # Ventana de la máscara sobre la zona visible
    wx, wy = OLED_VA_W / 2 + WINDOW_MARGIN, OLED_VA_H / 2 + WINDOW_MARGIN
    win = (cq.Workplane("XY").workplane(offset=z_of(D_OLED) - 0.1).center(0, VA_Y)
           .placeSketch(cq.Sketch().rect(2 * wx, 2 * wy).vertices().fillet(0.6)).extrude(MASK_T + 0.2))
    body = body.cut(win)
    # Alojamiento del cristal ahumado
    if GLASS_T > 0:
        ga, gb = GLASS_A + GLASS_FIT, GLASS_B + GLASS_FIT
        body = body.cut(outline_solid(ga, gb, GLASS_CR + GLASS_FIT, z_of(GLASS_T), T + 1))

    # Refuerzo en la esquina superior derecha (dentro del hueco) con el túnel de la anilla
    z_g1 = z_of(D_GUSSET0)
    tri = (cq.Workplane("XY").workplane(offset=Z_SEAM - 0.5)
           .polyline([(CAV_X + 0.3, K_IN - CAV_X - 0.3), (CAV_X + 0.3, CAV_Y + 0.3), (K_IN - CAV_Y - 0.3, CAV_Y + 0.3)])
           .close().extrude(z_g1 - Z_SEAM + 0.5))
    body = body.union(tri.intersect(offset_rect(0, Z_SEAM, z_g1)))

    # Unión trasera: chaflán interior a 45º que recibe la lengüeta de la tapa
    lap = cq.Workplane("XY").add(cq.Solid.makeLoft([
        wire(super_outline(CAV_X + SEAM_LAP, CAV_Y + SEAM_LAP, 0.4 + SEAM_LAP, z=Z_SEAM - 0.01)),
        wire(super_outline(CAV_X, CAV_Y, 0.4, z=Z_SEAM + SEAM_LAP)),
    ], True))
    body = body.cut(lap)

    # USB-C: paso justo para la boca + rebaje exterior para la cabeza del cable
    body = body.cut(stadium_yz(0, USB_ZC, USB_W + 2 * PORT_CLEAR, USB_H + 2 * PORT_CLEAR, -BX - 1, -CAV_X + 0.5))
    n = cq.Vector(1, 1, 0).normalized()
    t = cq.Vector(-1, 1, 0).normalized()
    p = n * (K_TUN / SQ2)
    tunnel = (cq.Workplane(cq.Plane(origin=(p.x, p.y, Z_TUN), xDir=n.toTuple(), normal=t.toTuple()))
              .workplane(offset=-15).circle(LANYARD_D / 2).extrude(30))
    body = body.cut(tunnel)
    body = body.cut(rrect_yz(-PLUG_W / 2 - RECESS_CLEAR, PLUG_W / 2 + RECESS_CLEAR,
                             USB_ZC - PLUG_T / 2 - RECESS_CLEAR, USB_ZC + PLUG_T / 2 + RECESS_CLEAR,
                             1.5, -BX - 1, -BX + RECESS_DEPTH))
    return body


# ---------------------------------------------------------------------------
# Tapa trasera
# ---------------------------------------------------------------------------
def make_back():
    cap = edge_loft(0, +1)                                         # z de 0 a e
    cap = cap.cut(offset_rect(0, BACK_WALL, Z_SEAM + 1))
    tongue = cq.Workplane("XY").add(cq.Solid.makeLoft([
        wire(super_outline(CAV_X + SEAM_LAP - SEAM_CLEAR, CAV_Y + SEAM_LAP - SEAM_CLEAR,
                           0.4 + SEAM_LAP - SEAM_CLEAR, z=Z_SEAM)),
        wire(super_outline(CAV_X + 0.02, CAV_Y + 0.02, 0.42, z=Z_SEAM + SEAM_LAP - SEAM_CLEAR - 0.02)),
    ], True))
    tongue = tongue.cut(offset_rect(0, Z_SEAM - 1, Z_SEAM + 2))
    return cap.union(tongue)


def make_glass():
    return outline_solid(GLASS_A, GLASS_B, GLASS_CR, z_of(GLASS_T), T)


# ---------------------------------------------------------------------------
# Modelos de referencia de las placas
# ---------------------------------------------------------------------------
def make_oled():
    hx, hy = OLED_W / 2, OLED_H / 2
    z_pcb0 = z_of(D_OLED_PCB_BACK)
    pcb = box(-hx, hx, -hy, hy, z_pcb0, z_pcb0 + OLED_PCB_T)
    for sx in (-1, 1):
        for sy in (-1, 1):
            pcb = pcb.cut(cq.Workplane("XY").workplane(offset=z_pcb0 - 1)
                          .center(sx * OLED_HOLES[0] / 2, sy * OLED_HOLES[1] / 2).circle(OLED_HOLE_D / 2).extrude(OLED_PCB_T + 2))
    for i in range(4):
        x = (i - 1.5) * 2.54
        pcb = pcb.cut(cq.Workplane("XY").workplane(offset=z_pcb0 - 1)
                      .center(x, hy - OLED_HEADER_FROM_TOP).circle(0.5).extrude(OLED_PCB_T + 2))
    gtop = hy - OLED_GLASS_TOP
    glass = box(-OLED_GLASS_W / 2, OLED_GLASS_W / 2, gtop - OLED_GLASS_H, gtop, z_pcb0 + OLED_PCB_T, z_of(D_OLED))
    comps = box(-10, 10, 6.0, hy - 2.6, z_pcb0 - OLED_BACK_COMP_T, z_pcb0)       # regulador y pasivos
    fpc = box(-6.5, 6.5, -hy, -hy + 6.0, z_pcb0 - 0.3, z_pcb0)                    # flex doblado por detrás
    return pcb.union(glass).union(comps).union(fpc)


def make_oled_active():
    y0 = OLED_H / 2 - OLED_AA_TOP
    return box(-OLED_AA_W / 2, OLED_AA_W / 2, y0 - OLED_AA_H, y0, z_of(D_OLED) - 0.05, z_of(D_OLED) - 0.01)


def make_xiao():
    z0 = z_of(D_XIAO_BOT)
    x0, x1 = XIAO_X0, XIAO_X0 + XIAO_L
    pcb = box(x0, x1, -XIAO_W / 2, XIAO_W / 2, z0, z0 + XIAO_PCB_T)
    for sy in (-1, 1):
        for k in range(7):
            x = XIAO_CX + (k - 3) * XIAO_PITCH
            pcb = pcb.cut(cq.Workplane("XY").workplane(offset=z0 - 1).center(x, sy * XIAO_ROW_SPACING / 2)
                          .circle(0.5).extrude(XIAO_PCB_T + 2))
    comps = box(USB_FACE_X + USB_L + 0.3, x1 - 1.0, -7.0, 7.0, z0 + XIAO_PCB_T, z0 + XIAO_PCB_T + XIAO_COMP_T)
    return pcb.union(comps)


def make_usb():
    """Receptáculo USB-C: sección de estadio 8,94 x 3,26 con extremos semicirculares."""
    return stadium_yz(0, USB_ZC, USB_W, USB_H, USB_FACE_X, USB_FACE_X + USB_L)


def make_battery():
    z0 = z_of(D_BAT + BAT_T)
    return box(BAT_X - BAT_W / 2, BAT_X + BAT_W / 2, -BAT_L / 2, BAT_L / 2, z0, z0 + BAT_T)


def make_plug():
    """Cabeza de un cable USB-C típico (12,2 x 6,5 con esquinas de radio 1) hasta la boca del receptáculo."""
    return rrect_yz(-PLUG_W / 2, PLUG_W / 2, USB_ZC - PLUG_T / 2, USB_ZC + PLUG_T / 2, 1.0, USB_FACE_X - 25, USB_FACE_X)


# ---------------------------------------------------------------------------
def volume(wp):
    return sum(s.Volume() for s in wp.solids().vals())


def clean_stl(path):
    import trimesh
    m = trimesh.load(str(path))
    m.merge_vertices()
    m.update_faces(m.nondegenerate_faces(height=1e-9))
    m.remove_unreferenced_vertices()
    m = max(m.split(only_watertight=False), key=lambda q: len(q.faces))
    m.export(str(path))
    return m.is_watertight


def main():
    out = Path(__file__).resolve().parent / "salida"
    (out / "imprimir").mkdir(parents=True, exist_ok=True)
    (out / "montaje").mkdir(exist_ok=True)

    parts = {"carcasa": make_front(), "tapa": make_back(), "cristal": make_glass()}
    refs = {"pantalla": make_oled(), "pantalla_pixeles": make_oled_active(), "xiao": make_xiao(),
            "usb_c": make_usb(), "bateria": make_battery(), "cargador_usb": make_plug()}

    print(f"Caja: {2 * BX:.2f} x {2 * BY:.2f} x {T:.2f} mm (sin contar nada que sobresalga)")
    print(f"Capas (desde el frente): cristal {GLASS_T}, máscara {MASK_T}, OLED {OLED_GLASS_T + OLED_PCB_T:.2f}, "
          f"hueco USB {GAP_USB:.2f}, XIAO {XIAO_PCB_T}, cables {WIRE_GAP}, espuma {FOAM_T}, LiPo {BAT_T}+{BAT_CLEAR}, fondo {BACK_WALL}")
    print(f"USB-C: centro en y=0, a {D_XIAO_TOP - USB_H / 2:.2f} mm del frente; boca a {RECESS_DEPTH:.2f} mm de la superficie")
    print(f"Píxeles: centro en y={PIX_Y:+.2f}; cristal ahumado {2 * GLASS_A:.2f} x {2 * GLASS_B:.2f}")
    print(f"Túnel anilla: x+y={K_TUN:.2f}, z={Z_TUN:.2f}")

    items = {**parts, **refs}
    skip = {frozenset(("usb_c", "cargador_usb")), frozenset(("pantalla", "pantalla_pixeles")),
            frozenset(("cristal", "pantalla_pixeles"))}
    bad = 0
    names = list(items)
    for i in range(len(names)):
        for j in range(i + 1, len(names)):
            a, b = names[i], names[j]
            if frozenset((a, b)) in skip:
                continue
            v = volume(items[a].intersect(items[b]))
            if v > 0.01:
                bad += 1
                print(f"  CHOQUE {a} vs {b}: {v:.3f} mm3")
    print("Choques:", bad)

    front_print = parts["carcasa"].translate((0, 0, -Z_SEAM))          # frente arriba, unión sobre la cama
    back_print = parts["tapa"]                                          # cara exterior sobre la cama
    for name, wp in (("carcasa", front_print), ("tapa", back_print)):
        p = out / "imprimir" / f"{name}.stl"
        cq.exporters.export(wp, str(p), tolerance=0.005, angularTolerance=0.05)
        print(f"  {name}.stl cerrada: {clean_stl(p)}")
    for name, wp in items.items():
        cq.exporters.export(wp, str(out / "montaje" / f"{name}.stl"), tolerance=0.01, angularTolerance=0.1)
    for name, wp in parts.items():
        cq.exporters.export(wp, str(out / f"{name}.step"))
    cq.exporters.export(cq.Workplane("XY").add(cq.Face.makeFromWires(wire(super_outline(GLASS_A, GLASS_B, GLASS_CR)))),
                        str(out / "cristal_ahumado.dxf"))

    assy = cq.Assembly(name="llavero_v5")
    col = {"carcasa": (0.12, 0.12, 0.13), "tapa": (0.16, 0.16, 0.17), "cristal": (0.1, 0.1, 0.12, 0.5),
           "pantalla": (0.1, 0.25, 0.6), "pantalla_pixeles": (0.9, 0.9, 1.0), "xiao": (0.1, 0.1, 0.1),
           "usb_c": (0.8, 0.8, 0.8), "bateria": (0.75, 0.75, 0.78), "cargador_usb": (0.95, 0.95, 0.95, 0.4)}
    for name, wp in items.items():
        assy.add(wp, name=name, color=cq.Color(*col[name]))
    assy.export(str(out / "llavero_v5_montaje.step"))
    print("Exportado en", out)


if __name__ == "__main__":
    main()
