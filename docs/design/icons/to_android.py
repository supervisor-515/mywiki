"""이 폴더의 SVG를 안드로이드 벡터(app/src/main/res/drawable/ic_*.xml)로 바꾼다. SVG를 고친 뒤 실행한다."""
import pathlib
import xml.etree.ElementTree as ET

here = pathlib.Path(__file__).parent
out = here.parents[2] / "app/src/main/res/drawable"
num = lambda v: f"{v:.3f}".rstrip("0").rstrip(".")


def path_of(e):
    tag = e.tag.split("}")[-1]
    if tag == "path":
        return e.get("d")
    if tag == "circle":
        x, y, r = (float(e.get(k)) for k in ("cx", "cy", "r"))
        d = num(2 * r)
        return f"M{num(x - r)} {num(y)}a{num(r)} {num(r)} 0 1 0 {d} 0a{num(r)} {num(r)} 0 1 0 -{d} 0z"
    if tag == "rect":
        x, y, w, h, r = (float(e.get(k)) for k in ("x", "y", "width", "height", "rx"))
        a = f"a{num(r)} {num(r)} 0 0 1"
        return (f"M{num(x + r)} {num(y)}h{num(w - 2 * r)}{a} {num(r)} {num(r)}v{num(h - 2 * r)}{a} -{num(r)} {num(r)}"
                f"h-{num(w - 2 * r)}{a} -{num(r)} -{num(r)}v-{num(h - 2 * r)}{a} {num(r)} -{num(r)}z")
    raise ValueError(tag)


for svg in sorted(here.glob("*.svg")):
    root = ET.parse(svg).getroot()
    rows = []
    for e in root:
        attrs = [f'android:pathData="{path_of(e)}"']
        if e.get("fill", "none") != "none":
            attrs.append('android:fillColor="#000000"')
        if e.get("fill-rule") == "evenodd":
            attrs.append('android:fillType="evenOdd"')
        if e.get("stroke") != "none":
            attrs += ['android:strokeColor="#000000"',
                      f'android:strokeWidth="{e.get("stroke-width", root.get("stroke-width"))}"',
                      'android:strokeLineCap="round"', 'android:strokeLineJoin="round"']
        rows.append("    <path\n        " + "\n        ".join(attrs) + " />\n")
    mirror = '    android:autoMirrored="true"\n' if svg.stem in ("back", "list", "toc") else ""
    (out / f"ic_{svg.stem.replace('-', '_')}.xml").write_text(
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n    android:width="24dp"\n'
        '    android:height="24dp"\n' + mirror + '    android:viewportWidth="24"\n    android:viewportHeight="24">\n'
        + "".join(rows) + "</vector>\n")
