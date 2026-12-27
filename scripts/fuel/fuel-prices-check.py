#!/usr/bin/env python3
"""Self-checks for scripts/fuel/build-fuel-prices.py without network access."""
from __future__ import annotations

import gzip
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest

HERE = Path(__file__).resolve().parent
SPEC = importlib.util.spec_from_file_location("build_fuel_prices", HERE / "build-fuel-prices.py")
assert SPEC and SPEC.loader
MOD = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MOD)


class BuildFuelPricesTest(unittest.TestCase):
    def test_fr_scales_1e5_coords_and_parses_maj(self):
        rows = [
            {
                "id": 25115001,
                "latitude": "4725741.3021458",
                "longitude": "592408.72885659",
                "adresse": "Z.A. les Salines",
                "ville": "Pouilley-les-Vignes",
                "gazole_prix": "1.919",
                "gazole_maj": "2026-12-26T07:45:06+00:00",
                "e10_prix": "1.959",
                "e10_maj": "2026-12-26 07:45:06",
            },
            {"id": 999, "latitude": "0", "longitude": "0", "gazole_prix": "1.5"},
        ]
        out = MOD.parse_fr_payload(rows, fetched_at=1_798_326_000, catalog_modified=1_798_325_900)
        self.assertEqual(1, len(out["stations"]))
        st = out["stations"][0]
        self.assertAlmostEqual(47.25741, st["lat"], places=5)
        self.assertAlmostEqual(5.92409, st["lon"], places=5)
        self.assertEqual("diesel", st["prices"][0]["grade"])
        self.assertEqual(1.919, st["prices"][0]["price"])
        self.assertEqual(3600, st["prices"][0]["at"] - st["prices"][1]["at"])
        self.assertEqual(1_798_325_900, out["sourceUpdatedAt"])

    def test_es_parses_commas_fecha_and_skips_agricultural_diesel(self):
        payload = {
            "Fecha": "27/12/2026 0:09:13",
            "ListaEESSPrecio": [
                {
                    "IDEESS": "4375",
                    "Rótulo": "REPSOL",
                    "Dirección": "AV. CASTILLA, 26",
                    "Municipio": "Abengibre",
                    "Latitud": "39,211417",
                    "Longitud (WGS84)": "-1,539167",
                    "Precio Gasoleo A": "1,539",
                    "Precio Gasoleo B": "1,269",
                    "Precio Gasolina 95 E5": "1,299",
                    "Precio Gas Natural Comprimido": "1,410",
                }
            ],
        }
        out = MOD.parse_es_payload(payload, fetched_at=1_798_326_000)
        st = out["stations"][0]
        grades = {p["grade"]: p for p in st["prices"]}
        self.assertIn("diesel", grades)
        self.assertIn("petrol95", grades)
        self.assertIn("cng", grades)
        self.assertEqual("kg", grades["cng"]["unit"])
        self.assertEqual(2, len(grades) - 1)  # diesel, petrol95, cng (no Gasoleo B)
        self.assertEqual("REPSOL", st["brand"])

    def test_it_joins_anagrafica_and_prezzo_with_self_serve_and_extraction_date(self):
        anag = "\n".join(
            [
                "Estrazione del 2026-12-25",
                "idImpianto|Gestore|Bandiera|Tipo Impianto|Nome Impianto|Indirizzo|Comune|Provincia|Latitudine|Longitudine",
                "3464|ENIMOOV|Agip Eni|Stradale|AREA 3464|VIA ROMA 1|MILANO|MI|45.4642|9.1900",
            ]
        )
        prezzo = "\n".join(
            [
                "Estrazione del 2026-12-25",
                "idImpianto|descCarburante|prezzo|isSelf|dtComu",
                "3464|Gasolio|2.179|1|24/12/2026 19:30:11",
                "3464|Gasolio|2.529|0|24/12/2026 19:30:13",
                "3464|Metano|2.149|0|24/12/2026 19:30:12",
            ]
        )
        out = MOD.parse_it_payload(anag, prezzo, fetched_at=1_798_326_000)
        st = out["stations"][0]
        self.assertEqual("Agip Eni", st["brand"])
        self.assertEqual(3, len(st["prices"]))
        self.assertTrue(any(p["grade"] == "diesel" and p.get("self") is True and p["price"] == 2.179 for p in st["prices"]))
        self.assertTrue(any(p["grade"] == "diesel" and p.get("self") is False and p["price"] == 2.529 for p in st["prices"]))
        self.assertTrue(any(p["grade"] == "cng" and p.get("unit") == "kg" for p in st["prices"]))

    def test_si_drops_placeholder_0001_and_heating_oil(self):
        out = MOD.parse_si_payload(
            franchises={1: "Petrol"},
            results=[
                {
                    "pk": 2048,
                    "franchise": 1,
                    "name": "PETROL TIVOLSKA",
                    "address": "TIVOLSKA CESTA 43",
                    "lat": 46.05807,
                    "lng": 14.50345,
                    "prices": {"95": 1.53, "dizel": 0.001, "avtoplin-lpg": 0.995, "KOEL": 1.15},
                }
            ],
            fetched_at=1_798_326_000,
        )
        st = out["stations"][0]
        grades = [p["grade"] for p in st["prices"]]
        self.assertEqual(["petrol95", "lpg"], grades)

    def test_hr_swaps_lat_long_drops_gas_bottles_and_keeps_last_modified(self):
        payload = {
            "obvezniks": [{"id": 5, "naziv": "Tifon"}],
            "vrsta_gorivas": [
                {"id": 8, "vrsta_goriva": "Eurodizel bez aditiva"},
                {"id": 20, "vrsta_goriva": "Smjesa UNP za boce sadržaja 7.5kg"},
            ],
            "gorivos": [
                {"id": 829, "vrsta_goriva_id": 8},
                {"id": 999, "vrsta_goriva_id": 20},
            ],
            "postajas": [
                {
                    "id": 1425,
                    "naziv": "SLANO",
                    "adresa": "Banići 40",
                    "mjesto": "Banići",
                    "obveznik_id": 5,
                    "long": "42.798694",
                    "lat": "17.850944",
                    "cjenici": [
                        {"id": 1, "gorivo_id": 829, "cijena": 1.64},
                        {"id": 2, "gorivo_id": 999, "cijena": 2.99},
                    ],
                }
            ],
        }
        out = MOD.parse_hr_payload(payload, fetched_at=1_798_326_000, last_modified=1_792_660_113)
        st = out["stations"][0]
        self.assertAlmostEqual(42.79869, st["lat"], places=5)
        self.assertAlmostEqual(17.85094, st["lon"], places=5)
        self.assertEqual(1_792_660_113, out["sourceUpdatedAt"])
        self.assertEqual([{"grade": "diesel", "price": 1.64, "at": 1_792_660_113}], st["prices"])

    def test_pt_parses_comma_euro_and_excludes_heating_diesel(self):
        rows = [
            {
                "Id": 78668,
                "Nome": "COPREL",
                "Marca": "GALP",
                "Combustivel": "GPL Auto",
                "Preco": "0,948 €",
                "DataAtualizacao": "2026-12-21 19:00",
                "Morada": "RUA A",
                "Municipio": "Mafra",
                "Latitude": 38.9516,
                "Longitude": -9.33227,
            },
            {
                "Id": 78668,
                "Nome": "COPREL",
                "Marca": "GALP",
                "Combustivel": "Gasóleo de aquecimento",
                "Preco": "1,400 €",
                "DataAtualizacao": "2026-12-21 19:00",
                "Morada": "RUA A",
                "Municipio": "Mafra",
                "Latitude": 38.9516,
                "Longitude": -9.33227,
            },
        ]
        out = MOD.parse_pt_rows(rows, fetched_at=1_798_326_000)
        st = out["stations"][0]
        self.assertEqual(1, len(st["prices"]))
        self.assertEqual(0.948, st["prices"][0]["price"])
        self.assertEqual("lpg", st["prices"][0]["grade"])

    def test_build_writes_manifest_and_keeps_previous_on_failure(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            prev = root / "prev"
            out = root / "out"
            prev.mkdir()
            prev_payload = {"country": "si", "fetchedAt": 100, "sourceUpdatedAt": 100, "stations": [{"id": "1", "lat": 46.05, "lon": 14.5, "prices": [{"grade": "diesel", "price": 1.65}]}]}
            prev_entry = MOD.write_country_gz(prev, "si", prev_payload)
            (prev / "fuel-manifest.json").write_text(json.dumps({"version": 1, "builtAt": 100, "countries": [prev_entry]}))

            orig = MOD.FETCHERS["si"]
            try:
                def fail(_now: int):
                    raise RuntimeError("upstream down")

                MOD.FETCHERS["si"] = fail
                manifest = MOD.build(["si"], out, prev, now_epoch=200)
            finally:
                MOD.FETCHERS["si"] = orig

            self.assertEqual(1, len(manifest["countries"]))
            self.assertEqual(100, manifest["countries"][0]["fetchedAt"])
            unpacked = json.loads(gzip.decompress((out / "si.json.gz").read_bytes()))
            self.assertEqual("1", unpacked["stations"][0]["id"])


if __name__ == "__main__":
    unittest.main()
