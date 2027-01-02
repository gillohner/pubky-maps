#!/usr/bin/env python3
"""Fetches and compacts keyless fuel-price datasets into one gzipped JSON file per country
plus fuel-manifest.json for the Pubky Maps scheduled fuel-prices release.

Usage:
  python3 -I scripts/fuel/build-fuel-prices.py --out dist/ [--previous-dir prev/]
"""
from __future__ import annotations

import argparse
from concurrent.futures import FIRST_COMPLETED, ThreadPoolExecutor, wait
import csv
from datetime import date, datetime, timedelta, timezone
from email.utils import parsedate_to_datetime
import gzip
import hashlib
import inspect
import io
import json
import math
from pathlib import Path
import re
import sys
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
from zoneinfo import ZoneInfo

USER_AGENT = "PubkyMaps-FuelBuilder/1.0 (+https://github.com/gillohner/pubky-maps)"
MAX_HTTP_BYTES = 20 * 1024 * 1024
MAX_FR_UNPACKED_BYTES = 64 * 1024 * 1024
MIN_PLAUSIBLE_PRICE = 0.05
MIN_PLAUSIBLE_PRICE_BY_CURRENCY = {
    "EUR": MIN_PLAUSIBLE_PRICE,
    "DKK": 3.0,
    "ISK": 50.0,
    "AUD": 0.5,
    "MXN": 10.0,
    "TWD": 10.0,
}
MAX_PLAUSIBLE_PRICE = 10.0
MAX_PLAUSIBLE_PRICE_BY_CURRENCY = {
    "EUR": MAX_PLAUSIBLE_PRICE,
    "DKK": 100.0,
    "ISK": 1000.0,
    "AUD": 10.0,
    "MXN": 100.0,
    "TWD": 100.0,
}
Q8_RETRY_INTERVAL_SECONDS = 86400
Q8_MAX_DETAIL_REQUESTS = 600
Q8_DETAIL_WORKERS = 4
Q8_DETAIL_BUDGET_SECONDS = 180.0
Q8_MAX_CONSECUTIVE_ERRORS = 10

SOURCES = {
    "fr": {
        "sourceName": "Prix des carburants (data.economie.gouv.fr)",
        "sourceUrl": "https://www.prix-carburants.gouv.fr/",
        "currency": "EUR",
        "rhythmHours": 24,
        "priceRhythmHours": 168,
    },
    "es": {
        "sourceName": "Ministerio para la Transición Ecológica",
        "sourceUrl": "https://geoportalgasolineras.es/",
        "currency": "EUR",
        "rhythmHours": 6,
        "priceRhythmHours": 24,
    },
    "it": {
        "sourceName": "MIMIT Osservaprezzi Carburanti",
        "sourceUrl": "https://carburanti.mise.gov.it/",
        "currency": "EUR",
        "rhythmHours": 60,
        "priceRhythmHours": 168,
    },
    "at": {
        "sourceName": "E-Control Spritpreisrechner",
        "sourceUrl": "https://www.e-control.at/spritpreisrechner",
        "currency": "EUR",
        "rhythmHours": 12,
        "priceRhythmHours": 24,
    },
    "pt": {
        "sourceName": "DGEG Preços dos Combustíveis",
        "sourceUrl": "https://precoscombustiveis.dgeg.gov.pt/",
        "currency": "EUR",
        "rhythmHours": 36,
        "priceRhythmHours": 168,
    },
    "si": {
        "sourceName": "goriva.si",
        "sourceUrl": "https://goriva.si/",
        "currency": "EUR",
        "rhythmHours": 36,
        "priceRhythmHours": 48,
    },
    "hr": {
        "sourceName": "Min2Go (mzoe-gor.hr)",
        "sourceUrl": "https://mzoe-gor.hr/",
        "currency": "EUR",
        "rhythmHours": 48,
        "priceRhythmHours": 168,
    },
    "dk": {
        "sourceName": "OK, Shell & Q8/F24 (BEK 1351/2025)",
        "sourceUrl": "https://www.retsinformation.dk/eli/lta/2025/1351",
        "currency": "DKK",
        "rhythmHours": 24,
        "priceRhythmHours": 168,
    },
    "lu": {
        "sourceName": "STATEC Prix maxima des carburants",
        "sourceUrl": "https://data.public.lu/fr/datasets/economie-totale-et-prix-prix-prix-de-lenergie/",
        "currency": "EUR",
        "rhythmHours": 24,
        "priceRhythmHours": 720,
    },
    "be": {
        "sourceName": "Statbel / FPS Economy (CC0)",
        "sourceUrl": "https://statbel.fgov.be/en/themes/energy/official-rate-petroleum-products",
        "currency": "EUR",
        "rhythmHours": 24,
        "priceRhythmHours": 720,
    },
    "is": {
        "sourceName": "Gasvaktin",
        "sourceUrl": "https://gasvaktin.is/",
        "currency": "ISK",
        "rhythmHours": 96,
        "priceRhythmHours": 168,
    },
    "au": {
        "sourceName": "FuelWatch",
        "sourceUrl": "https://www.fuelwatch.wa.gov.au/",
        "currency": "AUD",
        # A FuelWatch day's prices hold from 06:00 to 06:00 Perth: one day, then they are old.
        "rhythmHours": 24,
        "priceRhythmHours": 24,
    },
    "mx": {
        "sourceName": "Comisión Reguladora de Energía",
        "sourceUrl": "https://www.gob.mx/cre",
        "currency": "MXN",
        "rhythmHours": 24,
        "priceRhythmHours": 168,
    },
    "tw": {
        "sourceName": "CPC Corporation, Taiwan",
        "sourceUrl": "https://www.cpc.com.tw/",
        "currency": "TWD",
        "rhythmHours": 24,
        # CPC adjusts retail pump prices weekly (typically Monday 00:00 Asia/Taipei = 168 h).
        "priceRhythmHours": 192,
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
    "dk": (54.4, 57.9, 7.9, 15.3),
    "is": (63.0, 67.0, -25.0, -13.0),
    "au": (-36.0, -13.0, 112.0, 129.5),
    "mx": (14.0, 33.0, -118.5, -86.0),
}


class _PayloadTooLargeError(ValueError):
    """Raised when an HTTP response exceeds the configured byte limit."""


def _read_limited(resp: object, max_bytes: int) -> bytes:
    chunks: list[bytes] = []
    total = 0
    while True:
        chunk = resp.read(65536)  # type: ignore[attr-defined]
        if not chunk:
            break
        total += len(chunk)
        if total > max_bytes:
            raise _PayloadTooLargeError(f"Response exceeds {max_bytes} bytes")
        chunks.append(chunk)
    return b"".join(chunks)


def _gunzip_limited(raw: bytes, max_bytes: int) -> bytes:
    chunks: list[bytes] = []
    total = 0
    with gzip.GzipFile(fileobj=io.BytesIO(raw)) as gz:
        while True:
            chunk = gz.read(65536)
            if not chunk:
                break
            total += len(chunk)
            if total > max_bytes:
                raise _PayloadTooLargeError(f"Unpacked response exceeds {max_bytes} bytes")
            chunks.append(chunk)
    return b"".join(chunks)


def _http_request(
    url: str,
    data: bytes | None = None,
    headers: dict[str, str] | None = None,
    method: str | None = None,
    timeout: int = 40,
    retries: int = 3,
    max_bytes: int = MAX_HTTP_BYTES,
    max_unpacked_bytes: int = MAX_HTTP_BYTES,
) -> tuple[dict[str, str], bytes]:
    req_headers = {"User-Agent": USER_AGENT, "Accept-Encoding": "gzip"}
    if headers:
        req_headers.update(headers)
    last_err: Exception | None = None
    for attempt in range(retries):
        try:
            req = urllib.request.Request(url, data=data, headers=req_headers, method=method)
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                raw = _read_limited(resp, max_bytes)
                if resp.headers.get("Content-Encoding") == "gzip" or raw[:2] == b"\x1f\x8b":
                    raw = _gunzip_limited(raw, max_unpacked_bytes)
                return {k.lower(): v for k, v in resp.headers.items()}, raw
        except _PayloadTooLargeError:
            raise
        except (urllib.error.URLError, TimeoutError, OSError, EOFError) as err:
            last_err = err
            if attempt + 1 < retries:
                time.sleep(2 * (attempt + 1))
    assert last_err is not None
    raise last_err


def http_get(
    url: str,
    timeout: int = 40,
    retries: int = 3,
    max_bytes: int = MAX_HTTP_BYTES,
    max_unpacked_bytes: int = MAX_HTTP_BYTES,
    headers: dict[str, str] | None = None,
) -> tuple[dict[str, str], bytes]:
    return _http_request(
        url,
        headers=headers,
        timeout=timeout,
        retries=retries,
        max_bytes=max_bytes,
        max_unpacked_bytes=max_unpacked_bytes,
    )


def http_post_json(
    url: str,
    body: dict[str, object],
    timeout: int = 25,
    retries: int = 3,
    max_bytes: int = MAX_HTTP_BYTES,
    max_unpacked_bytes: int = MAX_HTTP_BYTES,
) -> object:
    payload = json.dumps(body).encode("utf-8")
    last_err: Exception | None = None
    for attempt in range(retries):
        try:
            _, raw = _http_request(
                url,
                data=payload,
                headers={"Content-Type": "application/json"},
                method="POST",
                timeout=timeout,
                retries=1,
                max_bytes=max_bytes,
                max_unpacked_bytes=max_unpacked_bytes,
            )
            return json.loads(raw.decode("utf-8"))
        except _PayloadTooLargeError:
            raise
        except (urllib.error.URLError, TimeoutError, OSError, EOFError, ValueError) as err:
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


def parse_decimal(value: object, currency: str = "EUR") -> float | None:
    if value is None or isinstance(value, bool):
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
    cur = currency.upper()
    min_price = MIN_PLAUSIBLE_PRICE_BY_CURRENCY.get(cur, MIN_PLAUSIBLE_PRICE)
    max_price = MAX_PLAUSIBLE_PRICE_BY_CURRENCY.get(cur, MAX_PLAUSIBLE_PRICE)
    in_bounds = (min_price < num <= max_price) if min_price == MIN_PLAUSIBLE_PRICE else (min_price <= num <= max_price)
    if in_bounds:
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
    _, raw = http_get(
        export_url,
        timeout=60,
        max_bytes=MAX_FR_UNPACKED_BYTES,
        max_unpacked_bytes=MAX_FR_UNPACKED_BYTES,
    )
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
        except (TypeError, ValueError, IndexError):
            last_modified = None
    return parse_hr_payload(json.loads(decode_text(raw)), fetched_at, last_modified)


def parse_iso_dt(raw: str | None) -> int | None:
    if not raw:
        return None
    text = raw.strip()
    if not text:
        return None
    if text.endswith("Z"):
        text = text[:-1] + "+00:00"
    try:
        dt = datetime.fromisoformat(text)
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
        return int(dt.timestamp())
    except ValueError:
        return None


def _norm_dk_addr(raw: str | None) -> str:
    return re.sub(r"\s+", " ", (raw or "").strip().lower())


_HOUSE_NUMBER_STREET_RE = re.compile(r"(?:^|\s)\d+(?:\s*[a-zæøå]|[-/][0-9a-zæøå]+)?(?:\s*\([^)]+\))?$")


def _dk_street_matches_addr(st_norm: str, norm_addr: str) -> bool:
    # Street without a house number matches nothing.
    if not _HOUSE_NUMBER_STREET_RE.search(st_norm):
        return False
    m = re.match(rf"^{re.escape(st_norm)}(?=$|[\s,])", norm_addr)
    if not m:
        return False
    # Reject house-number continuations like "Vej 12 A" or "Vej 12 - 14" when st_norm is "vej 12".
    rest = norm_addr[m.end():].lstrip(" ,")
    if re.match(r"^(?:\d|[a-zæøå](?=$|[\s,])|[-/])", rest):
        return False
    return True


def normalize_dk_ok_fuel(name: str) -> tuple[str, str] | None:
    low = name.strip().lower()
    if "hvo" in low:
        return "hvo", "L"
    if "adblue" in low:
        return "adblue", "L"
    if "diesel" in low:
        return "diesel", "L"
    if "e10" in low:
        return "e10", "L"
    if "blyfri 95" in low or low == "95":
        return "petrol95", "L"
    if "98" in low:
        return "petrol98", "L"
    if "100" in low:
        return "petrol100", "L"
    return None


def normalize_dk_shell_fuel(fuel_type: str, octane: object, product_name: str) -> tuple[str, str] | None:
    ft = fuel_type.strip().lower()
    pn = product_name.strip().lower()
    oct_s = str(octane).strip() if octane is not None else ""
    if "diesel" in ft or "diesel" in pn:
        if any(tok in pn for tok in ("v-power", "extra", "plus", "supreme")):
            return "diesel_plus", "L"
        return "diesel", "L"
    if "benzin" in ft or "blyfri" in pn or "v-power" in pn:
        if oct_s == "100" or "100" in pn:
            return "petrol100", "L"
        if oct_s == "98" or "98" in pn or "v-power" in pn:
            return "petrol98", "L"
        if "e10" in pn:
            return "e10", "L"
        if oct_s == "95" or "95" in pn:
            return "petrol95", "L"
    return None


def normalize_dk_q8_fuel(product_name: str, unit: str) -> tuple[str, str] | None:
    unit_norm = unit.strip().lower()
    if unit_norm and unit_norm not in ("l", "liter", "litre", "liters", "litres"):
        return None
    low = product_name.strip().lower()
    if "hpc" in low or "ladning" in low:
        return None
    if "hvo" in low or "neste my" in low:
        return "hvo", "L"
    if "adblue" in low:
        return "adblue", "L"
    if "diesel" in low:
        if "extra" in low or "plus" in low:
            return "diesel_plus", "L"
        return "diesel", "L"
    if "e10" in low and re.search(r"(?:^|\D)95(?:\D|$)", low):
        return "e10", "L"
    if re.search(r"(?:^|\D)95(?:\D|$)", low):
        return "petrol95", "L"
    if re.search(r"(?:^|\D)98(?:\D|$)", low):
        return "petrol98", "L"
    if re.search(r"(?:^|\D)100(?:\D|$)", low):
        return "petrol100", "L"
    return None


def _upsert_min_grade_price(by_grade: dict[str, dict[str, object]], grade: str, price: float, at: int | None, unit: str) -> None:
    existing = by_grade.get(grade)
    if existing is None or price < float(existing["price"]):  # type: ignore[arg-type]
        by_grade[grade] = make_price(grade, price, at=at, unit=unit)


def _parse_dk_ok_stations(ok_payload: object) -> tuple[list[dict[str, object]], int] | None:
    if not isinstance(ok_payload, dict):
        return None
    items = ok_payload.get("items")
    if not isinstance(items, list):
        return None
    stations: list[dict[str, object]] = []
    max_at = 0
    for row in items:
        if not isinstance(row, dict):
            continue
        sid = clean_text(row.get("facility_number"))
        coord = row.get("coordinates")
        if not sid or not isinstance(coord, dict):
            continue
        try:
            lat = float(coord.get("latitude"))  # type: ignore[arg-type]
            lon = float(coord.get("longitude"))  # type: ignore[arg-type]
        except (TypeError, ValueError):
            continue
        coords = valid_coords("dk", lat, lon)
        if not coords:
            continue
        at = parse_iso_dt(clean_text(row.get("last_updated_time")))
        if at and at > max_at:
            max_at = at
        prices_raw = row.get("prices")
        if not isinstance(prices_raw, list):
            continue
        by_grade: dict[str, dict[str, object]] = {}
        for p in prices_raw:
            if not isinstance(p, dict):
                continue
            mapped = normalize_dk_ok_fuel(str(p.get("product_name") or ""))
            if mapped is None:
                continue
            price = parse_decimal(p.get("price"), currency="DKK")
            if price is None:
                continue
            grade, unit = mapped
            _upsert_min_grade_price(by_grade, grade, price, at, unit)
        if not by_grade:
            continue
        street_line = " ".join(p for p in [clean_text(row.get("street")), clean_text(row.get("house_number"))] if p)
        city_line = " ".join(p for p in [clean_text(row.get("postal_code")), clean_text(row.get("city"))] if p)
        address = ", ".join(p for p in [street_line, city_line] if p) or None
        stations.append(make_station(f"ok:{sid}", coords[0], coords[1], "OK", None, address, list(by_grade.values())))
    return stations, max_at


def _parse_dk_shell_stations(shell_rows: object) -> tuple[list[dict[str, object]], int] | None:
    if not isinstance(shell_rows, list):
        return None
    stations: list[dict[str, object]] = []
    max_at = 0
    for row in shell_rows:
        if not isinstance(row, dict):
            continue
        sid = clean_text(row.get("stationId"))
        coord = row.get("coordinates")
        if not sid or not isinstance(coord, dict):
            continue
        try:
            lat = float(coord.get("latitude"))  # type: ignore[arg-type]
            lon = float(coord.get("longitude"))  # type: ignore[arg-type]
        except (TypeError, ValueError):
            continue
        coords = valid_coords("dk", lat, lon)
        if not coords:
            continue
        prices_raw = row.get("prices")
        if not isinstance(prices_raw, list):
            continue
        by_grade: dict[str, dict[str, object]] = {}
        for p in prices_raw:
            if not isinstance(p, dict):
                continue
            cur = clean_text(p.get("currency"))
            if cur and cur.upper() != "DKK":
                continue
            mapped = normalize_dk_shell_fuel(
                str(p.get("fuelType") or ""),
                p.get("octane"),
                str(p.get("productName") or ""),
            )
            if mapped is None:
                continue
            price = parse_decimal(p.get("price"), currency="DKK")
            if price is None:
                continue
            raw_at = clean_text(p.get("lastUpdated"))
            at = None
            if raw_at:
                if raw_at.endswith("Z") or "+" in raw_at[10:]:
                    at = parse_iso_dt(raw_at)
                else:
                    at = parse_local_dt(raw_at[:19], "%Y-%m-%dT%H:%M:%S", "Europe/Copenhagen")
            if at and at > max_at:
                max_at = at
            grade, unit = mapped
            _upsert_min_grade_price(by_grade, grade, price, at, unit)
        if not by_grade:
            continue
        brand = clean_text(row.get("brand")) or "Shell"
        street_line = " ".join(p for p in [clean_text(row.get("street")), clean_text(row.get("houseNumber"))] if p)
        city_line = " ".join(p for p in [clean_text(row.get("postalCode")), clean_text(row.get("city"))] if p)
        address = ", ".join(p for p in [street_line, city_line] if p) or None
        stations.append(make_station(f"shell:{sid}", coords[0], coords[1], brand, None, address, list(by_grade.values())))
    return stations, max_at


def _parse_dk_q8_stations(
    q8_prices_payload: object,
    q8_details: list[dict[str, object]] | None = None,
    prev_q8_coords: dict[str, tuple[float, float, str] | tuple[float, float, str, str]] | None = None,
) -> tuple[list[dict[str, object]], int] | None:
    if not isinstance(q8_prices_payload, dict):
        return None
    data_obj = q8_prices_payload.get("data")
    if not isinstance(data_obj, dict):
        return None
    q8_rows = data_obj.get("stationsPrices")
    if not isinstance(q8_rows, list):
        return None

    detail_entries: list[tuple[str, str, float, float, str]] = []
    for d in q8_details or ():
        if not isinstance(d, dict):
            continue
        street_norm = _norm_dk_addr(clean_text(d.get("street")))
        pc_norm = _norm_dk_addr(clean_text(d.get("postalCode")))
        net_norm = (clean_text(d.get("network")) or "").lower()
        try:
            lat = float(d.get("latitude"))  # type: ignore[arg-type]
            lon = float(d.get("longitude"))  # type: ignore[arg-type]
        except (TypeError, ValueError):
            continue
        if street_norm and pc_norm and _HOUSE_NUMBER_STREET_RE.search(street_norm):
            detail_entries.append((street_norm, pc_norm, lat, lon, net_norm))
    detail_entries.sort(key=lambda item: len(item[0]), reverse=True)

    max_at = 0
    candidates_by_pos: dict[tuple[float, float], list[tuple[str, dict[str, object]]]] = {}
    for row in q8_rows:
        if not isinstance(row, dict):
            continue
        raw_sid = clean_text(row.get("stationId"))
        if not raw_sid:
            continue
        sid = f"q8:{raw_sid}"
        station_name = clean_text(row.get("stationName")) or "Q8"
        brand = "F24" if "f24" in station_name.lower() else "Q8"
        raw_addr = clean_text(row.get("address")) or ""
        addr_clean = re.sub(r",?\s*Danmark$", "", raw_addr, flags=re.I).strip() or None
        norm_addr = _norm_dk_addr(addr_clean)
        lat_lon: tuple[float, float] | None = None
        detail_net = ""
        if prev_q8_coords and sid in prev_q8_coords:
            cached = prev_q8_coords[sid]
            plat, plon, paddr = cached[0], cached[1], cached[2]
            if _norm_dk_addr(paddr) == norm_addr:
                lat_lon = (plat, plon)
                detail_net = cached[3].lower() if len(cached) > 3 else brand.lower()
        if lat_lon is None and norm_addr:
            matched_pos: dict[tuple[float, float], str] = {}
            for st_norm, pc_norm, dlat, dlon, net_norm in detail_entries:
                if net_norm in ("q8", "f24") and net_norm != brand.lower():
                    continue
                if (
                    re.search(rf"(?:^|[\s,]){re.escape(pc_norm)}(?:$|[\s,])", norm_addr)
                    and _dk_street_matches_addr(st_norm, norm_addr)
                ):
                    c_pair = valid_coords("dk", dlat, dlon)
                    if c_pair is not None:
                        matched_pos[c_pair] = net_norm
            if len(matched_pos) == 1:
                lat_lon, detail_net = next(iter(matched_pos.items()))
        if lat_lon is None:
            continue
        coords = valid_coords("dk", lat_lon[0], lat_lon[1])
        if not coords:
            continue
        products_raw = row.get("products")
        if not isinstance(products_raw, list):
            continue
        by_grade: dict[str, dict[str, object]] = {}
        for prod in products_raw:
            if not isinstance(prod, dict):
                continue
            mapped = normalize_dk_q8_fuel(str(prod.get("productName") or ""), str(prod.get("unit") or "L"))
            if mapped is None:
                continue
            price = parse_decimal(prod.get("price"), currency="DKK")
            if price is None:
                continue
            at = parse_iso_dt(clean_text(prod.get("priceChangeDate")))
            if at and at > max_at:
                max_at = at
            grade, unit = mapped
            _upsert_min_grade_price(by_grade, grade, price, at, unit)
        if not by_grade:
            continue
        st_obj = make_station(sid, coords[0], coords[1], brand, None, addr_clean, list(by_grade.values()))
        candidates_by_pos.setdefault(coords, []).append((detail_net, st_obj))

    stations: list[dict[str, object]] = []
    for group in candidates_by_pos.values():
        if len(group) == 1:
            stations.append(group[0][1])
        elif len(group) == 2 and {net for net, _ in group} == {"q8", "f24"}:
            stations.append(group[0][1])
            stations.append(group[1][1])
    return stations, max_at


def parse_dk_payloads(
    ok_payload: object,
    shell_rows: object,
    q8_prices_payload: object,
    q8_details: list[dict[str, object]] | None = None,
    prev_q8_coords: dict[str, tuple[float, float, str] | tuple[float, float, str, str]] | None = None,
    fetched_at: int = 0,
) -> dict[str, object]:
    stations: list[dict[str, object]] = []
    max_at = 0
    for parsed in (
        _parse_dk_ok_stations(ok_payload),
        _parse_dk_shell_stations(shell_rows),
        _parse_dk_q8_stations(q8_prices_payload, q8_details=q8_details, prev_q8_coords=prev_q8_coords),
    ):
        if parsed is None:
            continue
        part_stations, part_max_at = parsed
        stations.extend(part_stations)
        if part_max_at > max_at:
            max_at = part_max_at

    source_updated = max_at if max_at > 0 else fetched_at
    return {
        "country": "dk",
        "currency": "DKK",
        "fetchedAt": fetched_at,
        "sourceUpdatedAt": source_updated,
        "stations": stations,
    }


def _load_prev_dk_state(
    previous_dir: Path | None,
    prev_entry: dict[str, object] | None,
) -> tuple[
    dict[str, list[dict[str, object]]],
    dict[str, tuple[float, float, str, str]],
    dict[str, int],
    dict[str, int],
]:
    prev_by_chain: dict[str, list[dict[str, object]]] = {"ok": [], "shell": [], "q8": []}
    prev_q8_coords: dict[str, tuple[float, float, str, str]] = {}
    prev_q8_misses: dict[str, int] = {}
    prev_chain_fetched: dict[str, int] = {}
    if previous_dir is None or not prev_entry:
        return prev_by_chain, prev_q8_coords, prev_q8_misses, prev_chain_fetched
    filename = _safe_country_filename("dk", prev_entry.get("file"))
    path = previous_dir / filename
    if not path.is_file():
        return prev_by_chain, prev_q8_coords, prev_q8_misses, prev_chain_fetched
    try:
        prev_json = json.loads(gzip.decompress(path.read_bytes()).decode("utf-8"))
        if not isinstance(prev_json, dict):
            return prev_by_chain, prev_q8_coords, prev_q8_misses, prev_chain_fetched
        raw_stations = prev_json.get("stations")
        if isinstance(raw_stations, list):
            for st in raw_stations:
                if not isinstance(st, dict):
                    continue
                sid = str(st.get("id") or "")
                if sid.startswith("ok:"):
                    prev_by_chain["ok"].append(st)
                elif sid.startswith("shell:"):
                    prev_by_chain["shell"].append(st)
                elif sid.startswith("q8:"):
                    prev_by_chain["q8"].append(st)
                    try:
                        lat = float(st.get("lat"))  # type: ignore[arg-type]
                        lon = float(st.get("lon"))  # type: ignore[arg-type]
                    except (TypeError, ValueError):
                        continue
                    prev_q8_coords[sid] = (lat, lon, str(st.get("address") or ""), str(st.get("brand") or "Q8"))
        raw_misses = prev_json.get("q8Misses")
        if isinstance(raw_misses, dict):
            for sid, ts in raw_misses.items():
                if isinstance(sid, str) and isinstance(ts, int) and not isinstance(ts, bool):
                    prev_q8_misses[sid] = ts
        raw_fetched_at = prev_json.get("fetchedAt")
        if isinstance(raw_fetched_at, int) and not isinstance(raw_fetched_at, bool):
            prev_file_fetched_at: int | None = raw_fetched_at
        elif isinstance(prev_entry.get("fetchedAt"), int) and not isinstance(prev_entry.get("fetchedAt"), bool):
            prev_file_fetched_at = int(prev_entry["fetchedAt"])  # type: ignore[arg-type]
        else:
            prev_file_fetched_at = None
        raw_chain_fetched = prev_json.get("chainFetchedAt")
        for chain in ("ok", "shell", "q8"):
            if (
                isinstance(raw_chain_fetched, dict)
                and isinstance(raw_chain_fetched.get(chain), int)
                and not isinstance(raw_chain_fetched.get(chain), bool)
            ):
                prev_chain_fetched[chain] = int(raw_chain_fetched[chain])
            elif prev_by_chain[chain] and prev_file_fetched_at is not None:
                prev_chain_fetched[chain] = prev_file_fetched_at
    except Exception:
        return {"ok": [], "shell": [], "q8": []}, {}, {}, {}
    return prev_by_chain, prev_q8_coords, prev_q8_misses, prev_chain_fetched


def _fallback_chain_stations(
    prev_stations: list[dict[str, object]],
    chain_fetched_at: int | None,
) -> list[dict[str, object]]:
    if chain_fetched_at is None:
        return prev_stations
    out: list[dict[str, object]] = []
    for st in prev_stations:
        prices_raw = st.get("prices")
        if not isinstance(prices_raw, list):
            out.append(st)
            continue
        new_prices: list[object] = []
        changed = False
        for p in prices_raw:
            if isinstance(p, dict) and (not isinstance(p.get("at"), int) or isinstance(p.get("at"), bool)):
                p_copy = dict(p)
                p_copy["at"] = chain_fetched_at
                new_prices.append(p_copy)
                changed = True
            else:
                new_prices.append(p)
        if changed:
            st_copy = dict(st)
            st_copy["prices"] = new_prices
            out.append(st_copy)
        else:
            out.append(st)
    return out


def _is_known_q8_position(
    lat: float,
    lon: float,
    net_norm: str,
    known_positions: list[tuple[float, float, str]],
) -> bool:
    for klat, klon, kbrand in known_positions:
        if abs(lat - klat) <= 0.00005 and abs(lon - klon) <= 0.00005:
            if not net_norm or net_norm == kbrand:
                return True
    return False


def _fetch_q8_details(
    all_rows: list[object],
    known_positions: list[tuple[float, float, str]],
) -> tuple[list[dict[str, object]], bool]:
    to_fetch: list[str] = []
    truncated = False
    for entry in all_rows:
        if not isinstance(entry, list) or not entry:
            continue
        detail_id = clean_text(entry[0])
        if not detail_id:
            continue
        net_norm = (clean_text(entry[3]) or "").lower() if len(entry) >= 4 else ""
        if net_norm and net_norm not in ("q8", "f24"):
            continue
        if len(entry) >= 3:
            try:
                dlon = float(entry[1])  # type: ignore[arg-type]
                dlat = float(entry[2])  # type: ignore[arg-type]
                if _is_known_q8_position(dlat, dlon, net_norm, known_positions):
                    continue
            except (TypeError, ValueError):
                pass
        if len(to_fetch) >= Q8_MAX_DETAIL_REQUESTS:
            truncated = True
            break
        to_fetch.append(detail_id)

    if not to_fetch:
        return [], not truncated

    def fetch_detail(detail_id: str) -> dict[str, object] | None:
        try:
            res = http_post_json(
                "https://beta.q8.dk/Station/GetStationDetails",
                {"Id": detail_id, "language": "da", "siteId": "https://beta.q8.dk/"},
                timeout=15,
                retries=2,
            )
            data = res.get("data") if isinstance(res, dict) else None
            return data if isinstance(data, dict) else None
        except Exception:
            return None

    details: list[dict[str, object]] = []
    deadline = time.monotonic() + Q8_DETAIL_BUDGET_SECONDS
    idx = 0
    consecutive_errors = 0
    aborted = False
    with ThreadPoolExecutor(max_workers=Q8_DETAIL_WORKERS) as ex:
        in_flight = set()
        while (idx < len(to_fetch) and time.monotonic() < deadline and consecutive_errors < Q8_MAX_CONSECUTIVE_ERRORS) or in_flight:
            while idx < len(to_fetch) and len(in_flight) < Q8_DETAIL_WORKERS and time.monotonic() < deadline and consecutive_errors < Q8_MAX_CONSECUTIVE_ERRORS:
                in_flight.add(ex.submit(fetch_detail, to_fetch[idx]))
                idx += 1
            if not in_flight:
                break
            remaining = max(0.05, deadline - time.monotonic())
            done, in_flight = wait(in_flight, timeout=remaining, return_when=FIRST_COMPLETED)
            if not done:
                aborted = True
                for pending in in_flight:
                    pending.cancel()
                in_flight.clear()
                break
            for fut in done:
                item = fut.result()
                if item is not None:
                    details.append(item)
                    consecutive_errors = 0
                else:
                    consecutive_errors += 1
            if consecutive_errors >= Q8_MAX_CONSECUTIVE_ERRORS:
                aborted = True
                for pending in in_flight:
                    pending.cancel()
                in_flight.clear()
                break
    complete = not truncated and not aborted and idx == len(to_fetch)
    return details, complete


def _check_chain_count(chain: str, fresh: list[dict[str, object]], previous: list[dict[str, object]]) -> None:
    if not fresh:
        raise ValueError(f"dk {chain} returned 0 stations")
    if previous and len(fresh) < len(previous) * MIN_STATION_KEEP_RATIO:
        raise ValueError(f"dk {chain} returned {len(fresh)} stations (< 70% of previous {len(previous)})")


def fetch_dk(
    fetched_at: int,
    previous_dir: Path | None = None,
    prev_entry: dict[str, object] | None = None,
    stale_fallbacks: list[str] | None = None,
) -> dict[str, object]:
    prev_by_chain, prev_q8_coords, prev_q8_misses, prev_chain_fetched = _load_prev_dk_state(previous_dir, prev_entry)
    stations: list[dict[str, object]] = []
    max_at = 0
    succeeded_chains = 0
    q8_misses = dict(prev_q8_misses)
    chain_fetched_at: dict[str, int] = {}
    local_stale: list[str] = []

    def keep_chain_fallback(chain: str, err: Exception) -> None:
        prev_stations = prev_by_chain[chain]
        if prev_stations:
            prev_ts = prev_chain_fetched.get(chain)
            if prev_ts is not None:
                chain_fetched_at[chain] = prev_ts
                if fetched_at - prev_ts > MAX_STALE_FALLBACK_SECONDS:
                    local_stale.append(f"dk:{chain}")
            kept = _fallback_chain_stations(prev_stations, prev_ts)
            print(f"warning: dk {chain}: fetch failed ({err}); kept {len(kept)} previous stations", file=sys.stderr)
            stations.extend(kept)
        else:
            print(f"warning: dk {chain}: fetch failed ({err}); no previous stations", file=sys.stderr)

    # 1. OK
    try:
        _, ok_raw = http_get("https://mobility-prices.ok.dk/api/v1/fuel-prices", timeout=40)
        ok_parsed = _parse_dk_ok_stations(json.loads(decode_text(ok_raw)))
        if ok_parsed is None:
            raise ValueError("dk ok returned unexpected payload shape")
        ok_stations, ok_max_at = ok_parsed
        _check_chain_count("ok", ok_stations, prev_by_chain["ok"])
        stations.extend(ok_stations)
        if ok_max_at > max_at:
            max_at = ok_max_at
        chain_fetched_at["ok"] = fetched_at
        succeeded_chains += 1
    except Exception as err:
        keep_chain_fallback("ok", err)

    # 2. Shell
    try:
        _, shell_raw = http_get("https://shellpumpepriser.geoapp.me/v1/prices", timeout=40)
        shell_parsed = _parse_dk_shell_stations(json.loads(decode_text(shell_raw)))
        if shell_parsed is None:
            raise ValueError("dk shell returned unexpected payload shape")
        shell_stations, shell_max_at = shell_parsed
        _check_chain_count("shell", shell_stations, prev_by_chain["shell"])
        stations.extend(shell_stations)
        if shell_max_at > max_at:
            max_at = shell_max_at
        chain_fetched_at["shell"] = fetched_at
        succeeded_chains += 1
    except Exception as err:
        keep_chain_fallback("shell", err)

    # 3. Q8 / F24
    try:
        _, q8_raw = http_get("https://beta.q8.dk/Station/GetStationPrices?page=1&pageSize=2000", timeout=40)
        q8_prices_payload = json.loads(decode_text(q8_raw))
        if (
            not isinstance(q8_prices_payload, dict)
            or not isinstance(q8_prices_payload.get("data"), dict)
            or not isinstance(q8_prices_payload["data"].get("stationsPrices"), list)
        ):
            raise ValueError("dk q8 returned unexpected payload shape")
        q8_rows = q8_prices_payload["data"]["stationsPrices"]

        ids_to_lookup: set[str] = set()
        candidate_sids: set[str] = set()
        known_positions: list[tuple[float, float, str]] = []
        for row in q8_rows:
            if not isinstance(row, dict):
                continue
            raw_sid = clean_text(row.get("stationId"))
            if not raw_sid:
                continue
            products_raw = row.get("products")
            if not isinstance(products_raw, list):
                continue
            has_plausible_fuel = any(
                isinstance(prod, dict)
                and normalize_dk_q8_fuel(str(prod.get("productName") or ""), str(prod.get("unit") or "L")) is not None
                and parse_decimal(prod.get("price"), currency="DKK") is not None
                for prod in products_raw
            )
            if not has_plausible_fuel:
                continue
            sid = f"q8:{raw_sid}"
            candidate_sids.add(sid)
            raw_addr = clean_text(row.get("address")) or ""
            addr_clean = re.sub(r",?\s*Danmark$", "", raw_addr, flags=re.I).strip()
            cached = prev_q8_coords.get(sid)
            if cached and _norm_dk_addr(cached[2]) == _norm_dk_addr(addr_clean):
                known_positions.append((cached[0], cached[1], cached[3].lower()))
                continue
            last_miss = prev_q8_misses.get(sid)
            if last_miss is not None and 0 <= fetched_at - last_miss < Q8_RETRY_INTERVAL_SECONDS:
                continue
            ids_to_lookup.add(sid)

        q8_details: list[dict[str, object]] = []
        details_completed = False
        if ids_to_lookup:
            try:
                all_resp = http_post_json("https://beta.q8.dk/Station/GetAllStations", {}, timeout=25)
                all_rows = (all_resp.get("data") if isinstance(all_resp, dict) else None)
                if isinstance(all_rows, dict) and isinstance(all_rows.get("stations"), list):
                    q8_details, details_completed = _fetch_q8_details(all_rows["stations"], known_positions)
            except Exception as err:
                print(f"warning: dk q8 GetAllStations failed ({err})", file=sys.stderr)

        q8_parsed = _parse_dk_q8_stations(
            q8_prices_payload,
            q8_details=q8_details,
            prev_q8_coords=prev_q8_coords,
        )
        if q8_parsed is None:
            raise ValueError("dk q8 returned unexpected payload shape")
        q8_stations, q8_max_at = q8_parsed
        _check_chain_count("q8", q8_stations, prev_by_chain["q8"])
        matched_q8_sids = {str(st["id"]) for st in q8_stations}
        new_misses: dict[str, int] = {}
        for sid in candidate_sids:
            if sid in matched_q8_sids:
                continue
            if details_completed and sid in ids_to_lookup:
                new_misses[sid] = fetched_at
            elif sid in prev_q8_misses:
                new_misses[sid] = prev_q8_misses[sid]
        q8_misses = new_misses
        stations.extend(q8_stations)
        if q8_max_at > max_at:
            max_at = q8_max_at
        chain_fetched_at["q8"] = fetched_at
        succeeded_chains += 1
    except Exception as err:
        keep_chain_fallback("q8", err)

    if succeeded_chains == 0:
        raise RuntimeError("All Danish fuel chains failed")

    if stale_fallbacks is not None:
        stale_fallbacks.extend(local_stale)

    source_updated = max_at if max_at > 0 else fetched_at
    out: dict[str, object] = {
        "country": "dk",
        "currency": "DKK",
        "fetchedAt": fetched_at,
        "sourceUpdatedAt": source_updated,
        "chainFetchedAt": chain_fetched_at,
        "stations": stations,
    }
    if q8_misses:
        out["q8Misses"] = q8_misses
    return out


LU_FLOWS: tuple[tuple[str, str, tuple[str, ...]], ...] = (
    ("petrol", "DSD_PRIX_ESSENCE@DF_E5301", ("petrol95", "petrol98")),
    ("diesel", "DSD_PRIX_ESSENCE@DF_E5302", ("diesel",)),
    ("lpg", "DSD_PRIX_ESSENCE@DF_E5305", ("lpg",)),
)
LU_ENERGY_TO_GRADE = {
    "SP95": "petrol95",
    "SP98": "petrol98",
    "DIE": "diesel",
    "LPG": "lpg",
}
LU_SDMX_HEADERS = {"Accept": "application/vnd.sdmx.data+csv;version=1.0.0"}

_EN_MONTHS = {
    "JAN": 1,
    "FEB": 2,
    "MAR": 3,
    "APR": 4,
    "MAY": 5,
    "JUN": 6,
    "JUL": 7,
    "AUG": 8,
    "SEP": 9,
    "OCT": 10,
    "NOV": 11,
    "DEC": 12,
}

BE_PRODUCT_GRADES = {
    "euro super 95 e5 (€/l)": "petrol95",
    "euro super 95 e10 (€/l)": "e10",
    "super plus 98 e5 (€/l)": "petrol98",
    "super plus 98 e10 (€/l)": "petrol98",
    "road diesel b7 (€/l)": "diesel",
    "autogas lpg (at the pump) (€/l)": "lpg",
}


def _parse_lu_csv(csv_text: str, fetched_at: int | None = None) -> dict[str, dict[str, object]]:
    reader = csv.DictReader(io.StringIO(csv_text.lstrip("\ufeff")))
    best: dict[str, tuple[tuple[int, str], dict[str, object]]] = {}
    tz = ZoneInfo("Europe/Luxembourg")
    for row in reader:
        if not isinstance(row, dict):
            continue
        measure = (row.get("MEASURE") or "").strip().upper()
        if measure and measure != "PRIX":
            continue
        energy = (row.get("MOTOR_ENERGY") or "").strip().upper()
        grade = LU_ENERGY_TO_GRADE.get(energy)
        if not grade:
            continue
        unit_measure = (row.get("UNIT_MEASURE") or "").strip().upper()
        if unit_measure and unit_measure != "EUR_LI":
            continue
        unit_mult = (row.get("UNIT_MULT") or "").strip()
        if unit_mult and unit_mult != "0":
            continue
        period = (row.get("TIME_PERIOD") or "").strip()
        m = re.fullmatch(r"(\d{4})-(\d{2})-(\d{2})", period)
        if not m:
            continue
        try:
            dt = datetime(int(m.group(1)), int(m.group(2)), int(m.group(3)), tzinfo=tz)
        except ValueError:
            continue
        at = int(dt.timestamp())
        if fetched_at is not None and at > fetched_at:
            continue
        price = parse_decimal(row.get("OBS_VALUE"), "EUR")
        if price is None:
            continue
        order_key = (at, period)
        prev = best.get(grade)
        if prev is None or order_key > prev[0]:
            best[grade] = (order_key, make_price(grade, price, at=at))
    return {grade: entry for grade, (_, entry) in best.items()}


def parse_lu_payloads(
    petrol_csv: str,
    diesel_csv: str,
    lpg_csv: str,
    fetched_at: int,
) -> dict[str, object]:
    by_grade: dict[str, dict[str, object]] = {}
    for text in (petrol_csv, diesel_csv, lpg_csv):
        by_grade.update(_parse_lu_csv(text, fetched_at=fetched_at))
    max_prices = [by_grade[g] for g in ("diesel", "petrol95", "petrol98", "lpg") if g in by_grade]
    return {
        "country": "lu",
        "currency": "EUR",
        "fetchedAt": fetched_at,
        "sourceUpdatedAt": fetched_at,
        "stations": [],
        "maxPrices": max_prices,
    }


def _load_prev_lu_state(
    previous_dir: Path | None,
    prev_entry: dict[str, object] | None,
) -> tuple[dict[str, dict[str, object]], dict[str, int]]:
    prev_by_grade: dict[str, dict[str, object]] = {}
    prev_flow_fetched: dict[str, int] = {}
    if previous_dir is None or not prev_entry:
        return prev_by_grade, prev_flow_fetched
    filename = _safe_country_filename("lu", prev_entry.get("file"))
    path = previous_dir / filename
    if not path.is_file():
        return prev_by_grade, prev_flow_fetched
    try:
        prev_json = json.loads(gzip.decompress(path.read_bytes()).decode("utf-8"))
        if not isinstance(prev_json, dict):
            return prev_by_grade, prev_flow_fetched
        raw_prices = prev_json.get("maxPrices")
        if isinstance(raw_prices, list):
            for p in raw_prices:
                if isinstance(p, dict) and isinstance(p.get("grade"), str):
                    prev_by_grade[p["grade"]] = p
        raw_fetched_at = prev_json.get("fetchedAt")
        if isinstance(raw_fetched_at, int) and not isinstance(raw_fetched_at, bool):
            prev_file_fetched_at: int | None = raw_fetched_at
        elif isinstance(prev_entry.get("fetchedAt"), int) and not isinstance(prev_entry.get("fetchedAt"), bool):
            prev_file_fetched_at = int(prev_entry["fetchedAt"])  # type: ignore[arg-type]
        else:
            prev_file_fetched_at = None
        raw_flow_fetched = prev_json.get("flowFetchedAt")
        for flow_name, _, grades in LU_FLOWS:
            if (
                isinstance(raw_flow_fetched, dict)
                and isinstance(raw_flow_fetched.get(flow_name), int)
                and not isinstance(raw_flow_fetched.get(flow_name), bool)
            ):
                prev_flow_fetched[flow_name] = int(raw_flow_fetched[flow_name])
            elif any(g in prev_by_grade for g in grades) and prev_file_fetched_at is not None:
                prev_flow_fetched[flow_name] = prev_file_fetched_at
    except Exception:
        return {}, {}
    return prev_by_grade, prev_flow_fetched


def fetch_lu(
    fetched_at: int,
    previous_dir: Path | None = None,
    prev_entry: dict[str, object] | None = None,
    stale_fallbacks: list[str] | None = None,
) -> dict[str, object]:
    prev_by_grade, prev_flow_fetched = _load_prev_lu_state(previous_dir, prev_entry)
    by_grade: dict[str, dict[str, object]] = {}
    flow_fetched_at: dict[str, int] = {}
    any_fresh = False
    for flow_name, flow_id, flow_grades in LU_FLOWS:
        url = f"https://lustat.statec.lu/rest/data/LU1,{flow_id}/all?lastNObservations=5"
        try:
            _, raw = http_get(url, headers=LU_SDMX_HEADERS)
            parsed = _parse_lu_csv(decode_text(raw), fetched_at=fetched_at)
            if not parsed:
                raise ValueError(f"lu {flow_name} returned 0 max prices")
            by_grade.update(parsed)
            flow_fetched_at[flow_name] = fetched_at
            any_fresh = True
        except Exception as err:
            kept_flow = {g: prev_by_grade[g] for g in flow_grades if g in prev_by_grade}
            if kept_flow:
                by_grade.update(kept_flow)
                prev_ts = prev_flow_fetched.get(flow_name)
                if prev_ts is not None:
                    flow_fetched_at[flow_name] = prev_ts
                    if stale_fallbacks is not None and fetched_at - prev_ts > MAX_STALE_FALLBACK_SECONDS:
                        stale_fallbacks.append(f"lu:{flow_name}")
                print(
                    f"warning: lu {flow_name} fetch failed ({err}); kept {len(kept_flow)} previous grades",
                    file=sys.stderr,
                )
            else:
                print(f"warning: lu {flow_name} fetch failed ({err}); no previous grades", file=sys.stderr)
    max_prices = [by_grade[g] for g in ("diesel", "petrol95", "petrol98", "lpg") if g in by_grade]
    if not any_fresh or not max_prices:
        raise RuntimeError("lu: all flows failed or returned 0 max prices")
    return {
        "country": "lu",
        "currency": "EUR",
        "fetchedAt": fetched_at,
        "sourceUpdatedAt": fetched_at,
        "flowFetchedAt": flow_fetched_at,
        "stations": [],
        "maxPrices": max_prices,
    }


def _parse_be_day(raw: object, fetched_at: int | None = None) -> int | None:
    if not isinstance(raw, str):
        return None
    m = re.fullmatch(r"(\d{1,2})([A-Za-z]{3})(\d{2,4})", raw.strip())
    if not m:
        return None
    day = int(m.group(1))
    month = _EN_MONTHS.get(m.group(2).upper())
    if month is None:
        return None
    year_str = m.group(3)
    tz = ZoneInfo("Europe/Brussels")
    if len(year_str) == 2:
        ref_year = (
            datetime.fromtimestamp(fetched_at, tz=tz).year
            if fetched_at is not None
            else datetime.now(tz=tz).year
        )
        year = 2000 + int(year_str)
        if year > ref_year + 1:
            year = 1900 + int(year_str)
    else:
        year = int(year_str)
    if year < 2000:
        return None
    try:
        dt = datetime(year, month, day, tzinfo=tz)
    except ValueError:
        return None
    return int(dt.timestamp())


def parse_be_payload(payload: object, fetched_at: int) -> dict[str, object]:
    if not isinstance(payload, dict):
        raise ValueError("Belgium response must be a JSON object")
    facts = payload.get("facts")
    if not isinstance(facts, list):
        raise ValueError("Belgium response missing facts list")
    best: dict[str, tuple[int, float]] = {}
    for row in facts:
        if not isinstance(row, dict):
            continue
        product = re.sub(r"\s+", " ", str(row.get("Product") or "").strip().lower())
        grade = BE_PRODUCT_GRADES.get(product)
        if not grade:
            continue
        price = parse_decimal(row.get("Price incl. VAT"), "EUR")
        if price is None:
            continue
        day_at = _parse_be_day(row.get("Day"), fetched_at=fetched_at)
        if day_at is None or day_at > fetched_at:
            continue
        prev = best.get(grade)
        if prev is None or day_at > prev[0] or (day_at == prev[0] and price > prev[1]):
            best[grade] = (day_at, price)
    max_prices = [
        make_price(grade, best[grade][1], at=best[grade][0])
        for grade in ("diesel", "petrol95", "e10", "petrol98", "lpg")
        if grade in best
    ]
    return {
        "country": "be",
        "currency": "EUR",
        "fetchedAt": fetched_at,
        "sourceUpdatedAt": fetched_at,
        "stations": [],
        "maxPrices": max_prices,
    }


def fetch_be(fetched_at: int) -> dict[str, object]:
    url = "https://bestat.statbel.fgov.be/bestat/api/views/665e2960-bf86-4d64-b4a8-90f2d30ea892/result/JSON"
    _, raw = http_get(url)
    return parse_be_payload(json.loads(decode_text(raw)), fetched_at)


MAX_IS_ATOM_CLOCK_SKEW_SECONDS = 900


def _parse_atom_updated(atom_raw: bytes, fetched_at: int) -> int | None:
    m = re.search(rb"<updated>\s*([^<\s]+)\s*</updated>", atom_raw)
    if not m:
        return None
    try:
        text = m.group(1).decode("utf-8")
    except UnicodeDecodeError:
        return None
    at = parse_iso_dt(text)
    if at is None or at <= 0:
        return None
    if at > fetched_at:
        if at - fetched_at <= MAX_IS_ATOM_CLOCK_SKEW_SECONDS:
            return fetched_at
        return None
    return at


def parse_is_payload(
    payload: object,
    fetched_at: int,
    source_updated_at: int | None = None,
) -> dict[str, object]:
    if not isinstance(payload, dict):
        raise ValueError("Iceland response must be a JSON object")
    rows = payload.get("stations")
    if not isinstance(rows, list):
        raise ValueError("Iceland response missing stations list")
    if source_updated_at is None or source_updated_at <= 0:
        raise ValueError("Iceland response missing valid sourceUpdatedAt")
    if source_updated_at > fetched_at + MAX_IS_ATOM_CLOCK_SKEW_SECONDS:
        raise ValueError(f"Iceland sourceUpdatedAt {source_updated_at} ahead of fetchedAt {fetched_at}")
    at = min(source_updated_at, fetched_at)
    stations: list[dict[str, object]] = []
    for row in rows:
        if not isinstance(row, dict):
            continue
        sid = clean_text(row.get("key"))
        geo = row.get("geo")
        if not sid or not isinstance(geo, dict):
            continue
        try:
            lat = float(geo.get("lat"))  # type: ignore[arg-type]
            lon = float(geo.get("lon"))  # type: ignore[arg-type]
        except (TypeError, ValueError):
            continue
        coords = valid_coords("is", lat, lon)
        if not coords:
            continue
        prices: list[dict[str, object]] = []
        for field, grade in (("bensin95", "petrol95"), ("diesel", "diesel")):
            val = parse_decimal(row.get(field), currency="ISK")
            if val is not None:
                prices.append(make_price(grade, val, at=at, unit="L"))
        if not prices:
            continue
        stations.append(
            make_station(
                sid,
                coords[0],
                coords[1],
                clean_text(row.get("company")),
                clean_text(row.get("name")),
                None,
                prices,
            )
        )
    return {
        "country": "is",
        "currency": "ISK",
        "fetchedAt": fetched_at,
        "sourceUpdatedAt": at,
        "stations": stations,
    }


def fetch_is(fetched_at: int) -> dict[str, object]:
    url = "https://raw.githubusercontent.com/gasvaktin/gasvaktin/master/vaktin/gas.min.json"
    atom_url = "https://github.com/gasvaktin/gasvaktin/commits/master/vaktin/gas.min.json.atom"
    _, raw = http_get(url)
    _, atom_raw = http_get(atom_url)
    source_updated_at = _parse_atom_updated(atom_raw, fetched_at)
    if source_updated_at is None:
        raise ValueError("Iceland Atom feed missing valid <updated> timestamp")
    return parse_is_payload(json.loads(decode_text(raw)), fetched_at, source_updated_at=source_updated_at)


AU_PRODUCTS: tuple[tuple[int, str], ...] = (
    (1, "petrol91"),
    (2, "petrol95"),
    (4, "diesel"),
    (5, "lpg"),
    (6, "petrol98"),
    (10, "e85"),
    (11, "diesel_plus"),
)
AU_GRADE_ORDER = {grade: idx for idx, (_, grade) in enumerate(AU_PRODUCTS)}
MAX_AU_CLOCK_SKEW_SECONDS = 900
_PERTH_TZ = ZoneInfo("Australia/Perth")


def _parse_au_rfc2822_dt(raw: str | None, fetched_at: int) -> int | None:
    text = clean_text(raw)
    if not text:
        return None
    try:
        dt = parsedate_to_datetime(text)
    except (TypeError, ValueError, IndexError):
        return None
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=_PERTH_TZ)
    at = int(dt.astimezone(timezone.utc).timestamp())
    if at <= 0:
        return None
    if at > fetched_at:
        if at - fetched_at <= MAX_AU_CLOCK_SKEW_SECONDS:
            return fetched_at
        return None
    return at


AU_DAY_START_HOUR = 6
# Petrol 91 and Diesel are what most WA drivers fill up with: a run without them keeps the last file.
AU_CORE_GRADES = ("petrol91", "diesel")


def au_valid_day(at: int) -> date:
    """The FuelWatch day whose prices hold at [at]: day D holds from D 06:00 to D+1 06:00 Perth."""
    local = datetime.fromtimestamp(at, _PERTH_TZ)
    if local.hour < AU_DAY_START_HOUR:
        return local.date() - timedelta(days=1)
    return local.date()


def _au_day_start(day: date) -> int:
    return int(datetime(day.year, day.month, day.day, AU_DAY_START_HOUR, 0, 0, tzinfo=_PERTH_TZ).timestamp())


def _parse_strict_xml_root(xml_bytes: bytes, label: str) -> ET.Element:
    """Parses XML bytes strictly, refusing non-UTF-8 encodings, NUL characters, DTDs, or entities."""
    try:
        text = xml_bytes.decode("utf-8-sig", errors="strict")
    except UnicodeDecodeError as err:
        raise ValueError(f"{label} XML is not UTF-8: {err}") from err
    # A NUL is never in a UTF-8 feed; UTF-16 without a BOM decodes as UTF-8 with NULs between letters.
    if "\x00" in text:
        raise ValueError(f"{label} XML contains NUL characters")
    if re.search(r"<!(?:DOCTYPE|ENTITY)\b", text, re.IGNORECASE):
        raise ValueError(f"{label} XML contains disallowed DOCTYPE/ENTITY")
    return ET.fromstring(text)


def _au_channel(xml_bytes: bytes) -> ET.Element:
    """Parses one FuelWatch RSS answer, refusing anything but UTF-8 without DTDs or entities."""
    root = _parse_strict_xml_root(xml_bytes, "Australia FuelWatch")
    channel = root.find("channel")
    if channel is None:
        raise ValueError("Australia FuelWatch RSS missing <channel>")
    return channel


def _au_feed_days(xml_bytes: bytes) -> set[str]:
    return {clean_text(item.findtext("date")) or "" for item in _au_channel(xml_bytes).findall("item")}


def _format_au_suburb(raw: str | None) -> str | None:
    text = clean_text(raw)
    if not text:
        return None
    return text.title() if text.isupper() else text


def _au_station_id(name: str, address: str | None, location: str | None) -> str:
    key = "|".join((name.lower(), (address or "").lower(), (location or "").lower()))
    digest = hashlib.sha256(key.encode("utf-8")).hexdigest()[:12]
    return f"wa-{digest}"


def parse_au_feeds(
    feeds: list[tuple[str, bytes]],
    fetched_at: int,
    previous_grade_counts: dict[str, int] | None = None,
) -> dict[str, object]:
    """Merges FuelWatch's product feeds, keeping only the day whose prices hold at [fetched_at].

    Every price is stamped with its day's 06:00 Perth, when it starts to hold. Raises when Petrol 91 or
    Diesel has no price, or fewer than 70 % of [previous_grade_counts], so the previous file is kept.
    """
    valid_day = au_valid_day(fetched_at)
    valid_day_text = valid_day.isoformat()
    valid_from = _au_day_start(valid_day)
    stations_by_id: dict[str, dict[str, object]] = {}
    prices_by_station: dict[str, dict[str, dict[str, object]]] = {}
    build_times: list[int] = []

    for grade, xml_bytes in feeds:
        if grade not in AU_GRADE_ORDER:
            continue
        channel = _au_channel(xml_bytes)
        build_at = _parse_au_rfc2822_dt(channel.findtext("lastBuildDate"), fetched_at)
        if build_at is None:
            raise ValueError("Australia FuelWatch RSS missing valid <lastBuildDate>")
        build_times.append(build_at)

        for item in channel.findall("item"):
            # Another day's prices do not hold now: neither yesterday's after 06:00 nor today's before.
            if clean_text(item.findtext("date")) != valid_day_text:
                continue
            name = clean_text(item.findtext("trading-name"))
            if not name:
                continue
            try:
                lat = float(clean_text(item.findtext("latitude")) or "")
                lon = float(clean_text(item.findtext("longitude")) or "")
            except ValueError:
                continue
            coords = valid_coords("au", lat, lon)
            if not coords:
                continue
            raw_price = clean_text(item.findtext("price"))
            if not raw_price:
                continue
            try:
                cents = float(raw_price.replace(",", "."))
            except ValueError:
                continue
            if cents != cents:  # NaN
                continue
            price_aud = parse_decimal(cents / 100.0, currency="AUD")
            if price_aud is None:
                continue
            item_at = valid_from

            brand = clean_text(item.findtext("brand"))
            street = clean_text(item.findtext("address"))
            suburb = _format_au_suburb(item.findtext("location"))
            address = ", ".join(p for p in (street, suburb) if p) or None
            sid = _au_station_id(name, street, suburb)

            if sid not in stations_by_id:
                stations_by_id[sid] = {
                    "id": sid,
                    "lat": coords[0],
                    "lon": coords[1],
                    "brand": brand,
                    "name": name,
                    "address": address,
                }
                prices_by_station[sid] = {}
            else:
                existing = stations_by_id[sid]
                if not existing.get("brand") and brand:
                    existing["brand"] = brand
                if not existing.get("address") and address:
                    existing["address"] = address

            _upsert_min_grade_price(prices_by_station[sid], grade, price_aud, item_at, "L")

    if not build_times:
        raise ValueError("Australia FuelWatch feeds missing valid <lastBuildDate>")
    # Every price holds from the day's 06:00, also when a feed was built before it (Day=yesterday).
    source_updated_at = valid_from

    for grade in AU_CORE_GRADES:
        count = sum(1 for grade_map in prices_by_station.values() if grade in grade_map)
        if count == 0:
            raise ValueError(f"Australia FuelWatch has no {grade} prices for {valid_day_text}")
        prev = (previous_grade_counts or {}).get(grade, 0)
        if prev > 0 and count < prev * MIN_STATION_KEEP_RATIO:
            raise ValueError(f"Australia FuelWatch has {count} {grade} prices (< 70% of previous {prev})")

    stations: list[dict[str, object]] = []
    for sid in sorted(stations_by_id):
        grade_map = prices_by_station[sid]
        if not grade_map:
            continue
        ordered_prices = [grade_map[g] for g in sorted(grade_map, key=lambda k: AU_GRADE_ORDER[k])]
        meta = stations_by_id[sid]
        stations.append(
            make_station(
                sid,
                float(meta["lat"]),  # type: ignore[arg-type]
                float(meta["lon"]),  # type: ignore[arg-type]
                meta["brand"],  # type: ignore[arg-type]
                meta["name"],  # type: ignore[arg-type]
                meta["address"],  # type: ignore[arg-type]
                ordered_prices,
            )
        )

    return {
        "country": "au",
        "currency": "AUD",
        "fetchedAt": fetched_at,
        "sourceUpdatedAt": source_updated_at,
        "stations": stations,
    }


def _positive_int(value: object) -> int | None:
    if isinstance(value, int) and not isinstance(value, bool) and value > 0:
        return value
    return None


def _load_prev_json(
    country: str,
    previous_dir: Path | None,
    prev_entry: dict[str, object] | None,
) -> dict[str, object] | None:
    if previous_dir is None or not prev_entry:
        return None
    path = previous_dir / _safe_country_filename(country, prev_entry.get("file"))
    if not path.is_file():
        return None
    try:
        prev_json = json.loads(gzip.decompress(path.read_bytes()).decode("utf-8"))
    except Exception as err:
        print(f"warning: {country}: ignoring unreadable previous file: {err}", file=sys.stderr)
        return None
    return prev_json if isinstance(prev_json, dict) else None


def _load_prev_grade_counts(
    country: str,
    previous_dir: Path | None,
    prev_entry: dict[str, object] | None,
    prev_json: dict[str, object] | None = None,
) -> dict[str, int]:
    counts: dict[str, int] = {}
    if prev_json is None:
        prev_json = _load_prev_json(country, previous_dir, prev_entry)
    if prev_json is None:
        return counts
    raw_stations = prev_json.get("stations")
    for st in raw_stations if isinstance(raw_stations, list) else []:
        prices = st.get("prices") if isinstance(st, dict) else None
        grades = {p.get("grade") for p in prices if isinstance(p, dict)} if isinstance(prices, list) else set()
        for grade in grades:
            if isinstance(grade, str):
                counts[grade] = counts.get(grade, 0) + 1
    return counts


def _load_prev_mx_state(
    previous_dir: Path | None,
    prev_entry: dict[str, object] | None,
) -> tuple[dict[str, int], dict[tuple[str, str], float], dict[tuple[str, str], int], int | None]:
    prev_json = _load_prev_json("mx", previous_dir, prev_entry)
    if prev_json is None:
        return {}, {}, {}, None
    counts = _load_prev_grade_counts("mx", previous_dir, prev_entry, prev_json=prev_json)
    prev_prices: dict[tuple[str, str], float] = {}
    prev_price_times: dict[tuple[str, str], int] = {}
    raw_stations = prev_json.get("stations")
    for st in raw_stations if isinstance(raw_stations, list) else []:
        if not isinstance(st, dict):
            continue
        sid = st.get("id")
        if not isinstance(sid, str) or not sid:
            continue
        prices = st.get("prices")
        if not isinstance(prices, list):
            continue
        for p in prices:
            if not isinstance(p, dict):
                continue
            grade = p.get("grade")
            raw_price = p.get("price")
            if not isinstance(grade, str) or not isinstance(raw_price, (int, float)) or isinstance(raw_price, bool):
                continue
            prev_prices[(sid, grade)] = round(float(raw_price), 3)
            at = _positive_int(p.get("at"))
            if at is not None:
                prev_price_times[(sid, grade)] = at
    prev_source_updated = (
        _positive_int(prev_json.get("sourceUpdatedAt"))
        or _positive_int((prev_entry or {}).get("sourceUpdatedAt"))
        or _positive_int(prev_json.get("fetchedAt"))
        or _positive_int((prev_entry or {}).get("fetchedAt"))
    )
    return counts, prev_prices, prev_price_times, prev_source_updated


def _au_feed_url(product_id: int, day: str) -> str:
    return f"https://www.fuelwatch.wa.gov.au/fuelwatch/fuelWatchRSS?Product={product_id}&Day={day}"


def fetch_au(
    fetched_at: int,
    previous_dir: Path | None = None,
    prev_entry: dict[str, object] | None = None,
) -> dict[str, object]:
    # Day=today follows the calendar: before 06:00 Perth it already shows prices that hold only
    # from 06:00, so the day that holds now is then Day=yesterday.
    valid_day_text = au_valid_day(fetched_at).isoformat()
    feeds: list[tuple[str, bytes]] = []
    for product_id, grade in AU_PRODUCTS:
        _, raw = http_get(_au_feed_url(product_id, "today"))
        if valid_day_text not in _au_feed_days(raw):
            _, raw = http_get(_au_feed_url(product_id, "yesterday"))
        feeds.append((grade, raw))
    return parse_au_feeds(feeds, fetched_at, _load_prev_grade_counts("au", previous_dir, prev_entry))


MX_GRADE_MAP = {
    "regular": "petrol87",
    "premium": "petrol91",
    "diesel": "diesel",
}
MX_GRADE_ORDER = {"petrol87": 0, "petrol91": 1, "diesel": 2}
MX_CORE_GRADES = ("petrol87", "petrol91", "diesel")
MAX_MX_CLOCK_SKEW_SECONDS = 900


def _mx_root(xml_bytes: bytes, feed_name: str) -> ET.Element:
    root = _parse_strict_xml_root(xml_bytes, f"Mexico CRE {feed_name}")
    if root.tag != "places":
        raise ValueError(f"Mexico CRE {feed_name} XML missing <places> root")
    return root


def parse_mx_feeds(
    places_bytes: bytes,
    prices_bytes: bytes,
    fetched_at: int,
    previous_grade_counts: dict[str, int] | None = None,
    source_updated: int | None = None,
    previous_prices: dict[tuple[str, str], float] | None = None,
    previous_price_times: dict[tuple[str, str], int] | None = None,
    previous_source_updated: int | None = None,
) -> dict[str, object]:
    """Joins Mexico CRE's stations and prices XML feeds into a compact MXN payload."""
    places_root = _mx_root(places_bytes, "places")
    prices_root = _mx_root(prices_bytes, "prices")
    valid_source_updated = _positive_int(source_updated)
    if valid_source_updated is not None and valid_source_updated > fetched_at + MAX_MX_CLOCK_SKEW_SECONDS:
        raise ValueError(f"Mexico CRE Last-Modified {valid_source_updated} ahead of fetchedAt {fetched_at}")

    places_by_id: dict[str, dict[str, object]] = {}
    for place_el in places_root.findall("place"):
        pid = clean_text(place_el.attrib.get("place_id"))
        if not pid:
            continue
        x_raw = clean_text(place_el.findtext("location/x"))
        y_raw = clean_text(place_el.findtext("location/y"))
        if not x_raw or not y_raw:
            continue
        try:
            lon = float(x_raw)
            lat = float(y_raw)
        except ValueError:
            continue
        if not (math.isfinite(lat) and math.isfinite(lon)):
            continue
        coords = valid_coords("mx", lat, lon)
        if not coords:
            continue
        places_by_id[pid] = {
            "id": f"cre-{pid}",
            "lat": coords[0],
            "lon": coords[1],
            "name": clean_text(place_el.findtext("name")),
        }

    min_prices_by_station: dict[str, dict[str, float]] = {}
    for price_el in prices_root.findall("place"):
        pid = clean_text(price_el.attrib.get("place_id"))
        if not pid or pid not in places_by_id:
            continue
        for gp in price_el.findall("gas_price"):
            raw_type = (gp.attrib.get("type") or "").strip().lower()
            grade = MX_GRADE_MAP.get(raw_type)
            if grade is None:
                continue
            price_mxn = parse_decimal(gp.text, currency="MXN")
            if price_mxn is None:
                continue
            station_grades = min_prices_by_station.setdefault(pid, {})
            prev_val = station_grades.get(grade)
            if prev_val is None or price_mxn < prev_val:
                station_grades[grade] = price_mxn

    for grade in MX_CORE_GRADES:
        count = sum(1 for grade_map in min_prices_by_station.values() if grade in grade_map)
        if count == 0:
            raise ValueError(f"Mexico CRE feed has no {grade} prices")
        prev = (previous_grade_counts or {}).get(grade, 0)
        if prev > 0 and count < prev * MIN_STATION_KEEP_RATIO:
            raise ValueError(f"Mexico CRE feed has {count} {grade} prices (< 70% of previous {prev})")

    current_prices: dict[tuple[str, str], float] = {
        (f"cre-{pid}", grade): price
        for pid, grade_map in min_prices_by_station.items()
        for grade, price in grade_map.items()
    }
    if valid_source_updated is not None:
        effective_at = min(valid_source_updated, fetched_at)
    elif previous_prices and current_prices == previous_prices:
        # CRE often omits Last-Modified; an unchanged snapshot keeps the previous file's date so a
        # frozen feed ages out after rhythmHours instead of looking newly updated on every run.
        prev_ts = _positive_int(previous_source_updated)
        effective_at = min(prev_ts, fetched_at) if prev_ts is not None else fetched_at
    else:
        effective_at = fetched_at
    # CRE sends no per-price timestamps: a (station, grade) whose price is the same as in the
    # previous file keeps the time we first saw that price, so one changed price elsewhere (which
    # moves Last-Modified or the fetch time) does not make a station that never changes look fresh;
    # it turns Old after priceRhythmHours.
    price_times: dict[tuple[str, str], int] = {}
    for key, price in current_prices.items():
        prev_at = _positive_int((previous_price_times or {}).get(key))
        if prev_at is not None and (previous_prices or {}).get(key) == price:
            price_times[key] = min(prev_at, effective_at)

    stations: list[dict[str, object]] = []
    for pid in sorted(min_prices_by_station):
        grade_map = min_prices_by_station[pid]
        if not grade_map:
            continue
        meta = places_by_id[pid]
        sid = str(meta["id"])
        ordered_prices = [
            make_price(grade, grade_map[grade], at=price_times.get((sid, grade), effective_at), unit="L")
            for grade in sorted(grade_map, key=lambda k: MX_GRADE_ORDER[k])
        ]
        stations.append(
            make_station(
                sid,
                float(meta["lat"]),  # type: ignore[arg-type]
                float(meta["lon"]),  # type: ignore[arg-type]
                None,
                meta["name"],  # type: ignore[arg-type]
                None,
                ordered_prices,
            )
        )

    return {
        "country": "mx",
        "currency": "MXN",
        "fetchedAt": fetched_at,
        "sourceUpdatedAt": effective_at,
        "stations": stations,
    }


def fetch_mx(
    fetched_at: int,
    previous_dir: Path | None = None,
    prev_entry: dict[str, object] | None = None,
) -> dict[str, object]:
    _, places_raw = http_get("https://publicacionexterna.azurewebsites.net/publicaciones/places", timeout=60)
    headers, prices_raw = http_get("https://publicacionexterna.azurewebsites.net/publicaciones/prices", timeout=60)
    last_modified = None
    lm = headers.get("last-modified")
    if lm:
        try:
            dt = parsedate_to_datetime(lm)
            if dt is not None:
                if dt.tzinfo is None:
                    dt = dt.replace(tzinfo=timezone.utc)
                ts = int(dt.timestamp())
                if ts > 0:
                    last_modified = ts
        except (TypeError, ValueError, IndexError, OverflowError, OSError):
            last_modified = None
    prev_counts, prev_prices, prev_price_times, prev_source_updated = _load_prev_mx_state(previous_dir, prev_entry)
    return parse_mx_feeds(
        places_raw,
        prices_raw,
        fetched_at,
        prev_counts,
        source_updated=last_modified,
        previous_prices=prev_prices,
        previous_price_times=prev_price_times,
        previous_source_updated=prev_source_updated,
    )


_TAIPEI_TZ = ZoneInfo("Asia/Taipei")
TW_LIST_PRICE_URL = "https://vipmbr.cpc.com.tw/CPCSTN/ListPriceWebService.asmx/getCPCMainProdListPrice_XML"
TW_PRODUCT_GRADES = {
    "92無鉛汽油": "petrol92",
    "95無鉛汽油": "petrol95",
    "98無鉛汽油": "petrol98",
    "超級柴油": "diesel",
}
TW_CORE_GRADES = ("diesel", "petrol92", "petrol95", "petrol98")
MAX_TW_CLOCK_SKEW_SECONDS = 86400


def _parse_tw_roc_date(raw: object, fetched_at: int) -> int | None:
    text = clean_text(str(raw) if raw is not None else None)
    if not text or not re.fullmatch(r"\d{6,7}", text):
        return None
    roc_year = int(text[:-4])
    month = int(text[-4:-2])
    day = int(text[-2:])
    year = 1911 + roc_year
    if year < 2000:
        return None
    try:
        dt = datetime(year, month, day, 0, 0, 0, tzinfo=_TAIPEI_TZ)
    except ValueError:
        return None
    at = int(dt.astimezone(timezone.utc).timestamp())
    if at <= 0 or at > fetched_at + MAX_TW_CLOCK_SKEW_SECONDS:
        return None
    return min(at, fetched_at)


def parse_tw_xml(xml_bytes: bytes, fetched_at: int) -> dict[str, object]:
    """Parses CPC Taiwan's retail fuel price XML into a compact TWD national list-price payload."""
    root = _parse_strict_xml_root(xml_bytes, "Taiwan CPC")
    if root.tag != "Dataset":
        raise ValueError("Taiwan CPC XML missing <Dataset> root")
    best: dict[str, tuple[int, float]] = {}
    for table in root.findall("Table"):
        category = clean_text(table.findtext("型別名稱"))
        if category != "汽柴油零售":
            continue
        customer = clean_text(table.findtext("銷售對象")) or ""
        if not customer.startswith("一般自用客戶"):
            continue
        delivery = clean_text(table.findtext("交貨地點"))
        if delivery != "中油自營站":
            continue
        unit = re.sub(r"\s+", "", clean_text(table.findtext("計價單位")) or "")
        if unit != "元/公升":
            continue
        product = clean_text(table.findtext("產品名稱")) or ""
        grade = TW_PRODUCT_GRADES.get(product)
        if grade is None:
            continue
        price = parse_decimal(table.findtext("參考牌價_金額"), currency="TWD")
        if price is None:
            continue
        effective_at = _parse_tw_roc_date(table.findtext("牌價生效日期"), fetched_at)
        if effective_at is None:
            continue
        prev = best.get(grade)
        if prev is None or effective_at > prev[0] or (effective_at == prev[0] and price < prev[1]):
            best[grade] = (effective_at, price)
    for grade in TW_CORE_GRADES:
        if grade not in best:
            raise ValueError(f"Taiwan CPC feed missing {grade} price")
    list_prices = [make_price(grade, best[grade][1], at=best[grade][0], unit="L") for grade in TW_CORE_GRADES]
    return {
        "country": "tw",
        "currency": "TWD",
        "fetchedAt": fetched_at,
        "sourceUpdatedAt": fetched_at,
        "stations": [],
        "listPrices": list_prices,
    }


def fetch_tw(fetched_at: int) -> dict[str, object]:
    _, raw = http_get(TW_LIST_PRICE_URL)
    return parse_tw_xml(raw, fetched_at)


FETCHERS = {
    "fr": fetch_fr,
    "es": fetch_es,
    "it": fetch_it,
    "at": fetch_at,
    "pt": fetch_pt,
    "si": fetch_si,
    "hr": fetch_hr,
    "dk": fetch_dk,
    "lu": fetch_lu,
    "be": fetch_be,
    "is": fetch_is,
    "au": fetch_au,
    "mx": fetch_mx,
    "tw": fetch_tw,
}


MAX_STALE_FALLBACK_SECONDS = 3 * 86400
MIN_STATION_KEEP_RATIO = 0.7


def write_country_gz(out_dir: Path, country: str, payload: dict[str, object]) -> dict[str, object]:
    meta = SOURCES[country]
    out_payload = dict(payload)
    out_payload.setdefault("currency", meta["currency"])
    raw = json.dumps(out_payload, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
    gz_bytes = gzip.compress(raw, compresslevel=6, mtime=0)
    sha = hashlib.sha256(gz_bytes).hexdigest()
    filename = f"{country}-{sha[:8]}.json.gz"
    (out_dir / filename).write_bytes(gz_bytes)
    stations_list = out_payload.get("stations") or []
    max_prices_list = out_payload.get("maxPrices") or []
    list_prices_list = out_payload.get("listPrices") or []
    entry: dict[str, object] = {
        "country": country,
        "sourceName": meta["sourceName"],
        "sourceUrl": meta["sourceUrl"],
        "currency": meta["currency"],
        "rhythmHours": meta["rhythmHours"],
        "priceRhythmHours": meta["priceRhythmHours"],
        "fetchedAt": out_payload["fetchedAt"],
        "sourceUpdatedAt": out_payload["sourceUpdatedAt"],
        "stationCount": len(stations_list),  # type: ignore[arg-type]
        "file": filename,
        "sha256": sha,
        "sizeBytes": len(gz_bytes),
    }
    if max_prices_list:
        entry["maxPriceCount"] = len(max_prices_list)  # type: ignore[arg-type]
    if list_prices_list:
        entry["listPriceCount"] = len(list_prices_list)  # type: ignore[arg-type]
    return entry


def _safe_country_filename(country: str, raw_file: object) -> str:
    text = str(raw_file or "").strip()
    if re.fullmatch(rf"{re.escape(country)}(?:-[0-9a-f]{{8}})?\.json\.gz", text):
        return text
    return f"{country}.json.gz"


def build(
    countries: list[str],
    out_dir: Path,
    previous_dir: Path | None,
    now_epoch: int,
    stale_file: Path | None = None,
) -> dict[str, object]:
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
            params = inspect.signature(fetcher).parameters
            country_stale: list[str] = []
            kwargs: dict[str, object] = {}
            if "previous_dir" in params and "prev_entry" in params:
                kwargs["previous_dir"] = previous_dir
                kwargs["prev_entry"] = prev_entry
            if "stale_fallbacks" in params:
                kwargs["stale_fallbacks"] = country_stale
            data = fetcher(now_epoch, **kwargs)
            stations = data.get("stations") or []
            max_prices = data.get("maxPrices") or []
            list_prices = data.get("listPrices") or []
            if not stations and not max_prices and not list_prices:
                raise ValueError(f"{cc} returned 0 stations, 0 maxPrices, and 0 listPrices")
            if prev_count > 0 and len(stations) < prev_count * MIN_STATION_KEEP_RATIO:
                raise ValueError(
                    f"{cc} returned {len(stations)} stations (< 70% of previous {prev_count})"
                )
            prev_max_count = int(prev_entry.get("maxPriceCount") or 0) if prev_entry else 0
            if prev_max_count > 0 and len(max_prices) < prev_max_count * MIN_STATION_KEEP_RATIO:
                raise ValueError(
                    f"{cc} returned {len(max_prices)} maxPrices (< 70% of previous {prev_max_count})"
                )
            prev_list_count = int(prev_entry.get("listPriceCount") or 0) if prev_entry else 0
            if prev_list_count > 0 and len(list_prices) < prev_list_count * MIN_STATION_KEEP_RATIO:
                raise ValueError(
                    f"{cc} returned {len(list_prices)} listPrices (< 70% of previous {prev_list_count})"
                )
            entry = write_country_gz(out_dir, cc, data)
            manifest_countries.append(entry)
            stale_fallbacks.extend(country_stale)
            if max_prices and not stations:
                print(f"{cc}: {len(max_prices)} maxPrices -> {entry['sizeBytes']} B gz")
            elif list_prices and not stations:
                print(f"{cc}: {len(list_prices)} listPrices -> {entry['sizeBytes']} B gz")
            else:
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
                elif cc == "dk":
                    _, _, _, prev_chain_fetched = _load_prev_dk_state(previous_dir, prev_entry)
                    for chain, ts in prev_chain_fetched.items():
                        if now_epoch - ts > MAX_STALE_FALLBACK_SECONDS:
                            stale_fallbacks.append(f"dk:{chain}")
                elif cc == "lu":
                    _, prev_flow_fetched = _load_prev_lu_state(previous_dir, prev_entry)
                    for flow_name, ts in prev_flow_fetched.items():
                        if now_epoch - ts > MAX_STALE_FALLBACK_SECONDS:
                            stale_fallbacks.append(f"lu:{flow_name}")
            else:
                print(f"warning: {cc}: fetch failed ({err}); no previous file", file=sys.stderr)

    if not manifest_countries:
        raise RuntimeError("All country fuel builds failed with no fallback")

    manifest = {"version": 1, "builtAt": now_epoch, "countries": manifest_countries}
    (out_dir / "fuel-manifest.json").write_text(
        json.dumps(manifest, separators=(",", ":"), ensure_ascii=False),
        encoding="utf-8",
    )
    if stale_file is not None:
        stale_file.parent.mkdir(parents=True, exist_ok=True)
        stale_file.write_text(", ".join(stale_fallbacks), encoding="utf-8")
    elif stale_fallbacks:
        raise RuntimeError(
            f"Previous fuel build is older than 3 days for: {', '.join(stale_fallbacks)}"
        )
    return manifest


def main() -> int:
    parser = argparse.ArgumentParser(description="Build compact per-country fuel-price files.")
    parser.add_argument("--countries", nargs="+", default=list(SOURCES.keys()), choices=list(SOURCES.keys()))
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--previous-dir", type=Path, default=None)
    parser.add_argument("--now", type=int, default=int(time.time()))
    parser.add_argument("--stale-file", type=Path, default=None)
    args = parser.parse_args()
    build(args.countries, args.out, args.previous_dir, args.now, stale_file=args.stale_file)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
