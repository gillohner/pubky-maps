#!/usr/bin/env python3
"""Self-checks for scripts/fuel/build-fuel-prices.py without network access."""
from __future__ import annotations

import gzip
import importlib.util
import io
import json
from pathlib import Path
import os
import re
import subprocess
import sys
import tempfile
import textwrap
import unittest

HERE = Path(__file__).resolve().parent
SPEC = importlib.util.spec_from_file_location("build_fuel_prices", HERE / "build-fuel-prices.py")
assert SPEC and SPEC.loader
MOD = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MOD)

PRUNE_SPEC = importlib.util.spec_from_file_location("prune_fuel_assets", HERE / "prune-fuel-assets.py")
assert PRUNE_SPEC and PRUNE_SPEC.loader
PRUNE_MOD = importlib.util.module_from_spec(PRUNE_SPEC)
PRUNE_SPEC.loader.exec_module(PRUNE_MOD)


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
        self.assertEqual(st["prices"][0]["at"], st["prices"][1]["at"])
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

    def test_hr_reads_the_file_the_ministrys_map_reads(self):
        asked = []
        original = MOD.http_get

        def fake_get(url, timeout=40, retries=3):
            asked.append(url)
            return {"last-modified": "Sun, 27 Dec 2026 05:40:28 GMT"}, b'{"postajas": [], "gorivos": []}'

        MOD.http_get = fake_get
        try:
            out = MOD.fetch_hr(1_798_350_000)
        finally:
            MOD.http_get = original
        self.assertEqual(asked, ["https://webservis.mzoe-gor.hr/data.gz"])
        self.assertEqual(out["sourceUpdatedAt"], 1_798_350_028)

    def test_fr_reads_the_mislabelled_offset_as_paris_time(self):
        row = {"id": 1, "latitude": "4700000", "longitude": "600000", "gazole_prix": "1.9"}
        expected = {"2026-12-27T06:16:23+00:00": 1_798_348_583, "2026-07-01T12:00:00+00:00": 1_782_900_000}
        for text, epoch in expected.items():
            out = MOD.parse_fr_payload([{**row, "gazole_maj": text}], fetched_at=1_798_350_000)
            self.assertEqual(epoch, out["stations"][0]["prices"][0]["at"])

    def test_hr_drops_prices_still_in_kuna(self):
        payload = {
            "vrsta_gorivas": [{"id": 8, "vrsta_goriva": "Eurodizel bez aditiva"}],
            "gorivos": [{"id": 829, "vrsta_goriva_id": 8}],
            "postajas": [
                {"id": n, "naziv": "X", "long": "45.8", "lat": "16.0", "cjenici": [{"gorivo_id": 829, "cijena": price}]}
                for n, price in ((1, 8.29), (2, 1.64))
            ],
        }
        out = MOD.parse_hr_payload(payload, fetched_at=1_798_350_000)
        self.assertEqual(["2"], [s["id"] for s in out["stations"]])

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
            filename = manifest["countries"][0]["file"]
            self.assertRegex(filename, r"^si-[0-9a-f]{8}\.json\.gz$")
            unpacked = json.loads(gzip.decompress((out / filename).read_bytes()))
            self.assertEqual("1", unpacked["stations"][0]["id"])

    def test_it_rhythm_covers_daily_delayed_extract_and_price_rhythms_stay_wide(self):
        # MIMIT publishes ~07:45Z with yesterday's 07:00Z snapshot (25 h to 49 h old); 60 h prevents daily false "Old".
        self.assertEqual(60, MOD.SOURCES["it"]["rhythmHours"])
        for cc in ("fr", "it", "pt", "hr"):
            self.assertGreaterEqual(MOD.SOURCES[cc]["priceRhythmHours"], 168)

    def test_partial_country_keeps_previous_and_stale_fallback_turns_red(self):
        def make_stations(count: int):
            return [
                {"id": str(i), "lat": 46.05 + i * 0.001, "lon": 14.5, "prices": [{"grade": "diesel", "price": 1.65}]}
                for i in range(count)
            ]

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            prev = root / "prev"
            out = root / "out"
            prev.mkdir()
            prev_payload = {"country": "si", "fetchedAt": 1_000_000, "sourceUpdatedAt": 1_000_000, "stations": make_stations(10)}
            prev_entry = MOD.write_country_gz(prev, "si", prev_payload)
            # Simulate Croatia whose upstream prices are 65 days old, while our download was recent.
            hr_payload = {"country": "hr", "fetchedAt": 1_000_000, "sourceUpdatedAt": 1_000_000 - 65 * 86400, "stations": make_stations(10)}
            hr_entry = MOD.write_country_gz(prev, "hr", hr_payload)
            (prev / "fuel-manifest.json").write_text(json.dumps({"version": 1, "builtAt": 1_000_000, "countries": [prev_entry, hr_entry]}))

            orig_si = MOD.FETCHERS["si"]
            orig_hr = MOD.FETCHERS["hr"]
            try:
                # Half a country (5 of 10 < 70%) keeps previous and prints warning.
                MOD.FETCHERS["si"] = lambda now: {"country": "si", "fetchedAt": now, "sourceUpdatedAt": now, "stations": make_stations(5)}
                MOD.FETCHERS["hr"] = lambda _now: (_ for _ in ()).throw(RuntimeError("hr down"))
                stderr_buf = io.StringIO()
                old_stderr = sys.stderr
                sys.stderr = stderr_buf
                try:
                    manifest = MOD.build(["si", "hr"], out, prev, now_epoch=1_000_000 + 2 * 86400)
                finally:
                    sys.stderr = old_stderr
                self.assertEqual(2, len(manifest["countries"]))
                self.assertEqual(10, manifest["countries"][0]["stationCount"])
                self.assertIn("warning:", stderr_buf.getvalue())
                self.assertIn("< 70% of previous 10", stderr_buf.getvalue())

                # > 3 days since previous download turns red.
                with self.assertRaises(RuntimeError):
                    MOD.build(["si"], root / "out_stale", prev, now_epoch=1_000_000 + 3 * 86400 + 1)
            finally:
                MOD.FETCHERS["si"] = orig_si
                MOD.FETCHERS["hr"] = orig_hr

    def test_workflow_prevents_latest_and_uploads_hashed_bundles_before_manifest(self):
        workflow_path = HERE.parent.parent / ".github" / "workflows" / "fuel-prices.yml"
        text = workflow_path.read_text(encoding="utf-8")
        self.assertIn("cancel-in-progress: false", text)
        create_match = re.search(r"gh release create fuel-prices[^\n]*(?:\n[ \t]+[^\n]*)*", text)
        edit_match = re.search(r"gh release edit fuel-prices[^\n]*", text)
        self.assertIsNotNone(create_match)
        self.assertIsNotNone(edit_match)
        self.assertIn("--prerelease", create_match.group(0))
        self.assertIn("--latest=false", create_match.group(0))
        self.assertIn("--prerelease", edit_match.group(0))
        self.assertIn("--latest=false", edit_match.group(0))
        bundle_pos = text.index("dist/*.json.gz")
        manifest_pos = text.index("gh release upload fuel-prices dist/fuel-manifest.json")
        prune_pos = text.index("prune-fuel-assets.py")
        self.assertLess(bundle_pos, manifest_pos)
        self.assertLess(manifest_pos, prune_pos)
        self.assertIn("--previous-manifest prev/fuel-manifest.json", text)
        self.assertIn("--min-age-seconds 3600", text)
        self.assertNotIn("--dir prev || true", text)
        download_block = text[text.index("download previous fuel prices"):text.index("build per-country fuel prices")]
        self.assertIn("gh release view fuel-prices", download_block)
        self.assertIn(".assets | length", download_block)

    def test_download_step_reads_the_answer_apart_from_gh_warnings(self):
        """The step that fetches the previous files, run as GitHub runs it, against a made-up gh
        that warns on stderr: the warning must not reach the asset count."""
        text = (HERE.parent.parent / ".github" / "workflows" / "fuel-prices.yml").read_text(encoding="utf-8")
        step = re.search(r"(?m)^ +- name: download previous fuel prices if present\n(?:(?! +- ).*\n)*", text)
        self.assertIsNotNone(step)
        run = re.search(r"(?m)^( +)run: \|\n((?:\1 .*\n|\n)*)", step.group(0))
        self.assertIsNotNone(run)
        script = textwrap.dedent(run.group(2))
        fake_gh = textwrap.dedent("""\
            #!/bin/sh
            echo "$*" >> "$GH_LOG"
            case "$1 $2 $FAKE" in
              "release view warn") echo "A new release of gh is available: 2.99.0" >&2; echo "$ASSETS" ;;
              "release view missing") echo "release not found" >&2; exit 1 ;;
              "release view down") echo "HTTP 502: Bad Gateway" >&2; exit 1 ;;
              "release download "*) ;;
              *) echo "unexpected: $*" >&2; exit 3 ;;
            esac
            """)
        cases = [
            # (fake answer, assets, exit status, previous files downloaded, words in the output)
            ("warn", "3", 0, True, ""),
            ("warn", "0", 0, False, "has no assets yet"),
            ("warn", "{}", 1, False, "gave no asset count"),
            ("missing", "", 0, False, "No previous fuel-prices release yet."),
            ("down", "", 1, False, "HTTP 502: Bad Gateway"),
        ]
        for fake, assets, status, downloaded, words in cases:
            with self.subTest(fake=fake, assets=assets), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                bin_dir = root / "bin"
                bin_dir.mkdir()
                (bin_dir / "gh").write_text(fake_gh, encoding="utf-8")
                (bin_dir / "gh").chmod(0o755)
                (root / "step.sh").write_text(script, encoding="utf-8")
                log = root / "gh.log"
                env = dict(os.environ, PATH=f"{bin_dir}{os.pathsep}{os.environ.get('PATH', '')}", GH_LOG=str(log),
                           FAKE=fake, ASSETS=assets, GITHUB_REPOSITORY="example/repo", RUNNER_TEMP=str(root))
                work = root / "work"
                work.mkdir()
                done = subprocess.run(["bash", "--noprofile", "--norc", "-eo", "pipefail", str(root / "step.sh")],
                                      cwd=work, env=env, capture_output=True, text=True, timeout=30)
                output = done.stdout + done.stderr
                self.assertEqual(status, done.returncode, output)
                calls = log.read_text(encoding="utf-8") if log.exists() else ""
                self.assertEqual(downloaded, "release download fuel-prices" in calls, output)
                self.assertIn(words, output)
                self.assertNotRegex(output, r"integer exp")  # "integer expression expected" or, bash 5.3, "integer expected"

    def test_prune_keeps_active_and_recent_assets(self):
        assets = [
            {"name": "fuel-manifest.json", "updatedAt": "2020-01-01T00:00:00Z"},
            {"name": "it-11111111.json.gz", "updatedAt": "2020-01-01T00:00:00Z"},
            {"name": "it-00000000.json.gz", "updatedAt": "2026-12-27T00:40:00Z"},  # 20m old: keep
            {"name": "it-old00000.json.gz", "updatedAt": "2026-12-26T22:00:00Z"},  # 3h old: prune
            {"name": "fr-old00000.json.gz", "updatedAt": "2026-12-26T23:00:00Z"},  # 2h old: prune
        ]
        now_epoch = PRUNE_MOD.parse_iso_epoch("2026-12-27T01:00:00Z")
        assert now_epoch is not None
        obsolete = PRUNE_MOD.select_obsolete_assets(
            assets,
            active_files={"it-11111111.json.gz"},
            now_epoch=now_epoch,
            min_age_seconds=3600,
        )
        self.assertEqual(["fr-old00000.json.gz", "it-old00000.json.gz"], obsolete)

    def test_prune_keeps_previous_manifest_files_even_when_old(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            prev_manifest = root / "prev-manifest.json"
            prev_manifest.write_text(
                json.dumps({"version": 1, "countries": [{"country": "it", "file": "it-prev0000.json.gz"}]}),
                encoding="utf-8",
            )
            previous_files = PRUNE_MOD.read_manifest_files(prev_manifest)
            self.assertEqual({"it-prev0000.json.gz"}, previous_files)
            self.assertEqual(set(), PRUNE_MOD.read_manifest_files(root / "missing.json"))

            assets = [
                {"name": "fuel-manifest.json", "updatedAt": "2020-01-01T00:00:00Z"},
                {"name": "it-curr0000.json.gz", "updatedAt": "2026-12-27T01:00:00Z"},
                {"name": "it-prev0000.json.gz", "updatedAt": "2026-12-26T22:00:00Z"},  # 3h old, in prev: keep
                {"name": "it-old00000.json.gz", "updatedAt": "2026-12-26T22:00:00Z"},  # 3h old, in neither: prune
            ]
            now_epoch = PRUNE_MOD.parse_iso_epoch("2026-12-27T01:00:00Z")
            assert now_epoch is not None
            obsolete = PRUNE_MOD.select_obsolete_assets(
                assets,
                active_files={"it-curr0000.json.gz"},
                now_epoch=now_epoch,
                min_age_seconds=3600,
                previous_files=previous_files,
            )
            self.assertEqual(["it-old00000.json.gz"], obsolete)


if __name__ == "__main__":
    unittest.main()
