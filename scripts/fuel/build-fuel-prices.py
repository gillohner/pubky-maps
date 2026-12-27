#!/usr/bin/env python3
"""Fetches and compacts the seven keyless European fuel-price datasets into one gzipped JSON file
per country plus fuel-manifest.json for the Pubky Maps scheduled fuel-prices release.

Usage:
  python3 -I scripts/fuel/build-fuel-prices.py --out dist/ [--previous-dir prev/]
"""
from __future__ import annotations

import argparse
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
from email.utils import parsedate_to_datetime
import gzip
import hashlib
import json
from pathlib import Path
import re
import sys
import time
import urllib.error
import urllib.request
from zoneinfo import ZoneInfo

USER_AGENT = "PubkyMaps-FuelBuilder/1.0 (+https://github.com/gillohner/pubky-maps)"
MIN_PLAUSIBLE_PRICE = 0.05
MAX_PLAUSIBLE_PRICE = 10.0

SOURCES = {
    "fr": {
        "sourceName": "Prix des carburants (data.economie.gouv.fr)",
        "sourceUrl": "https://www.prix-carburants.gouv.fr/",
        "rhythmHours": 24,
        "priceRhythmHours": 168,
    },
    "es": {
        "sourceName": "Ministerio para la Transición Ecológica",
        "sourceUrl": "https://geoportalgasolineras.es/",
        "rhythmHours": 6,
        "priceRhythmHours": 24,
    },
    "it": {
        "sourceName": "MIMIT Osservaprezzi Carburanti",
        "sourceUrl": "https://carburanti.mise.gov.it/",
        "rhythmHours": 36,
        "priceRhythmHours": 168,
    },
    "at": {
        "sourceName": "E-Control Spritpreisrechner",
        "sourceUrl": "https://www.e-control.at/spritpreisrechner",
        "rhythmHours": 12,
        "priceRhythmHours": 24,
    },
    "pt": {
        "sourceName": "DGEG Preços dos Combustíveis",
        "sourceUrl": "https://precoscombustiveis.dgeg.gov.pt/",
        "rhythmHours": 36,
        "priceRhythmHours": 168,
    },
    "si": {
        "sourceName": "goriva.si",
        "sourceUrl": "https://goriva.si/",
        "rhythmHours": 36,
        "priceRhythmHours": 48,
    },
    "hr": {
        "sourceName": "Min2Go (mzoe-gor.hr)",
        "sourceUrl": "https://mzoe-gor.hr/",
        "rhythmHours": 48,
        "priceRhythmHours": 168,
    },
}

COUNTRY_BOUNDS = {
    "fr": (-25.0, 52.0, -65.0, 60.0),
    "es": (27.0, 44.5, -19.0, 5.0),
    "it": (35.0, 47.5, 6.0, 19.0),
    "at": (46.0, 49.5, 9.0, 17.5),
    "pt": (32.0, 42.5, -32.0, -6.0),
    "si": (45.2, 47.0, 13.2, 16.7),
    "hr": (42.2, 46.7, 13.3, 19.6),
}


def http_get(url: str, timeout: int = 40, retries: int = 3) -> tuple[dict[str, str], bytes]:
    last_err: Exception | None = None
    for attempt in range(retries):
        try:
            req = urllib.request.Request(
                url,
                headers={"User-Agent": USER_AGENT, "Accept-Encoding": "gzip"},
            )
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                raw = resp.read()
                if resp.headers.get("Content-Encoding") == "gzip" or raw[:2] == b"\x1f\x8b":
                    raw = gzip.decompress(raw)
                return {k.lower(): v for k, v in resp.headers.items()}, raw
        except (urllib.error.URLError, TimeoutError, OSError, EOFError) as err:
            last_err = err
            if attempt + 1 < retries:
                time.sleep(2 * (attempt + 1))
    assert last_err is not None
    raise last_err


def decode_text(raw: bytes) -> str:
    try:
        return raw.decode("utf-8-sig")
    except UnicodeDecodeError:
        return raw.decode("latin-1", errors="replace")


def parse_decimal(value: object) -> float | None:
    if value is None:
        return None
    if isinstance(value, (int, float)):
        num = float(value)
    else:
        text = str(value).strip().replace("€", "").replace(" ", "").replace(",", ".")
        if not text:
            return None
        try:
            num = float(text)
        except ValueError:
            return None
    if MIN_PLAUSIBLE_PRICE < num <= MAX_PLAUSIBLE_PRICE:
        return round(num, 3)
    return None


def valid_coords(country: str, lat: float | None, lon: float | None) -> tuple[float, float] | None:
    if lat is None or lon is None:
        return None
    if not (-90.0 <= lat <= 90.0 and -180.0 <= lon <= 180.0):
        return None
    if abs(lat) < 0.1 and abs(lon) < 0.1:
        return None
    min_lat, max_lat, min_lon, max_lon = COUNTRY_BOUNDS[country]
    if not (min_lat <= lat <= max_lat and min_lon <= lon <= max_lon):
        return None
    return round(lat, 5), round(lon, 5)


def clean_text(value: object) -> str | None:
    if value is None:
        return None
    text = re.sub(r"\s+", " ", str(value)).strip()
    return text or None


def make_price(
    grade: str,
    price: float,
    at: int | None = None,
    self_serve: bool | None = None,
    unit: str = "L",
) -> dict[str, object]:
    out: dict[str, object] = {"grade": grade, "price": price}
    if at is not None:
        out["at"] = at
    if self_serve is not None:
        out["self"] = self_serve
    if unit != "L":
        out["unit"] = unit
    return out


def make_station(
    station_id: object,
    lat: float,
    lon: float,
    brand: str | None,
    name: str | None,
    address: str | None,
    prices: list[dict[str, object]],
) -> dict[str, object]:
    out: dict[str, object] = {"id": str(station_id), "lat": lat, "lon": lon}
    if brand:
        out["brand"] = brand
    if name:
        out["name"] = name
    if address:
        out["address"] = address
    out["prices"] = prices
    return out


def parse_local_dt(raw: str | None, fmt: str, tz_name: str) -> int | None:
    if not raw:
        return None
    text = raw.strip()
    if not text:
        return None
    try:
        dt = datetime.strptime(text, fmt).replace(tzinfo=ZoneInfo(tz_name))
        return int(dt.timestamp())
    except ValueError:
        return None


def parse_fr_payload(
    rows: list[dict[str, object]],
    fetched_at: int,
    catalog_modified: int | None = None,
) -> dict[str, object]:
    stations: list[dict[str, object]] = []
    max_maj = 0
    mapping = [
        ("diesel", "gazole"),
        ("petrol95", "sp95"),
        ("e10", "e10"),
        ("petrol98", "sp98"),
        ("e85", "e85"),
        ("lpg", "gplc"),
    ]
    for row in rows:
        try:
            raw_lat = float(row.get("latitude"))  # type: ignore[arg-type]
            raw_lon = float(row.get("longitude"))  # type: ignore[arg-type]
        except (TypeError, ValueError):
            continue
        lat = raw_lat / 100_000.0 if abs(raw_lat) > 180.0 else raw_lat
        lon = raw_lon / 100_000.0 if abs(raw_lon) > 180.0 else raw_lon
        coords = valid_coords("fr", lat, lon)
        if not coords:
            continue
        prices: list[dict[str, object]] = []
        for grade, field in mapping:
            val = parse_decimal(row.get(f"{field}_prix"))
            if val is None:
                continue
            maj_raw = clean_text(row.get(f"{field}_maj"))
            at = None
            if maj_raw:
                try:
                    # The feed writes Paris time and labels it "+00:00".
                    dt = datetime.fromisoformat(maj_raw.replace("Z", "+00:00")).replace(tzinfo=ZoneInfo("Europe/Paris"))
                    at = int(dt.timestamp())
                    if at > max_maj:
                        max_maj = at
                except ValueError:
                    at = None
            prices.append(make_price(grade, val, at=at))
        if not prices:
            continue
        addr_parts = [clean_text(row.get("adresse")), clean_text(row.get("ville"))]
        address = ", ".join(p for p in addr_parts if p) or None
        stations.append(make_station(row.get("id"), coords[0], coords[1], None, None, address, prices))
    source_updated = catalog_modified or (max_maj if max_maj > 0 else fetched_at)
    return {"country": "fr", "fetchedAt": fetched_at, "sourceUpdatedAt": source_updated, "stations": stations}


def fetch_fr(fetched_at: int) -> dict[str, object]:
    meta_url = "https://data.economie.gouv.fr/api/explore/v2.1/catalog/datasets/prix-des-carburants-en-france-flux-instantane-v2"
    export_url = f"{meta_url}/exports/json"
    catalog_modified: int | None = None
    try:
        _, meta_raw = http_get(meta_url)
        mod_str = json.loads(meta_raw).get("metas", {}).get("default", {}).get("modified")
        if mod_str:
            catalog_modified = int(datetime.fromisoformat(mod_str.replace("Z", "+00:00")).timestamp())
    except Exception:
        catalog_modified = None
    _, raw = http_get(export_url, timeout=60)
    return parse_fr_payload(json.loads(raw), fetched_at, catalog_modified)


def parse_es_payload(payload: dict[str, object], fetched_at: int) -> dict[str, object]:
    source_updated = parse_local_dt(clean_text(payload.get("Fecha")), "%d/%m/%Y %H:%M:%S", "Europe/Madrid") or fetched_at
    col_map = [
        ("Precio Gasoleo A", "diesel", "L"),
        ("Precio Gasoleo Premium", "diesel_plus", "L"),
        ("Precio Gasolina 95 E5", "petrol95", "L"),
        ("Precio Gasolina 95 E10", "e10", "L"),
        ("Precio Gasolina 98 E5", "petrol98", "L"),
        ("Precio Gases licuados del petróleo", "lpg", "L"),
        ("Precio Gas Natural Comprimido", "cng", "kg"),
        ("Precio Gas Natural Licuado", "lng", "kg"),
        ("Precio Adblue", "adblue", "L"),
        ("Precio Bioetanol", "e85", "L"),
        ("Precio Biodiesel", "biodiesel", "L"),
        ("Precio Hidrogeno", "h2", "kg"),
    ]
    stations: list[dict[str, object]] = []
    for row in payload.get("ListaEESSPrecio") or []:  # type: ignore[union-attr]
        if not isinstance(row, dict):
            continue
        lat = None
        lon = None
        try:
            lat = float(str(row.get("Latitud", "")).strip().replace(",", "."))
            lon = float(str(row.get("Longitud (WGS84)", "")).strip().replace(",", "."))
        except ValueError:
            continue
        coords = valid_coords("es", lat, lon)
        if not coords:
            continue
        prices: list[dict[str, object]] = []
        for col, grade, unit in col_map:
            val = parse_decimal(row.get(col))
            if val is not None:
                prices.append(make_price(grade, val, at=source_updated, unit=unit))
        if not prices:
            continue
        brand = clean_text(row.get("Rótulo"))
        addr_parts = [clean_text(row.get("Dirección")), clean_text(row.get("Municipio"))]
        address = ", ".join(p for p in addr_parts if p) or None
        stations.append(make_station(row.get("IDEESS"), coords[0], coords[1], brand, None, address, prices))
    return {"country": "es", "fetchedAt": fetched_at, "sourceUpdatedAt": source_updated, "stations": stations}


def fetch_es(fetched_at: int) -> dict[str, object]:
    url = "https://energia.serviciosmin.gob.es/ServiciosRESTCarburantes/PreciosCarburantes/EstacionesTerrestres/"
    _, raw = http_get(url, timeout=60)
    return parse_es_payload(json.loads(decode_text(raw)), fetched_at)


def normalize_it_fuel(desc: str) -> tuple[str, str] | None:
    low = desc.strip().lower()
    if low == "benzina":
        return "petrol95", "L"
    if low == "gasolio":
        return "diesel", "L"
    if low == "gpl":
        return "lpg", "L"
    if low == "metano":
        return "cng", "kg"
    if low in ("gnl", "l-gnc"):
        return "lng", "kg"
    if low.startswith("hvo"):
        return "hvo", "L"
    if "100" in low and ("benzina" in low or "wr" in low or "v-power" in low or "v power" in low):
        return "petrol100", "L"
    if "98" in low or low == "blue super":
        return "petrol98", "L"
    if "benzina" in low:
        return "petrol95", "L"
    if any(tok in low for tok in ("gasolio", "diesel", "blue", "supreme", "hi-q", "hiq", "excellium", "oro", "artico", "alpino", "gelo")):
        return "diesel_plus", "L"
    return None


def parse_it_payload(anag_text: str, prezzo_text: str, fetched_at: int) -> dict[str, object]:
    anag_lines = anag_text.splitlines()
    prezzo_lines = prezzo_text.splitlines()
    source_updated = fetched_at
    if prezzo_lines:
        m = re.search(r"Estrazione del (\d{4}-\d{2}-\d{2})", prezzo_lines[0])
        if m:
            parsed = parse_local_dt(f"{m.group(1)} 08:00:00", "%Y-%m-%d %H:%M:%S", "Europe/Rome")
            if parsed:
                source_updated = parsed

    stations_by_id: dict[str, dict[str, object]] = {}
    for line in anag_lines[2:]:
        cols = line.split("|")
        if len(cols) < 10:
            continue
        try:
            lat = float(cols[8].strip().replace(",", "."))
            lon = float(cols[9].strip().replace(",", "."))
        except ValueError:
            continue
        coords = valid_coords("it", lat, lon)
        if not coords:
            continue
        sid = cols[0].strip()
        brand = clean_text(cols[2])
        name = clean_text(cols[4])
        addr_parts = [clean_text(cols[5]), clean_text(cols[6])]
        address = ", ".join(p for p in addr_parts if p) or None
        stations_by_id[sid] = {
            "id": sid,
            "lat": coords[0],
            "lon": coords[1],
            "brand": brand,
            "name": name,
            "address": address,
            "by_key": {},
        }

    for line in prezzo_lines[2:]:
        cols = line.split("|")
        if len(cols) < 5:
            continue
        st = stations_by_id.get(cols[0].strip())
        if st is None:
            continue
        mapped = normalize_it_fuel(cols[1])
        if mapped is None:
            continue
        price = parse_decimal(cols[2])
        if price is None:
            continue
        grade, unit = mapped
        self_serve = cols[3].strip() == "1"
        at = parse_local_dt(cols[4], "%d/%m/%Y %H:%M:%S", "Europe/Rome")
        key = (grade, self_serve)
        by_key: dict[tuple[str, bool], dict[str, object]] = st["by_key"]  # type: ignore[assignment]
        existing = by_key.get(key)
        if existing is None or price < float(existing["price"]):  # type: ignore[arg-type]
            by_key[key] = make_price(grade, price, at=at, self_serve=self_serve, unit=unit)

    out_stations: list[dict[str, object]] = []
    for st in stations_by_id.values():
        by_key = st["by_key"]  # type: ignore[assignment]
        if not by_key:
            continue
        prices = list(by_key.values())
        out_stations.append(
            make_station(
                st["id"],
                float(st["lat"]),  # type: ignore[arg-type]
                float(st["lon"]),  # type: ignore[arg-type]
                st["brand"],  # type: ignore[arg-type]
                st["name"],  # type: ignore[arg-type]
                st["address"],  # type: ignore[arg-type]
                prices,
            )
        )
    return {"country": "it", "fetchedAt": fetched_at, "sourceUpdatedAt": source_updated, "stations": out_stations}


def fetch_it(fetched_at: int) -> dict[str, object]:
    _, anag_raw = http_get("https://www.mimit.gov.it/images/exportCSV/anagrafica_impianti_attivi.csv", timeout=60)
    _, prezzo_raw = http_get("https://www.mimit.gov.it/images/exportCSV/prezzo_alle_8.csv", timeout=60)
    return parse_it_payload(decode_text(anag_raw), decode_text(prezzo_raw), fetched_at)


def parse_at_batches(batches: list[list[dict[str, object]]], fetched_at: int) -> dict[str, object]:
    type_map = {"DIE": ("diesel", "L"), "SUP": ("petrol95", "L"), "GAS": ("cng", "kg")}
    by_id: dict[str, dict[str, object]] = {}
    for arr in batches:
        for s in arr:
            sid = str(s.get("id", ""))
            loc = s.get("location")
            if not sid or not isinstance(loc, dict):
                continue
            try:
                lat = float(loc.get("latitude"))  # type: ignore[arg-type]
                lon = float(loc.get("longitude"))  # type: ignore[arg-type]
            except (TypeError, ValueError):
                continue
            coords = valid_coords("at", lat, lon)
            if not coords:
                continue
            entry = by_id.setdefault(
                sid,
                {
                    "id": sid,
                    "lat": coords[0],
                    "lon": coords[1],
                    "name": clean_text(s.get("name")),
                    "address": ", ".join(p for p in [clean_text(loc.get("address")), clean_text(loc.get("city"))] if p) or None,
                    "prices": {},
                },
            )
            for p in s.get("prices") or []:  # type: ignore[union-attr]
                if not isinstance(p, dict):
                    continue
                ft = str(p.get("fuelType", "")).upper()
                mapped = type_map.get(ft)
                if not mapped:
                    continue
                val = parse_decimal(p.get("amount"))
                if val is None:
                    continue
                grade, unit = mapped
                entry["prices"][grade] = make_price(grade, val, at=fetched_at, unit=unit)  # type: ignore[index]
    stations = [
        make_station(
            v["id"],
            float(v["lat"]),  # type: ignore[arg-type]
            float(v["lon"]),  # type: ignore[arg-type]
            v["name"],  # type: ignore[arg-type]
            v["name"],  # type: ignore[arg-type]
            v["address"],  # type: ignore[arg-type]
            list(v["prices"].values()),  # type: ignore[union-attr]
        )
        for v in by_id.values()
        if v["prices"]
    ]
    return {"country": "at", "fetchedAt": fetched_at, "sourceUpdatedAt": fetched_at, "stations": stations}


def fetch_at(fetched_at: int) -> dict[str, object]:
    _, reg_raw = http_get("https://api.e-control.at/sprit/1.0/regions")
    regs = json.loads(reg_raw)
    pb_codes = [pb["code"] for bl in regs for pb in bl.get("subRegions", []) if pb.get("code") is not None]
    tasks = [(code, ft) for code in pb_codes for ft in ("DIE", "SUP", "GAS")]

    def one(item: tuple[int, str]) -> list[dict[str, object]]:
        code, ft = item
        url = f"https://api.e-control.at/sprit/1.0/search/gas-stations/by-region?code={code}&type=PB&fuelType={ft}&includeClosed=true"
        _, raw = http_get(url)
        return json.loads(raw)

    with ThreadPoolExecutor(max_workers=6) as ex:
        batches = list(ex.map(one, tasks))
    return parse_at_batches(batches, fetched_at)


def normalize_pt_fuel(desc: str) -> tuple[str, str] | None:
    low = desc.strip().lower()
    if "aquecimento" in low or "colorido" in low or "mistura" in low:
        return None
    if low == "gasóleo simples":
        return "diesel", "L"
    if "gasóleo especial" in low:
        return "diesel_plus", "L"
    if low == "gasolina simples 95":
        return "petrol95", "L"
    if "gasolina especial 95" in low:
        return "petrol95", "L"
    if "gasolina" in low and "98" in low:
        return "petrol98", "L"
    if "gpl" in low:
        return "lpg", "L"
    if "gnc" in low and "m3" in low:
        return "cng_m3", "m3"
    if "gnc" in low:
        return "cng", "kg"
    if "gnl" in low:
        return "lng", "kg"
    if "biodiesel" in low:
        return "biodiesel", "L"
    return None


def parse_pt_rows(rows: list[dict[str, object]], fetched_at: int) -> dict[str, object]:
    by_id: dict[str, dict[str, object]] = {}
    max_at = 0
    for row in rows:
        sid = str(row.get("Id", ""))
        if not sid:
            continue
        try:
            lat = float(row.get("Latitude"))  # type: ignore[arg-type]
            lon = float(row.get("Longitude"))  # type: ignore[arg-type]
        except (TypeError, ValueError):
            continue
        coords = valid_coords("pt", lat, lon)
        if not coords:
            continue
        mapped = normalize_pt_fuel(str(row.get("Combustivel", "")))
        if mapped is None:
            continue
        price = parse_decimal(row.get("Preco"))
        if price is None:
            continue
        grade, unit = mapped
        at = parse_local_dt(clean_text(row.get("DataAtualizacao")), "%Y-%m-%d %H:%M", "Europe/Lisbon")
        if at and at > max_at:
            max_at = at
        st = by_id.setdefault(
            sid,
            {
                "id": sid,
                "lat": coords[0],
                "lon": coords[1],
                "brand": clean_text(row.get("Marca")),
                "name": clean_text(row.get("Nome")),
                "address": ", ".join(p for p in [clean_text(row.get("Morada")), clean_text(row.get("Municipio"))] if p) or None,
                "prices": {},
            },
        )
        existing = st["prices"].get(grade)  # type: ignore[union-attr]
        if existing is None or price < float(existing["price"]):
            st["prices"][grade] = make_price(grade, price, at=at, unit=unit)  # type: ignore[index]
    stations = [
        make_station(
            v["id"],
            float(v["lat"]),  # type: ignore[arg-type]
            float(v["lon"]),  # type: ignore[arg-type]
            v["brand"],  # type: ignore[arg-type]
            v["name"],  # type: ignore[arg-type]
            v["address"],  # type: ignore[arg-type]
            list(v["prices"].values()),  # type: ignore[union-attr]
        )
        for v in by_id.values()
        if v["prices"]
    ]
    source_updated = max_at if max_at > 0 else fetched_at
    return {"country": "pt", "fetchedAt": fetched_at, "sourceUpdatedAt": source_updated, "stations": stations}


def fetch_pt(fetched_at: int) -> dict[str, object]:
    rows: list[dict[str, object]] = []
    for page in range(1, 12):
        url = (
            "https://precoscombustiveis.dgeg.gov.pt/api/PrecoComb/PesquisarPostos"
            f"?idsTiposComb=&idMarca=&idTipoPosto=&idDistrito=&idsMunicipios=&qtdPorPagina=5000&pagina={page}"
        )
        _, raw = http_get(url, timeout=40)
        res = json.loads(raw).get("resultado") or []
        if not res:
            break
        rows.extend(res)
        if len(res) < 5000:
            break
    return parse_pt_rows(rows, fetched_at)


def parse_si_payload(
    franchises: dict[int, str],
    results: list[dict[str, object]],
    fetched_at: int,
) -> dict[str, object]:
    si_map = {
        "95": ("petrol95", "L"),
        "dizel": ("diesel", "L"),
        "98": ("petrol98", "L"),
        "100": ("petrol100", "L"),
        "dizel-premium": ("diesel_plus", "L"),
        "avtoplin-lpg": ("lpg", "L"),
        "hvo": ("hvo", "L"),
        "cng": ("cng", "kg"),
        "lng": ("lng", "kg"),
    }
    stations: list[dict[str, object]] = []
    for r in results:
        try:
            lat = float(r.get("lat"))  # type: ignore[arg-type]
            lon = float(r.get("lng"))  # type: ignore[arg-type]
        except (TypeError, ValueError):
            continue
        coords = valid_coords("si", lat, lon)
        if not coords:
            continue
        prices: list[dict[str, object]] = []
        raw_prices = r.get("prices") or {}
        if isinstance(raw_prices, dict):
            for key, (grade, unit) in si_map.items():
                val = parse_decimal(raw_prices.get(key))
                if val is not None:
                    prices.append(make_price(grade, val, at=fetched_at, unit=unit))
        if not prices:
            continue
        fid = r.get("franchise")
        brand = franchises.get(fid) if isinstance(fid, int) else None
        stations.append(
            make_station(
                r.get("pk"),
                coords[0],
                coords[1],
                clean_text(brand),
                clean_text(r.get("name")),
                clean_text(r.get("address")),
                prices,
            )
        )
    return {"country": "si", "fetchedAt": fetched_at, "sourceUpdatedAt": fetched_at, "stations": stations}


def fetch_si(fetched_at: int) -> dict[str, object]:
    _, f_raw = http_get("https://goriva.si/api/v1/franchise/")
    franchises = {int(f["pk"]): str(f["name"]) for f in json.loads(f_raw)}
    results: list[dict[str, object]] = []
    url: str | None = "https://goriva.si/api/v1/search/?position=46.15,14.99&radius=250000"
    for _ in range(40):
        if not url:
            break
        _, raw = http_get(url)
        page = json.loads(raw)
        results.extend(page.get("results") or [])
        url = page.get("next")
    return parse_si_payload(franchises, results, fetched_at)


def normalize_hr_fuel(vrsta_id: int | None, vrsta_name: str) -> tuple[str, str] | None:
    if vrsta_id in (10, 11, 20, 21, 22, 23, 24, 25):
        return None
    low = vrsta_name.strip().lower()
    if "plinsko ulje" in low or "boce" in low or "charging" in low or "level" in low:
        return None
    if vrsta_id == 2 or ("95" in low and "bez aditiva" in low):
        return "petrol95", "L"
    if vrsta_id == 1 or "95" in low:
        return "petrol95", "L"
    if vrsta_id in (5, 6) or "100" in low:
        return "petrol100", "L"
    if vrsta_id == 8 or ("dizel" in low and "bez aditiva" in low):
        return "diesel", "L"
    if vrsta_id == 7 or "dizel" in low:
        return "diesel_plus", "L"
    if vrsta_id == 9 or "autoplin" in low:
        return "lpg", "L"
    if vrsta_id == 12 or "bioetanol" in low:
        return "e85", "L"
    if vrsta_id == 13 or "biodizel" in low:
        return "biodiesel", "L"
    if vrsta_id == 26 or "stlačeni prirodni plin" in low:
        return "cng", "kg"
    if vrsta_id == 19 or "vodik" in low:
        return "h2", "kg"
    return None


# Some stations still list prices in kuna from before 2023 (7.53 kuna were 1 euro).
MAX_HR_EUR_PER_LITRE = 3.0


def parse_hr_payload(payload: dict[str, object], fetched_at: int, last_modified: int | None = None) -> dict[str, object]:
    obv = {o["id"]: clean_text(o.get("naziv")) for o in (payload.get("obvezniks") or []) if isinstance(o, dict)}  # type: ignore[union-attr]
    vg = {v["id"]: str(v.get("vrsta_goriva", "")) for v in (payload.get("vrsta_gorivas") or []) if isinstance(v, dict)}  # type: ignore[union-attr]
    gor = {}
    for g in payload.get("gorivos") or []:  # type: ignore[union-attr]
        if isinstance(g, dict):
            vid = g.get("vrsta_goriva_id")
            gor[g["id"]] = (vid, vg.get(vid, ""))
    source_updated = last_modified or fetched_at
    stations: list[dict[str, object]] = []
    for p in payload.get("postajas") or []:  # type: ignore[union-attr]
        if not isinstance(p, dict):
            continue
        try:
            # Croatia's official JSON swaps latitude into "long" and longitude into "lat".
            lat = float(str(p.get("long", "")).strip())
            lon = float(str(p.get("lat", "")).strip())
        except ValueError:
            continue
        coords = valid_coords("hr", lat, lon)
        if not coords:
            continue
        by_grade: dict[str, dict[str, object]] = {}
        for c in p.get("cjenici") or []:
            if not isinstance(c, dict):
                continue
            vid, vname = gor.get(c.get("gorivo_id"), (None, ""))
            mapped = normalize_hr_fuel(vid, vname)
            if mapped is None:
                continue
            price = parse_decimal(c.get("cijena"))
            if price is None:
                continue
            grade, unit = mapped
            if unit == "L" and price > MAX_HR_EUR_PER_LITRE:
                continue
            existing = by_grade.get(grade)
            if existing is None or price < float(existing["price"]):  # type: ignore[arg-type]
                by_grade[grade] = make_price(grade, price, at=source_updated, unit=unit)
        if not by_grade:
            continue
        brand = obv.get(p.get("obveznik_id"))
        if brand == "-":
            brand = None
        addr_parts = [clean_text(p.get("adresa")), clean_text(p.get("mjesto"))]
        address = ", ".join(x for x in addr_parts if x) or None
        stations.append(make_station(p.get("id"), coords[0], coords[1], brand, clean_text(p.get("naziv")), address, list(by_grade.values())))
    return {"country": "hr", "fetchedAt": fetched_at, "sourceUpdatedAt": source_updated, "stations": stations}


def fetch_hr(fetched_at: int) -> dict[str, object]:
    # The file the ministry's own map reads. mzoe-gor.hr/data.json is a leftover from 2026-10-22.
    headers, raw = http_get("https://webservis.mzoe-gor.hr/data.gz", timeout=40)
    last_modified = None
    lm = headers.get("last-modified")
    if lm:
        try:
            dt = parsedate_to_datetime(lm)
            if dt.tzinfo is None:
                dt = dt.replace(tzinfo=timezone.utc)
            last_modified = int(dt.timestamp())
        except (TypeError, ValueError):
            last_modified = None
    return parse_hr_payload(json.loads(decode_text(raw)), fetched_at, last_modified)


FETCHERS = {
    "fr": fetch_fr,
    "es": fetch_es,
    "it": fetch_it,
    "at": fetch_at,
    "pt": fetch_pt,
    "si": fetch_si,
    "hr": fetch_hr,
}


MAX_STALE_FALLBACK_SECONDS = 3 * 86400
MIN_STATION_KEEP_RATIO = 0.7


def write_country_gz(out_dir: Path, country: str, payload: dict[str, object]) -> dict[str, object]:
    raw = json.dumps(payload, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
    gz_bytes = gzip.compress(raw, compresslevel=6, mtime=0)
    sha = hashlib.sha256(gz_bytes).hexdigest()
    filename = f"{country}-{sha[:8]}.json.gz"
    (out_dir / filename).write_bytes(gz_bytes)
    meta = SOURCES[country]
    return {
        "country": country,
        "sourceName": meta["sourceName"],
        "sourceUrl": meta["sourceUrl"],
        "rhythmHours": meta["rhythmHours"],
        "priceRhythmHours": meta["priceRhythmHours"],
        "fetchedAt": payload["fetchedAt"],
        "sourceUpdatedAt": payload["sourceUpdatedAt"],
        "stationCount": len(payload["stations"]),  # type: ignore[arg-type]
        "file": filename,
        "sha256": sha,
        "sizeBytes": len(gz_bytes),
    }


def _safe_country_filename(country: str, raw_file: object) -> str:
    text = str(raw_file or "").strip()
    if re.fullmatch(rf"{re.escape(country)}(?:-[0-9a-f]{{8}})?\.json\.gz", text):
        return text
    return f"{country}.json.gz"


def build(countries: list[str], out_dir: Path, previous_dir: Path | None, now_epoch: int) -> dict[str, object]:
    out_dir.mkdir(parents=True, exist_ok=True)
    prev_entries: dict[str, dict[str, object]] = {}
    if previous_dir and (previous_dir / "fuel-manifest.json").exists():
        try:
            prev_manifest = json.loads((previous_dir / "fuel-manifest.json").read_text(encoding="utf-8"))
            for item in prev_manifest.get("countries") or []:
                if isinstance(item, dict) and item.get("country"):
                    prev_entries[str(item["country"])] = item
        except Exception as err:
            print(f"warning: ignoring unreadable previous manifest: {err}", file=sys.stderr)

    manifest_countries: list[dict[str, object]] = []
    stale_fallbacks: list[str] = []
    for cc in countries:
        fetcher = FETCHERS[cc]
        prev_entry = prev_entries.get(cc)
        prev_count = int(prev_entry.get("stationCount") or 0) if prev_entry else 0
        try:
            data = fetcher(now_epoch)
            stations = data.get("stations") or []
            if not stations:
                raise ValueError(f"{cc} returned 0 stations")
            if prev_count > 0 and len(stations) < prev_count * MIN_STATION_KEEP_RATIO:
                raise ValueError(
                    f"{cc} returned {len(stations)} stations (< 70% of previous {prev_count})"
                )
            entry = write_country_gz(out_dir, cc, data)
            manifest_countries.append(entry)
            print(f"{cc}: {entry['stationCount']} stations -> {entry['sizeBytes']} B gz")
        except Exception as err:
            prev_file_name = _safe_country_filename(cc, prev_entry.get("file")) if prev_entry else f"{cc}.json.gz"
            prev_file = previous_dir / prev_file_name if previous_dir else None
            if prev_entry and prev_file and prev_file.exists():
                gz_bytes = prev_file.read_bytes()
                (out_dir / prev_file_name).write_bytes(gz_bytes)
                manifest_countries.append(prev_entry)
                prev_fetched = int(prev_entry.get("fetchedAt") or 0)
                print(
                    f"warning: {cc}: fetch failed ({err}); kept previous build from {prev_fetched}",
                    file=sys.stderr,
                )
                if now_epoch - prev_fetched > MAX_STALE_FALLBACK_SECONDS:
                    stale_fallbacks.append(cc)
            else:
                print(f"warning: {cc}: fetch failed ({err}); no previous file", file=sys.stderr)

    if not manifest_countries:
        raise RuntimeError("All country fuel builds failed with no fallback")

    manifest = {"version": 1, "builtAt": now_epoch, "countries": manifest_countries}
    (out_dir / "fuel-manifest.json").write_text(
        json.dumps(manifest, separators=(",", ":"), ensure_ascii=False),
        encoding="utf-8",
    )
    if stale_fallbacks:
        raise RuntimeError(
            f"Previous fuel build is older than 3 days for: {', '.join(stale_fallbacks)}"
        )
    return manifest


def main() -> int:
    parser = argparse.ArgumentParser(description="Build compact per-country European fuel-price files.")
    parser.add_argument("--countries", nargs="+", default=list(SOURCES.keys()), choices=list(SOURCES.keys()))
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--previous-dir", type=Path, default=None)
    parser.add_argument("--now", type=int, default=int(time.time()))
    args = parser.parse_args()
    build(args.countries, args.out, args.previous_dir, args.now)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
