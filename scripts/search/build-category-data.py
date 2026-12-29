#!/usr/bin/env python3
"""Builds bundled category-search data from OpenStreetMap iD presets, CLDR, and Natural Earth.

Outputs into androidApp/src/main/assets/search/:
  - id-presets.tsv.gz: single-tag POI preset names & aliases per language from @openstreetmap/id-tagging-schema
  - countries.tsv.gz: simplified 50m (+ 10m small-island) country polygons (world-atlas) + official languages (cldr-core)

Usage:
  python3 scripts/search/build-category-data.py \\
      --id-schema /path/to/id-tagging-schema/package \\
      --cldr /path/to/cldr-core/package \\
      --atlas /path/to/world-atlas/package

If a path is omitted, the script downloads the pinned npm package into a temporary directory.
"""
from __future__ import annotations

import argparse
import gzip
import io
import json
import pathlib
import re
import subprocess
import tarfile
import tempfile
import unicodedata

ID_SCHEMA_PKG = "@openstreetmap/id-tagging-schema@7.4.0"
CLDR_CORE_PKG = "cldr-core@46.0.0"
WORLD_ATLAS_PKG = "world-atlas@2.0.2"

ALLOWED_KEYS = {"amenity", "shop", "tourism", "leisure", "healthcare"}
EXTRA_PRESET_IDS = {
    "highway/bus_stop",
    "railway/station",
    "railway/tram_stop",
    "railway/subway_entrance",
    "aeroway/aerodrome",
}

# Preferred order when two presets share the same normalized phrase within one language.
PREFERRED_TAGS = [
    "amenity/restaurant",
    "amenity/cafe",
    "amenity/bar",
    "amenity/pub",
    "amenity/fast_food",
    "amenity/ice_cream",
    "amenity/biergarten",
    "amenity/nightclub",
    "amenity/bank",
    "amenity/atm",
    "amenity/pharmacy",
    "amenity/hospital",
    "amenity/clinic",
    "amenity/doctors",
    "amenity/dentist",
    "amenity/veterinary",
    "amenity/post_office",
    "amenity/library",
    "amenity/cinema",
    "amenity/theatre",
    "amenity/fuel",
    "amenity/toilets",
    "amenity/parking",
    "amenity/drinking_water",
    "amenity/charging_station",
    "amenity/kindergarten",
    "amenity/school",
    "amenity/place_of_worship",
    "amenity/marketplace",
    "shop/supermarket",
    "shop/bakery",
    "shop/convenience",
    "shop/butcher",
    "shop/greengrocer",
    "shop/deli",
    "shop/chocolate",
    "shop/confectionery",
    "shop/kiosk",
    "shop/florist",
    "shop/hairdresser",
    "shop/books",
    "shop/clothes",
    "shop/shoes",
    "shop/chemist",
    "shop/optician",
    "shop/bicycle",
    "shop/electronics",
    "shop/hardware",
    "shop/doityourself",
    "shop/toys",
    "shop/jewelry",
    "shop/gift",
    "shop/beverages",
    "shop/alcohol",
    "shop/department_store",
    "shop/mall",
    "shop/sports",
    "shop/outdoor",
    "shop/furniture",
    "shop/pet",
    "shop/laundry",
    "tourism/hotel",
    "tourism/hostel",
    "tourism/guest_house",
    "tourism/museum",
    "tourism/gallery",
    "tourism/camp_site",
    "leisure/fitness_centre",
    "leisure/swimming_pool",
    "leisure/playground",
    "railway/subway_entrance",
]
PREFERRED_RANK = {tag: idx for idx, tag in enumerate(PREFERRED_TAGS)}
KEY_RANK = {
    "amenity": 0,
    "shop": 1,
    "tourism": 2,
    "leisure": 3,
    "healthcare": 4,
    "railway": 5,
    "highway": 6,
    "aeroway": 7,
}

# Territory names in Natural Earth 50m lacking an ISO numeric ID in CLDR codeMappings.
EXTRA_TERRITORY_CODES = {
    "Kosovo": "XK",
    "N. Cyprus": "CY",
    "Somaliland": "SO",
}

FOLDS = {
    "à": "a", "á": "a", "â": "a", "ã": "a", "ä": "a", "å": "a", "ā": "a", "ă": "a", "ą": "a",
    "ç": "c", "ć": "c", "ĉ": "c", "ċ": "c", "č": "c",
    "ď": "d", "đ": "d",
    "è": "e", "é": "e", "ê": "e", "ë": "e", "ē": "e", "ĕ": "e", "ė": "e", "ę": "e", "ě": "e",
    "ĝ": "g", "ğ": "g", "ġ": "g", "ģ": "g",
    "ì": "i", "í": "i", "î": "i", "ï": "i", "ĩ": "i", "ī": "i", "ĭ": "i", "į": "i", "ı": "i",
    "ñ": "n", "ń": "n", "ņ": "n", "ň": "n", "ŉ": "n",
    "ò": "o", "ó": "o", "ô": "o", "õ": "o", "ö": "o", "ø": "o", "ō": "o", "ŏ": "o", "ő": "o",
    "ŕ": "r", "ŗ": "r", "ř": "r",
    "ś": "s", "ŝ": "s", "ş": "s", "š": "s", "ș": "s",
    "ţ": "t", "ť": "t", "ŧ": "t", "ț": "t",
    "ù": "u", "ú": "u", "û": "u", "ü": "u", "ũ": "u", "ū": "u", "ŭ": "u", "ů": "u", "ű": "u", "ų": "u",
    "ý": "y", "ÿ": "y", "ŷ": "y",
    "ź": "z", "ż": "z", "ž": "z",
    "ß": "ss", "æ": "ae", "œ": "oe", "ł": "l",
}


def normalize_for_match(text: str) -> str:
    """Matches SearchRanking.normalizeForMatch."""
    out: list[str] = []
    need_space = False
    has_word = False
    for ch in unicodedata.normalize("NFC", text.lower()):
        if ch in FOLDS:
            if need_space and has_word:
                out.append(" ")
            need_space = False
            has_word = True
            out.append(FOLDS[ch])
        elif ch.isalnum():
            if need_space and has_word:
                out.append(" ")
            need_space = False
            has_word = True
            out.append(ch)
        else:
            need_space = True
    return "".join(out)


def split_preset_names(raw: str) -> list[str]:
    """Extracts the full name, parenthetical-free form, and `/` or `・` segments."""
    no_paren = re.sub(r"\s*[（(][^）)]*[）)]\s*", " ", raw).strip()
    parts = [p.strip() for p in re.split(r"\s*/\s*|・", no_paren) if p.strip()]
    seen: list[str] = []
    for candidate in [raw.strip(), no_paren, *parts]:
        if candidate and candidate not in seen:
            seen.append(candidate)
    return seen


def tag_sort_key(tag: str) -> tuple[int, int, str]:
    key = tag.split("/", 1)[0]
    return (PREFERRED_RANK.get(tag, 10_000), KEY_RANK.get(key, 99), tag)


def write_gzip_utf8(path: pathlib.Path, content: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    buf = io.BytesIO()
    with gzip.GzipFile(filename="", mode="wb", fileobj=buf, mtime=0) as gz:
        gz.write(content.encode("utf-8"))
    path.write_bytes(buf.getvalue())


def npm_unpack(spec: str, dest: pathlib.Path) -> pathlib.Path:
    sub = dest / re.sub(r"[^a-zA-Z0-9._-]", "_", spec)
    sub.mkdir(parents=True, exist_ok=True)
    subprocess.run(["npm", "pack", spec], cwd=sub, check=True, stdout=subprocess.DEVNULL)
    tgz = next(sub.glob("*.tgz"))
    with tarfile.open(tgz, "r:gz") as tar:
        tar.extractall(sub, filter="data")
    return sub / "package"


def build_presets(id_schema: pathlib.Path, out_path: pathlib.Path) -> set[str]:
    dist = id_schema / "dist"
    presets = json.loads((dist / "presets.min.json").read_text(encoding="utf-8"))
    poi_pids: dict[str, str] = {}
    for pid, preset in sorted(presets.items()):
        if preset.get("searchable") is False:
            continue
        tags = preset.get("tags", {})
        if len(tags) != 1:
            continue
        key, val = next(iter(tags.items()))
        if val == "*":
            continue
        if key in ALLOWED_KEYS or pid in EXTRA_PRESET_IDS:
            poi_pids[pid] = f"{key}/{val}"

    by_lang: dict[str, dict[str, list[str]]] = {}
    for tr_file in sorted((dist / "translations").glob("*.min.json")):
        lang = tr_file.name[: -len(".min.json")]
        tr = json.loads(tr_file.read_text(encoding="utf-8")).get(lang, {}).get("presets", {}).get("presets", {})
        tag_phrases: dict[str, list[str]] = {}
        for pid, tag in sorted(poi_pids.items(), key=lambda item: tag_sort_key(item[1])):
            entry = tr.get(pid)
            if not entry:
                continue
            raws = ([entry["name"]] if entry.get("name") else []) + (entry.get("aliases") or [])
            candidates: list[str] = []
            for raw in raws:
                candidates.extend(split_preset_names(raw))
            norm_names = {normalize_for_match(c) for c in candidates if normalize_for_match(c)}
            # Keep only morphological/stem terms of the preset's own name (e.g. German plural "toiletten",
            # Japanese short form "スーパー" of "スーパーマーケット"). Never turn one word of a
            # multi-word phrase (e.g. "cash" of "Cash Machine") into a standalone category trigger.
            for term in entry.get("terms") or []:
                nt = normalize_for_match(term)
                if len(nt) >= 4 and any(
                    (nt.startswith(nn[:-1]) or (nn.startswith(nt) and (" " not in nn or " " in nt)))
                    for nn in norm_names
                    if len(nn) >= 4
                ):
                    candidates.append(term)
            deduped: list[str] = []
            seen_norm: set[str] = set()
            for cand in candidates:
                clean = cand.replace("\t", " ").replace("|", " ").strip()
                norm = normalize_for_match(clean)
                if norm and norm not in seen_norm:
                    seen_norm.add(norm)
                    deduped.append(clean)
            if deduped:
                existing = tag_phrases.setdefault(tag, [])
                existing_norm = {normalize_for_match(w) for w in existing}
                for w in deduped:
                    if normalize_for_match(w) not in existing_norm:
                        existing.append(w)
                        existing_norm.add(normalize_for_match(w))
        if tag_phrases:
            by_lang[lang] = tag_phrases

    lines: list[str] = []
    for lang, tag_phrases in sorted(by_lang.items()):
        base_lang = lang.split("-", 1)[0] if "-" in lang else None
        base_map = by_lang.get(base_lang, {}) if base_lang else {}
        for tag, phrases in sorted(tag_phrases.items(), key=lambda item: tag_sort_key(item[0])):
            if base_map.get(tag) == phrases:
                continue
            lines.append(f"{lang}\t{tag}\t{'|'.join(phrases)}")

    write_gzip_utf8(out_path, "\n".join(lines) + "\n")
    return set(by_lang.keys())


def dp_open(arr: list[tuple[float, float]], tol: float) -> list[tuple[float, float]]:
    if len(arr) <= 2:
        return list(arr)
    stack = [(0, len(arr) - 1)]
    keep = [False] * len(arr)
    keep[0] = keep[-1] = True
    while stack:
        s, e = stack.pop()
        if e <= s + 1:
            continue
        ax, ay = arr[s]
        bx, by = arr[e]
        dx, dy = bx - ax, by - ay
        len2 = dx * dx + dy * dy
        best_d2 = -1.0
        best_i = -1
        for i in range(s + 1, e):
            px, py = arr[i]
            if len2 == 0.0:
                d2 = (px - ax) ** 2 + (py - ay) ** 2
            else:
                t = ((px - ax) * dx + (py - ay) * dy) / len2
                d2 = (px - (ax + t * dx)) ** 2 + (py - (ay + t * dy)) ** 2
            if d2 > best_d2:
                best_d2 = d2
                best_i = i
        if best_d2 > tol * tol and best_i != -1:
            keep[best_i] = True
            stack.append((s, best_i))
            stack.append((best_i, e))
    return [arr[i] for i, k in enumerate(keep) if k]


def dp_simplify(pts: list[tuple[float, float]], tol: float) -> list[tuple[float, float]]:
    if len(pts) <= 4:
        return pts

    far = max(range(1, len(pts)), key=lambda i: (pts[i][0] - pts[0][0]) ** 2 + (pts[i][1] - pts[0][1]) ** 2)
    a = dp_open(pts[: far + 1], tol)
    b = dp_open(pts[far:] + [pts[0]], tol)
    res = a[:-1] + b[:-1]
    return res if len(res) >= 3 else pts


def build_countries(cldr: pathlib.Path, atlas: pathlib.Path, available_langs: set[str], out_path: pathlib.Path) -> None:
    territory_info = json.loads((cldr / "supplemental/territoryInfo.json").read_text(encoding="utf-8"))["supplemental"]["territoryInfo"]
    code_mappings = json.loads((cldr / "supplemental/codeMappings.json").read_text(encoding="utf-8"))["supplemental"]["codeMappings"]
    territory_aliases = json.loads((cldr / "supplemental/aliases.json").read_text(encoding="utf-8"))["supplemental"]["metadata"]["alias"]["territoryAlias"]
    # Exclude deprecated ISO 3166-1 aliases (e.g. ZR -> CD, TP -> TL, BU -> MM) so they never
    # overwrite current codes that share the same UN M.49 numeric ID.
    num_to_alpha2 = {
        info["_numeric"]: a2
        for a2, info in code_mappings.items()
        if info.get("_numeric") and len(a2) == 2 and a2 not in territory_aliases
    }

    def langs_for_cc(cc: str) -> list[str]:
        lp = territory_info.get(cc, {}).get("languagePopulation", {})
        items: list[tuple[int, float, str]] = []
        for raw_lang, info in lp.items():
            status = info.get("_officialStatus")
            if status not in ("official", "de_facto_official", "official_regional"):
                continue
            code = raw_lang.replace("_", "-")
            base = code.split("-", 1)[0]
            regional = f"{base}-{cc}"
            candidates = [c for c in (code, regional, base) if c in available_langs]
            if not candidates:
                continue
            rank = 0 if status in ("official", "de_facto_official") else 1
            pct = float(info.get("_populationPercent", "0"))
            for idx, c in enumerate(candidates):
                # Prefer exact/regional match (e.g. pt-BR before pt, en-GB before en).
                sub_rank = 0 if c == regional or c == code else 1
                items.append((rank, -pct, sub_rank, idx, c))
        if not items and lp:
            # Fallback to majority language when territory lacks official status metadata.
            for raw_lang, info in lp.items():
                code = raw_lang.replace("_", "-")
                base = code.split("-", 1)[0]
                pct = float(info.get("_populationPercent", "0"))
                for idx, c in enumerate((code, base)):
                    if c in available_langs:
                        items.append((2, -pct, idx, idx, c))
        items.sort()
        seen: list[str] = []
        for *_, code in items:
            if code not in seen:
                seen.append(code)
        return seen

    def load_atlas(path: pathlib.Path) -> tuple[list[dict], list[list[tuple[float, float]]]]:
        topo = json.loads(path.read_text(encoding="utf-8"))
        tx = topo["transform"]["translate"]
        sc = topo["transform"]["scale"]
        arcs: list[list[tuple[float, float]]] = []
        for arc in topo["arcs"]:
            pts: list[tuple[float, float]] = []
            x = y = 0
            for dx, dy in arc:
                x += dx
                y += dy
                pts.append((round(x * sc[0] + tx[0], 3), round(y * sc[1] + tx[1], 3)))
            arcs.append(pts)
        return topo["objects"]["countries"]["geometries"], arcs

    def decode_ring(arcs: list[list[tuple[float, float]]], ring_arcs: list[int]) -> list[tuple[float, float]]:
        pts: list[tuple[float, float]] = []
        for idx in ring_arcs:
            a = arcs[~idx][::-1] if idx < 0 else arcs[idx]
            for pt in a:
                if not pts or pts[-1] != pt:
                    pts.append(pt)
        if len(pts) > 1 and pts[-1] == pts[0]:
            pts.pop()
        return pts

    def split_antimeridian_ring(pts: list[tuple[float, float]]) -> list[list[tuple[float, float]]]:
        """Splits a closed lon/lat ring that crosses ±180° at each antimeridian boundary."""
        if len(pts) < 3:
            return []
        has_jump = any(abs(pts[(i + 1) % len(pts)][0] - pts[i][0]) > 180.0 for i in range(len(pts)))
        if not has_jump:
            return [pts]
        unwrapped: list[tuple[float, float]] = [pts[0]]
        for x, y in pts[1:]:
            prev_x = unwrapped[-1][0]
            while x - prev_x > 180.0:
                x -= 360.0
            while x - prev_x < -180.0:
                x += 360.0
            unwrapped.append((x, y))
        if abs(unwrapped[0][0] - unwrapped[-1][0]) > 180.0:
            # Polar wrap-around ring (e.g. Antarctica): keep unsplit.
            return [pts]

        def clip_x_band(poly: list[tuple[float, float]], lo: float, hi: float) -> list[tuple[float, float]]:
            def clip_side(ring: list[tuple[float, float]], bound: float, keep_ge: bool) -> list[tuple[float, float]]:
                out: list[tuple[float, float]] = []
                n = len(ring)
                for i in range(n):
                    ax, ay = ring[i]
                    bx, by = ring[(i + 1) % n]
                    a_in = ax >= bound if keep_ge else ax <= bound
                    b_in = bx >= bound if keep_ge else bx <= bound
                    if a_in != b_in and bx != ax:
                        t = (bound - ax) / (bx - ax)
                        iy = ay + t * (by - ay)
                        inter = (bound, iy)
                    else:
                        inter = None
                    if b_in:
                        if not a_in and inter is not None:
                            out.append(inter)
                        out.append((bx, by))
                    elif a_in and inter is not None:
                        out.append(inter)
                return out

            band = clip_side(poly, lo, True)
            if len(band) < 3:
                return []
            band = clip_side(band, hi, False)
            return band if len(band) >= 3 else []

        xs = [p[0] for p in unwrapped]
        min_k = int((min(xs) + 180.0) // 360.0)
        max_k = int((max(xs) + 180.0) // 360.0)
        parts: list[list[tuple[float, float]]] = []
        for k in range(min_k, max_k + 1):
            shift = 360.0 * k
            clipped = clip_x_band(unwrapped, -180.0 + shift, 180.0 + shift)
            if len(clipped) >= 3:
                parts.append([(x - shift, y) for x, y in clipped])
        return parts or [pts]

    by_country: dict[str, tuple[list[str], list[tuple[list[tuple[float, float]], list[list[tuple[float, float]]]]]]] = {}

    def add_geometry(geom: dict, arcs: list[list[tuple[float, float]]], a2: str) -> None:
        langs = langs_for_cc(a2)
        polys = [geom["arcs"]] if geom["type"] == "Polygon" else (geom["arcs"] if geom["type"] == "MultiPolygon" else [])
        _, poly_list = by_country.setdefault(a2, (langs, []))
        for poly in polys:
            raw_outer = decode_ring(arcs, poly[0])
            if len(poly) > 1 and raw_outer and all(y <= -89.9 for _, y in raw_outer):
                # Polar-cap TopoJSON convention (Antarctica mainland): poly[0] is a -89.999 cap and
                # poly[1] is the coastline running from -180° eastward to +180°. Close via -90°.
                coast = decode_ring(arcs, poly[1])
                if len(coast) >= 3:
                    simplified = [(round(x, 2), round(y, 2)) for x, y in dp_open(coast, 0.02)]
                    if simplified[0][0] > -180.0:
                        simplified.insert(0, (-180.0, simplified[0][1]))
                    if simplified[-1][0] < 180.0:
                        simplified.append((180.0, simplified[-1][1]))
                    simplified.extend([(180.0, -90.0), (-180.0, -90.0)])
                    poly_list.append((simplified, []))
                continue
            split_outers = split_antimeridian_ring(raw_outer)
            split_holes: list[list[tuple[float, float]]] = []
            for h_arcs in poly[1:]:
                for sh in split_antimeridian_ring(decode_ring(arcs, h_arcs)):
                    h = dp_simplify(sh, 0.02)
                    if len(h) >= 3:
                        split_holes.append([(round(x, 2), round(y, 2)) for x, y in h])
            for raw_part in split_outers:
                outer = dp_simplify(raw_part, 0.02)
                if len(outer) < 3:
                    continue
                raw_xs = [p[0] for p in outer]
                raw_ys = [p[1] for p in outer]
                # Tiny islands (e.g. GI, TV, UM atolls) collapse to zero-width lines at 0.01° rounding.
                digits = 3 if (max(raw_xs) - min(raw_xs) < 0.05 or max(raw_ys) - min(raw_ys) < 0.05) else 2
                outer = [(round(x, digits), round(y, digits)) for x, y in outer]
                xs = [p[0] for p in outer]
                ys = [p[1] for p in outer]
                ox0, oy0, ox1, oy1 = min(xs), min(ys), max(xs), max(ys)
                part_holes = [
                    h
                    for h in split_holes
                    if all(ox0 <= hx <= ox1 and oy0 <= hy <= oy1 for hx, hy in h)
                ]
                poly_list.append((outer, part_holes))

    geoms_50m, arcs_50m = load_atlas(atlas / "countries-50m.json")
    for geom in geoms_50m:
        a2 = num_to_alpha2.get(geom.get("id")) or EXTRA_TERRITORY_CODES.get(geom.get("properties", {}).get("name", ""))
        if a2:
            add_geometry(geom, arcs_50m, a2)

    atlas_10m = atlas / "countries-10m.json"
    if atlas_10m.exists():
        # Include small ISO 3166-1 territories (e.g. GI, TV, UM) omitted from the 50m scale.
        geoms_10m, arcs_10m = load_atlas(atlas_10m)
        seen_50m = set(by_country.keys())
        for geom in geoms_10m:
            a2 = num_to_alpha2.get(geom.get("id"))
            if a2 and a2 not in seen_50m:
                add_geometry(geom, arcs_10m, a2)

    lines: list[str] = []
    for a2, (langs, poly_list) in sorted(by_country.items()):
        if not poly_list:
            continue
        lines.append(f"C\t{a2}\t{','.join(langs)}")
        for outer, holes in poly_list:
            xs = [p[0] for p in outer]
            ys = [p[1] for p in outer]
            lines.append(f"P\t{min(xs)},{min(ys)},{max(xs)},{max(ys)}\t" + ";".join(f"{x},{y}" for x, y in outer))
            for hole in holes:
                lines.append("H\t" + ";".join(f"{x},{y}" for x, y in hole))

    write_gzip_utf8(out_path, "\n".join(lines) + "\n")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--id-schema", type=pathlib.Path)
    parser.add_argument("--cldr", type=pathlib.Path)
    parser.add_argument("--atlas", type=pathlib.Path)
    parser.add_argument(
        "--out-dir",
        type=pathlib.Path,
        default=pathlib.Path(__file__).resolve().parents[2] / "androidApp/src/main/assets/search",
    )
    args = parser.parse_args()

    with tempfile.TemporaryDirectory() as tmp:
        tmp_path = pathlib.Path(tmp)
        id_schema = args.id_schema or npm_unpack(ID_SCHEMA_PKG, tmp_path)
        cldr = args.cldr or npm_unpack(CLDR_CORE_PKG, tmp_path)
        atlas = args.atlas or npm_unpack(WORLD_ATLAS_PKG, tmp_path)
        langs = build_presets(id_schema, args.out_dir / "id-presets.tsv.gz")
        build_countries(cldr, atlas, langs, args.out_dir / "countries.tsv.gz")


if __name__ == "__main__":
    main()
